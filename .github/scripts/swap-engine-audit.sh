#!/usr/bin/env bash
# The swap engine's cargo audit, run in swap-engine/build/eigenwallet after fetch.sh (with the overlay lock in place) and with cargo-audit
# installed. Prints a Markdown report (for the run summary) and fails when a vulnerability in a crate compiled into ashigaru-swap is not
# accepted in swap-engine/audit-ignore.txt; see .github/scripts/cargo-audit-gate.py.
set -uo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
out="${RUNNER_TEMP:-$(mktemp -d)}"

echo "### cargo audit"
echo "Version: \`$(cargo audit --version)\`"
# cargo audit exits non-zero whenever any advisory is open, in the engine or not; the gate below decides, from the JSON
status=0
cargo audit --json > "$out/cargo-audit.json" 2> "$out/cargo-audit.log" || status=$?
echo "cargo audit exit status: $status (not the result: see below)"
echo ""
# What is compiled into the library, on any platform, so each advisory says whether it reaches Ashigaru at all
if ! cargo tree -p ashigaru-swap --locked --target all -e normal,build --prefix none --format '{p}' 2> "$out/cargo-tree.log" \
    | sed 's/ (.*//' | sort -u > "$out/engine-deps.txt"; then
  echo "cargo tree failed:"
  echo '```'
  tail -n 30 "$out/cargo-tree.log"
  echo '```'
  exit 1
fi
gate=0
python3 "$here/cargo-audit-gate.py" "$out/cargo-audit.json" "$out/engine-deps.txt" "$here/../../swap-engine/audit-ignore.txt" || gate=$?
if [ "$gate" -ne 0 ] && [ ! -s "$out/cargo-audit.json" ]; then
  echo '```'
  tail -n 30 "$out/cargo-audit.log"
  echo '```'
fi
exit "$gate"
