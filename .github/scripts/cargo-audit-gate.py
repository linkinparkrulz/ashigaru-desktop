#!/usr/bin/env python3
"""The swap engine's cargo audit gate (swap-engine.yaml and swap-engine-pr.yaml).

Usage: cargo-audit-gate.py <cargo audit --json output> <engine deps: one "name vX.Y.Z" per line> <swap-engine/audit-ignore.txt>

Writes a Markdown report to stdout. Exits 1 when a vulnerability in a crate compiled into ashigaru-swap is not accepted in the ignore file,
or when an input cannot be read; 0 otherwise. Vulnerabilities in crates the engine does not compile, and the unmaintained/unsound/yanked
warnings, are listed but do not fail.
"""
import json
import sys


def read_ignores(path):
    ignores = {}
    with open(path, encoding="utf-8") as f:
        for number, line in enumerate(f, 1):
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split(None, 3)
            if len(parts) < 4 or not parts[0].startswith("RUSTSEC-"):
                raise ValueError(f"{path}:{number}: expected '<advisory> <crate> <version> <reason>': {line}")
            ignores[(parts[0], parts[1], parts[2])] = parts[3]
    return ignores


def main(audit_json, engine_deps, ignore_file):
    report = json.load(open(audit_json, encoding="utf-8"))
    engine = {line.strip() for line in open(engine_deps, encoding="utf-8") if line.strip()}
    if not engine:
        raise ValueError(f"{engine_deps} is empty: cargo tree found nothing, so nothing could be checked")
    ignores = read_ignores(ignore_file)

    def in_engine(pkg):
        return f"{pkg['name']} v{pkg['version']}" in engine

    vulns = report["vulnerabilities"]["list"]
    used = set()
    failing = []
    rows = []
    for v in sorted(vulns, key=lambda v: (not in_engine(v["package"]), v["package"]["name"], v["advisory"]["id"])):
        adv, pkg = v["advisory"], v["package"]
        key = (adv["id"], pkg["name"], pkg["version"])
        if not in_engine(pkg):
            status = "not in the engine"
        elif key in ignores:
            used.add(key)
            status = "accepted"
        else:
            status = "**FAILS**"
            failing.append(key)
        fixed = ", ".join(v["versions"]["patched"]) or "no fix yet"
        title = adv["title"].replace("|", "\\|")
        rows.append(f"| [{adv['id']}](https://rustsec.org/advisories/{adv['id']}) | {pkg['name']} {pkg['version']} | {status} | {title} | {fixed} |")

    built = sum(1 for v in vulns if in_engine(v["package"]))
    print(f"**{len(vulns)} vulnerabilities**, {built} in crates built into the swap engine, "
          f"{built - len(failing)} of those accepted in `swap-engine/audit-ignore.txt`, **{len(failing)} not accepted**.\n")
    if rows:
        print("| Advisory | Crate | Status | Title | Fixed in |")
        print("|---|---|---|---|---|")
        print("\n".join(rows))
    for kind, warnings in sorted(report.get("warnings", {}).items()):
        names = sorted({f"{w['package']['name']} {w['package']['version']}" for w in warnings})
        print(f"\n**{len(warnings)} {kind}** (not gated): {', '.join(names)}")
    stale = sorted(set(ignores) - used)
    if stale:
        print("\nAccepted in `swap-engine/audit-ignore.txt` but no longer reported, so the line can go: "
              + ", ".join(" ".join(k) for k in stale))
    if failing:
        print("\nNot accepted (fix in swap-engine/Cargo.lock.overlay, or triage into swap-engine/audit-ignore.txt with a reason): "
              + ", ".join(" ".join(k) for k in failing))
        return 1
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 4:
        print(__doc__, file=sys.stderr)
        sys.exit(2)
    try:
        sys.exit(main(*sys.argv[1:]))
    except (OSError, ValueError, KeyError, json.JSONDecodeError) as e:
        print(f"The cargo audit report could not be checked: {e}")
        sys.exit(1)
