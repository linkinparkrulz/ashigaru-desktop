# Native binaries

Two kinds of native code reach an Ashigaru build, and they are handled differently:

1. **Prebuilt libraries committed to this repository.** Only libsecp256k1 (below).
2. **The swap engine**, a native library built from source in CI and never committed ([how it is built](#the-swap-engine-built-in-ci)).

Native code that arrives as a Maven dependency (for example the Tor daemon in `kmp-tor`'s `resource-exec-tor-gpl`, and JNA's
own native stubs) is fetched by Gradle at build time and is not committed here.

## Committed binaries: libsecp256k1

None of these is built from source in this repository. This file records where each one came from and its SHA-256, so a
changed binary is visible in review: any pull request that touches a file below must update its hash here and say where
the new file came from.

Every file below is byte-identical (same git blob) to the file at the same path under `src/main/resources/native/` in
sparrowwallet/drongo at commit `13059eb`. That records continuity with upstream, not a reproducible build; upstream does
not publish a build recipe for these files.

To re-check a file against upstream:

```bash
git hash-object <file>
```

and compare with `git ls-tree 13059eb -- src/main/resources/native/<os>/<arch>/<file>` in a clone of
https://github.com/sparrowwallet/drongo.

To re-check this table against the repository:

```bash
git ls-files | grep -E '\.(so|dylib|dll|exe)$' | xargs sha256sum
```

| File | Component | Upstream match | SHA-256 |
|---|---|---|---|
| `drongo/src/main/resources/native/linux/aarch64/libsecp256k1.so` | libsecp256k1 | sparrowwallet/drongo `13059eb` | `bebbd3129cad960743fcf13877716b04542fe552259dd7403aef5b6a4b7121d5` |
| `drongo/src/main/resources/native/linux/x64/libsecp256k1.so` | libsecp256k1 | sparrowwallet/drongo `13059eb` | `61ca7ca3090552417b946ddc537135c9b18b01cea6f4cae9883b0fb6f501146f` |
| `drongo/src/main/resources/native/osx/aarch64/libsecp256k1.dylib` | libsecp256k1 | sparrowwallet/drongo `13059eb` | `41f7df9a64982c0b6ecb9568e11c32c3cd989690687852f853e53614853b1a86` |
| `drongo/src/main/resources/native/osx/x64/libsecp256k1.dylib` | libsecp256k1 | sparrowwallet/drongo `13059eb` | `9d7538a3eda0823a37d056beeeb45a221d608dafbca1eaee2f60661e89c87cf6` |
| `drongo/src/main/resources/native/windows/x64/libsecp256k1-0.dll` | libsecp256k1 | sparrowwallet/drongo `13059eb` | `440644944b12373a07954eeb032bbe8e3cae34c78aeda7bdc9ed3650f59a657d` |

These are the only native libraries, executables or archives of native code committed to the repository (the Gradle
wrapper jar, `gradle/wrapper/gradle-wrapper.jar`, is build tooling, not
application code). Earlier versions of this file listed other prebuilt binaries; they were deleted from the repository, with their Java wrappers,
in commit `1f76008` ("Prune unused native binaries, assets, and legacy Sparrow dependencies"), which is part of
[PR #38](https://github.com/linkinparkrulz/ashigaru-desktop/pull/38) (`ux/phase-5-copy-continuity`), and none remains.

## The swap engine (built in CI)

The swap engine is the Rust library `ashigaru-swap` (`swap-engine/ashigaru-swap/`), which embeds eigenwallet's swap code.
It is **not committed as a binary**: `.github/workflows/swap-engine.yaml` builds it for each platform, and the package
workflows bundle the result into the app. A build without it has no Swaps feature
(`SwapEngine.loadBundled()` reports "This build does not include the swap engine").

### Inputs

| Input | What it is |
|---|---|
| `swap-engine/EIGENWALLET_REV` | The one eigenwallet/core commit the engine is built from |
| `swap-engine/patches/*.patch` | Ashigaru's patches to eigenwallet, applied in file-name order (`0001`…`0009`) |
| `swap-engine/ashigaru-swap/` | Ashigaru's own crate: the C interface (`lib.rs`, `bridge.rs`) and the engine glue |
| `swap-engine/vendor/` | `simple-request` and `electrum-client`, which replace the crates.io versions through `[patch.crates-io]` |
| `swap-engine/Cargo.lock.overlay` | The reviewed dependency lock for the whole workspace |

`swap-engine/fetch.sh` prepares the workspace in `swap-engine/build/eigenwallet`: it clones eigenwallet/core at the pinned
commit with the Monero submodules, applies the patches, copies in the lock overlay (when committed), adds `ashigaru-swap`
to the workspace, and puts the vendored crates in place.

### The workflow

`swap-engine.yaml` runs on `workflow_call` (from the release, package and swap-package workflows) and on manual
`workflow_dispatch`. It builds one library per target:

| Target | Runner | Library | Tests run |
|---|---|---|---|
| `x86_64-unknown-linux-gnu` | `ubuntu-22.04` | `libashigaru_swap.so` | yes |
| `aarch64-unknown-linux-gnu` | `ubuntu-22.04-arm` | `libashigaru_swap.so` | yes |
| `aarch64-apple-darwin` | `macos-15` | `libashigaru_swap.dylib` | yes |
| `x86_64-apple-darwin` | `macos-15-intel` | `libashigaru_swap.dylib` | yes |
| `x86_64-pc-windows-gnu` | `ubuntu-22.04` (MinGW cross-compile) | `ashigaru_swap.dll` | no |

Each job, in order: fetches eigenwallet and applies the patches (`fetch.sh`); installs Rust 1.92.0 and checks that is the
version in use; sets flags that remove build paths from the output and fixes `SOURCE_DATE_EPOCH` to the commit time;
installs the system build packages (the Arm Linux runner leaves out the Windows cross-build tools); for Windows, restores or builds MinGW gcc 14.3; runs the `ashigaru-swap` and
`simple-request` tests, the Electrum certificate-check tests, and (Linux x86_64 only) `cargo clippy -- -D warnings`; then builds
with `cargo build -p ashigaru-swap --lib --release` using `CARGO_PROFILE_RELEASE_STRIP=symbols`, thin LTO and one codegen
unit. On macOS it records the minimum macOS version the library needs. On Windows it also ships the MinGW runtime DLLs the
library imports (`libwinpthread-1.dll`, `libgcc_s_seh-1.dll`, `libstdc++-6.dll`). The files are uploaded as the artifact
`swap-engine-<target>`. The Linux x86_64 job also runs `cargo audit` (informational: `continue-on-error`) and uploads the resolved
`Cargo.lock` as the artifact `swap-engine-cargo-lock`, to be reviewed and committed as `swap-engine/Cargo.lock.overlay`.

**Locked builds.** With `swap-engine/Cargo.lock.overlay` committed, cargo runs with `--locked`. Without it the build still
works but resolves dependencies afresh and prints a warning. The release calls the workflow with `require_lock: true`,
which fails the build when the overlay is not committed.

### How it gets into the app

The package workflows (`release.yaml`, `package.yaml` when "Include the swap engine" is ticked, and `swap-package.yaml`, all through
their shared packaging job `package-platforms.yaml`) download `swap-engine-<target>` and copy the files into `src/main/resources/<jna-prefix>/` before building, where JNA
looks on the class path:

| Platform | JNA prefix | File |
|---|---|---|
| Windows x64 | `win32-x86-64` | `ashigaru_swap.dll` and the three MinGW DLLs |
| Linux x64 | `linux-x86-64` | `libashigaru_swap.so` |
| Linux Arm64 | `linux-aarch64` | `libashigaru_swap.so` |
| macOS Apple Silicon | `darwin-aarch64` | `libashigaru_swap.dylib` |
| macOS Intel | `darwin-x86-64` | `libashigaru_swap.dylib` |

The workflow then checks the library is inside the built jar. The release also publishes each engine file as a release
asset named `swap-engine-<target>-<file>`, so it is covered by `SHA256SUMS` and the build attestation, and the library
inside a package can be compared with the one the release names. Engine files built this way are not listed in the table
above because they are not in the repository.

A developer can load another engine library with `-Dashigaru.swap.engine=<path>` or the `ASHIGARU_SWAP_ENGINE`
environment variable (`SwapService.ENGINE_PROPERTY` / `ENGINE_ENVIRONMENT`); a `swapEngineLibrary` setting in the config file
is ignored on purpose.

## The Tor daemon on macOS

The Tor daemon comes from the `resource-exec-tor-gpl` Maven artifact (`vTor` in `build.gradle`). On macOS, `build.gradle`'s
`signTorDaemon` task re-signs the daemon inside the resource jar with the allow-jit entitlement from
`src/main/deploy/package/osx/Tor.entitlements` (allow-jit, allow-unsigned-executable-memory and disable-library-validation, nothing else), so Tor can compile its proof-of-work solver. The daemon kmp-tor ships is only a launcher that loads `libtor.dylib` (signed by kmp-tor's own team) from its own directory, so once it is re-signed ad hoc it needs disable-library-validation to load it at all. It is a build step on a
dependency, not a committed file.
