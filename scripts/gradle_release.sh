#!/usr/bin/env bash
# Android Gradle release build of the library AAR. Run through scripts/cf_run.sh.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Run through scripts/cf_run.sh}"
version=9.1.0
gradle=/tmp/gradle-$version/bin/gradle
if [[ ! -x $gradle ]]; then
    command -v unzip >/dev/null || { apt-get update -qq && apt-get install -y -qq unzip >/dev/null; }
    curl -fsSL --retry 3 "https://services.gradle.org/distributions/gradle-$version-bin.zip" -o /tmp/gradle.zip
    unzip -q /tmp/gradle.zip -d /tmp
fi
echo "sdk.dir=$ANDROID_HOME" > local.properties
"$gradle" --no-daemon --console=plain -q assembleRelease
aar=$(ls build/outputs/aar/*-release.aar)
work=$(mktemp -d)
unzip -q "$aar" -d "$work"
unzip -l "$work/classes.jar" | grep -q 'evm/Vm.class'
unzip -l "$work/classes.jar" | grep -q 'evm/Schedule.class'
grep -q 'Levm/Vm;->tier1' "$work/baseline-prof.txt"
printf 'Release AAR %s: %s bytes, %s engine classes, baseline profile %s rules\n' "$aar" "$(stat -c %s "$aar")" \
    "$(unzip -l "$work/classes.jar" | grep -c 'evm/.*\.class')" "$(wc -l < "$work/baseline-prof.txt")"
