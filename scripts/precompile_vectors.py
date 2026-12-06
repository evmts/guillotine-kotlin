"""Fetch public geth vectors for the Cloudflare precompile integration check."""
import argparse
import concurrent.futures
import json
from pathlib import Path
import urllib.request

# Geth's JSON remains external test input, downloaded only to the build directory.
REVISION = "91bc0a9482cbab7c2f05696eb73dd4b9a0fea5b1"
BASE = f"https://raw.githubusercontent.com/ethereum/go-ethereum/{REVISION}/core/vm/testdata/precompiles"
SUITES = {
    "ecRecover": 1, "blake2F": 9,
    "modexp": 5, "modexp_eip2565": 5, "modexp_eip7883": 5,
    "bn256Add": 6, "bn256ScalarMul": 7, "bn256Pairing": 8, "pointEvaluation": 10,
    "blsG1Add": 11, "blsG1MultiExp": 12, "blsG2Add": 13, "blsG2MultiExp": 14,
    "blsPairing": 15, "blsMapG1": 16, "blsMapG2": 17, "p256Verify": 256,
}
SUITES.update({f"fail-{name}": address for name, address in SUITES.items() if 11 <= address <= 17})
SUITES["fail-blake2f"] = 9


def rows(name, full):
    with urllib.request.urlopen(f"{BASE}/{name}.json", timeout=60) as response:
        vectors = json.load(response)
    if not full:
        vectors = vectors[-2:] if name.startswith("fail-") else vectors[:2]
    fork = {"modexp": 4, "modexp_eip2565": 8}.get(name, 14)
    return [(SUITES[name], fork, vector.get("Gas", 10000000), vector["Input"],
             vector.get("Expected", "FAIL"), vector["Name"]) for vector in vectors]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--all", action="store_true", help="fetch every case per suite")
    args = parser.parse_args()
    output = Path("build/precompiles.tsv")
    output.parent.mkdir(exist_ok=True)
    with concurrent.futures.ThreadPoolExecutor(6) as pool:
        cases = [row for group in pool.map(lambda n: rows(n, args.all), SUITES) for row in group]
    with output.open("w") as f:
        for case in cases:
            print(*case, sep="\t", file=f)
    print(f"Fetched {len(cases)} geth vectors at {REVISION}")
