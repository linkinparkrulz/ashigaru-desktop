# Scope: moving the swap engine from eigenwallet 4.16.1 to 5.0.2

**Status: implemented on `xmr-swap` (option A, one password prompt at Review offer), not yet run against a
real maker.** The pin, toolchain, sixth patch, shim and the Java side are in. This note is kept as the
reasoning and the checklist for the real-swap verification.

Why: makers are moving to 5.x, and a 4.x taker cannot set up a swap with them ("no protocols could be
agreed upon"). Today Ashigaru hides those offers and says why. The longer this waits, the fewer offers
there are. This note scopes the upgrade. Nothing has been changed yet.

How this was checked: the pinned source (`be3a2f97`, 4.16.1) was compared with `cc1de7f3` (5.0.2) in a
scratch clone. The five patches in `swap-engine/patches` were applied in order to 5.0.2. Rust and the
Monero build cannot be fetched in the development sandbox (git dependencies are blocked), so **none of
this has been compiled**. Every claim below about the shim is from reading code, and the first real check
is the `Swap build` workflow.

## Size of the gap

- 9 upstream commits, 106 files, +9.4k / -1.4k lines. Almost all of it is one change: `9e43bac`
  "transaction pinning + input proofs". The rest is release housekeeping and Tor/orchestrator changes
  that do not touch the taker.
- Rust toolchain moves from 1.90 to 1.92. `swap-engine.yaml` pins `dtolnay/rust-toolchain@1.90` and must
  follow (a one-line change, but it also changes the build cache key).
- Database: one new migration, an index on swap states. Additive. Persisted swap states use
  `#[serde(default)]` for the new fields, so swaps stored by 4.x still load. Going back to 4.x after
  running 5.x is not something to promise.
- The event surface Ashigaru forwards (`swap/src/cli/api/tauri_bindings.rs`) is unchanged, as is the
  signature of `cancel_and_refund(swap_id, wallet, db)`. The shim's event forwarding, `TimelockChange`
  handling and `resume_all` need no change.

## Patches

All five apply to 5.0.2 textually in order (not yet compiled). They touch Electrum SOCKS5, the event
sink, Electrum client subscriptions, Monero witness nodes and the Monero RPC timeout. A sixth is needed:

6. **Expose the ownership challenge.** `utxo_ownership_proof::Challenge` wraps `[u8; 32]` with a private
   field and no accessor. The shim must hand those 32 bytes to Java to be signed. Add `as_bytes()` (about
   3 lines). Without a patch the only alternative is to rebuild the challenge in Java, which duplicates a
   protocol detail (`swap_id`, both public keys, lock txid, tagged hash) that must then be kept in step by
   hand.

## The shim (`swap-engine/ashigaru-swap`)

The `BitcoinWallet` trait changed. Both `QuoteOnlyWallet` and `HybridWallet` need:

| Change | Work |
|---|---|
| `send_to_address(..., max_inputs: Option<usize>)` and `send_to_address_dynamic_fee(..., max_inputs)` | pass the cap in the `fund_lock` request; Badbank selects at most that many inputs |
| `max_giveable(script_size, max_inputs)` | pass the cap in the `max_giveable` request |
| `swap_fee_rate() -> FeeRate` (new) | answer from Ashigaru's `fee_rate` request. It must be an uncapped rate, used for the presigned cancel, refund and redeem transactions |
| `prove_utxo_ownership(&Psbt, Challenge) -> Result<Vec<OwnershipProof>>` (new, **synchronous**) | see below |

Things that are not trait changes but need checking when it compiles: `bob::Swap::new` and `from_db`
(unchanged in the diff from what was read), `VerifyPsbtPrevouts` (new, used when the shim acts as a
maker; the taker side does not implement it), and `check_lock_psbt`, which must still match the
maker's `TxLock::from_psbt` checks (two outputs at most) plus the new input cap.

### Ownership proofs are the real design change

In 5.x the taker proves, during swap setup, that it controls the keys behind every lock input:

```
setup_swap -> State0::receive -> TxLock::new (asks for fund_lock)
                              -> wallet.prove_utxo_ownership(psbt, challenge)   <-- NEW, needs private keys
           -> SwapSetupCompleted -> sign_and_finalize (the "Prepare" step today)
                                  -> approval (the "Commit" step today)
```

The proof is an ECDSA signature per input over a 32-byte domain-separated challenge. It cannot be
used as a transaction signature, but it does need the Badbank private keys, and it happens **before**
today's signing prompt, right after the user picks an offer. Constraints:

- **P2WPKH inputs only.** Badbank is a Whirlpool account, so its coins are native segwit and this should
  hold, but `fund_lock` must refuse to select anything else rather than fail inside the engine.
- **Maximum 25 inputs** from the taker. `max_giveable` and `fund_lock` must honour the cap. A Badbank with
  many tiny coins gets a lower maximum swap amount than its balance.
- **The trait method is synchronous**, called from async code. The shim's bridge is async. It needs
  `tokio::task::block_in_place` with `Handle::block_on`, which works because the engine runs on a
  multi-thread runtime (`lib.rs`). The call must finish quickly: the maker is waiting inside the setup.
- **Java needs a new request type** (`prove`: psbt, 32-byte challenge, returns public key and signature per
  input). Drongo gives the keys through the wallet's keystore and derivation paths; ECDSA over a raw
  digest needs checking against what Drongo exposes (it signs message hashes and sighashes today).

### Decision for you: when to ask for the password

Because proofs come first, the wallet must be unlocked while the setup is running. Options:

- **A. Unlock once, up front (recommended).** The password is asked when the user presses "Review offer"
  (or "Continue"), the keys are held in memory only for the length of that one swap setup, then wiped. The
  proof is then instant and the later "Sign" step needs no second prompt. This is also better for the
  clock (below). Cost: the password dialog moves earlier, and the in-page review's Prepare stage becomes a
  confirmation of the already-built transaction, not the moment of signing. `SwapReview` and the dialog
  fallback change with it.
- **B. Ask when the proof is requested.** Smaller change to the review flow, but a password dialog appears
  by itself in the middle of a network negotiation, and the maker may time out while the user types.

### The clock gets tighter

- The pre-lock approval timeout drops from **180 s to 90 s** (`PRE_BTC_LOCK_APPROVAL_TIMEOUT_SECS`).
- The maker now also holds the setup open for at most **180 s** (`SWAP_SETUP_DECISION_TIMEOUT`). Signing
  happens inside that window, so password entry plus review must fit in it, and the approval itself in 90 s.
- Java's review countdown (170 s, and the "180 second" wording in `docs/SwapUiPlan.md`, `SwapCopy` and the
  dialog) must be re-derived. With option A the password is out of the window, leaving the review roughly
  80 to 85 s on screen. That is shorter than today and the review screen should say so.

