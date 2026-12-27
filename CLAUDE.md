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

## When something cannot run where you are

Cloud containers often cannot reach Maven Central (HTTP 429 or 404), so Gradle may not start. Do not retry in a loop: say which checks did not
run, and let the pull request's `Test` run them. Monero's own dependencies may be out of reach too; `cargo check` and Clippy on the shim still
need them, so use `Swap engine check`.
