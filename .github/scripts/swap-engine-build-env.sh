#!/usr/bin/env bash
# The compiler settings of a swap engine build, written to $GITHUB_ENV for the steps after it. Used by swap-engine.yaml and swap-engine-pr.yaml,
# so the PR check compiles Monero exactly like the engine build and can reuse its Monero cache. This file is part of that cache's key: a change
# here changes every compiled file.
#
# Toward a reproducible engine: no build machine paths in the library (the home folder, which holds the cargo registry, and the checkout),
# and the commit's time for tools that read SOURCE_DATE_EPOCH. Set per target (CARGO_TARGET_<TRIPLE>_RUSTFLAGS), which cargo joins with
# eigenwallet's own target flags; RUSTFLAGS would replace them and lose the Windows link settings.
# The C and C++ the same way: CFLAGS_<target> and CXXFLAGS_<target> are added by the cc and cmake crates to their own flags, so Monero
# (built through cmake) and the Rust-C++ bridge (cxx) get -ffile-prefix-map. The two maps do not overlap, so their order does not matter.
# Monero's depends libraries (built by its own make, which reads plain CFLAGS) are left as they are.
set -euo pipefail
rust_target="${1:?usage: swap-engine-build-env.sh <rust target triple>}"

triple=$(echo "$rust_target" | tr 'a-z-' 'A-Z_')
echo "CARGO_TARGET_${triple}_RUSTFLAGS=--remap-path-prefix=$HOME=/home/build --remap-path-prefix=$GITHUB_WORKSPACE=/build" >> "$GITHUB_ENV"
echo "SOURCE_DATE_EPOCH=$(git log -1 --format=%ct)" >> "$GITHUB_ENV"
target=$(echo "$rust_target" | tr '-' '_')
cmaps="-ffile-prefix-map=$GITHUB_WORKSPACE=/build -ffile-prefix-map=$HOME/.cargo=/cargo"
echo "CFLAGS_${target}=$cmaps" >> "$GITHUB_ENV"
echo "CXXFLAGS_${target}=$cmaps" >> "$GITHUB_ENV"

# The release profile of the shipped library: no non-exported or debug symbols, thin LTO, for a smaller library without changing Cargo.lock.
# Here and not on the build step alone, so the tests are compiled with it too: cargo reuses a compiled crate only when its profile is the same,
# and with the settings on one step every crate and Monero were compiled twice per platform. The tests also run what ships that way.
echo "CARGO_PROFILE_RELEASE_STRIP=symbols" >> "$GITHUB_ENV"
echo "CARGO_PROFILE_RELEASE_LTO=thin" >> "$GITHUB_ENV"
echo "CARGO_PROFILE_RELEASE_CODEGEN_UNITS=1" >> "$GITHUB_ENV"
