# Performance review

The published 0.068× figure had four causes: a call-bound dispatch loop, a hot-region table that thrashed, per-call O(code size) work, and BigInteger curve arithmetic. Fusion never lost to unfused dispatch; that reading was three-sample noise.

The fixes took the 45-workload geometric mean against native Zig from 0.077× to 0.337× warm and from 0.075× to 0.269× cold on Android 15 ART, measured in one emulator session.

Every number below comes from a Cloudflare Container running the Android 15 (API 35) x86-64 emulator with ART and `dex2oat64 --compiler-filter=speed`. "Before" is commit `57aaddc`. Before and after jars ran in the same emulator session, so the ratio between them does not depend on the host. Absolute times differ by up to 2× between boxes, so each section quotes one job.

## 1. The measurements were too thin to rank anything

`BENCHMARKS.md` used three samples per cell. Re-running `57aaddc` with 30 warmups, 41 samples and three fresh processes per cell (job `dd83efd7df341ed70e345f29`) gives a different table.

| Workload | Published µs | Re-measured median µs | Re-measured minimum µs |
| --- | ---: | ---: | ---: |
| fibonacci warm | 345.35 | 376.6 to 403.3 | 241.2 |
| factorial warm | 890.54 | 442.8 to 456.7 | 266.0 |
| loop_storage warm | 705.84 | 286.0 to 372.6 | 205.7 |
| loop_arithmetic warm | 1,480.23 | 1,093.3 to 1,322.8 | 755.2 |

The emulator is bimodal: the median sits about 1.5× above the minimum in every cell. A three-sample median lands on either mode.

AOT code is what runs. The same jar takes 18,917 µs for fibonacci under `-Xint` and 489 µs under `-Xusejit:false`, against 377 to 403 µs by default.

## 2. "Fused storage is 0.57× as fast" was noise

Three rounds of 41 samples on `loop_storage` warm, median µs:

```
fused     372.6  370.7  286.0
unfused   383.7  267.6  368.9
tier 0    358.5  398.4  279.3
```

The three engines are indistinguishable, and that is the real defect. Tier 1 and Tier 0 were one loop. `--trace-profile` shows what fusion bought on this workload: 10,890 opcodes became 9,738 dispatches, a 10.6% cut, limited to `PUSH+JUMPI` (640) and `PUSH+ADD` (512). Each fused dispatch then paid a top-of-stack spill, `executeFusion`, `fusedPush`, a four-limb `System.arraycopy` and `U256.binary`. The saved dispatch and the added calls cancelled.

`loop_storage` was never a slot-lookup problem. `SlotStore` already had a 64-entry direct-mapped memo. The workload ran 10,890 opcodes in 286 to 373 µs, 26 to 34 ns per opcode, and 1,152 of those opcodes touched storage.

## 3. Dispatch cost 14 to 22 ns per opcode

fibonacci runs 18,018 opcodes. At 241 to 403 µs that is 13 to 22 ns each; Zig spends about 1 ns. The old loop did this for every opcode:

```
load Opcodes.tables[fork][op]      load handlers[op]
call checkOpcode                   -> charge() writes Vm.gasLeft
evaluate the fusion guard          re-test code[pc] == JUMPDEST
packed-switch on 9 handler classes
  else: spill 4 limbs -> call ordinary() -> range `when` -> call U256.binary() -> second `when`
reload 4 limbs from the stack array
```

An `ADD` crossed three calls and three switches. Each call forces ART to save every live local that sits in a caller-saved register, so `t0..t3` gained nothing from being locals.

**Fix shipped.** Tier 1 compiles each reached region into a primitive `IntArray` of items. One `BEGIN` item per block pays the block's static gas and proves its stack bounds. Blocks end at jumps and at the eight opcodes that observe remaining gas (`GAS`, `SSTORE`, calls, creates). Hot handlers finish inline and `continue`; everything else leaves the `when` for a single out-of-line call site, after which the loop reloads its state. Gas is a local. The method is one packed-switch.

## 4. The hot-region table thrashed, so warm contracts stayed in Tier 0

`Schedule.hot` kept visit counts in a 64-entry direct-mapped table and reset a count on every collision. Two alternating entry points that shared a slot never reached three visits. Warm `--trace-profile` runs after 20 warmups (job `031afa2b63c27c51f50999bb`; the counters do not depend on the runtime):

| Workload (warm) | Opcodes | Still in Tier 0 |
| --- | ---: | ---: |
| aggregation_router_v6 | 19,606 | 14,286 (73%) |
| universal_router | 7,013 | 5,677 (81%) |
| uniswap_v4_pool_manager | 1,663 | 1,325 (80%) |
| balancer_vault | 8,235 | 5,986 (73%) |
| entry_point_v0_7 | 12,833 | 7,453 (58%) |
| snailtracer | 19,128,305 | 708,238 |

The same 64-entry shape backed the JUMPDEST proof memo: snailtracer re-proved 234,413 jump targets per run.

