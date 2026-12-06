# Android ART benchmarks

On Android 15 ART with `dex2oat64` AOT, Guillotine Kotlin runs the 45-workload suite at **0.337× warm and 0.269× cold** of native Linux Zig Guillotine. The previous release measured 0.077× and 0.075× in the same emulator session, so this release is **4.37× faster warm and 3.61× faster cold**.

All 90 comparisons (45 workloads, warm and cold) matched Zig on success, gas used and every output byte while running on ART. Kotlin ran on an Android 15 (API 35) x86-64 emulator with ART and KVM, two emulator vCPUs inside a four-vCPU Cloudflare Container. The release DEX was compiled with `dex2oat64 --compiler-filter=speed`. Zig ran as a native Linux executable in the same container, so every ratio includes the difference between those two environments. [PERF_REVIEW.md](PERF_REVIEW.md) explains what changed and why.

## Method

"Before" is commit `57aaddc`. "After" is this commit. `scripts/art_ab.sh` builds one DEX jar per source tree, AOT-compiles each on the device and times them alternately against Zig in one emulator session. Each cell is the median of three fresh processes; each process reports the median of 7 to 41 samples after up to 15 warmups. Warm samples reuse the engine and roll the transaction back. Cold samples use a fresh engine with the same genesis accounts. Timing excludes workload loading, process launch and DEX compilation.

Absolute times move by up to 2× between Cloudflare boxes, and the emulator's median sits about 1.5× above its minimum. Compare columns within one table, never across tables.

```sh
mkdir -p build/baseline && for f in $(jj file list -r 57aaddc | grep -E '^src/(main|cli)/'); do
  mkdir -p build/baseline/$(dirname $f); jj file show -r 57aaddc $f > build/baseline/$f; done
CF_ADD=build/baseline NEED_BENCH=1 ./scripts/cf_run.sh \
  'scripts/android_run.sh scripts/art_ab.sh before=build/baseline after=. -- --rounds 3'
```

## Before and after, 45 workloads

Cloudflare job `6efed2be943ee9292aebf2a1`. Times are median microseconds.

```
geometric mean of Zig time / Kotlin time     before    after    speedup
warm                                          0.077     0.337    4.37x
cold                                          0.075     0.269    3.61x
workloads at or above 0.18x of Zig            warm 42 of 45, cold 39 of 45
```

