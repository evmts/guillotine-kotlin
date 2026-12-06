# Guillotine Kotlin

Guillotine Kotlin is an Android ART/DEX implementation of the Ethereum Virtual Machine and an experimental cross-language testbed for the official [Zig Guillotine EVM](https://github.com/evmts/guillotine). The project is open source and welcomes forks.

The conformance target is **66,652 official Ethereum state tests** from EEST `tests@v21.0.3`, Frontier through Osaka, in each of the adaptive, forced Tier 0 and forced Tier 1 modes. Full-suite verification is in progress.

## Android library

The library targets Android API 26 and later and compiles against API 35 with Kotlin 2.5.0. Each VM frame has a primitive four-limb stack and reuses its memory slab. Tier 0 decodes bytecode directly. Tier 1 compiles reached regions into primitive arrays and fuses instructions. A transaction journals storage, transient storage, account mutations and logs for frame rollback.

Run the release DEX audit and Kotlin unit checks inside Cloudflare.

```sh
./scripts/cf_run.sh './scripts/build_dex.sh && ./scripts/test.sh'
```

The DEX audit reports method references, registers, direct allocation instructions and packed switches from build-tools 35.0.0. The direct DEX build uses the Android platform as its Java API classpath. The Android Gradle library configuration is in `build.gradle.kts`.
