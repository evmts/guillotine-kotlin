#!/usr/bin/env bash
# Inside cf_run.sh: boot AOSP API 35 with KVM, then run a DEX jar in ART.
set -euo pipefail
: "${ANDROID_HOME:?run with scripts/cf_run.sh}"
repo=https://dl.google.com/android/repository
scratch=$(mktemp -d /tmp/kotlin-art.XXXXXX)
export ANDROID_AVD_HOME="$scratch/avd"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
avd="$ANDROID_AVD_HOME/api35.avd"
sys="$ANDROID_HOME/system-images/android-35/default/x86_64"
mkdir -p "$avd" "$sys"
apt-get update -qq
apt-get install -y -qq adb unzip libx11-6 libxcomposite1 libxdamage1 libxext6 libxfixes3 libxkbcommon0 libpulse0 libnss3 libasound2 libgl1 >/dev/null
curl -fsSL --retry 2 "$repo/emulator-linux_x64-16982698.zip" -o "$scratch/emulator.zip" &
p=$!
curl -fsSL --retry 2 "$repo/sys-img/android/x86_64-35_r02.zip" -o "$scratch/sys.zip"
wait "$p"
curl -fsSL --retry 2 "$repo/platform-tools-latest-linux.zip" -o "$scratch/adb.zip"
unzip -qo "$scratch/adb.zip" -d "$ANDROID_HOME"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
unzip -qo "$scratch/emulator.zip" -d "$ANDROID_HOME"
unzip -qo "$scratch/sys.zip" -d "$(dirname "$sys")"
rm "$scratch"/*.zip
cat > "$ANDROID_AVD_HOME/api35.ini" <<CFG
avd.ini.encoding=UTF-8
path=$avd
target=android-35
CFG
cat > "$avd/config.ini" <<CFG
AvdId=api35
image.sysdir.1=system-images/android-35/default/x86_64/
abi.type=x86_64
hw.cpu.arch=x86_64
hw.ramSize=2048
hw.lcd.width=640
hw.lcd.height=480
hw.lcd.density=160
disk.dataPartition.size=768M
tag.id=default
target=android-35
CFG
emu="$ANDROID_HOME/emulator/emulator"
"$emu" -accel-check
"$emu" -avd api35 -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics -gpu swiftshader_indirect -cores 2 -port 5554 >"$scratch/emulator.log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT
export ANDROID_SERIAL=emulator-5554
for i in $(seq 1 180); do
    if [[ $(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]]; then break; fi
    if ! kill -0 "$pid" 2>/dev/null || [[ $i == 180 ]]; then tail -100 "$scratch/emulator.log"; exit 1; fi
    sleep 2
done
adb shell getprop ro.build.fingerprint
adb shell dalvikvm -showversion 2>&1 | head -10 || true
"$@"