| Workload | Gas | Before warm | After warm | Speedup | Zig warm | Before cold | After cold | Speedup | Zig cold |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| snailtracer | 205,087,902 | 350,819 | 106,200 | 3.3× | 32,882.6 | 370,706 | 111,519 | 3.3× | 37,464.8 |
| erc20_transfer | 13,529,850 | 26,426.5 | 18,413.9 | 1.4× | 5,363.9 | 27,913.0 | 19,368.6 | 1.4× | 5,960.8 |
| hash_10k | 2,572,907 | 17,849.5 | 9,956.1 | 1.8× | 3,024.5 | 18,252.2 | 10,500.2 | 1.7× | 3,174.8 |
| fibonacci | 84,203 | 227.9 | 47.0 | 4.9× | 14.9 | 237.7 | 49.7 | 4.8× | 14.7 |
| factorial | 87,203 | 221.3 | 45.5 | 4.9× | 12.2 | 238.9 | 47.9 | 5.0× | 16.1 |
| bswap64 | 21,986 | 5.6 | 2.2 | 2.6× | 0.8 | 13.1 | 3.7 | 3.6× | 1.1 |
| counter | 43,363 | 2.2 | 1.1 | 2.0× | 1.1 | 9.5 | 3.2 | 3.0× | 1.0 |
| weth | 51,318 | 11.7 | 5.1 | 2.3× | 1.9 | 20.8 | 9.2 | 2.2× | 2.5 |
| usdc_proxy | 25,644 | 4.9 | 1.5 | 3.4× | 0.6 | 12.2 | 5.6 | 2.2× | 1.2 |
| fiat_token | 23,445 | 25.4 | 1.2 | 21.6× | 0.6 | 25.6 | 4.3 | 6.0× | 0.9 |
| uniswap_v2_pair | 23,568 | 13.8 | 1.5 | 9.4× | 0.7 | 18.2 | 5.3 | 3.4× | 1.1 |
| uniswap_v3_pool | 79,765 | 103.2 | 26.4 | 3.9× | 7.4 | 151.1 | 69.8 | 2.2× | 14.1 |
| seaport | 24,051 | 26.9 | 2.3 | 11.8× | 1.5 | 25.0 | 6.0 | 4.1× | 1.2 |
| curve_stableswap | 157,780 | 435.4 | 117.0 | 3.7× | 29.7 | 489.9 | 193.4 | 2.5× | 41.2 |
| burntpix | 92,399,448 | 320,300 | 71,346.7 | 4.5× | 24,725.7 | 326,191 | 80,061.1 | 4.1× | 27,655.2 |
| push0_proxy | 23,652 | 1.3 | 0.9 | 1.4× | 0.5 | 10.7 | 2.0 | 5.3× | 0.6 |
| precompile_ecrecover | 25,676 | 4,335.4 | 250.6 | 17.3× | 28.1 | 4,469.5 | 249.4 | 17.9× | 28.1 |
| precompile_sha256 | 61,900 | 4.6 | 4.2 | 1.1× | 1.1 | 5.0 | 4.6 | 1.1× | 1.2 |
| precompile_modexp | 3,699,628 | 1,382.1 | 1,428.7 | 1.0× | 1,250.8 | 1,390.1 | 1,444.2 | 1.0× | 1,268.4 |
| precompile_bn254_pairing | 140,120 | 71,287.1 | 4,455.0 | 16.0× | 532.8 | 70,354.8 | 4,508.6 | 15.6× | 551.4 |
| precompile_bls12_381 | 29,320 | 98.0 | 9.2 | 10.6× | 3.3 | 161.6 | 9.7 | 16.7× | 3.5 |
| precompile_kzg | 73,988 | 131,807 | 5,487.3 | 24.0× | 876.7 | 133,849 | 5,198.9 | 25.7× | 872.1 |
| precompile_p256verify | 30,460 | 5,098.6 | 225.5 | 22.6× | 50.4 | 5,117.0 | 227.4 | 22.5× | 51.4 |
| onchain_lm_v2 | 456,640,284 | 2,118,316 | 564,552 | 3.8× | 146,151 | 2,153,289 | 591,038 | 3.6× | 149,197 |
| aggregation_router_v6 | 321,324 | 1,321.1 | 267.2 | 4.9× | 116.9 | 1,747.0 | 569.8 | 3.1× | 269.2 |
| universal_router | 116,932 | 399.9 | 74.5 | 5.4× | 31.5 | 538.2 | 184.7 | 2.9× | 74.6 |
| entry_point_v0_7 | 251,245 | 9,373.3 | 753.5 | 12.4× | 135.9 | 10,571.5 | 996.9 | 10.6× | 204.2 |
| curve_tricrypto2 | 100,307 | 632.5 | 96.5 | 6.6× | 20.2 | 841.3 | 249.2 | 3.4× | 62.6 |
| balancer_vault | 77,348 | 272.5 | 59.2 | 4.6× | 24.6 | 472.2 | 223.8 | 2.1× | 57.5 |
| succinct_staking | 49,735 | 91.6 | 12.8 | 7.1× | 4.1 | 162.1 | 52.9 | 3.1× | 16.8 |
| uniswap_v4_pool_manager | 100,521 | 81.0 | 16.3 | 5.0× | 7.2 | 92.9 | 44.7 | 2.1× | 7.3 |
| curve_3pool | 55,057 | 174.8 | 39.7 | 4.4× | 8.7 | 226.2 | 117.1 | 1.9× | 15.6 |
| usdt | 41,285 | 26.2 | 8.0 | 3.3× | 3.1 | 33.9 | 16.0 | 2.1× | 3.9 |
| univ2_router | 22,601 | 27.0 | 2.3 | 12.0× | 1.2 | 51.3 | 13.2 | 3.9× | 1.6 |
| airdrop | 23,435 | 7.4 | 1.3 | 5.9× | 0.9 | 15.8 | 4.4 | 3.6× | 1.7 |
| bswap64_opt | 21,836 | 5.0 | 3.2 | 1.6× | 0.8 | 13.6 | 5.0 | 2.7× | 1.2 |
| loop_arithmetic | 154,141 | 803.8 | 239.0 | 3.4× | 54.6 | 797.4 | 231.8 | 3.4× | 54.9 |
| loop_memory | 143,910 | 757.0 | 198.9 | 3.8× | 39.4 | 798.2 | 215.2 | 3.7× | 40.0 |
| loop_storage | 427,409 | 197.5 | 101.1 | 2.0× | 24.2 | 264.7 | 120.7 | 2.2× | 34.5 |
| loop_staticcall | 68,576 | 195.4 | 90.0 | 2.2× | 23.3 | 213.6 | 93.5 | 2.3× | 34.3 |
| cold_large_contract | 21,036 | 20.5 | 0.8 | 27.3× | 0.5 | 26.2 | 2.3 | 11.4× | 0.5 |
| loop_keccak_unique | 199,200 | 2,236.8 | 1,752.3 | 1.3× | 578.5 | 2,408.4 | 1,918.3 | 1.3× | 562.9 |
| loop_transient_storage | 540,116 | 635.4 | 219.9 | 2.9× | 81.2 | 807.0 | 320.1 | 2.5× | 81.9 |
| deep_call_revert | 745,513 | 39.7 | 21.4 | 1.9× | 14.5 | 256.7 | 51.0 | 5.0× | 123.2 |
| loop_create2_deploy | 1,103,743 | 147.3 | 149.2 | 1.0× | 67.6 | 231.9 | 155.5 | 1.5× | 63.4 |

