#!/usr/bin/env bash
# Moves the swap engine to the newest eigenwallet/core release, when there is a newer one than the pinned commit.
#
#   eigenwallet-update.sh [version]     (default: the newest release tag, X.Y.Z; a version can be given to pick one)
#
# What it changes in the working tree, all under swap-engine/ plus README.md:
#   - EIGENWALLET_REV: the commit of the release tag
#   - Cargo.lock.overlay: upstream's own Cargo.lock changes between the two releases, applied to the overlay, so
#     Ashigaru's additions (ashigaru-swap, the vendored crates) and its reviewed updates are kept
#   - README.md: the engine version it names
# Then it checks the result the way the build does: fetch.sh applies every patch in swap-engine/patches, and the
# overlay must resolve the workspace with --locked. It does not commit; the workflow does.
#
# Results, as key=value lines on stdout and in $GITHUB_OUTPUT when that is set:
#   update      true when a newer release was found and applied
#   current     the pinned release (or the pinned commit, when it is not a release)
#   latest      the release moved to
#   rev         its commit
#   patches     ok | failed           (failed: the patch that no longer applies is in patch_error)
#   lock        ok | stale | unchecked (stale: upstream's lock changes did not apply, or the overlay no longer resolves)
#   toolchain   the Rust release eigenwallet's rust-toolchain.toml now asks for
#   toolchain_changed  true when that is not the one the workflows install
#   major       true when the major version changes (a protocol change is likely)
# The notes for the PR (upstream changelog and the checks) are written to $NOTES (default: swap-engine/build/update-notes.md).
set -euo pipefail

upstream=https://github.com/eigenwallet/core.git
root="$(git rev-parse --show-toplevel)"
engine="$root/swap-engine"
pin="$engine/EIGENWALLET_REV"
work="$engine/build/update"
notes="${NOTES:-$engine/build/update-notes.md}"
wanted="${1:-}"

out() {
  echo "$1=$2"
  if [ -n "${GITHUB_OUTPUT:-}" ]; then
    echo "$1=$2" >> "$GITHUB_OUTPUT"
  fi
}

current_rev="$(tr -d '[:space:]' < "$pin")"

# Release tags and their commits. An annotated tag is listed twice; its peeled line (^{}) names the commit.
declare -A commit_of
while read -r sha ref; do
  tag="${ref#refs/tags/}"
  if [[ "$tag" == *'^{}' ]]; then
    commit_of["${tag%'^{}'}"]="$sha"
  elif [ -z "${commit_of[$tag]:-}" ]; then
    commit_of["$tag"]="$sha"
  fi
done < <(git ls-remote --tags "$upstream")

# Releases only: X.Y.Z, no release candidates
releases="$(printf '%s\n' "${!commit_of[@]}" | grep -E '^v?[0-9]+\.[0-9]+\.[0-9]+$' | sort -V)"
[ -n "$releases" ] || { echo "::error::No release tags found at $upstream" >&2; exit 1; }

current=""
for tag in $releases; do
  if [ "${commit_of[$tag]}" = "$current_rev" ]; then
    current="$tag"
  fi
done

if [ -n "$wanted" ]; then
  latest="$wanted"
  [ -n "${commit_of[$latest]:-}" ] || { echo "::error::eigenwallet has no tag $latest" >&2; exit 1; }
else
  latest="$(tail -n 1 <<< "$releases")"
fi
rev="${commit_of[$latest]}"

out current "${current:-$current_rev}"
out latest "$latest"
out rev "$rev"

if [ "$rev" = "$current_rev" ]; then
  echo "The engine is already at eigenwallet $latest"
  out update false
  exit 0
fi
if [ -z "$current" ]; then
  # A hand-picked commit: whether the release is newer cannot be told from version numbers
  echo "::warning::swap-engine/EIGENWALLET_REV ($current_rev) is not an eigenwallet release. Move it to $latest by hand." >&2
  out update false
  exit 0
fi
if [ -z "$wanted" ] && [ "$(printf '%s\n%s\n' "$current" "$latest" | sort -V | tail -n 1)" = "$current" ]; then
  echo "The pinned release $current is newer than or the same as $latest"
  out update false
  exit 0
fi
out update true
major_of() { local v="${1#v}"; echo "${v%%.*}"; }
if [ "$(major_of "$current")" != "$(major_of "$latest")" ]; then
  out major true
else
  out major false
fi

# Both releases' trees, for upstream's lock changes, its changelog and its Rust release
rm -rf "$work"
mkdir -p "$work"
git -C "$work" init -q
git -C "$work" remote add origin "$upstream"
git -C "$work" fetch -q --depth 1 origin "$current_rev" "$rev"

echo "$rev" > "$pin"

lock=ok
lock_note=""
if [ -f "$engine/Cargo.lock.overlay" ]; then
  git -C "$work" diff "$current_rev" "$rev" -- Cargo.lock > "$work/lock.diff"
  if [ ! -s "$work/lock.diff" ]; then
    lock_note="Upstream's Cargo.lock did not change."
  elif patch --dry-run --forward -s "$engine/Cargo.lock.overlay" < "$work/lock.diff" > "$work/lock.out" 2>&1; then
    patch --forward -s --no-backup-if-mismatch "$engine/Cargo.lock.overlay" < "$work/lock.diff"
    lock_note="Upstream's Cargo.lock changes ($(grep -c '^[-+][^-+]' "$work/lock.diff") lines) were applied to the overlay."
  else
    lock=stale
    lock_note="Upstream's Cargo.lock changes do not apply to the overlay: regenerate it (run the Swap engine workflow without the overlay and review its swap-engine-cargo-lock artifact)."
  fi
