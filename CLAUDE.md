# Notes for coding agents

Read `docs/DEVELOPMENT.md` for building and testing, `docs/ARCHITECTURE.md` for the code, and `docs/NativeBinaries.md` and
`docs/EngineUpgrade5x.md` for the swap engine.

## Use the cheapest check that covers the change

Building the swap engine is about 78% of all the runner time this repository has used. Times are medians of past runs.

| You changed | Run | Runner time |
|---|---|---|
| Java, FXML, CSS | The pull request's own `Test` and `Security checks`; locally `./gradlew :test --tests '<class>'` | about 5 min |
| `swap-engine/**` (shim, patches, lock) | `Swap engine check`: runs by itself on the pull request, or by hand on a branch | 20-30 min |
| Packaging, icons, installers | `Package` with "Include the swap engine" **off** | 10-30 min |
| Something a tester must swap with | `Package` with "Include the swap engine" **on**, once, when the change is finished | 3-5.5 hours |
| Workflow files | `./gradlew :test --tests '*ReleaseFormatTest*'` | seconds |

- Do not start `Package` with the engine, or `Swap build`, to find out whether something compiles.
- Collect changes before starting a build with the engine. A second one for a small follow-up costs as much as the first.
- One run per commit: look for a run on the same commit before starting another.
- Before tagging a release, have a green `Package` with the engine on that commit. Releases compile everything without caches, so finding a
  broken platform there costs hours: three attempts at v2.0.0 used about 17 runner hours before the fourth passed.

## Do not trade safety for speed

- A release uses no caches (`require_lock`, `release: true`). `ReleaseFormatTest` checks it; keep it so.
- Dependencies are verified against `gradle/verification-metadata.xml`, and actions are pinned to commits.
- Never skip or disable a test to save time.

## Do not wait for nothing

- **One test class:** `./gradlew :test --tests '*SwapIdentityTest'`, about 5 seconds. Keep the colon: without it Gradle also looks in `drongo` and
  `darkjar` and fails with "No tests found". The full suite takes about a minute; screens need `xvfb-run -a`.
- **Searching:** `git grep`, `rg`, or the search tool. After `swap-engine/fetch.sh` a plain `grep -r` also reads up to 15 GB of engine sources and
  build output, which takes a minute or more.
- **Maven Central refuses you** (HTTP 429 or 404, usual in cloud containers): add `-I gradle/central-mirror.init.gradle` to the Gradle command.
  Copy that file to `~/.gradle/init.d/` to have it for the whole session.
- **A GitHub run:** subscribe to the pull request or check back later; do not sit in `sleep`.

## When something cannot run where you are

Say which checks did not run, and let the pull request's `Test` run them. Do not retry in a loop. Monero's own dependencies may be out of reach;
`cargo check` and Clippy on the shim still need them, so use `Swap engine check`.
