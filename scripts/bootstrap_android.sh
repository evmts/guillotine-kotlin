#!/usr/bin/env bash
# Cold start for a Cloudflare container without the R2 toolchain.
set -euo pipefail
if ! command -v unzip >/dev/null; then
  apt-get update -qq
  apt-get install -y -qq unzip >/dev/null
fi
root=/opt/android-kotlin
sdk="$root/android-sdk"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$sdk/platforms" "$sdk/build-tools"
cd "$tmp"
curl -fsSL --retry 3 https://github.com/JetBrains/kotlin/releases/download/v2.5.0/kotlin-compiler-2.5.0.zip -o kotlin.zip
echo "eed3e0c994d7588d27f74e80c5623a97118006d78ed2c5bb756af97903815a27  kotlin.zip" | sha256sum -c -
unzip -q kotlin.zip -d "$root"
# Archive names and checksums from Google's repository2-3.xml.
repo=https://dl.google.com/android/repository
curl -fsSL --retry 3 "$repo/platform-35_r02.zip" -o platform.zip
curl -fsSL --retry 3 "$repo/build-tools_r35_linux.zip" -o build-tools.zip
echo "0bb560a90a7a2cbd0dd8348224d518b638fe7949  platform.zip" | sha1sum -c -
echo "2cfaa0bbb2336e9ec18ed3ecea84fa2e2af607bc  build-tools.zip" | sha1sum -c -
unzip -q platform.zip -d platform
unzip -q build-tools.zip -d tools
mv platform/* "$sdk/platforms/android-35"
mv tools/* "$sdk/build-tools/35.0.0"
