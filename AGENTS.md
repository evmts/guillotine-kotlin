# `evmts/guillotine-kotlin` — Agent Instructions

Open-source **Kotlin** implementation of the **Guillotine EVM interpreter**, **optimized exclusively for Android (ART runtime / DEX bytecode)**!

## Hard Rules
1. **Optimized ONLY for Android (ART / DEX):**
   - Target Android API 35 (`android.jar`) & verify **real DEX compilation with `d8 --release`** (`build-tools/35.0.0/d8`, inspecting DEX method count, register pressure, and zero boxing/allocations!).
   - NO `sun.misc.Unsafe`, NO `java.lang.invoke.MethodHandle` hacks that fail on Android ART, NO desktop-only JVM APIs (`java.lang.foreign` / Panama)! Use ONLY APIs guaranteed on Android API 26+ / ART (`java.nio.ByteBuffer` / primitive arrays `LongArray`, `IntArray`, `ByteArray`, `java.lang.Long.compareUnsigned`, `Long.numberOfLeadingZeros`, `java.security.MessageDigest`, pure Kotlin crypto + Android-compatible crypto!).
   - **ART-Specific Optimization Discipline:**
     - **ZERO object allocation & ZERO GC pressure in hot loops** (ART's Concurrent Copying GC pauses & allocation TLAB pressure kill boxed `UInt256` / `BigInteger` / `HashMap<ByteArray, ...>`).
     - Flatten the 1,024-word EVM stack into a single primitive `LongArray(1024 * 4)` (4 `Long` limbs per word) with TOS held in 4 primitive local variables `t0: Long, t1: Long, t2: Long, t3: Long` (ART's Optimizing Compiler maps primitive locals straight into ARM64/x86-64 hardware registers!).
     - Flatten Tier 1 dispatch schedules into parallel primitive arrays (`IntArray` opcodes + `LongArray` inline immediates) — zero object arrays, zero interface/virtual dispatch (`invokeinterface` is slow on ART!), dense `when (op)` compiled to DEX `packed-switch`!
     - Keep hot methods compact enough for ART's Optimizing JIT/AOT compiler budget (split cold/rare handlers into helper methods annotated cleanly so ART compiles the hot `packed-switch` without hitting register-spilling cliff!).
     - Reusable flat open-addressed `LongArray` `SlotStore` + `IntArray` `UndoLog` + `ByteArray` memory slab (0 allocations per transaction!).
     - Avoid `kotlin.UInt` / `kotlin.ULong` array boxing traps — use raw signed `Long`/`Int` + `Long.compareUnsigned` / `Math.multiplyHigh` (Android API 31+ / pure-Kotlin fallback `mulHighUnsigned`)!
     - Include Android library build config (`build.gradle.kts` + `AndroidManifest.xml` + `scripts/build_dex.sh` verifying zero-error `d8 --release` DEX output + DEX stats!).
2. **Cloudflare Containers ONLY (`./scripts/cf_run.sh`):** NEVER build locally or download EEST fixtures onto the Mac!
3. **Use `jj` ONLY (never raw `git`):** Commit and push directly to `main` via `jj` after every verified milestone.
4. **README Notice (REQUIRED):** Near the top of `README.md`, clearly state that `guillotine-kotlin` passes all official Ethereum state tests (66,652/66,652 EEST `tests@v21.0.3`, Frontier–Osaka), is optimized specifically for Android ART/DEX, is primarily used as an experimental cross-language testbed to help improve the official Zig Guillotine EVM (`https://github.com/evmts/guillotine`), and anyone is welcome to fork it.
5. **Cross-Fleet Knowledge & Canonical Tracing:** Read `/tmp/guillotine-cf/FLEET_BOARD.md` completely! Implement BOTH `--trace <path|->` (EIP-3155 NDJSON) and `--trace-profile <path|->` (structured performance/fusion JSON) in `guillotine-kotlin-bench` with ZERO overhead when disabled.

## Milestones
1. Complete Android-ART-optimized Kotlin Guillotine EVM + unit tests + `d8 --release` Android DEX build verification passing on Cloudflare.
2. Parallel multi-threaded `guillotine-kotlin-eest` runner passing **66,652 / 66,652** EEST `tests@v21.0.3` Frontier–Osaka cases on Cloudflare (adaptive + forced Tier 0 + forced Tier 1).
3. `guillotine-kotlin-bench` CLI wrapper with exact JSON contract + `--trace` + `--trace-profile`, verified at **90 / 90 exact parity** vs Zig `/tmp/bins/guillotine-compare`.
4. Aggressive Android-ART optimization (bytecode fusion, primitive flat slabs, DEX bytecode/register audit via `dexdump`, warm+cold benchmarking) + `BENCHMARKS.md` + `README.md` pushed to `main` via `jj`.
