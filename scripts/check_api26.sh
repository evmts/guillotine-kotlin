#!/usr/bin/env bash
# Compile against the minimum platform, then resolve every reachable DEX reference there.
set -euo pipefail
cd "$(dirname "$0")/.."
platform="${ANDROID_HOME:?Run through scripts/cf_run.sh}/platforms/android-26/android.jar"
work=build/api26
mkdir -p "$work/dex"
if [[ ! -f "$platform" ]]; then
  platform="$work/android.jar"
  curl -fsSL --retry 3 https://dl.google.com/android/repository/platform-26_r02.zip -o "$work/platform.zip"
  echo "e4ae5d7aa557a3c827135838ee400da8443ac4ef  $work/platform.zip" | sha1sum -c -
  unzip -p "$work/platform.zip" '*/android.jar' > "$platform"
fi
khome=$(cd "$(dirname "$(command -v kotlinc)")/.." && pwd)
annotations="$khome/lib/annotations-13.0.jar"
r8="$ANDROID_HOME/build-tools/35.0.0/lib/d8.jar"
kotlinc -no-jdk -classpath "$platform" -jvm-target 1.8 src/main/kotlin -d "$work/library.jar"
cat > "$work/keep.pro" <<'RULES'
-keep class evm.** { *; }
-dontobfuscate
-dontoptimize
RULES
# Keep all core entry points and their transitive Kotlin stdlib calls.
java -cp "$r8" com.android.tools.r8.R8 --release --min-api 26 --lib "$platform" \
  --lib "$annotations" --pg-conf "$work/keep.pro" --output "$work/dex" \
  "$work/library.jar" "$khome/lib/kotlin-stdlib.jar" > "$work/r8.log" 2>&1 || { cat "$work/r8.log"; exit 1; }
java -cp "$r8" com.android.tools.r8.tracereferences.TraceReferences --check \
  --lib "$platform" --source "$work/dex/classes.dex"
echo 'Android API 26 core compilation and reachable DEX reference check passed'
