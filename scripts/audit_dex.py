"""Summarize the shipping DEX, using instruction lines from Android's dexdump."""
import re
import struct
import sys
from pathlib import Path

header = Path(sys.argv[1]).read_bytes()[:112]
assert header.startswith(b"dex\n")
methods, = struct.unpack_from("<I", header, 88)
print("DEX method references:", methods)
owner = method = ""
registers = {}
allocations = {}
switches = {}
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
    if "|" not in line:
        continue
    instruction = line.split("|", 1)[1]
    if re.search(r": (new-instance|new-array|filled-new-array)|: invoke-static.*Ljava/lang/(Long|Integer|Boolean);\.valueOf", instruction):
        allocations[key] = allocations.get(key, 0) + 1
    if ": packed-switch " in instruction:
        switches[key] = switches.get(key, 0) + 1
for key, n in sorted(registers.items()):
    print(f"{key[0]} {key[1]} registers={n} allocation_sites={allocations.get(key,0)} packed_switches={switches.get(key,0)}")
if not registers:
    sys.exit("dexdump contained no EVM methods")