## Java and wording changes

- `SwapTimelock.CANCEL_BLOCKS` 24 to **30** (about 5 hours, not 4). `SwapCopy.cancelAfter()` and every
  string derived from it, plus `SwapTimelockTest`, `SwapCopyTest`, `SwapDashboardTest`.
- Punish timelock is **144** in 5.x too, so "about 24 hours" stands. A new **remaining-refund timelock of
  2 blocks** (about 20 minutes) governs the partial-refund deposit window. Check against the existing
  "about 30 minutes" deposit wording before reusing it.
- `SwapEngine.Quote`: `MIN_MAKER_VERSION` becomes 5.0.0 and `FIRST_UNSUPPORTED_MAKER_VERSION` goes away
  (4.x makers become the incompatible ones). `isTooNew()` becomes unnecessary; `isOutdated()` carries the
  filter. Reword the footer, the empty state and the `stopReason` special case, and `QuoteTest`.
- `WalletSwapHost`: new `prove` handler, `max_inputs` in `fund_lock` and `max_giveable`, `swap_fee_rate`
  via the existing `fee_rate` request, the P2WPKH and 25-input rules in coin selection.
- New cancel and refund transactions are TRUC (version 3). Confirm the Electrum servers Ashigaru's Tor
  path uses relay them; eigenwallet's own list is what the patches default to.
