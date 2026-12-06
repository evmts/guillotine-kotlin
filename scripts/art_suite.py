"""Time AOT-compiled engine jars on the booted API 35 device against native Zig.

Each engine process reports its own samples. A cell is the median over rounds of
the per-process median, so one disturbed process cannot set the figure.
"""
import argparse
import json
import math
from pathlib import Path
import statistics
import subprocess
import sys

parser = argparse.ArgumentParser()
parser.add_argument("--labels", required=True)
parser.add_argument("--filter", default="")
parser.add_argument("--only", default="", help="comma-separated exact workload names")
parser.add_argument("--rounds", type=int, default=3)
parser.add_argument("--warmup", type=int, default=15)
parser.add_argument("--min-samples", type=int, default=7)
parser.add_argument("--max-samples", type=int, default=41)
parser.add_argument("--target-ms", type=int, default=250)
parser.add_argument("--engine", default="guillotine-kotlin")
parser.add_argument("--engines", default="", help="comma-separated engines; adds one column per label and engine")
parser.add_argument("--json", default="build/art-suite.json")
opt = parser.parse_args()
labels = opt.labels.split()
engines = list(filter(None, opt.engines.split(","))) or [opt.engine]
# A column is one source tree run as one engine.
columns = [(label, engine, label if len(engines) == 1 else label + "_" + (engine.replace("guillotine-kotlin", "").strip("-") or "fused"))
           for label in labels for engine in engines]
root = Path("/tmp/workloads")
device = "/data/local/tmp/guillotine"
manifest = json.loads((root / "manifest.json").read_text())["workloads"]
only = set(filter(None, opt.only.split(",")))
flags = ["--min-samples", str(opt.min_samples), "--max-samples", str(opt.max_samples),
         "--warmup", str(opt.warmup), "--target-ms", str(opt.target_ms)]


def run(cmd):
    proc = subprocess.run(cmd, text=True, capture_output=True)
    try:
        result = json.loads(proc.stdout)
        assert proc.returncode == 0 and result["status"] == "ok" and result["success"] is True
        return result
    except (ValueError, KeyError, AssertionError):
        print("ERROR", " ".join(cmd[-8:]), (proc.stderr + proc.stdout)[-400:], flush=True)
        return None


rows = []
ok = True
for work in manifest:
    if opt.filter not in work["name"] or (only and work["name"] not in only):
        continue
    for mode in ("warm", "cold"):
        zig = run(["/tmp/bins/guillotine-compare", "--engine", "guillotine", "--mode", mode,
                   "--workload", str(root / work["file"])] + flags)
        row = {"workload": work["name"], "mode": mode, "gas": zig and zig["gas_used"],
               "zig_us": zig and zig["median_ns"] / 1e3}
        for tree, engine, label in columns:
            medians, lows = [], []
            for _ in range(opt.rounds):
                r = run(["adb", "shell", "dalvikvm", "-Xss16m", "-cp", f"{device}/{tree}/engine.jar", "evm.BenchKt",
                         "--engine", engine, "--mode", mode, "--workload", f"{device}/workloads/{work['file']}"] + flags)
                if r is None or zig is None or any(r[k] != zig[k] for k in ("success", "gas_used", "output_hex")):
                    ok = False
                    print("MISMATCH", label, work["name"], mode, flush=True)
                    continue
                medians.append(r["median_ns"] / 1e3)
                lows.append(r["min_ns"] / 1e3)
            row[label + "_us"] = statistics.median(medians) if medians else None
            row[label + "_min_us"] = min(lows) if lows else None
        rows.append(row)
        print("ROW", json.dumps(row), flush=True)

Path(opt.json).write_text(json.dumps(rows))
labels = [label for _, _, label in columns]
for mode in ("warm", "cold"):
    for label in labels:
        ratios = [r["zig_us"] / r[label + "_us"] for r in rows
                  if r["mode"] == mode and r["zig_us"] and r.get(label + "_us")]
        if ratios:
            geo = math.exp(sum(map(math.log, ratios)) / len(ratios))
            print(f"GEOMEAN {label} {mode} zig/kotlin={geo:.4f} over {len(ratios)} workloads", flush=True)
if len(labels) == 2:
    a, b = labels
    for mode in ("warm", "cold"):
        ratios = [r[a + "_us"] / r[b + "_us"] for r in rows if r["mode"] == mode and r.get(a + "_us") and r.get(b + "_us")]
        if ratios:
            geo = math.exp(sum(map(math.log, ratios)) / len(ratios))
            print(f"SPEEDUP {b} over {a} {mode}: {geo:.3f}x geometric mean", flush=True)
sys.exit(0 if ok and rows else 1)