`deep_call_revert` cold and `counter` warm now finish ahead of Zig. `precompile_modexp` still delegates to `BigInteger.modPow` and is unchanged. The slowest remaining rows are `precompile_ecrecover` (0.11×), `precompile_bn254_pairing` (0.12×) and `precompile_kzg` (0.16×).

## Cryptographic precompiles

Curve arithmetic moved from `BigInteger` to allocation-free Montgomery limbs: nine 29-bit limbs for the 256-bit fields, fourteen 28-bit limbs for BLS12-381, each product column accumulated in one `Long`. Cloudflare job `9192d0efa1300419ab0aadd9`, 15 warmups and 21 samples, before and after on the same device:

| Workload | Mode | Before µs | After µs | Speedup | Zig µs | After vs Zig |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| precompile_ecrecover | warm | 4,595.9 | 251.2 | 18.3× | 22.2 | 0.088× |
| precompile_ecrecover | cold | 4,516.8 | 214.2 | 21.1× | 26.4 | 0.123× |
| precompile_p256verify | warm | 4,835.6 | 169.9 | 28.5× | 50.2 | 0.296× |
| precompile_p256verify | cold | 5,398.0 | 190.3 | 28.4× | 39.5 | 0.208× |
| precompile_bn254_pairing | warm | 67,044.0 | 3,514.8 | 19.1× | 492.6 | 0.140× |
| precompile_bn254_pairing | cold | 68,861.3 | 3,726.5 | 18.5× | 495.4 | 0.133× |
| precompile_kzg | warm | 132,010.6 | 4,432.2 | 29.8× | 750.3 | 0.169× |
| precompile_kzg | cold | 126,768.5 | 3,938.0 | 32.2× | 928.2 | 0.236× |
| precompile_bls12_381 | warm | 159.8 | 11.4 | 14.0× | 3.6 | 0.319× |
| precompile_bls12_381 | cold | 173.3 | 7.5 | 23.2× | 2.9 | 0.394× |
| entry_point_v0_7 | warm | 9,514.9 | 642.3 | 14.8× | 126.3 | 0.197× |
| entry_point_v0_7 | cold | 10,894.8 | 1,017.3 | 10.7× | 185.7 | 0.183× |

Field kernels on ART, same job: a BN254 multiply takes 47 ns, a BLS12-381 multiply 103 ns, a 256-bit inversion by 30-bit divsteps 3.8 µs. One `BigInteger` multiply-and-reduce takes 604 ns and allocates 12 objects.

Android's JCA (`NONEwithECDSA`, provider AndroidOpenSSL) verifies P-256 in 112 µs against 166 µs for the Kotlin path in that job. The engine keeps pure Kotlin: JCA allocates 30 objects per call and makes a consensus result depend on the device's provider. Conscrypt has no secp256k1, BN254 or BLS12-381.

```sh
CF_ADD=build/baseline NEED_BENCH=1 ./scripts/cf_run.sh \
  'scripts/android_run.sh env BASELINE_DIR=build/baseline scripts/art_crypto.sh'
```

## Fusion against unfused Tier 1 and Tier 0

Cloudflare job `cf51182edacadbd4fba688a7`, five processes per cell, one source tree run as three engines. Geometric mean against Zig over these 15 workloads: fused 0.252× warm and 0.245× cold, unfused Tier 1 0.193× and 0.217×, Tier 0 0.139× and 0.171×.