**Fix shipped.** One open-addressed `LongArray` per schedule holds, for every JUMPDEST reached, either an exact visit count or the compiled stream index. Its presence is the proof memo. A region compiles on its twelfth arrival; section 8 gives the measurement behind twelve.

## 5. Per-call work scaled with code size

`Account.schedule` built `Schedule(code.copyOf())` and compared the copy with `contentEquals` on every call, 24 KiB each time for a full-size contract. The first compile allocated two `IntArray(code.size)`. Every nesting depth allocated its own `LongArray(4096)`. Arrays above 12 KiB go to ART's large-object space, one `mmap` each.

| Workload | Opcodes | Before µs | After µs |
| --- | ---: | ---: | ---: |
| cold_large_contract warm | 11 | 20.4 | 0.8 |
| fiat_token warm | 76 | 25.4 | 1.3 |
| univ2_router warm | 293 | 31.4 | 2.6 |
| deep_call_revert cold | 1,316 | 250.9 | 50.2 |

**Fix shipped.** Schedules key on code-array identity and hold no code-sized arrays. All frames share one stack slab; a child frame starts above its caller's top word.

## 6. BigInteger curve arithmetic

Five precompile workloads and `entry_point_v0_7` (two `ecrecover` calls) run 50× to 170× slower than Zig. Same-session medians on `57aaddc`:

| Workload (warm) | Zig µs | Kotlin µs | Ratio |
| --- | ---: | ---: | ---: |
| precompile_ecrecover | 28.9 | 4,819.6 | 167× |
| precompile_p256verify | 58.0 | 5,761.4 | 99× |
| precompile_bn254_pairing | 587.5 | 72,217.9 | 123× |
| precompile_kzg | 936.0 | 161,942.4 | 173× |
| precompile_bls12_381 | 3.3 | 155.0 | 47× |
| entry_point_v0_7 | 134.1 | 11,272.5 | 84× |

Every field multiply allocates a product and a remainder. Scalar multiplication is plain double-and-add with affine results, `ecrecover` runs two full multiplications instead of one interleaved pass, and subgroup checks multiply by the group order. These six rows alone pull the 45-workload geometric mean down by a factor of 1.9.

**Fix shipped.** Fixed-width Montgomery arithmetic on primitive limbs, Jacobian coordinates, interleaved double-scalar multiplication, divstep inversion, endomorphism subgroup checks, sparse line multiplication, cyclotomic squaring and one shared Miller loop.

The limb shape was chosen by measurement on ART (API 26 has no `Math.multiplyHigh`). Nine 29-bit limbs with one `Long` accumulator per product column took 74 ns per 256-bit multiply; eight saturated 32-bit limbs took 133 ns; four 64-bit limbs with a split high multiply took 127 ns. BLS12-381 uses fourteen 28-bit limbs for the same reason (151 ns against 211 ns for twelve 32-bit limbs).

Same-device results, job `9192d0efa1300419ab0aadd9`, warm medians:

| Workload | Before µs | After µs | Speedup | After vs Zig |
| --- | ---: | ---: | ---: | ---: |
| precompile_ecrecover | 4,595.9 | 251.2 | 18.3× | 0.088× |
| precompile_p256verify | 4,835.6 | 169.9 | 28.5× | 0.296× |
| precompile_bn254_pairing | 67,044.0 | 3,514.8 | 19.1× | 0.140× |
| precompile_kzg | 132,010.6 | 4,432.2 | 29.8× | 0.169× |
| precompile_bls12_381 | 159.8 | 11.4 | 14.0× | 0.319× |
| entry_point_v0_7 | 9,514.9 | 642.3 | 14.8× | 0.197× |

Field and curve loops allocate nothing. A precompile call allocates its output array and its result object.

**Conscrypt does not replace this.** JCA `NONEwithECDSA` verified P-256 in 112 µs against 166 µs for the Kotlin path, a 1.5× edge on one precompile. It allocates 30 objects per call, ties a consensus result to the device's provider, and offers no secp256k1, BN254 or BLS12-381. The engine stays pure Kotlin.

## 7. Correctness and portability defects found in the audit

| Defect | Consequence | Status |
| --- | --- | --- |
| `Long.divideUnsigned` and `remainderUnsigned` in `U256` | On Android 8 to 13 the class library allocates two BigIntegers for any dividend at or above 2^63, inside `DIV`, `MOD` and Knuth division | Replaced by `U256.udiv` |
| `VmTrace.enter` was never called | `--trace-profile` counted a phantom `STOP,STOP,x` trigram at each frame start | `Vm.prepare` now calls it |
| `scripts/` had no Gradle step | The `assembleRelease` row in `BENCHMARKS.md` could not be reproduced from the repository | `scripts/gradle_release.sh` |
| `baseline-prof.txt` named `dispatchFast` | The rule would match nothing after any dispatch rename | Rewritten for the current methods |

## 8. What ART rewarded and what it punished

