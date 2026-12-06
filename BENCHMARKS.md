# Android ART benchmarks

All 45 workloads matched Zig on success, gas used and every output byte in both modes. The table reports median elapsed microseconds from each engine's own sample loop. The setup ran Android’s dex2oat64 speed compiler on the release DEX and generated x86-64 ODEX/VDEX artifacts alongside the DEX jar. Kotlin ran on an Android 15 (API 35) x86-64 emulator using ART and KVM, with two emulator vCPUs inside a four-vCPU Cloudflare Container. The reference was the native Linux Zig executable in the same container. These figures include the differences between those two execution environments.

Cloudflare run `15ae5f82d295e8b9918579cd` used three measured samples per workload/mode, after preflight and up to three warmups. Warm samples reused the interpreter and rolled transaction effects back. Cold samples used fresh engine state with the same genesis accounts. Timing excludes workload JSON loading, device boot, process launch and DEX compilation. Across the 45 workloads, the geometric mean of Zig time divided by Kotlin time was **0.068× warm** and **0.057× cold**. A value above one means Kotlin finished faster.

```sh
NEED_BENCH=1 ./scripts/cf_run.sh 'ART_AOT=1 scripts/android_run.sh scripts/art_bench.sh --suite --samples 3 --warmup 3'
```

| Workload | Gas | ART warm µs | ART cold µs | Zig warm µs | Zig cold µs |
| --- | ---: | ---: | ---: | ---: | ---: |
| snailtracer | 205,087,902 | 833,430.65 | 840,748.27 | 79,294.02 | 86,380.60 |
| erc20_transfer | 13,529,850 | 56,372.16 | 53,617.00 | 13,107.42 | 14,972.07 |
| hash_10k | 2,572,907 | 48,892.41 | 52,217.54 | 5,327.00 | 8,468.54 |
| fibonacci | 84,203 | 345.35 | 758.78 | 41.16 | 25.00 |
| factorial | 87,203 | 890.54 | 529.85 | 23.53 | 22.13 |
| bswap64 | 21,986 | 17.09 | 56.29 | 1.58 | 3.78 |
| counter | 43,363 | 6.40 | 22.82 | 1.68 | 3.21 |
| weth | 51,318 | 169.96 | 77.70 | 5.37 | 38.22 |
| usdc_proxy | 25,644 | 8.28 | 31.28 | 2.50 | 3.70 |
| fiat_token | 23,445 | 34.79 | 167.66 | 1.04 | 3.31 |
| uniswap_v2_pair | 23,568 | 24.58 | 50.11 | 2.23 | 3.64 |
| uniswap_v3_pool | 79,765 | 288.28 | 1,030.44 | 21.52 | 24.97 |
| seaport | 24,051 | 65.80 | 137.07 | 3.66 | 2.01 |
| curve_stableswap | 157,780 | 1,696.20 | 1,394.37 | 142.95 | 156.11 |
| burntpix | 92,399,448 | 706,872.23 | 645,471.74 | 48,664.36 | 55,148.21 |
| push0_proxy | 23,652 | 3.43 | 32.28 | 0.71 | 0.97 |
| precompile_ecrecover | 25,676 | 8,599.25 | 9,319.08 | 45.13 | 51.61 |
| precompile_sha256 | 61,900 | 11.53 | 13.89 | 2.17 | 3.45 |
| precompile_modexp | 3,699,628 | 2,477.54 | 2,419.49 | 2,063.61 | 2,121.81 |
| precompile_bn254_pairing | 140,120 | 129,327.40 | 234,396.09 | 975.37 | 968.17 |
| precompile_bls12_381 | 29,320 | 522.01 | 371.76 | 6.64 | 5.67 |
| precompile_kzg | 73,988 | 253,696.00 | 245,071.86 | 3,230.04 | 1,368.47 |
| precompile_p256verify | 30,460 | 9,416.48 | 10,695.49 | 95.85 | 74.81 |
| onchain_lm_v2 | 456,640,284 | 4,971,304.84 | 5,420,663.03 | 267,512.36 | 282,984.02 |
| aggregation_router_v6 | 321,324 | 3,448.26 | 3,874.40 | 202.93 | 835.60 |
| universal_router | 116,932 | 729.06 | 1,210.39 | 61.94 | 128.31 |
| entry_point_v0_7 | 251,245 | 20,458.86 | 22,422.57 | 212.21 | 394.89 |
| curve_tricrypto2 | 100,307 | 1,652.87 | 1,810.34 | 64.27 | 130.22 |
| balancer_vault | 77,348 | 892.33 | 1,447.40 | 58.04 | 135.21 |
| succinct_staking | 49,735 | 203.35 | 413.47 | 8.73 | 45.15 |
| uniswap_v4_pool_manager | 100,521 | 181.71 | 428.07 | 22.71 | 27.74 |
| curve_3pool | 55,057 | 288.01 | 676.09 | 27.31 | 43.66 |
| usdt | 41,285 | 74.99 | 140.78 | 4.68 | 10.88 |
| univ2_router | 22,601 | 69.06 | 1,096.31 | 1.93 | 4.67 |
| airdrop | 23,435 | 18.58 | 56.51 | 1.11 | 3.26 |
| bswap64_opt | 21,836 | 14.77 | 37.47 | 2.07 | 3.28 |
| loop_arithmetic | 154,141 | 1,480.23 | 1,883.72 | 172.80 | 101.85 |
| loop_memory | 143,910 | 1,987.52 | 3,000.67 | 105.91 | 88.42 |
| loop_storage | 427,409 | 705.84 | 1,964.55 | 59.75 | 88.35 |
| loop_staticcall | 68,576 | 600.96 | 368.36 | 58.60 | 45.36 |
| cold_large_contract | 21,036 | 53.23 | 66.40 | 1.25 | 0.81 |
| loop_keccak_unique | 199,200 | 4,549.21 | 4,851.24 | 923.11 | 960.19 |
| loop_transient_storage | 540,116 | 1,448.21 | 1,829.41 | 102.47 | 129.57 |
| deep_call_revert | 745,513 | 74.18 | 600.84 | 21.71 | 315.81 |
| loop_create2_deploy | 1,103,743 | 313.47 | 1,024.20 | 151.00 | 85.93 |

