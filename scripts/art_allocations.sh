#!/usr/bin/env bash
# Invoked by scripts/android_run.sh in a Cloudflare container.
set -euo pipefail
mkdir -p build
platform="$ANDROID_HOME/platforms/android-35/android.jar"
khome=$(cd "$(dirname "$(command -v kotlinc)")/.." && pwd)
kotlinc -no-jdk -classpath "$platform" -jvm-target 1.8 src/main/kotlin src/artTest/kotlin -d build/allocation-checks.jar
if ! d8 --release --min-api 26 --lib "$platform" --output build/art-allocations.jar build/allocation-checks.jar "$khome/lib/kotlin-stdlib.jar" >build/allocation-d8.log 2>&1; then
    tail -80 build/allocation-d8.log >&2
    exit 1
fi
target=/data/local/tmp/guillotine-allocations.jar
adb push build/art-allocations.jar "$target" >/dev/null
adb shell chmod 444 "$target"
adb shell dalvikvm -cp "$target" evm.AllocationChecksKt
