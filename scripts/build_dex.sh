#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
sdk=${ANDROID_HOME:?Run through scripts/cf_run.sh}
platform="$sdk/platforms/android-35/android.jar"
tools="$sdk/build-tools/35.0.0"
khome=$(cd "$(dirname "$(command -v kotlinc)")/.." && pwd)
stdlib="$khome/lib/kotlin-stdlib.jar"
mkdir -p build/dex
kotlinc -version 2>&1 | tee build/kotlin.version
grep -Eq 'kotlinc-jvm 2\.5\.0([ (]|$)' build/kotlin.version
kotlinc -no-jdk -classpath "$platform" -jvm-target 1.8 src/main/kotlin -d build/guillotine.jar
# The Android library consumer supplies kotlin-stdlib. Resolve its symbols as a
# classpath dependency so this audit counts only the engine shipped in the AAR.
if ! "$tools/d8" --release --min-api 26 --lib "$platform" --classpath "$stdlib" \
    --output build/dex build/guillotine.jar >build/d8.log 2>&1; then
    cat build/d8.log >&2
    exit 1
fi
printf 'D8 diagnostic lines: %s (build/d8.log)\n' "$(wc -l < build/d8.log)"
"$tools/dexdump" -d build/dex/classes.dex > build/dexdump.txt
python3 scripts/audit_dex.py build/dex/classes.dex build/dexdump.txt
