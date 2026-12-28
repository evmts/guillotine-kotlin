# Guillotine Kotlin

Guillotine Kotlin is an Ethereum Virtual Machine optimized specifically for Android ART and DEX bytecode. It serves primarily as an experimental cross-language testbed for improving the official [Zig Guillotine EVM](https://github.com/evmts/guillotine). The project is open source and welcomes forks.

Guillotine Kotlin **passes all 66,652/66,652 official Ethereum state tests** in EEST `tests@v21.0.3` (Frontier–Osaka). Each of adaptive dispatch, forced Tier 0 and forced Tier 1 passed independently on Cloudflare. The runner compares the post-state trie root, receipt log hash and expected transaction exception for every case. It also checks cumulative gas and receipt status when the fixture supplies them.

Run all three tiers with the pinned fixtures in the container.

```sh
NEED_EEST=1 ./scripts/cf_run.sh './scripts/build_cli.sh && ./guillotine-kotlin-eest --dir "$EEST_DIR" --all-tiers'
```

## Android library

The library targets Android API 26 and later and compiles against API 35 with Kotlin 2.5.0. It is pure Kotlin: no JNI, no `Unsafe`, no method handles.

```
bytecode ──► Tier 0  decodes opcodes directly, counts arrivals at each JUMPDEST
               │ twelfth arrival
               ▼
             Schedule  compiles that region into an IntArray of items:
               │       BEGIN (block gas + stack bounds) · inline handlers · superinstructions
               ▼
             Tier 1  one packed-switch, top word in four Long locals, one out-of-line call site
```

All frames of a transaction share one `LongArray` stack slab and one flat slot store with an undo log. Precompile curve arithmetic runs on fixed-width Montgomery limbs in primitive arrays. A transaction journals storage, transient storage, account mutations and logs for frame rollback.

Run the release DEX audit and Kotlin unit checks inside Cloudflare.

```sh
./scripts/cf_run.sh './scripts/build_dex.sh && ./scripts/test.sh'
```

If the shared toolchain is missing, the runner downloads Kotlin 2.5.0 and Android 35 from their official distributions and verifies the archives inside the container. With `NEED_EEST=1`, an HTTP 404 for the fixture cache also triggers a checksum-verified download of the official `tests@v21.0.3` state tests.

The standard suite checks CALLDATACOPY, CODECOPY and MCOPY against independent byte snapshots at exact gas and one gas short. Each tier runs 410 input shapes per opcode. RETURNDATACOPY runs inside transactions with returning and reverting child contracts, including zero-length reads at and beyond the end.

Run the separate arithmetic proofs and negative controls inside Cloudflare.

```sh
./scripts/cf_run.sh 'apt-get update -qq && apt-get install -y python3-z3 && /usr/bin/python3 scripts/check_copy.py'
```

Z3 checks the copy and memory expansion formulas on integer models of the admitted inputs. The checks do not prove Kotlin or DEX execution. Two intentionally false claims must have counterexamples. The script also compiles an unchanged baseline and three isolated Kotlin mutations. The copy tests must reject each mutation.

The DEX audit reports method references, registers, direct allocation instructions and packed switches from build-tools 35.0.0. The direct DEX build uses the Android platform as its Java API classpath. The Android Gradle library configuration is in `build.gradle.kts`. The `evm.Evm` entry point accepts genesis accounts and decoded transactions, retains state across transactions and exposes the state root and logs hash. The lower-level `evm.Vm` runs individual frames. Both are thread-confined. Run independent instances on separate threads.

The minimum-API check resolves the engine and its reachable Kotlin library calls against Android 26. Extended unit checks include 1,847 external precompile vectors.

```sh
./scripts/cf_run.sh 'scripts/check_api26.sh && scripts/test.sh --all'
./scripts/cf_run.sh 'scripts/gradle_release.sh'
```

## Benchmarks and traces

The CLI accepts fleet workload JSON. All **90/90** benchmark comparisons (45 workloads, warm and cold) match the Zig comparator on success, gas used and output bytes.

```sh
NEED_BENCH=1 ./scripts/cf_run.sh './scripts/build_cli.sh && python3 scripts/parity.py'
NEED_BENCH=1 ./scripts/cf_run.sh './scripts/build_cli.sh && ./guillotine-kotlin-bench --workload /tmp/workloads/factorial.json --trace -'
NEED_BENCH=1 ./scripts/cf_run.sh './scripts/build_cli.sh && ./guillotine-kotlin-bench --workload /tmp/workloads/factorial.json --mode warm --trace-profile -'
```

`--trace` writes one pre-execution record per opcode and a final transaction summary. The summary reports the requested engine in `engine` and the observed Tier 0 policy in `execution_tier`. Use `--trace-profile` to measure the selected engine’s tier policy. `--trace-profile` times ordinary execution, then collects dispatch, opcode, fusion and trigram counts in a separate replay. Both options accept a file path or `-` for standard output.

On Android 15 x86-64 ART with `dex2oat64` AOT, the geometric-mean speed across all 45 workloads is **0.337× warm and 0.269× cold** of native Linux Zig, up from 0.077× and 0.075× for the previous release in the same emulator session. `loop_arithmetic` warm takes 239 µs. Cryptographic precompiles run 14× to 32× faster than the previous `BigInteger` code.

```sh
CF_ADD=build/baseline NEED_BENCH=1 ./scripts/cf_run.sh \
  'scripts/android_run.sh scripts/art_ab.sh before=build/baseline after=. -- --rounds 3'
```

[BENCHMARKS.md](BENCHMARKS.md) has the full before/after table, the fusion comparison, allocation counts, the DEX audit and the verification job ids. [PERF_REVIEW.md](PERF_REVIEW.md) records the audit that found each bottleneck and the evidence behind each fix.

## Checking documented behavior

The [copy checks](src/test/kotlin/evm/CopyChecks.kt) compare memory and output against independent byte snapshots at the exact gas limit. The [test runner](scripts/test.sh) fetches pinned reference vectors before compiling the suite. A network error during that download prevents the VM checks from running even if the API 26 compilation check passed.

Run the selected checks in a Cloudflare Container from the repository root.

```sh
./scripts/cf_run.sh 'scripts/check_api26.sh && scripts/test.sh --all'
```

Update this page in the same change as a [linked test](.smithers/doc-tests.json). The [Smithers check](https://github.com/smithersai/action/blob/201f5da6e2334d60b13ad220f33c391a5403cbab/docs/impact.md) on GitHub checks that dependency. Compilation and test execution stay in Cloudflare.
