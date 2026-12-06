#!/usr/bin/env bash
# Run by android_run.sh in a NEED_BENCH Cloudflare container. Measures the
# cryptographic precompiles on ART after dex2oat: allocations, field
# representations, JCA P-256 and, when BASELINE_DIR holds another source tree,
# before/after workload timings from the same device.
set -euo pipefail
mkdir -p build
platform="$ANDROID_HOME/platforms/android-35/android.jar"
khome=$(cd "$(dirname "$(command -v kotlinc)")/.." && pwd)
target=/data/local/tmp/guillotine-crypto
push_engine() {
    local name=$1; shift
    kotlinc -no-jdk -classpath "$platform" -jvm-target 1.8 "$@" -d "build/$name-classes.jar" 2>"build/$name-kotlinc.log" ||
        { tail -40 "build/$name-kotlinc.log" >&2; exit 1; }
    if ! d8 --release --min-api 26 --lib "$platform" --output "build/$name.jar" "build/$name-classes.jar" \
        "$khome/lib/kotlin-stdlib.jar" >"build/$name-d8.log" 2>&1; then
        tail -80 "build/$name-d8.log" >&2
        exit 1
    fi
    adb shell mkdir -p "$target/$name/oat/x86_64"
    adb push "build/$name.jar" "$target/$name/engine.jar" >/dev/null
    adb shell chmod 444 "$target/$name/engine.jar"
    adb shell /apex/com.android.art/bin/dex2oat64 --dex-file="$target/$name/engine.jar" \
        --oat-file="$target/$name/oat/x86_64/engine.odex" --instruction-set=x86_64 \
        --class-loader-context='PCL[]' --compiler-filter=speed
}
adb shell mkdir -p "$target"
adb push /tmp/workloads "$target/" >/dev/null
python3 - > build/precompile-inputs.tsv <<'PY'
import json
from pathlib import Path
root = Path("/tmp/workloads")
for work in json.loads((root / "manifest.json").read_text())["workloads"]:
    if work["name"].startswith("precompile_"):
        tx = json.loads((root / work["file"]).read_text())["tx"]
        print(work["name"][len("precompile_"):], int(tx["to"], 16), tx["input"], sep="\t")
PY
adb push build/precompile-inputs.tsv "$target/inputs.tsv" >/dev/null

push_engine checks src/main/kotlin src/artTest/kotlin/evm/CryptoArtChecks.kt
adb shell dalvikvm -Xss16m -cp "$target/checks/engine.jar" evm.CryptoArtChecksKt "$target/inputs.tsv" | tr -d '\r'

engines=(after)
push_engine after src/main/kotlin src/cli/kotlin
if [[ -n ${BASELINE_DIR:-} ]]; then
    push_engine before "$BASELINE_DIR/src/main/kotlin" "$BASELINE_DIR/src/cli/kotlin"
    engines=(before after)
fi
python3 - "$target" "${engines[@]}" <<'PY'
import json, subprocess, sys
target, engines = sys.argv[1], sys.argv[2:]
names = ["precompile_ecrecover", "precompile_p256verify", "precompile_bn254_pairing", "precompile_kzg",
         "precompile_bls12_381", "entry_point_v0_7"]
for name in names:
    for mode in ("warm", "cold"):
        row = {}
        for engine in engines + ["zig"]:
            if engine == "zig":
                cmd = ["/tmp/bins/guillotine-compare", "--engine", "guillotine", "--workload", f"/tmp/workloads/{name}.json"]
            else:
                cmd = ["adb", "shell", "dalvikvm", "-Xss16m", "-cp", f"{target}/{engine}/engine.jar", "evm.BenchKt",
                       "--workload", f"{target}/workloads/{name}.json"]
            out = subprocess.run(cmd + ["--mode", mode, "--warmup", "15", "--min-samples", "21", "--max-samples", "21",
                                        "--target-ms", "0"], text=True, capture_output=True)
            try:
                r = json.loads(out.stdout)
                assert r["status"] == "ok" and r["success"] is True
                row[engine] = r
            except (ValueError, KeyError, AssertionError):
                print("ERROR", engine, name, mode, (out.stderr + out.stdout)[-400:], flush=True)
        if len(row) == len(engines) + 1:
            assert len({(r["gas_used"], r["output_hex"]) for r in row.values()}) == 1, "outputs differ"
            cells = " ".join(f"{e}_us={row[e]['median_ns'] / 1e3:.1f}" for e in engines + ["zig"])
            gain = f" speedup={row['before']['median_ns'] / row['after']['median_ns']:.1f}x" if "before" in row else ""
            print("CRYPTO", name, mode, cells + gain, f"after_vs_zig={row['zig']['median_ns'] / row['after']['median_ns']:.3f}", flush=True)
PY
