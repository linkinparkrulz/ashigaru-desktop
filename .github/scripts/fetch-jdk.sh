#!/usr/bin/env bash
# Downloads Temurin 21.0.13.1+2 for this runner from Adoptium's GitHub releases and checks it against the SHA-256 below. setup-java's own
# "temurin" download asks api.adoptium.net where these same files are, and every build stops while that service is offline (24 December 2026).
# To move to another JDK: change the release, the five checksums (from the release's .sha256.txt files) and java-version in the workflows.
#
#   fetch-jdk.sh      prints the path of the archive, and sets the step output "file"
set -euo pipefail

release='jdk-21.0.13.1+2'
build='21.0.13.1_2'
case "${RUNNER_OS:?}-${RUNNER_ARCH:?}" in
  Linux-X64)   asset=x64_linux ext=tar.gz sha256=bb8a93f9ae6e7a693b2b721e85dbeff26ae1a77447985a8d7afcdd9c7cf6222e ;;
  Linux-ARM64) asset=aarch64_linux ext=tar.gz sha256=8c72816a6b308842d5ed1f13e5826b69c567da4784f7238d7e800efa71fe54b1 ;;
  macOS-X64)   asset=x64_mac ext=tar.gz sha256=1b5eff1741bb83d32e2e19aade71452bb42e40f047c01d3e178d438304c9a26d ;;
  macOS-ARM64) asset=aarch64_mac ext=tar.gz sha256=48067f2b7c958ed104a9d8a5749be7d25220b0a356b4d2d1bcfaab3e16ad0b14 ;;
  Windows-X64) asset=x64_windows ext=zip sha256=bbebea1469996b276683c9299c227b294f85c847039c82633218186a4ad4fbf2 ;;
  *) echo "fetch-jdk: no JDK pinned for $RUNNER_OS $RUNNER_ARCH" >&2; exit 1 ;;
esac

file="${RUNNER_TEMP:?}/temurin-$build.$ext"
curl --fail --silent --show-error --location --retry 5 --retry-all-errors --max-time 300 --output "$file" \
  "https://github.com/adoptium/temurin21-binaries/releases/download/${release/+/%2B}/OpenJDK21U-jdk_${asset}_hotspot_$build.$ext"
# Git Bash on Windows has sha256sum only, older macOS shasum only. From standard input, so that no Windows path ends up in the output.
if command -v sha256sum > /dev/null; then sum=(sha256sum); else sum=(shasum -a 256); fi
found="$("${sum[@]}" < "$file" | cut -d' ' -f1)"
if [[ "$found" != "$sha256" ]]; then
  echo "fetch-jdk: SHA-256 is $found, expected $sha256" >&2
  rm -f "$file"
  exit 1
fi
echo "$file"
if [[ -n "${GITHUB_OUTPUT:-}" ]]; then echo "file=$file" >> "$GITHUB_OUTPUT"; fi