- Docs: `SwapUiPlan.md` ("Known limit" section is replaced), `SwapEngineSpike.md`, `RELEASE_NOTES.md`.
- Screenshots (`SwapScreenshotsTest`): countdown frames and the timelock strings change.

## Risks

1. **Nothing here has been compiled.** The trait impl, the patch rebase and the block_on bridge are
   untested until CI runs. Expect two or three CI rounds, each of which is a full multi-platform build.
2. **Password timing UX** (above) is a product decision with security weight: keys held in memory for the
   duration of a setup.
3. **Real-swap verification is mandatory and costs real BTC.** A mainnet swap against a 5.x maker is the
   only way to test proofs, the TRUC cancel and refund, the 90 s window and `TimelockChange` at 30 blocks.
4. **Hard cut-over with makers.** After the upgrade, 4.x makers cannot be used. If a meaningful share of
   makers is still on 4.x on the day, offers drop instead of rising. Worth counting the version split in
   the current quote list before choosing the date.
5. **Swaps in flight.** A swap started on 4.x and resumed by 5.x should load, but this is untested. Ship
   with advice to finish or refund swaps first, and test resuming a 4.x record on the new engine.
6. **Upstream is moving.** 5.0.1 and 5.0.2 were two days apart. Pin 5.0.2, not a branch, and check
   upstream issues for known taker bugs before the pin is final.

## Plan and effort

Estimates are rough and assume CI is available and a 5.x maker can be reached.

| # | Step | Estimate |
|---|---|---|
| 1 | Bump pin to `cc1de7f3`, toolchain to 1.92, rebase patches, add patch 6, get the Rust workspace compiling | 1 to 2 days (CI-bound) |
| 2 | Shim: new trait methods, `max_inputs`, `swap_fee_rate`, synchronous proof bridge, unit tests | 1 to 2 days |
| 3 | Java: `prove` handler and key signing, input rules in `fund_lock` / `max_giveable`, tests | 2 days |
| 4 | Java: unlock-up-front flow, `SwapReview` and fallback dialog changes, new countdown, screenshots | 2 to 3 days |
| 5 | Constants, version gate, wording, docs, release notes | 1 day |
| 6 | Mainnet swap with a 5.x maker, then cancel and refund path (needs a stalled swap) | 1 to 2 days elapsed |

About 1.5 to 2 weeks of work, most of the uncertainty in steps 1 and 6. Steps 1 and 2 can be done and
built before any UI decision; step 4 depends on the password decision.

## Recommended order

1. Merge `xmr-swap` as it is. It is honest about the 4.x limit and is what exists to test.
2. Do the upgrade on its own branch from `xmr-swap`, steps 1 and 2 first so CI starts as early as possible.
3. Decide A or B for the password before step 4.
4. Release the upgraded engine only after step 6 passes. Until then keep 4.x makers and the 5.x notice.


## Update: 5.0.2 to 5.0.4

Pin `dfb4a4cd2e09225696567b4b951b9df866988b86`. 8 upstream commits, 79 files. No protocol or wire change is
stated, so `MIN_MAKER_VERSION` stays 5.0.0.

What changed for Ashigaru, and what was done:

- **Patch 0004** (Monero witness nodes) was reworked: `bob::Swap` gained fields, `advance_state` was renamed,
  and the witness hooks moved. All six patches apply in order with `fetch.sh` (checked in a scratch clone).
