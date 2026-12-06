# Guillotine Kotlin

Guillotine Kotlin is an Ethereum Virtual Machine optimized specifically for Android ART and DEX bytecode. It serves primarily as an experimental cross-language testbed for improving the official [Zig Guillotine EVM](https://github.com/evmts/guillotine). The project is open source and welcomes forks.

Guillotine Kotlin **passes all 66,652/66,652 official Ethereum state tests** in EEST `tests@v21.0.3` (Frontier–Osaka). Each of adaptive dispatch, forced Tier 0 and forced Tier 1 passed independently on Cloudflare. The runner compares the post-state trie root, receipt log hash and expected transaction exception for every case. It also checks cumulative gas and receipt status when the fixture supplies them.

Run all three tiers with the pinned fixtures in the container.

```sh
NEED_EEST=1 ./scripts/cf_run.sh './scripts/build_cli.sh && ./guillotine-kotlin-eest --dir "$EEST_DIR" --all-tiers'
```

## Android library

The library targets Android API 26 and later and compiles against API 35 with Kotlin 2.5.0. Each VM frame has a primitive four-limb stack and reuses its memory slab. Tier 0 decodes bytecode directly. Tier 1 compiles reached regions into primitive arrays and fuses instructions. A transaction journals storage, transient storage, account mutations and logs for frame rollback.

Run the release DEX audit and Kotlin unit checks inside Cloudflare.

```sh
./scripts/cf_run.sh './scripts/build_dex.sh && ./scripts/test.sh'
```

The DEX audit reports method references, registers, direct allocation instructions and packed switches from build-tools 35.0.0. The direct DEX build uses the Android platform as its Java API classpath. The Android Gradle library configuration is in `build.gradle.kts`. The `evm.Evm` entry point accepts genesis accounts and decoded transactions, retains state across transactions and exposes the state root and logs hash. The lower-level `evm.Vm` runs individual frames. Both are thread-confined. Run independent instances on separate threads.

The minimum-API check resolves the engine and its reachable Kotlin library calls against Android 26. Extended unit checks include 1,847 external precompile vectors.

```sh
./scripts/cf_run.sh 'scripts/check_api26.sh && scripts/test.sh --all'
```

## Benchmarks and traces

The CLI accepts fleet workload JSON. All **90/90** benchmark comparisons (45 workloads, warm and cold) match the Zig comparator on success, gas used and output bytes.

```sh
NEED_BENCH=1 ./scripts/cf_run.sh './scripts/build_cli.sh && python3 scripts/parity.py'
NEED_BENCH=1 ./scripts/cf_run.sh './scripts/build_cli.sh && ./guillotine-kotlin-bench --workload /tmp/workloads/factorial.json --trace -'
NEED_BENCH=1 ./scripts/cf_run.sh './scripts/build_cli.sh && ./guillotine-kotlin-bench --workload /tmp/workloads/factorial.json --mode warm --trace-profile -'
```

`--trace` writes one pre-execution record per opcode and a final transaction summary. `--trace-profile` times ordinary execution, then collects dispatch, opcode, fusion and trigram counts in a separate replay. Both options accept a file path or `-` for standard output.

On Android 15 x86-64 ART, the final release measured **1.480 ms warm and 1.884 ms cold** for `loop_arithmetic`. Across all 45 workloads its geometric-mean speed relative to native Linux Zig was **0.068× warm and 0.057× cold**. The full timings, DEX register audit, before/after comparisons and allocation counts are in [BENCHMARKS.md](BENCHMARKS.md).
