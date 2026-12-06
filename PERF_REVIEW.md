# Performance review

The published 0.068× figure had four causes: a call-bound dispatch loop, a hot-region table that thrashed, per-call O(code size) work, and BigInteger curve arithmetic. Fusion never lost to unfused dispatch; that reading was three-sample noise.

Every number below comes from a Cloudflare Container running the Android 15 (API 35) x86-64 emulator with ART and `dex2oat64 --compiler-filter=speed`. "Before" is commit `57aaddc`. Before and after jars ran in the same emulator session, so the ratio between them does not depend on the host.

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

`Schedule.hot` kept visit counts in a 64-entry direct-mapped table and reset a count on every collision. Two alternating entry points that shared a slot never reached three visits. Warm `--trace-profile` runs after 20 warmups (job in `kt-evidence`, JVM, counters are runtime-independent):

| Workload (warm) | Opcodes | Still in Tier 0 |
| --- | ---: | ---: |
| aggregation_router_v6 | 19,606 | 14,286 (73%) |
| universal_router | 7,013 | 5,677 (81%) |
| uniswap_v4_pool_manager | 1,663 | 1,325 (80%) |
| balancer_vault | 8,235 | 5,986 (73%) |
| entry_point_v0_7 | 12,833 | 7,453 (58%) |
| snailtracer | 19,128,305 | 708,238 |

The same 64-entry shape backed the JUMPDEST proof memo: snailtracer re-proved 234,413 jump targets per run.

**Fix shipped.** One open-addressed `LongArray` per schedule holds, for every JUMPDEST reached, either an exact visit count or the compiled stream index. Its presence is the proof memo. A region compiles on its third arrival.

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

**Fix.** Fixed-width Montgomery arithmetic on primitive limbs, Jacobian coordinates, interleaved double-scalar multiplication, endomorphism subgroup checks and one shared Miller loop. Results are in section 9.

## 7. Correctness and portability defects found in the audit

| Defect | Consequence | Status |
| --- | --- | --- |
| `Long.divideUnsigned` and `remainderUnsigned` in `U256` | On Android 8 to 13 the class library allocates two BigIntegers for any dividend at or above 2^63, inside `DIV`, `MOD` and Knuth division | Replaced by `U256.udiv` |
| `VmTrace.enter` was never called | `--trace-profile` counted a phantom `STOP,STOP,x` trigram at each frame start | `Vm.prepare` now calls it |
| `scripts/` had no Gradle step | The `assembleRelease` row in `BENCHMARKS.md` could not be reproduced from the repository | `scripts/gradle_release.sh` |
| `baseline-prof.txt` named `dispatchFast` | The rule would match nothing after any dispatch rename | Rewritten for the current methods |

## 8. Result of the interpreter work

Job `kt-ab1`, 45 workloads, three processes per cell, 15 warmups, 7 to 41 samples. Geometric mean of Zig time over Kotlin time:

```
            before    after    speedup
warm        0.074     0.199    2.68x
cold        0.073     0.151    2.08x
```

| Workload (warm) | Before µs | After µs | Speedup | After vs Zig |
| --- | ---: | ---: | ---: | ---: |
| snailtracer | 433,384 | 154,102 | 2.81× | 0.246× |
| burntpix | 375,624 | 100,305 | 3.74× | 0.256× |
| onchain_lm_v2 | 2,461,819 | 783,177 | 3.14× | 0.235× |
| fibonacci | 233.6 | 55.6 | 4.20× | 0.297× |
| factorial | 259.4 | 58.8 | 4.41× | 0.283× |
| loop_storage | 209.7 | 93.5 | 2.24× | 0.257× |
| loop_memory | 740.8 | 208.0 | 3.56× | 0.237× |
| aggregation_router_v6 | 1,389.5 | 431.5 | 3.22× | 0.313× |
| universal_router | 486.8 | 104.8 | 4.64× | 0.292× |
| curve_tricrypto2 | 690.9 | 136.1 | 5.08× | 0.209× |

`loop_arithmetic` (0.128×) and `curve_3pool` (0.152×) trail because wide `MUL`, `DIV` and `MULMOD` still left the loop through three calls. Section 9 covers the follow-up.

## 9. Final state

See `BENCHMARKS.md` for the full before/after table, the precompile results and the verification job ids.