- **Shim** (`swap-engine/ashigaru-swap`): `bob::Swap::new` and `from_db` take Apollo keys
  (`Seed::derive_apollo_encryption_key`, `derive_swap_secret_keys`) and `accepted_quote_terms`; the
  `BitcoinWallet` trait gained nine Apollo methods (implemented as "not supported" in both wallets; Apollo is
  never enabled); `is_complete` is now `is_swap_complete`. This was checked against the upstream source by hand.
  **It has not been compiled**: the sandbox cannot fetch Arti or build Monero. First compile is the
  `Swap engine` workflow.
- **Price protection.** Upstream's 5% stop (`check_offered_xmr_against_quote`) runs only when the swap carries
  `accepted_quote_terms`. Ashigaru now sends the quoted price and the deposit ratio from Java (`startSwap`),
  so it is active. The 2% warning is upstream GUI code, which Ashigaru does not use, so it is implemented in
  Java: `SwapTermsCheck` (rule), `PriceWarningDialog` (confirmation), `WalletSwapHost.approve` (flow).
  Thresholds come from the 5.0.4 release notes: warn above 2% less XMR; refuse above 5% less, on a changed
  refund policy, or on terms that cannot be read.
- **Not enabled:** Apollo. After it has run, older engines cannot open the database.


## Update: 5.0.4 to 5.0.5

Pin `9696d756f707709d8afc10b36813cc68f0968504`. 43 upstream files. No protocol or wire change, so
`MIN_MAKER_VERSION` stays 5.0.0.

What changed for Ashigaru, and what was done:

- **Patches:** all eight apply in order with `fetch.sh` (checked in a scratch clone).
- **Shim** (`swap-engine/ashigaru-swap`): `cli::Behaviour::new` takes an optional `DialPriorityTracker`
  (`None`: Ashigaru dials through Tor's SOCKS port with its own `SlotLimited`, not arti's dial limiter), and
  `EventLoop::new` takes a `Swarm<TorDialFilter<Behaviour>>`. The filter is built with Tor enabled, since every
  dial goes through Tor, so onion addresses are never filtered out. Checked against the upstream source by hand;
  the first compile is the `Swap engine` workflow.
- **Taken as is:** refund after a confirmed cancel despite a stale lock status, the highest Electrum chain tip,
  and the Monero RPC pool's idle-connection fix.
- **Not applicable:** upstream's separate onion and clearnet dial limiters (Ashigaru has its own slots, and
  patch 0008 already dials onion addresses first), and the GUI's Apollo default (Apollo stays off).
- **Lock:** 5.0.5's `Cargo.lock` with `ashigaru-swap` added and the same compatible updates as before
  (`Cargo.lock.overlay`, resolves with `--locked`). cargo-audit: 52 vulnerabilities, unchanged.


## Vendored simple-request: a closed Monero node connection no longer fails the claim

A tester's swap (engine 5.0.4) failed twice to claim its XMR, each time after about 8 minutes:

    Failed to construct sweep transaction to destinations: Decoys(InterfaceError("Hyper(hyper::Error(ChannelClosed))"))

It only went through after a Tor restart, which restarted the engine. 5.0.5 does not fix it: its idle-connection
fix is in `monero-rpc-pool`, which Ashigaru does not use (the engine reaches the node straight through its Tor relay).

- **Cause.** monero-oxide's `SimpleRequestTransport` talks to the node over a single kept-alive connection
  (`simple-request` 0.2.0, `without_connection_pool`). Once the node or Tor closes that connection, the next request
  fails at once with `ChannelClosed`. Only the request after that one reconnects. The claim's decoy selection is one
  step: it downloads the full output distribution (uncompressed, about 28 MB, several minutes over Tor) and then
  makes more requests. One `ChannelClosed` fails the whole step after its 45-second retry window
  (`bob/common.rs`) has already passed, so the next attempt starts again from the download.
