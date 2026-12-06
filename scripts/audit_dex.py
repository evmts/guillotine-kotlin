"""Audit the release DEX produced by Android build-tools' dexdump."""
import re
import struct
import sys
from collections import Counter, defaultdict
from pathlib import Path

header = Path(sys.argv[1]).read_bytes()[:112]
if not header.startswith(b"dex\n"):
    sys.exit("missing DEX header")
print("DEX method references:", struct.unpack_from("<I", header, 88)[0])

owner = method = ""
registers = {}
sizes = {}
allocations = Counter()
switches = Counter()
calls = defaultdict(set)
allocation_ops = defaultdict(set)
interfaces = Counter()
trace_refs = set()
target_re = re.compile(r", (L[^;]+;)\.([^: ]+):\(")
opcode_re = re.compile(r"^\s*[0-9a-f]+: ([a-z][\w/-]*)")
boxing = re.compile(r"Ljava/lang/(?:Long|Integer|Byte|Short|Character|Boolean|Float|Double);\.valueOf:")
for line in Path(sys.argv[2]).open():
    if m := re.search(r"Class descriptor\s*:\s*'(.*?)'", line):
        owner = m[1]
    if m := re.search(r"\bname\s*:\s*'(.*?)'", line):
        method = m[1]
    if not owner.startswith("Levm/"):
        continue
    key = (owner, method)
    if m := re.search(r"registers\s*:\s*(\d+)", line):
        registers[key] = max(registers.get(key, 0), int(m[1]))
    if m := re.search(r"insns size\s*:\s*(\d+)", line):
        sizes[key] = max(sizes.get(key, 0), int(m[1]))
    if "|" not in line:
        continue
    insn = line.split("|", 1)[1]
    op = opcode_re.match(insn)
    if op is None:
        continue
    opcode = op[1]
    if opcode.startswith("invoke-"):
        target = target_re.search(insn)
        if target:
            calls[key].add((target[1], target[2]))
        if opcode.startswith("invoke-interface"):
            interfaces[key] += 1
    if ("Levm/VmTrace;" in insn or "Levm/Vm;.selectObserved:" in insn or
            "Ljava/lang/System;.nanoTime:" in insn or "Levm/Vm;.trace:" in insn):
        trace_refs.add(key)
    if opcode == "packed-switch":
        switches[key] += 1
    if (opcode in ("new-instance", "new-array", "filled-new-array", "filled-new-array/range") or
            boxing.search(insn) or re.search(r";\.copyOf(?:Range)?[:$]", insn)):
        allocations[key] += 1
        allocation_ops[key].add(insn.split("//")[0].strip().split(": ", 1)[1])

for key, n in sorted(registers.items()):
    print(f"{key[0]} {key[1]} registers={n} code_units={sizes.get(key,0)} "
          f"allocation_sites={allocations[key]} packed_switches={switches[key]}")

# Enforce the normal dispatch loop and the arithmetic/memory/storage fast paths.
# Some reachable operations are intentionally cold or return caller-owned data.
# Print their sites so a source change cannot silently shift allocation to a callee.
root = ("Levm/Vm;", "dispatchFast")
if not switches[root]:
    sys.exit("uninstrumented dispatch has no DEX packed-switch")
boundaries = {
    ("Levm/Vm;", "returnBytes"),       # return buffer ownership leaves the frame
    ("Levm/Vm;", "growMemory"),        # only when high-water capacity increases
    ("Levm/VmHost;", "opcode"),        # external state/call boundary, separately audited
    ("Levm/Schedule;", "compile"),     # cold promotion
    ("Levm/Schedule;", "growProofs"),  # pathological cold prefix fallback
    ("Levm/SlotStore;", "grow"),       # distinct storage identities reach capacity
    ("Levm/UndoLog;", "grow"),         # nested mutations reach undo capacity
}
pending = [root]
seen = set()
problems = []
while pending:
    key = pending.pop()
    if key in seen:
        continue
    seen.add(key)
    if key in boundaries:
        print(f"Dispatch boundary {key[0]} {key[1]}")
        continue
    if key in trace_refs or interfaces[key]:
        problems.append(f"{key}: instrumentation or interface dispatch in fast path")
    for insn in sorted(allocation_ops[key]):
        # Arithmetic entry points validate their public opcode arguments. The VM's
        # decoded opcode table admits only legal entries; this exception is cold.
        if key[0] == "Levm/U256;" and "Ljava/lang/IllegalArgumentException;" in insn:
            print(f"Exceptional arithmetic path {key[1]} {insn}")
        else:
            problems.append(f"{key}: {insn}")
    pending.extend(c for c in calls[key] if c in registers)
if not calls[root] or len(seen) < 10:
    sys.exit("dexdump yielded an incomplete dispatch call graph")
if problems:
    sys.exit("\n".join(problems))
print(f"Dispatch audit passed: {len(seen)} reachable definitions/boundaries")
