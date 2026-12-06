#!/usr/bin/env bash
# Run by android_run.sh in a NEED_BENCH Cloudflare container.
# Builds one DEX jar per source tree, AOT-compiles each with dex2oat64 and times
# them in the same emulator session against native Zig.
#   scripts/art_ab.sh label=srcroot [label=srcroot ...] -- [art_suite.py options]
set -euo pipefail
mkdir -p build
platform="$ANDROID_HOME/platforms/android-35/android.jar"
khome=$(cd "$(dirname "$(command -v kotlinc)")/.." && pwd)
target=/data/local/tmp/guillotine
adb shell mkdir -p "$target"
adb push /tmp/workloads "$target/" >/dev/null
labels=()
while (( $# )) && [[ $1 != -- ]]; do
    label=${1%%=*}
    root=${1#*=}
    shift
    kotlinc -no-jdk -classpath "$platform" -jvm-target 1.8 "$root/src/main/kotlin" "$root/src/cli/kotlin" \
        -d "build/$label-cli.jar" 2>"build/$label-kotlinc.log" || { tail -40 "build/$label-kotlinc.log" >&2; exit 1; }
    mkdir -p "build/$label-dex"
    if ! d8 --release --min-api 26 --lib "$platform" --output "build/$label-dex/engine.jar" "build/$label-cli.jar" \
        "$khome/lib/kotlin-stdlib.jar" >"build/$label-d8.log" 2>&1; then
        tail -80 "build/$label-d8.log" >&2
        exit 1
    fi
    adb shell mkdir -p "$target/$label/oat/x86_64"
    adb push "build/$label-dex/engine.jar" "$target/$label/engine.jar" >/dev/null
    adb shell chmod 444 "$target/$label/engine.jar"
    adb shell /apex/com.android.art/bin/dex2oat64 --dex-file="$target/$label/engine.jar" \
        --oat-file="$target/$label/oat/x86_64/engine.odex" --instruction-set=x86_64 \
        --class-loader-context='PCL[]' --compiler-filter=speed
    labels+=("$label")
done
[[ ${1:-} == -- ]] && shift
exec python3 scripts/art_suite.py --labels "${labels[*]}" "$@"