| Workload | Mode | Fused µs | Unfused µs | Tier 0 µs | Unfused / fused | Minimum fused µs | Minimum unfused µs |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| snailtracer | warm | 229,781 | 233,218 | 395,344 | 1.01× | 193,866 | 202,879 |
| snailtracer | cold | 238,577 | 263,368 | 420,381 | 1.10× | 212,452 | 221,609 |
| erc20_transfer | warm | 40,000.4 | 42,167.5 | 38,189.1 | 1.05× | 26,907.0 | 27,380.4 |
| erc20_transfer | cold | 41,030.0 | 36,064.1 | 40,089.1 | 0.88× | 28,651.1 | 29,278.8 |
| hash_10k | warm | 17,397.1 | 19,709.0 | 30,557.9 | 1.13× | 14,350.4 | 15,896.4 |
| hash_10k | cold | 29,610.9 | 21,108.1 | 25,049.6 | 0.71× | 17,727.5 | 17,605.2 |
| fibonacci | warm | 113.9 | 121.9 | 238.8 | 1.07× | 65.2 | 96.1 |
| fibonacci | cold | 137.1 | 141.0 | 292.5 | 1.03× | 70.2 | 99.6 |
| factorial | warm | 95.3 | 167.0 | 343.0 | 1.75× | 63.3 | 106.3 |
| factorial | cold | 134.6 | 140.6 | 259.6 | 1.04× | 69.3 | 110.2 |
| uniswap_v3_pool | warm | 45.8 | 86.1 | 103.8 | 1.88× | 41.8 | 50.4 |
| uniswap_v3_pool | cold | 164.7 | 140.6 | 129.7 | 0.85× | 94.9 | 101.8 |
| curve_stableswap | warm | 288.6 | 373.9 | 571.0 | 1.30× | 184.2 | 215.0 |
| curve_stableswap | cold | 635.3 | 543.6 | 776.6 | 0.86× | 327.3 | 348.7 |
| burntpix | warm | 142,208 | 200,130 | 335,893 | 1.41× | 114,931 | 168,174 |
| burntpix | cold | 162,818 | 230,728 | 371,223 | 1.42× | 127,332 | 181,054 |
| aggregation_router_v6 | warm | 532.8 | 685.0 | 753.1 | 1.29× | 376.9 | 453.0 |
| aggregation_router_v6 | cold | 1,080.5 | 1,609.0 | 1,583.4 | 1.49× | 783.2 | 792.9 |
| loop_arithmetic | warm | 383.5 | 758.2 | 987.1 | 1.98× | 315.8 | 526.3 |
| loop_arithmetic | cold | 541.0 | 900.7 | 1,000.8 | 1.66× | 321.5 | 545.2 |
| loop_memory | warm | 361.7 | 589.5 | 801.4 | 1.63× | 268.1 | 348.9 |
| loop_memory | cold | 558.9 | 609.2 | 1,148.9 | 1.09× | 280.6 | 329.1 |
| loop_storage | warm | 204.2 | 243.1 | 327.8 | 1.19× | 115.0 | 135.2 |
| loop_storage | cold | 341.8 | 402.1 | 415.5 | 1.18× | 174.1 | 204.2 |
| loop_staticcall | warm | 288.0 | 245.6 | 314.5 | 0.85× | 145.0 | 147.7 |
| loop_staticcall | cold | 213.5 | 325.8 | 288.2 | 1.53× | 147.0 | 165.0 |
| loop_keccak_unique | warm | 3,631.4 | 3,626.2 | 4,361.7 | 1.00× | 2,335.7 | 2,417.5 |
| loop_keccak_unique | cold | 2,967.8 | 4,278.3 | 4,274.1 | 1.44× | 2,336.8 | 2,559.8 |
| loop_transient_storage | warm | 421.5 | 675.8 | 767.9 | 1.60× | 299.6 | 362.4 |
| loop_transient_storage | cold | 658.8 | 739.6 | 825.3 | 1.12× | 404.8 | 487.5 |

By minimum, fused Tier 1 beats unfused Tier 1 in 29 of 30 cells and ties `hash_10k` cold (17,727.5 against 17,605.2 µs). By median it wins 24 of 30; the six other medians sit on the emulator's slow mode while their minimums favour fusion. This box was the slowest of the session, so compare its columns with each other only.

## ART allocations

Android's per-thread allocation counters, with a positive control that registered 100 objects and 8,000 bytes. Cloudflare job `9192d0efa1300419ab0aadd9`.

