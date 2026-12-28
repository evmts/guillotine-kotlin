"""Run within NEED_BENCH=1 scripts/cf_run.sh after scripts/build_cli.sh."""
import argparse
import json
import math
import re
from pathlib import Path
import subprocess
import sys

parser = argparse.ArgumentParser()
parser.add_argument("--filter", default="")
parser.add_argument("--android", action="store_true", help="execute Kotlin on the booted API 35 device")
parser.add_argument("--warmup", type=int, default=2)
parser.add_argument("--samples", type=int, default=3)
opt = parser.parse_args()
if opt.samples < 1 or opt.warmup < 0:
    parser.error("samples must be positive and warmup nonnegative")
root = Path("/tmp/workloads")
manifest = json.loads((root / "manifest.json").read_text())["workloads"]
if len(manifest) != 45 or any(len({w[k] for w in manifest}) != 45 for k in ("name", "file")):
    sys.exit("expected 45 distinct workloads")
passed = checked = 0
for work in manifest:
    if opt.filter not in work["name"]:
        continue
    for mode in ("warm", "cold"):
        checked += 1
        rows = []
        for exe, engine in (("/tmp/bins/guillotine-compare","guillotine"), ("./guillotine-kotlin-bench","guillotine-kotlin")):
            cmd = [exe]
            workload_path = str(root / work["file"])
            if opt.android and engine == "guillotine-kotlin":
                target = "/data/local/tmp/guillotine"
                cmd = ["adb","shell","dalvikvm","-Xss16m","-cp",target+"/engine.jar","evm.BenchKt"]
                workload_path = target+"/workloads/"+work["file"]
            proc = subprocess.run(cmd + ["--engine", engine, "--mode", mode, "--workload", workload_path,
                "--min-samples", str(opt.samples), "--max-samples", str(opt.samples), "--warmup",str(opt.warmup),"--target-ms","0"],
                text=True, capture_output=True)
            try:
                r = json.loads(proc.stdout)
                if (proc.returncode or not isinstance(r, dict) or r["status"] != "ok"
                        or r["success"] is not True or r["engine"] != engine or r["mode"] != mode
                        or r["workload"] != work["name"] or r["hardfork"] != work["hardfork"]):
                    raise ValueError("runner failed or reported a different case")
                count = r["samples" if engine == "guillotine-kotlin" else "sample_count"]
                if (type(count) is not int or count != opt.samples
                        or type(r["median_ns"]) not in (int, float) or not 0 < r["median_ns"] < math.inf
                        or type(r["gas_used"]) is not int or r["gas_used"] < 0
                        or not isinstance(r["output_hex"], str)
                        or not re.fullmatch(r"0x(?:[a-fA-F0-9]{2})*", r["output_hex"])):
                    raise ValueError("invalid timing, gas or output bytes")
                rows.append(r)
            except (ValueError, KeyError) as exc:
                print("ERROR", engine, work["name"], mode, exc, (proc.stderr+proc.stdout)[-500:], flush=True)
        ok = len(rows)==2 and all(rows[0][k]==rows[1][k] for k in ("success","gas_used","output_hex"))
        passed += ok
        print("PASS" if ok else "FAIL", mode, work["name"], *[(r["gas_used"],r["median_ns"]) for r in rows], flush=True)
print(f"Parity {passed}/{checked}",flush=True)
sys.exit(checked==0 or passed!=checked)
