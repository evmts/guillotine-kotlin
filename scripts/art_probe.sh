#!/usr/bin/env bash
# Run by android_run.sh in a NEED_BENCH Cloudflare container after art_bench.sh
# has pushed engine.jar. Proves which ART execution mode produced the timings.
set -euo pipefail
target=/data/local/tmp/guillotine
art() { adb shell dalvikvm -Xss16m "$@" | tr -d '\r'; }
field() { python3 -c 'import json,sys
for line in sys.stdin:
    try: r=json.loads(line)
    except ValueError: print("RAW",line.strip()[:200]); continue
    print(sys.argv[1], r["workload"], r["engine"], r["mode"], "median_us=%.1f min_us=%.1f samples=%d" % (r["median_ns"]/1e3, r["min_ns"]/1e3, r["samples"]), flush=True)' "$1"; }
# 1. Is the dex2oat output mapped executable into the benchmark process?
adb shell "dalvikvm -Xss16m -cp $target/engine.jar evm.BenchKt --workload $target/workloads/snailtracer.json --mode warm --warmup 2 --iterations 3 >/data/local/tmp/probe.json & pid=\$!; sleep 5; echo MAPS; grep -E 'engine|jit-cache|jit-zygote' /proc/\$pid/maps | awk '{print \$2, \$6}' | sort | uniq -c; wait \$pid" | tr -d '\r'
adb shell cat /data/local/tmp/probe.json | tr -d '\r' | field default
# 2. Same binary under each execution mode.
for flags in "-Xusejit:false" "-Xint"; do
    for w in ${PROBE_WORKLOADS:-fibonacci loop_storage}; do
        art $flags -cp $target/engine.jar evm.BenchKt --workload $target/workloads/$w.json --mode warm --warmup 5 --iterations 9 | field "$flags"
    done
done
# 3. Engine A/B with enough samples to separate signal from emulator noise.
for w in ${PROBE_WORKLOADS:-fibonacci loop_storage} ${PROBE_MORE:-}; do
    for engine in ${PROBE_ENGINES:-guillotine-kotlin guillotine-kotlin-nofusion guillotine-kotlin-tier0}; do
        for round in 1 2 3; do
            art -cp $target/engine.jar evm.BenchKt --engine $engine --workload $target/workloads/$w.json --mode warm --warmup 30 --iterations 41 | field "round$round"
        done
    done
done
