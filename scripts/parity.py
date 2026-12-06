"""Run within NEED_BENCH=1 scripts/cf_run.sh after scripts/build_cli.sh."""
import argparse
import json
import math
from pathlib import Path
import subprocess
import sys

parser = argparse.ArgumentParser()
parser.add_argument("--filter", default="")
parser.add_argument("--android", action="store_true", help="execute Kotlin on the booted API 35 device")
parser.add_argument("--warmup", type=int, default=2)
parser.add_argument("--samples", type=int, default=3)
opt = parser.parse_args()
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
                assert proc.returncode == 0 and r["status"]=="ok" and r["success"] is True
                assert (r["engine"],r["mode"],r["workload"],r["hardfork"])==(engine,mode,work["name"],work["hardfork"])
                assert math.isfinite(r["median_ns"]) and r["median_ns"]>0
                rows.append(r)
            except (ValueError,KeyError,AssertionError):
                print("ERROR", engine, work["name"], mode, (proc.stderr+proc.stdout)[-500:], flush=True)
        ok = len(rows)==2 and all(rows[0][k]==rows[1][k] for k in ("success","gas_used","output_hex"))
        passed += ok
        print("PASS" if ok else "FAIL", mode, work["name"], *[(r["gas_used"],r["median_ns"]) for r in rows], flush=True)
print(f"Parity {passed}/{checked}",flush=True)
sys.exit(checked==0 or passed!=checked)
