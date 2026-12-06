#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build
kotlinc -jvm-target 1.8 src/main/kotlin src/cli/kotlin -include-runtime -d build/cli.jar
