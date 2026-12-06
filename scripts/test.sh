#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build
python3 scripts/precompile_vectors.py "$@"
kotlinc src/main/kotlin src/test/kotlin -include-runtime -d build/tests.jar
java -Xss16m -cp build/tests.jar evm.ChecksKt