`simpleperf record -e cpu-clock` on the AOT-compiled benchmark (`scripts/art_perf.sh`, job `f6dc97857e4298033af21285`) ranked the second round of work.

| Finding | Evidence | Change |
| --- | --- | --- |
| Cold `univ2_router` spent 6× more samples in `Schedule.prove` than in the interpreter | 3.47% against 0.54% of process samples | The proof now walks backward until 33 neighbouring decodes agree. No instruction exceeds 33 bytes, so their answer is exact. Cold time fell from 20.4 to 8.0 µs (job `7dc36de7e9ee5f671f7d805b`) |
| `Vm.ordinary` cost 8.8% of `loop_staticcall` in its own frame | Range `when` compiled to a compare chain; CALL sat at the end | Dense opcode-class table and one packed-switch |
| Knuth division took about 11% of `snailtracer` | `divRem`, `divide`, `udiv`, `pack`, `normalize` | One-limb divisors and moduli use 128-by-64 `divlu` steps |
| Wide `MUL`, `DIV` by a constant | `loop_arithmetic` 0.128× of Zig | Inline four-limb multiply by a constant below 2^24, `divSmall`; 326.1 to 194.4 µs (job `eefffbc9650ef7ac5fcbe173`) |
| A second call site inside the Tier 1 loop | fibonacci 39.1 µs with `Vm.expand` called from six memory handlers, 33.9 µs with one out-of-line call site, five processes each (job `316347160d86a65e1ff1667a`) | Memory expansion stays behind the single call. Calls made after the top word is spilled (wide math, `SLOAD`) stay inline |
| Compiling on the third arrival cost cold routers more than it saved | `aggregation_router_v6` cold 760.9 µs at three, 584.5 µs at twelve; `universal_router` 189.8 against 138.0 µs; 18 other workloads unchanged (job `97bd87d8b5e168f09538f37d`) | Threshold is twelve |
| Two-round unrolled Keccak | `loop_keccak_unique` 1.03×, within noise | Kept; it is no slower and reads each lane once per round |

The call-site row is the "ART register pressure" answer. Tier 1 keeps eight loop values and four top-of-stack limbs live. x86-64 ART has six callee-saved registers. A handler that calls out with the top word still live forces spills that the stack-only handlers then pay for.

## 9. Final state

Job `6efed2be943ee9292aebf2a1`: 45 workloads, three processes per cell, before and after in one emulator session, all 90 results equal to Zig's.

```
geometric mean of Zig time / Kotlin time     before    after    speedup
warm                                          0.077     0.337    4.37x
cold                                          0.075     0.269    3.61x
```

| Workload (warm) | Before µs | After µs | Speedup | After vs Zig |
| --- | ---: | ---: | ---: | ---: |
| snailtracer | 350,819 | 106,200 | 3.3× | 0.310× |
| burntpix | 320,300 | 71,347 | 4.5× | 0.347× |
| onchain_lm_v2 | 2,118,316 | 564,552 | 3.8× | 0.259× |
| fibonacci | 227.9 | 47.0 | 4.8× | 0.317× |
| loop_arithmetic | 803.8 | 239.0 | 3.4× | 0.228× |
| loop_storage | 197.5 | 101.1 | 2.0× | 0.239× |
| aggregation_router_v6 | 1,321.1 | 267.2 | 4.9× | 0.437× |
| fiat_token | 25.4 | 1.2 | 22× | 0.49× |
| cold_large_contract | 20.5 | 0.8 | 27× | 0.61× |

| Workload (cold) | Before µs | After µs | Speedup | After vs Zig |
| --- | ---: | ---: | ---: | ---: |
| univ2_router | 51.3 | 13.2 | 3.9× | 0.12× |
| deep_call_revert | 256.7 | 51.0 | 5.0× | 2.42× |
| aggregation_router_v6 | 1,747.0 | 569.8 | 3.1× | 0.47× |

Fused Tier 1 against unfused Tier 1 on the final tree (job `cf51182edacadbd4fba688a7`, 15 workloads, five processes per cell): geometric mean 1.30× warm and 1.13× cold. By minimum, fusion wins 29 of 30 cells and ties `hash_10k` cold.

## 10. What is still slow

| Row | After vs Zig | Next step |
| --- | ---: | --- |
| precompile_ecrecover | 0.11× | GLV endomorphism and a wider fixed-base table for secp256k1 |
| precompile_bn254_pairing, precompile_kzg | 0.12× to 0.17× | Lazy reduction in the Fp2 tower |
| univ2_router, curve_3pool cold | 0.12× to 0.13× | First-run cost is page faults on fresh arrays and Tier 0 decode; a per-thread scratch pool would remove the faults |
| loop_memory | 0.20× | `MSTORE` writes 32 bytes one at a time; ART has no unaligned `long` store on `byte[]` at API 26 |

Full tables, allocation counts and every verification job id are in [BENCHMARKS.md](BENCHMARKS.md).
