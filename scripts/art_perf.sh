#!/usr/bin/env bash
# Run by android_run.sh in a NEED_BENCH Cloudflare container.
# Samples the AOT-compiled benchmark with simpleperf's cpu-clock and prints hot symbols.
#   scripts/art_perf.sh workload:mode:samples [...]
set -euo pipefail
mkdir -p build
platform="$ANDROID_HOME/platforms/android-35/android.jar"
khome=$(cd "$(dirname "$(command -v kotlinc)")/.." && pwd)
target=/data/local/tmp/guillotine-perf
kotlinc -no-jdk -classpath "$platform" -jvm-target 1.8 src/main/kotlin src/cli/kotlin -d build/perf-cli.jar 2>build/perf-kotlinc.log
mkdir -p build/perf-dex
d8 --release --min-api 26 --lib "$platform" --output build/perf-dex/engine.jar build/perf-cli.jar "$khome/lib/kotlin-stdlib.jar" >build/perf-d8.log 2>&1
adb shell mkdir -p "$target/oat/x86_64"
adb push build/perf-dex/engine.jar "$target/engine.jar" >/dev/null
adb push /tmp/workloads "$target/" >/dev/null
adb shell /apex/com.android.art/bin/dex2oat64 --dex-file="$target/engine.jar" --oat-file="$target/oat/x86_64/engine.odex" \
    --instruction-set=x86_64 --class-loader-context='PCL[]' --compiler-filter=speed --generate-debug-info
for spec in "$@"; do
    IFS=: read -r work mode samples <<<"$spec"
    echo "== PERF $work $mode"
    adb shell "cd /data/local/tmp && simpleperf record -e cpu-clock -f 4000 -o $target/perf.data dalvikvm -Xss16m -cp $target/engine.jar evm.BenchKt --workload $target/workloads/$work.json --mode $mode --warmup 20 --min-samples $samples --max-samples $samples --target-ms 0 >/dev/null 2>$target/record.log; simpleperf report -i $target/perf.data --sort dso,symbol 2>/dev/null | head -${PERF_LINES:-45}" | tr -d '\r' | cut -c1-220 || { adb shell cat "$target/record.log" | tail -5; }
done
