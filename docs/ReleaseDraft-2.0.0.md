*Released [DATE]*

Ashigaru Desktop 2.0 delivers the two biggest items on the 1.0 roadmap: atomic swaps from Bitcoin to Monero
built into the wallet, and Dojo Bay server selection with BIP47-verified endpoints. Since 1.5.1 we have also
closed the paths that could take your traffic outside Tor, removed more than 150,000 lines of code the wallet
never used, and put the release process behind checks you can run yourself.

On a first launch Ashigaru does not quietly connect you to someone else's server: it asks you to choose a
verified Dojo or your own. A guided tour walks you through each area on the real screen, the status lights in
the top bar say what is connected, and anything with real risk, like swaps, stays off until you turn it on.

The full list of changes is in [RELEASE_NOTES.md](https://github.com/linkinparkrulz/ashigaru-desktop/blob/v2.0.0/RELEASE_NOTES.md).

## Swap Bitcoin to Monero

- **Swap one coin for XMR.** Pick a Badbank coin, or a Postmix change coin, and swap the whole coin. Mixed
  coins can't be swapped. Swaps run on the eigenwallet engine (5.1.0), over Tor only, on mainnet only, and are
  off until you turn them on in **Settings → Swaps**.
- **Offers you can compare.** Each offer shows the XMR you would get, the share refunded if the swap is
  cancelled, the maker, the rate and how far it sits from the market price, which comes from ChartXMR's onion
  service over Tor.
- **Protection from a worse price.** If the maker's final terms give you more than 2% less XMR than the offer
  you chose, Ashigaru asks first and **Reject** is the default. More than 5% less, or a changed refund policy,
  and the swap is refused. Nothing is locked until you approve the final review.
- **A dashboard for every swap.** It says where your funds are, whether you need to do anything, whether you can
  close Ashigaru, and what happens if the swap stalls. A running swap is cancelled and refunded by Ashigaru once
  the timelock allows.
- **Light by default.** The swap engine only runs while the Swaps screen is open, a swap is in progress, or one
  is unfinished.

## Mixing and your PayNym

- **Wallets reopen when Ashigaru starts, so mixing resumes after a restart.** At launch Ashigaru asks for your
  password and passphrase, one wallet at a time. Cancel leaves a wallet locked.
- **Safer Whirlpool messages.** Ashigaru accepts only the message types it expects from the coordinator, and
  caps their size.
- **See where your coins are.** Accounts are shown as a pipeline (Deposit, Premix, Postmix, Badbank), each coin
  shows its completed mixes, and a Whirlpool view places each coin on a ring by its number of mixes.
- **PayNym avatar.** The picture beside your wallet's name is its PayNym PepeHash, fetched through Tor. That
  tells paynym.rs your wallet's payment code. With no Tor and no proxy nothing is fetched.
- **Refresh** looks 1,000 addresses past the last used one, so coins sent far ahead are found.

## Sentinel and Dojo Bay

- **Pair with Sentinel** (wallet menu). Sentinel v6.0+ scans a QR code and asks for three one-time words before
  it can read it. The QR holds public keys only (XPUB, YPUB, ZPUB), never a seed or private key. Nothing is
  saved, logged or sent, and copied words are cleared from the clipboard after a minute.
- **Dojo Bay endpoints are verified before you connect.** Ashigaru checks each Electrum endpoint against the
  operator's BIP47 signature, over Tor. The four unsigned mainnet presets are gone, and there is no silent
  failover between operators.
- **Electrum over SSL needs a valid certificate that matches the server's name.** For your own server with a
  self-signed certificate, you see its fingerprint once and decide; it is pinned only if you say yes.

## A calmer, clearer app

- **A new splash screen and a guided tour by topic:** getting started, creating, restoring and watch-only
  wallets, mixing, swaps, signing and verifying, and your server and connection.
- **Tools → Sign** signs a message as your wallet's BIP47 payment code, the counterpart of the Verifier, which
  now takes the whole signed block in one paste.
- **Two lights in the top bar,** Coordinator and Swaps. Hover for details.
- **Plain words,** and calmer messages when something goes wrong (a wrong wallet password now says so, once).
- **Roboto** as the interface typeface. The window opens at 1280 × 800 and doesn't get smaller.
- **Watch-only fixes.** Bare zpub imports and `wpkh(zpub…)` descriptors work, keys Ashigaru can't watch are
  refused with a reason, and a full server address pasted into the private Electrum field works.

## Security

Before 2.0 the codebase went through a full security audit using a Codex cybersecurity model, and we fixed
what it turned up: how keys and seeds are wiped from memory and kept out of logs, how network traffic stays
inside Tor, how Electrum SSL certificates are checked, and how the app handles web requests, PSBTs, imports
and local app channels. No audit is a guarantee that nothing is left. The result was tested against wallets
created with 1.5.1.

- **Every release is signed and attested.** `SHA256SUMS`, a `MESSAGE.txt` signed with the release BIP47 key,
  and a GitHub build attestation. The in-app updater refuses any update whose signature is missing or doesn't
  verify.
- **Pinned dependencies.** Java dependencies are pinned by SHA-256, from Maven Central only. Swap-engine
  dependencies are checked against the RustSec advisory database on every engine build.
- **Scanned and tested.** Every pull request, every push and a weekly run scan the shipped jars for HIGH and
  CRITICAL CVEs. Swap-engine changes run their tests and Clippy with warnings denied, on Rust 1.92.0.
- **Built to be reproducible.** One pinned JDK (Temurin 21.0.13.1), normalized archives, and a guide in
  `docs/ReproducibleBuilds.md`. Nobody has independently reproduced a release yet.

## Harder, better, faster, stronger

- **More than 150,000 lines gone since 1.5.1** (151,401 deleted, 80,109 added across 1,505 files): unused
  bundled library code, generated files, old assets and dead code. The app's own jar went from 909 to 769
  classes.
- **Lower CPU use.** The swap engine no longer dials makers in the background, and the mix icons turn together:
  19% of a CPU core instead of 112% in our test.
- **A bigger test suite:** 992 test methods, up from 181 in 1.5.1, including a wallet created with 1.5.1 as a
  fixture.

## Removed

- **The 18 hardware-wallet file importers** (Coldcard, Keystone, Passport, Jade, Cobo Vault, BlueWallet,
  Specter Desktop, Specter DIY, SeedSigner, Krux, Gordian Seed Tool, AirGap Vault, Caravan). Nothing in the app
  called them any more. Ashigaru Desktop is receive-only; spending happens on mobile.
- **The terminal interface**, and **all webcam and camera code**.
- **The unsigned mainnet server presets.**
- **Payjoin plumbing, historical exchange-rate lookups and the bitcoinfees fee source** (a saved bitcoinfees
  setting now reads as mempool.space).

## Upgrading from 1.5.1

**Your wallets carry over.** They live in `~/.ashigaru` (or `%APPDATA%\Ashigaru`), and 2.0 opens wallets and
settings made by 1.5.1. Back up your wallet and seed words before any upgrade, as always.

What may look different on first launch:

- If your saved server was one of the retired unsigned presets, Ashigaru clears it, connects to nothing, and asks
  you to choose a verified Dojo from Dojo Bay or your own Private Electrum server.
- Wallets that were open when you last quit ask for their password and passphrase at launch.
- Your wallet's picture becomes its PayNym avatar once the server connects.
- A Postmix change or Badbank coin shows **Swap to XMR** once swaps are turned on in Settings.

**If you used the removed importers:** a wallet already created from one of them still opens. To watch a
wallet again, import it as watch-only with its xpub or output descriptor.

**If you ran a swap on a test build,** finish or refund it before you update.

## Downloads

| Platform | Package |
|---|---|
| Windows 10+ | `Ashigaru-2.0.0.exe` |
| macOS Apple Silicon, 11.0+ | `Ashigaru-2.0.0-aarch64.dmg` |
| macOS Intel, 11.0+ | `Ashigaru-2.0.0-x86_64.dmg` |
| Linux x86_64 | `Ashigaru-2.0.0-x86_64.AppImage` |
| Linux 64-bit Arm (Raspberry Pi 4/5) | `Ashigaru-2.0.0-aarch64.AppImage` **new** |

Every package bundles the swap engine. macOS builds are ad-hoc signed and not notarized; the
[README](https://github.com/linkinparkrulz/ashigaru-desktop#readme) explains how to open them. Ashigaru 1.5.1
and earlier may offer the Arm AppImage on an x86_64 computer: pick the `-x86_64` one there.

## Verify before you run

1. Run `sha256sum -c SHA256SUMS --ignore-missing` and check that your file says `OK`.
2. Check the hash of `SHA256SUMS` against the line inside `MESSAGE.txt`.
3. In Ashigaru, open **Tools → Verifier**, choose **Use Release Signing Code**, paste all of
   `RELEASE-BIP47-SIGNATURE.txt` and verify. The signer must be `1K8CDoBYWBuaeAhejLAk5hiACAgbbPnDCJ`
   (PayNym: +linkinparkrulz).
4. `gh attestation verify <file> --repo linkinparkrulz/ashigaru-desktop` shows which workflow and commit built
   it.

**Settings → Update** does these checks for you, and refuses and deletes anything that fails. The signature
says the maintainer who holds the key signed the release; the attestation says which workflow and commit built
each file. Neither means anyone else endorses the builds.

Report a vulnerability privately, as described in [SECURITY.md](https://github.com/linkinparkrulz/ashigaru-desktop/blob/v2.0.0/SECURITY.md),
not in a public issue.

## Thanks

A huge thank you to the testers, **sudonym, Me, kortik, arkad, sovereign stack, cryptosquid, colonial and
btcwrestle**, who went through iteration after iteration, saved a massive amount of time, and made sure
everything felt smooth and clearly explained. Thank you as well to **the Sentinel team** for the collaboration
and FOSS integration, **blackcoffee** for the unprompted security analysis, and **Ashigaru** for the
infrastructure to build this in the wild.

**Full Changelog**: https://github.com/linkinparkrulz/ashigaru-desktop/compare/v1.5.1...v2.0.0