| Kernel | Work measured | Objects | Bytes |
| --- | --- | ---: | ---: |
| Tier 0 dispatch | 32,768 iterations of arithmetic, MSTORE, KECCAK256 and a branch | 0 | 0 |
| Tier 1 dispatch | same program, forced Tier 1 | 0 | 0 |
| Adaptive dispatch | same program, promoted mid-run | 0 | 0 |
| Slot store and journal | 8,192 lookups, persistent and transient writes, rollback | 0 | 0 |
| Receipt encoding | 1,024 LOG4 RLP appends | 0 | 0 |
| Nested calls | 512 zero-data STATICCALLs to a STOP child | 1 | 40 |
| Field multiply, square, add, inversion | 100,000 operations per field | 0 | 0 |
| ecrecover, P256VERIFY, BN254 pairing | one warm call each | 2 | 72 |
| BLS12-381 G1 add | one warm call | 2 | 168 |
| KZG point evaluation | one warm call | 4 | 200 |
| SHA-256 | one warm call | 2 | 72 |

The two objects per precompile call are the output array and the `PrecompileResult`. The nested-call object is the public transaction result. New high-water memory, returned buffers, region compilation, `MODEXP` and transaction-level `BigInteger` fee arithmetic can allocate; `scripts/audit_dex.py` prints each such boundary.

```sh
./scripts/cf_run.sh 'scripts/android_run.sh scripts/art_allocations.sh'
```

## Dispatch and DEX size

Build-tools 35.0.0 compiled the library with `d8 --release --min-api 26` against `platforms/android-35/android.jar`. The shipping DEX has **920 method references** with Kotlin stdlib on the classpath (768 before; the Montgomery fields and curves account for the growth).

| Method | Role | DEX registers | Code units | Packed switches |
| --- | --- | ---: | ---: | ---: |
| `Vm.tier1` | compiled-block dispatch | 53 | 5,202 | 1 |
| `Vm.interpretFast` | bytecode dispatch | 48 | 1,182 | 1 |
| `Vm.ordinary` | out-of-line opcodes | 21 | 782 | 1 |
| `Keccak.permute` | two rounds per iteration | 95 | 1,062 | 0 |

The audit starts at both dispatch roots, requires exactly one packed-switch in each, and walks 78 reachable definitions for allocation, boxing, interface dispatch and tracing references. These are DEX register-file sizes; physical assignment is ART's.

`Vm.tier1` is large on purpose and has one out-of-line call site on purpose. A build that called `Vm.expand` from six memory handlers inside the loop ran fibonacci at 39.1 µs against 33.9 µs for the single-call-site build, five processes each (job `316347160d86a65e1ff1667a`). Every call site that leaves loop state live costs the stack-only handlers a register.

A region compiles on its twelfth arrival. Against a threshold of three, twelve cut `aggregation_router_v6` cold from 760.9 to 584.5 µs and `universal_router` cold from 189.8 to 138.0 µs and left the other 18 workloads in that run within noise (job `97bd87d8b5e168f09538f37d`).

Build-tools 35.0.0 reports that its Kotlin metadata reader supports metadata through 2.1 while processing Kotlin 2.5 classes. The DEX build keeps those diagnostics in `build/d8.log`.

## Release verification

Every check ran on this commit's tree inside Cloudflare Containers.

| Check | Cloudflare job | Result |
| --- | --- | --- |
| EEST `tests@v21.0.3` | `5613a7994fa4049af40ef70b` | 66,652 passed, 0 failed, independently in adaptive, forced Tier 0 and forced Tier 1 |
| Release DEX audit, API 26 references, Kotlin checks, Geth vectors | `1347a41761f791fb35af58e5` | Passed: 1,847 precompile vectors, 863 differential curve comparisons, 6,000 tier-differential programs |
| Canonical `--trace` and `--trace-profile`, JVM parity | `8d20cc6986a5d9a31a2e8dc9` | Nested step trace and cold/warm profiles passed; 90/90 exact comparisons |
| Android 15 ART AOT parity and timings | `6efed2be943ee9292aebf2a1` | 90/90 exact comparisons against Zig; table above |
| API 35 ART allocation counters | `9192d0efa1300419ab0aadd9` | Positive control and every kernel passed |
| Android Gradle `assembleRelease` | `65479c385a4055bc62c55009` | Release AAR, 222,889 bytes, 63 engine classes, baseline profile with 12 rules |

```sh
./scripts/cf_run.sh './scripts/build_dex.sh && scripts/check_api26.sh && scripts/test.sh --all'
NEED_EEST=1 ./scripts/cf_run.sh './scripts/build_cli.sh && ./guillotine-kotlin-eest --dir "$EEST_DIR" --all-tiers'
NEED_BENCH=1 ./scripts/cf_run.sh './scripts/build_cli.sh && python3 scripts/trace_check.py && python3 scripts/parity.py'
./scripts/cf_run.sh 'scripts/gradle_release.sh'
```
