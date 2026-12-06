#!/usr/bin/env bash
# Run by android_run.sh in a NEED_BENCH Cloudflare container.
set -euo pipefail
mkdir -p build
platform="$ANDROID_HOME/platforms/android-35/android.jar"
khome=$(cd "$(dirname "$(command -v kotlinc)")/.." && pwd)
kotlinc -no-jdk -classpath "$platform" -jvm-target 1.8 src/main/kotlin src/cli/kotlin -d build/android-cli.jar
if ! d8 --release --min-api 26 --lib "$platform" --output build/art.jar build/android-cli.jar "$khome/lib/kotlin-stdlib.jar" >build/art-d8.log 2>&1; then
    tail -80 build/art-d8.log >&2
    exit 1
fi
target=/data/local/tmp/guillotine
adb shell mkdir -p "$target"
adb push build/art.jar "$target/engine.jar" >/dev/null
adb shell chmod 444 "$target/engine.jar"
adb push /tmp/workloads "$target/" >/dev/null
if [[ ${ART_AOT:-0} == 1 ]]; then
    adb shell mkdir -p "$target/oat/x86_64"
    adb shell /apex/com.android.art/bin/dex2oat64 --dex-file="$target/engine.jar" \
        --oat-file="$target/oat/x86_64/engine.odex" --instruction-set=x86_64 \
        --class-loader-context='PCL[]' --compiler-filter=speed
    adb shell ls -l "$target/oat/x86_64/"
fi
if [[ ${1:-} == --suite ]]; then
    shift
    exec python3 scripts/parity.py --android "$@"
fi
run_art() {
    adb shell dalvikvm -Xss16m -cp "$target/engine.jar" evm.BenchKt "$@" | tr -d '\r'
}
for f in "${@:-factorial}"; do
    for mode in warm cold; do
        run_art --workload "$target/workloads/$f.json" --mode "$mode" --warmup 5 --iterations 7
    done
done