fi

toolchain="$(git -C "$work" show "$rev:rust-toolchain.toml" | sed -n 's/^channel *= *"\(.*\)"/\1/p')"
installed="$(sed -n 's/.*rustup toolchain install \([0-9.]*\) .*/\1/p' "$root/.github/workflows/swap-engine.yaml" | sed -n 1p)"
out toolchain "$toolchain"
if [ "$toolchain" != "$installed" ]; then
  out toolchain_changed true
else
  out toolchain_changed false
fi

sed -i.bak -E "s/eigenwallet [0-9]+\.[0-9]+\.[0-9]+ swap engine/eigenwallet ${latest#v} swap engine/" "$root/README.md"
rm -f "$root/README.md.bak"

# The patches, as the build applies them
patches=ok
patch_error=""
if ! "$engine/fetch.sh" > "$work/fetch.log" 2>&1; then
  patches=failed
  patch_error="$(grep -E '^Applying|error' "$work/fetch.log" | tail -n 3 | tr '\n' ' ')"
fi
out patches "$patches"
out patch_error "$patch_error"

# The overlay must resolve the patched workspace as it is (what --locked builds need)
if [ "$patches" = ok ] && [ "$lock" = ok ] && [ -f "$engine/Cargo.lock.overlay" ]; then
  if ! (cd "$engine/build/eigenwallet" && cargo metadata --locked --format-version 1 > /dev/null 2> "$work/metadata.log"); then
    lock=stale
    lock_note="$lock_note The overlay does not resolve the workspace with --locked: $(tail -n 3 "$work/metadata.log" | tr '\n' ' ')"
  fi
elif [ "$patches" != ok ]; then
  [ "$lock" = ok ] && lock=unchecked
fi
out lock "$lock"

# Upstream's changelog from the pinned release up to the new one. awk reads to the end rather
# than exit at the pinned release: under pipefail, an early exit kills git show with SIGPIPE (141)
# once the file outgrows the pipe buffer, as eigenwallet 5.2.0's 94 KB CHANGELOG.md did.
changelog="$(git -C "$work" show "$rev:CHANGELOG.md" | awk -v stop="## [${current#v}]" '
  index($0, "## [") == 1 && index($0, "## [Unreleased]") != 1 { started = 1 }
  index($0, stop) == 1 { done = 1 }
  started && !done { print }' | sed 's/^## /### /')"

mkdir -p "$(dirname "$notes")"
{
  echo "Moves the swap engine from eigenwallet $current to **$latest** (\`$rev\`)."
  echo
  echo "Opened by the \`Eigenwallet update\` workflow. Nothing here has been reviewed or tested against a maker yet."
  echo
  echo "## Checks"
  echo
  if [ "$patches" = ok ]; then
    echo "- Patches: all of \`swap-engine/patches\` apply."
  else
    echo "- Patches: **a patch no longer applies**: \`$patch_error\`. Rebase it on $latest."
  fi
  echo "- Lock: $lock. $lock_note"
  if [ "$toolchain" != "$installed" ]; then
    echo "- Rust: **eigenwallet now asks for $toolchain**, the workflows install $installed. Update the version in \`swap-engine.yaml\` and \`swap-engine-pr.yaml\` (install step, version check and cache keys). A workflow token cannot change workflow files, so this is by hand."
  else
    echo "- Rust: $toolchain, as before."
  fi
  if [ "$(major_of "$current")" != "$(major_of "$latest")" ]; then
    echo "- **New major version.** The swap protocol has probably changed: check \`SwapEngine.Quote\` (which makers are compatible), the timelocks and the approval timeout before anything else."
  fi
  if [ "$patches" = ok ] && [ "$lock" = ok ]; then
    echo "- Builds: \`Swap build\` was started on this branch: the engine on every platform, with the Rust tests, Clippy and audit of \`Swap engine check\` in its Linux job, and Ashigaru packages with it."
  else
    echo "- Builds: not started, since the engine cannot be fetched and locked as it is. Fix the above on this branch; the builds then run on the pull request."
  fi
  echo
  echo "## Before merging"
  echo
  echo "- [ ] \`Swap build\`'s engine jobs pass. A failure to compile \`ashigaru-swap\` means an upstream API changed: fix the shim on this branch."
  echo "- [ ] Read the changes for the taker: \`git diff ${current_rev:0:10} ${rev:0:10} -- swap swap-machine swap-core swap-p2p swap-env bitcoin-wallet\` in eigenwallet/core. Timelocks (\`swap-env/src/env.rs\`), the approval timeout and the protocol version must match \`SwapTimelock\`, \`WalletSwapHost\` and \`SwapEngine.Quote\`."
  echo "- [ ] Add an \"Update\" section to \`docs/EngineUpgrade5x.md\` and a line to \`RELEASE_NOTES.md\`."
  echo "- [ ] A real swap with a packaged build from \`Swap build\`."
  echo
  echo "## Upstream changelog"
  echo
  if [ -n "$changelog" ]; then
    echo "$changelog"
  else
    echo "(No entries found in eigenwallet's CHANGELOG.md.)"
  fi
} > "$notes"

echo "Moved to eigenwallet $latest. Notes: $notes"