- **Fix.** `swap-engine/vendor/simple-request` is crates.io's 0.2.0 with one change in `Client::request`: a held
  connection that has closed is replaced before the request is sent. If hyper hands an unsent request back
  (`try_send_request`), it is sent once more on a new connection. A request that was already sent is never sent
  again. `fetch.sh` puts the crate in the workspace's `[patch.crates-io]` and adds it as a member, so its tests run in
  CI with the same lock (`cargo test -p simple-request`). Only `monero-simple-request-rpc` uses it.
- **Lock.** `simple-request` loses its registry source. As a member, its optional features' crates (`base64ct`,
  `zeroize`, `webpki-roots`) are listed in the lock but are not built into the engine. cargo-audit is unchanged at 52.
- **Not done.** monero-oxide asks for the distribution uncompressed (`compress: 0`, a TODO upstream). A compressed
  request would make each claim attempt much shorter.


## Update: 5.0.5 to 5.1.0

Pin `93839a2d2d3740048000c0651c0a461ea99d8c2b` (tag 5.1.0, through 5.0.6). 12 upstream commits, 63 files. No protocol or
wire change, so `MIN_MAKER_VERSION` stays 5.0.0. Timelocks (30 and 144) and the approval timeout are unchanged.

What changed for Ashigaru, and what was done:

