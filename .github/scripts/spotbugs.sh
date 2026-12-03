#!/usr/bin/env bash
# SpotBugs over the app, drongo and darkjar classes, with the shipped jars (build/ci-runtime-jars) as the auxiliary classpath.
#   spotbugs.sh check     fails on any finding of rank 1-14 (scariest to troubling), medium confidence or higher, that is not in the baseline
#   spotbugs.sh baseline  rewrites .github/security/spotbugs-baseline.xml from the current findings (review the diff before committing)
# Needs: ./gradlew --init-script .github/scripts/ci-runtime-jars.init.gradle classes ciRuntimeJars, and SPOTBUGS_HOME (security.yaml).
set -euo pipefail
mode="${1:?usage: spotbugs.sh check|baseline}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root"
baseline=.github/security/spotbugs-baseline.xml
classes=(build/classes/java/main drongo/build/classes/java/main darkjar/build/classes/java/main)
for dir in "${classes[@]}"; do
  [ -d "$dir" ] || { echo "$dir is missing: build the classes first" >&2; exit 1; }
done
# The project's own jars are analysed as classes above, not as auxiliary jars
aux=$(find build/ci-runtime-jars -name '*.jar' ! -name 'drongo*.jar' ! -name 'darkjar-*.jar' | sort | paste -sd: -)
[ -n "$aux" ] || { echo "build/ci-runtime-jars is empty: run the ciRuntimeJars task first" >&2; exit 1; }
out="${RUNNER_TEMP:-$(mktemp -d)}"
common=(-textui -effort:default -medium -maxRank 14 -auxclasspath "$aux")

case "$mode" in
  baseline)
    java -jar "$SPOTBUGS_HOME/lib/spotbugs.jar" "${common[@]}" -quiet -xml:withMessages="$out/spotbugs-all.xml" "${classes[@]}"
    python3 .github/scripts/spotbugs-baseline.py "$baseline" "$out/spotbugs-all.xml"
    ;;
  check)
    [ -f "$baseline" ] || { echo "$baseline is missing" >&2; exit 1; }
    # -exitcode: non-zero when there are findings left after the baseline, or analysis errors (such as a baseline it cannot read)
    status=0
    java -jar "$SPOTBUGS_HOME/lib/spotbugs.jar" "${common[@]}" -excludeBugs "$baseline" -exitcode "${classes[@]}" > "$out/spotbugs.txt" 2>&1 || status=$?
    cat "$out/spotbugs.txt"
    if grep -q 'The following errors occurred during analysis' "$out/spotbugs.txt"; then
      echo "SpotBugs reported analysis errors (above)" >&2
      exit 1
    fi
    if [ "$status" -ne 0 ]; then
      echo "SpotBugs found new issues (above), or failed (exit $status). Fix them, or if one is a false positive, regenerate the baseline and say why in the commit." >&2
      exit 1
    fi
    echo "SpotBugs: no new findings beyond the baseline"
    ;;
  *) echo "usage: spotbugs.sh check|baseline" >&2; exit 2 ;;
esac