## Arithmetic and Keccak

The arithmetic implementation uses four signed `Long` limbs interpreted as unsigned, column multiplication and wide modular reduction. Keccak keeps the 25 lanes in primitive locals during the permutation. An API 35 ART A/B run compared the previous and revised math implementations with the rest of the engine fixed. Each cell below is the median of three fresh-process medians, with 61 timed executions per process. Both versions returned identical gas and output in every round. Cloudflare run `aa6107a65267058d6244085c`.

| Workload | Mode | Before µs | After µs | Speedup |
| --- | --- | ---: | ---: | ---: |
| loop_keccak_unique | warm | 4,988.77 | 3,361.44 | 1.48× |
| loop_keccak_unique | cold | 4,936.67 | 3,695.94 | 1.34× |
| loop_arithmetic | warm | 1,313.63 | 1,147.47 | 1.14× |
| loop_arithmetic | cold | 1,306.53 | 1,150.19 | 1.14× |
| factorial | warm | 476.11 | 453.45 | 1.05× |
| factorial | cold | 510.30 | 510.16 | 1.00× |

## ART allocations

The allocation check runs Android's per-thread allocation counter with a positive control. After warming reusable buffers, the control registered 100 objects and 8,000 bytes. The following kernels registered **zero objects and zero bytes**.

| Kernel | Work measured |
| --- | --- |
| Interpreter dispatch | 32,768 iterations with arithmetic, MSTORE, KECCAK256 and a branch, separately in adaptive, Tier 0 and Tier 1 |
| Slot store and journal | 8,192 slot lookups, persistent and transient writes, and rollback |
| Receipt encoding | 1,024 LOG4 RLP appends |

An additional comparison measured nested calls. Before per-depth checkpoint reuse and primitive result delivery, a message issuing 512 zero-data STATICCALLs to a STOP child allocated 3,074 objects and 81,984 bytes. After the change it allocated one 40-byte public result, the same as the single-child message. Cloudflare runs `45412fb6dd547bf69ee14e57` and `0f8b92dab656d444e3304214`.

New high-water memory capacity, owned output and input buffers, public transaction results, and cryptographic big-integer operations can allocate. The DEX audit checks normal dispatch and prints the boundaries for buffer growth, compilation and host operations.

```sh
./scripts/cf_run.sh 'scripts/android_run.sh scripts/art_allocations.sh'
./scripts/cf_run.sh 'scripts/build_dex.sh && scripts/check_api26.sh'
```

## Dispatch and DEX size

Build-tools 35.0.0 compiled the library with `d8 --release --min-api 26` against `platforms/android-35/android.jar`. The shipping library DEX has **768 method references** with Kotlin stdlib on the classpath. The normal dispatch method contains one packed switch, 718 DEX code units and 41 DEX registers. The earlier release audit found 1,086 code units and 52 registers. The final audit visited 73 reachable methods and explicit boundaries. The Keccak permutation uses 88 DEX registers and 820 code units. These are DEX register-file sizes. Physical register assignment depends on ART and the target CPU.

Build-tools 35.0.0 reports that its Kotlin metadata reader supports metadata through 2.1 while processing Kotlin 2.5 classes. The DEX build preserves those diagnostics in `build/d8.log`. The resulting executable bytecode passed the Android 15 tests.

The driver runs nested frames iteratively. Its regression reaches a child at depth 1,025 (one-based trace numbering) on a 256 KiB Java thread stack. Tier 0 validates JUMPDEST locally using the preceding 32 bytes, with an incremental scan fallback for ambiguous regions. Tier 1 records reached regions in primitive schedules and applies superinstructions.

Fusion performance varies by workload. In a separate x86-64 ART AOT run with 15 warmups and 17 measurements, fused warm arithmetic was 1.15× as fast as unfused, while fused warm storage was 0.57× as fast. Use `--engine guillotine-kotlin-nofusion` to reproduce an unfused run with Tier 1 enabled. Cloudflare run `95a6c522615207a030f8e3d6`.

## Release verification

| Check on the optimized engine | Cloudflare job | Result |
| --- | --- | --- |
| EEST `tests@v21.0.3` | `191d1708cfccf6d0e2297c9a` | 66,652 passed independently in adaptive, forced Tier 0 and forced Tier 1 |
| Release DEX, API 26 references, Kotlin checks and complete Geth vectors | `36de382e0beeba62f74b7c23` | Passed, including 1,847 precompile vectors |
| Benchmark CLI and canonical traces | `c6da1427bb2633e926882f2b` | Nested step trace, cold/warm profiles and 90/90 exact comparisons passed |
| API 35 ART allocation counters | `16a626fe252cf53d4422c6d2` | Positive control and all measured kernels passed |
| Android Gradle `assembleRelease` | `a48d3510e49c31d632e69e0c` | Release AAR contains engine classes and the baseline profile |