- **Patches:** all nine apply in order with `fetch.sh` (checked in a scratch clone).
- **Shim** (`swap-engine/ashigaru-swap`): `EventLoop::new` is now `async`: it reads the peers of past swaps from the
  database (`Database::get_swap_peer_ids`, implemented by eigenwallet's `SqliteDatabase`) so that their wormholes can
  still be dialled. The shim awaits it. `TorDialFilter::new`'s flag is renamed (`allow_onion_dials`); Ashigaru passes
  `true`, as before, since every dial goes through Tor.
- **Taken as is:** wormholes are only dialled for swap partners (5.0.6); a maker's fee rate is accepted down to a
  quarter of the local estimate, not half (5.0.6); low-S signatures are required from the maker during setup, and
  witness signatures are normalized to low-S before broadcast (5.1.0). Swaps set up before 5.1.0 verify the maker's
  stored signatures without the low-S rule, so they still load.
- **Not applicable:** the GUI's zoom and full-screen changes, the onion-dial setting (Ashigaru dials only through Tor),
  and the maker's price sources (HTX, Hyperliquid, KuCoin removed).
- **Lock:** 5.1.0's `Cargo.lock` differs from 5.0.5's only in eigenwallet's own crate versions, so the overlay is the
  previous one with those four versions changed. No dependency changed, so cargo-audit is unchanged.

Later releases are picked up by the `Eigenwallet update` workflow (`.github/workflows/eigenwallet-update.yaml`): see
"Automatic engine updates" below.


## Update: 5.1.0 to 5.2.0

Pin `62a24c0e009d9671eafb3ab14c55c4d6c92c135b` (tag 5.2.0), proposed by the `Eigenwallet update` workflow. 20 upstream
files. No protocol or wire change, so `MIN_MAKER_VERSION` stays 5.0.0. Timelocks (30 and 144) and the approval timeout are
unchanged.

- **Patches:** all apply. **Shim:** builds unchanged. `Swap engine check` and `Swap build` passed on the branch.
- **Taken as is:** a maker keeps a computed quote for 30 seconds instead of 120 (`maker.quote_cache_ttl_secs`), so a quote
  Ashigaru fetches is at most 30 seconds old. Ashigaru asks for a fresh quote each time and assumes no quote lifetime.
- **Not applicable:** `swap-orchestrator`'s new maker site and compose options, and the maker documentation.
- **Lock:** eigenwallet's own crate versions, and `serde_json` added to `swap-orchestrator`'s dependencies.

## Update: 5.2.0 to 5.3.1

Pin `8ebc6a0f33f8932d4016df9d0d4fab433ac18d99` (tag 5.3.1, through 5.3.0), proposed by the `Eigenwallet update` workflow. 7
upstream commits. No protocol or wire change for the taker, so `MIN_MAKER_VERSION` stays 5.0.0. `swap-env` and `swap-machine`
are untouched, so the timelocks (30 and 144) and the approval timeout are unchanged.

- **Patches:** 0004 (`advance_state`'s log lines) and 0008 (`libp2p_ext.rs`'s imports) no longer applied because upstream changed
  the lines around them. Only their context lines were updated; what they add is the same. The other seven apply as they were.
- **Shim: the maker's reserve proof is checked before a swap starts.** 5.3.1 verifies it against the Monero node and refuses the swap if
  the proof is missing or invalid, or if the unspent reserve is too small for the swap. Upstream does this in `buy_xmr`
  (`swap/src/cli/api/request.rs`), which Ashigaru does not use, so `Engine::start_swap` runs the same function first, in the swap's own
  task, before anything is asked of the maker. New patch 0010 exports `verify_reserve_proof` for it.
  - It uses the proof from the maker's listed quote and the price the user chose. Upstream's retries apply: a fresh quote up to five
    times, within three minutes in all. If it fails, the swap stops with the reason, and nothing was locked.
  - A resumed swap is not checked again, as upstream.
  - Only the main Monero node is asked, not the witnesses. They still check the maker's actual lock (patch 0004).
  - Java: a new first step, `SwapProgress.Step.RESERVE`, reads `VerifyingReserveProof` and `ReserveProofVerificationFailed`.
  - The check's own log lines carry the swap's amount, so they go to the log file, which redacts amounts, and not to the swap log.
- **Fewer offers may show:** the engine now leaves makers whose quote has no reserve proof out of the quote list.
- **Logs:** each state change of a swap is now an INFO line, so it reaches the swap log. Failed dials are logged at WARN only for the
  maker of a running swap, and at DEBUG otherwise, so failed dials to other makers no longer reach Ashigaru's log.
- **Not applicable:** the Tor proof-of-work toggle (it configures arti, and Ashigaru dials through its own Tor), and the maker's
  Kraken prices and `GET /quote`.
- **Lock:** eigenwallet's own crate versions, `monero-address` and `monero-base58` as direct dependencies of its Monero crates, and a newer
  commit of eigenwallet's arti fork.

## Automatic engine updates

`.github/workflows/eigenwallet-update.yaml` runs daily (and by hand from the Actions tab, optionally with a version). When
eigenwallet/core has a release newer than `EIGENWALLET_REV` it runs `.github/scripts/eigenwallet-update.sh`, which:

1. moves `EIGENWALLET_REV` to the release tag's commit, applies upstream's own `Cargo.lock` changes between the two releases
   to `Cargo.lock.overlay` (so `ashigaru-swap`, the vendored crates and the reviewed updates stay), and updates the
   version in `README.md`;
2. runs `fetch.sh`, so every patch must still apply, and `cargo metadata --locked`, so the overlay must still resolve;
3. notes whether eigenwallet's Rust release changed (the workflows pin it, and a workflow token cannot edit workflows).

The workflow then pushes `engine/eigenwallet-<version>`, opens a pull request against the default branch with upstream's
changelog, the results and a review checklist (an issue instead, if Actions may not open pull requests), and, when the
patches and the lock are fine, starts `Swap engine check` and `Swap build` on the branch. A release that already has a
branch is not proposed again.

It does not merge, tag or release. What it cannot do is listed in the pull request: rebase a patch, adapt the shim to an
upstream API change (5.1.0's async `EventLoop::new` was one), the Java side when the protocol, timelocks or approval
timeout change, the notes in this file and `RELEASE_NOTES.md`, and the real swap before a release.

The script can be run locally from a clean checkout: `bash .github/scripts/eigenwallet-update.sh [version]`.
