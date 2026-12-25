#!/usr/bin/env bash
# Keeps Monero's compiled C++ between runs with ccache, for test builds and the pull request check; never called for a release. Used by
# swap-engine.yaml and swap-engine-pr.yaml, which cache the folder named here.
#
# Restoring monero-sys's own build folder does not do it: a fresh checkout gives every source file a new time, so cargo and make compile all of
# Monero again (about 13 minutes of one core) whatever was restored. ccache goes by content: the compiler, its flags and the preprocessed
# source. Monero's CMake uses it by itself when it is installed.
set -euo pipefail

{
  echo "CCACHE_DIR=$GITHUB_WORKSPACE/swap-engine/build/ccache"
  # Paths under the checkout are compared relative to the build folder, so the tests' and the build's own copies of Monero share entries
  echo "CCACHE_BASEDIR=$GITHUB_WORKSPACE"
  echo "CCACHE_NOHASHDIR=1"
  # The compiler itself is part of the comparison, not its file time: an updated gcc or clang compiles everything again
  echo "CCACHE_COMPILERCHECK=content"
  # One set of Monero's objects is about 25 MB; old ones are dropped rather than carried along for good
  echo "CCACHE_MAXSIZE=250M"
} >> "$GITHUB_ENV"

# Homebrew has no ccache bottle for Intel Macs, and compiling it there takes longer than it saves: the project's own release, checked
if [ "$(uname)-$(uname -m)" = Darwin-x86_64 ] && ! command -v ccache > /dev/null; then
  version=4.11.3
  sha256=6f187a79fc57864d900aff28f9c3f93d020ed7a849be2f2ead6799959ccf30b0
  file="ccache-$version-darwin.tar.gz"
  curl -sSfL --retry 3 -o "$RUNNER_TEMP/$file" "https://github.com/ccache/ccache/releases/download/v$version/$file"
  echo "$sha256  $RUNNER_TEMP/$file" | shasum -a 256 -c -
  tar -xzf "$RUNNER_TEMP/$file" -C "$RUNNER_TEMP"
  echo "$RUNNER_TEMP/ccache-$version-darwin" >> "$GITHUB_PATH"
fi
