# Ashigaru Desktop 2.1.1

*Released 2026-12-27*

**If you use swaps, update to this version.** It fixes a bug in 2.0.0, 2.0.1 and 2.1.0 that could make
a swap miss its refund and lose the BTC in it. Coming from 1.5.1, read the 2.0.0 notes below as well,
starting with Upgrading from 1.5.1.

**If a swap is stuck now** after the maker locked its Monero, don't wait for the update. About 5 hours
after your BTC was locked, quit Ashigaru and open it again with swaps on, so that it can cancel the swap
and refund you. Do this as soon as you can: about 24 hours after the maker cancels the swap, the maker
can claim your BTC.

**Updating from 1.5.x on Linux: choose the x86_64 AppImage.** The 1.5.x updater preselects
`Ashigaru-2.1.1-aarch64.AppImage`, the 64-bit Arm build, which will not start on an Intel or AMD PC.
In Preferences → Update, open the Package list and choose `Ashigaru-2.1.1-x86_64.AppImage`. From
2.0.0 on, the updater picks the right one itself.

## Fixes

- **A Monero node that stops answering no longer makes a swap miss its refund.** With public Monero
  nodes, every node you ticked has to confirm that the maker locked its Monero. If one of the extra
  nodes did not answer, the swap waited for it without limit and stopped watching the refund deadline.
  It now keeps watching while it waits, and cancels and refunds the swap when the deadline passes.
  Every node must still agree before the swap goes on. Swaps that use only your own Monero node were
  not affected.
- **The update check copes with GitHub refusing it.** GitHub limits how often one address may ask, and
  over Tor that address is shared, so the check often said "Could not reach GitHub". Ashigaru now
  switches to a new Tor identity and asks again, up to twice.

## Downloads

| Platform | Package |
|---|---|
| Windows 10+ | `Ashigaru-2.1.1.exe` |
| macOS Apple Silicon, 11.0+ | `Ashigaru-2.1.1-aarch64.dmg` |
| macOS Intel, 11.0+ | `Ashigaru-2.1.1-x86_64.dmg` |
| Linux x86_64 | `Ashigaru-2.1.1-x86_64.AppImage` |
| Linux 64-bit Arm | `Ashigaru-2.1.1-aarch64.AppImage` |

Verify it as described for 2.0.0 below: the signer must be `1K8CDoBYWBuaeAhejLAk5hiACAgbbPnDCJ`.

# Ashigaru Desktop 2.1.0

*Released 2026-12-20*

PayNyms come to Desktop: a new wallet gets one, as in Ashigaru Mobile, and you can claim it here.
Coming from 1.5.1, read the 2.0.0 notes below as well, starting with Upgrading from 1.5.1.

**Updating from 1.5.x on Linux: choose the x86_64 AppImage.** The 1.5.x updater preselects
`Ashigaru-2.1.0-aarch64.AppImage`, the 64-bit Arm build, which will not start on an Intel or AMD PC.
In Preferences → Update, open the Package list and choose `Ashigaru-2.1.0-x86_64.AppImage`. From
2.0.0 on, the updater picks the right one itself.

## New

- **New wallets get a PayNym, as in Ashigaru Mobile.** When you create a wallet with a new seed,
  Ashigaru creates its PayNym at paynym.rs through Tor, so the wallet shows its +name and PayNym
  picture straight away. If Tor is not up yet, the PayNym is created once it is, and if paynym.rs
  cannot be reached it is tried again every few minutes. Restored wallets are left as they were.
- **Claim your PayNym.** While a wallet's PayNym is not claimed yet, a **Claim your PayNym** link
  shows under the wallet's name and opens Tools → PayNym on it.
- **Tools → PayNym.** A new tab showing the wallet's PayNym: its +name, its picture and whether it is
  claimed. It opens on the wallet you are viewing. **Claim PayNym** proves the PayNym is this
  wallet's by signing with the payment code's key, the same way Ashigaru Mobile does. A wallet that
  has no PayNym yet, such as one made before this release, gets a **Create PayNym** button first. A
  PayNym claimed in Ashigaru Mobile with the same seed and passphrase is the same one and shows here
  as claimed. Until now Desktop could show a PayNym but not make one.
- **What a PayNym makes public.** Its name, picture and payment code are listed at paynym.rs, and
  anyone with the name can see the code and who it follows. Your balance, addresses and transactions
  are not shared, and Ashigaru only reaches paynym.rs through Tor.

## Swaps

- **The swap engine is eigenwallet 5.2.0.** Makers now keep a quote for 30 seconds instead of two
  minutes, so the prices you see are fresher. Nothing changes in how a swap runs.

## Downloads

| Platform | Package |
|---|---|
| Windows 10+ | `Ashigaru-2.1.0.exe` |
| macOS Apple Silicon, 11.0+ | `Ashigaru-2.1.0-aarch64.dmg` |
| macOS Intel, 11.0+ | `Ashigaru-2.1.0-x86_64.dmg` |
| Linux x86_64 | `Ashigaru-2.1.0-x86_64.AppImage` |
| Linux 64-bit Arm | `Ashigaru-2.1.0-aarch64.AppImage` |

Verify it as described for 2.0.0 below: the signer must be `1K8CDoBYWBuaeAhejLAk5hiACAgbbPnDCJ`.

# Ashigaru Desktop 2.0.1

*Released 2026-12-16*

2.0.0 with one fix, for Linux. Coming from 1.5.1, read the 2.0.0 notes below, starting with
Upgrading from 1.5.1: everything there is in 2.0.1.

**Updating from 1.5.x on Linux: choose the x86_64 AppImage.** The 1.5.x updater preselects
`Ashigaru-2.0.1-aarch64.AppImage`, the 64-bit Arm build, which will not start on an Intel or AMD PC.
In Preferences → Update, open the Package list and choose `Ashigaru-2.0.1-x86_64.AppImage`. From 2.0.0
the updater picks the AppImage for your processor.

## Fixes

- **The splash shows whole on tiling window managers.** On Hyprland (Omarchy) and sway, the splash
  was black for several seconds and then showed the logo with the eagle already landed: the window
  manager stretched the splash to fill the screen, and the round cut-out made for the splash stayed
  in its top left corner. The splash now shows whole there, with the eagle flying in within the ring.

## Downloads

| Platform | Package |
|---|---|
| Windows 10+ | `Ashigaru-2.0.1.exe` |
| macOS Apple Silicon, 11.0+ | `Ashigaru-2.0.1-aarch64.dmg` |
| macOS Intel, 11.0+ | `Ashigaru-2.0.1-x86_64.dmg` |
| Linux x86_64 | `Ashigaru-2.0.1-x86_64.AppImage` |
| Linux 64-bit Arm | `Ashigaru-2.0.1-aarch64.AppImage` |

Verify it as described for 2.0.0 below: the signer must be `1K8CDoBYWBuaeAhejLAk5hiACAgbbPnDCJ`.

# Ashigaru Desktop 2.0.0

*Released 2026-12-16*

Everything since 1.5.1, including the 1.5.2 fixes, which were never released on their own. Swaps
from Bitcoin to Monero are built into the wallet, a first mainnet run connects to no server until
you choose a BIP47-verified Dojo from Dojo Bay or your own, nothing goes around Tor, wallets reopen
at launch so mixing resumes after a restart, and there is a guided tour by topic, Tools → Sign and
Pair with Sentinel. The codebase went through a security audit, more than 150,000 lines the wallet
never used are gone, and every release is signed, attested and built from pinned dependencies.

## Upgrading from 1.5.1

- **On Linux, choose the x86_64 AppImage in the updater.** 1.5.1 preselects the first AppImage in the
  release, which is now the 64-bit Arm build (`-aarch64`) and will not start on an Intel or AMD PC.
  Open the Package list and choose the `-x86_64.AppImage`. 2.0 picks the one for your processor.
- **Your wallets carry over.** They stay in `~/.ashigaru` (or `%APPDATA%\Ashigaru`). 2.0 opens
  wallets and settings files made by 1.5.1; this was tested against a wallet created with 1.5.1. Back
  up your wallet and seed words before upgrading, as always.
- **A retired unsigned server is cleared on first launch.** If your saved server was one of the four
  unsigned mainnet presets, Ashigaru clears it, connects to nothing, and asks you to browse Dojo Bay
  or enter your own Private Electrum server; the window says which default was removed. In offline
  mode it does not ask.
- **Wallets that were open when you last quit ask for their password and passphrase at launch**, one
  at a time. Cancel leaves a wallet locked.
- **The wallet's picture becomes its PayNym avatar** once the server connects (see below for what
  that tells paynym.rs).
- **"Swap to XMR" appears on a Badbank or Postmix change coin** once swaps are turned on in
  Settings → Swaps. They are off until you turn them on.
- **If you loaded a wallet from one of the removed hardware-wallet export files**, the wallet still
  opens. To watch a wallet again, import it as watch-only with its xpub or output descriptor.
- **If you ran a swap on a test build**, finish or refund it before you update. Ashigaru will not start
  the swap engine if swap data exists and its seed cannot be recovered.

## Swaps

- **Swap one coin for XMR, from inside the wallet.** Pick a Badbank coin, or a Postmix change coin (a
  leftover from your own spend), and swap the whole coin. Mixed coins can't be swapped. Swaps run on the
  eigenwallet engine (5.1.0), over Tor only, on mainnet only, and are off until you turn them on in
  Settings → Swaps. The engine only runs while the Swaps screen is open, a swap is in progress, or one is
  unfinished. A Postmix change swap refunds to a fresh Postmix change address kept for that swap. The
  market price shown beside the offers comes from ChartXMR's onion service over Tor.
- **A maker that refuses a swap is left out of the offers for that coin, and the stopped swap says
  why.** A maker can list a range that includes your coin and still turn it down: its real buy limit
  may be higher than it advertises (0.01 BTC for a coin of 0.00035 BTC), the anti-spam deposit on a
  small coin may come to less than its minimum, or it may fail on its own side ("Seller encountered a
  problem"). The engine retried each of these for about two minutes and stopped with the engine's
  wording, and the same maker was on the list again. Ashigaru now reads these refusals, explains them
  in plain words (nothing was locked; choose another maker), and leaves that maker out of the offers
  for coins it would refuse again until Ashigaru is closed. A maker with a fault of its own is left
  out for 15 minutes. If every maker refuses a very small coin, it is too small to swap.
- **The swap engine is eigenwallet 5.1.0.** Makers are moving to version 5, which changed the swap
  protocol: both sides must run it, so a version 4 engine could not swap with them. Ashigaru now
  can, and offers from makers still on version 4 are left out and counted in the "not shown" line.
  Version 5 makes a taker prove, while the swap is set up, that it controls the coin. Ashigaru
  therefore asks for your wallet password **once, when you press Review offer**, signs that proof and
  the lock together, and wipes the keys as soon as the lock is signed (or after 15 minutes if the
  swap fails first). Nothing is published until you approve the final terms, which is asked
  separately. Other protocol changes you will notice: the cancel timelock is 30 blocks (about 5
  hours instead of 4), and the final approval now closes after about 90 seconds instead of 3
  minutes, shown as a countdown. A swap that was still being set up when Ashigaru closed is
  abandoned safely, with nothing locked. Finish or refund any swap started on the previous version
  before updating.
- **Ashigaru warns you when the maker's final price is worse than the offer you chose, and refuses
  it when it is much worse.** Between the offer you click and the final approval, the maker answers
  with its real terms, and they can be worse. As in eigenwallet 5.0.4, if they give you more than 2%
  less Monero than the offer you chose, a "Price changed" window shows both amounts and the
  difference, and the swap goes on only if you accept the worse price; **Reject swap** is the default
  answer, and the window counts down with the approval time and closes as a rejection. If they give
  more than 5% less Monero, or the maker changed its refund policy (a full refund that became a
  deposit, or a different deposit share), the swap is refused without asking, with the reason on the
  dashboard. Nothing is locked in any of these cases, and an accepted worse price is shown again on
  the final review. The price and refund terms of the chosen offer are also handed to the engine, so
  its own 5% check runs as a second line of defence. Makers on 5.0.4 no longer quote amounts whose
  anti-spam deposit is too small, which is the refusal many small coins met before.
- **The engine does not turn on eigenwallet's new on-chain backup (Apollo).** 5.0.3 added it as an
  optional feature; once it has run, older versions cannot open the swap database. Ashigaru never
  enables it. As before, finish or refund running swaps before updating.
- **Claiming your XMR no longer stalls when the connection to the Monero node drops.** When the
  node or Tor closed the engine's connection to it, the next request failed. The claim then started
  over, re-downloading several minutes of data over Tor each time, and could keep failing until Tor
  was restarted. The engine now opens a new connection and carries on.
- **Engine 5.0.5 fixes for refunds and confirmations.** A swap whose cancel transaction has
  confirmed now goes on to the refund even when the Bitcoin server still reports the lock as
  unconfirmed, instead of stopping. The block height follows the highest chain tip of the Electrum
  servers, so one server stuck on an old block no longer freezes confirmations and timelocks. The
  Monero node pool no longer fails after a node closes an idle connection. Nothing changes in the
  swap protocol, and 5.0.5's GUI change to turn Apollo on by default does not apply to Ashigaru.
- **Engine 5.0.6 and 5.1.0: stricter signatures, fewer connections, more makers.** The engine only
  connects directly to a maker's own addresses (its "wormhole") once you have started a swap with that
  maker, instead of to every maker it has heard of. It accepts a maker's fee rate down to a quarter of
  its own estimate (it was half), so fewer swaps fail on fee disagreement when fees are moving. During
  setup it now requires low-S Bitcoin signatures from the maker, and both sides' signatures are put in
  the standard low-S form before a transaction is published. Swaps set up before the update still load
  and refund as before. Nothing changes in the timelocks or the approval time, and makers on any 5.x
  version can still be used. 5.1.0's other changes are to eigenwallet's own window and do not apply.
- **A Bitcoin server on your own network works with swaps.** The swap engine used to reach every
  Electrum server through Tor, and Tor refuses private addresses, so a Dojo or Electrum server at
  192.168.x.x, on this computer or at a `.local` name could never publish the swap's lock: the swap
  stopped right after you approved. Such a server is now reached directly (nothing leaves your own
  network); any other server still goes through Tor only. Starting a swap now also checks that the
  engine can reach the Bitcoin server, as it already did for the Monero nodes, and says so before
  anything is asked of you if it cannot.
- **A swap that stopped while publishing the lock no longer says your BTC is locked.** The engine
  saves the signed lock before trying to publish it, so after a failure it cannot say whether the lock
  got out. The dashboard, the notice above the offers and the stop message now say exactly that, point
  you to Badbank (if the coin is still there, nothing was locked), and do not show a Cancel and refund
  that cannot open.
- **Bug reports say what the swap engine is doing.** If the engine cannot be loaded (for example on a Mac
  older than the build supports), the reason is now written to the swap engine's log, so the Logs
  screen shows the Swap engine source and the saved report carries it. The report's header also says
  whether swaps are on, whether the engine loaded and running, and what the Swaps screen reports,
  with the home folder shortened to `~`.
- **The final review is a proper screen.** The approval is a panel in the Swaps screen instead of a
  dialog. It leads with what you send and receive (the XMR to twelve decimals), the destination
  address, and the maker's anti-spam deposit in its own callout, then the recovery terms, with the
  fee breakdown and the full address below. Approve and Reject stay in view under the scrolling body,
  and the real approval deadline shows as a countdown. If the Swaps screen is not showing when the
  request arrives, or you leave it, the same decision is asked in a dialog, with only the time that is
  left.
- **A dashboard replaces the progress card.** It says where your funds are, whether you need to do
  anything, whether you can close Ashigaru, what happens if the swap stalls and when recovery
  opens. Five named stages (Review and authorize, Lock BTC, Verify the maker's XMR, Claim XMR,
  Complete) replace the percentage bar, which read as nearly finished during waits of unknown
  length. Protocol steps and identifiers are in a collapsed section, and a finished swap shows a
  receipt.
- **Recovery says what actually happens.** A running swap is cancelled and refunded by Ashigaru
  itself once the timelock allows; you only need to keep Ashigaru running. Only a swap that is not
  running, after its cancel timelock has expired, has a Cancel and refund button, and before that
  the button is shown disabled with when it opens. The countdown is worked out from the engine's
  timelock events, and every time is shown as "about". Refunds are stated as estimates ("up to",
  minus network fees).
- **Offers are a comparison.** A table led by the estimated XMR for your coin and what the maker may
  keep if the swap is cancelled, then the maker and rate, with the gaps to the best offer and to
  the market in one quiet line. Sorting is explicit. The market rate is a reference, apart from
  the offers. Take is now Review offer, with the reason shown while it is unavailable, and with no
  coin chosen there is a button to Choose coin from Badbank. The receiving address has a
  permanent label and a live check.
- **Unfinished swaps come first.** A swap that holds your BTC and is not running is shown above the
  offers with a way to its recovery screen. After a restart, a swap is placed from the engine's own
  record, and the amounts, address and maker are kept with it, so its recovery screen still says what
  is at stake.
- **Consistent wording.** The offer card, the approval, the progress text and the quit prompt used
  to describe refunds in different ways. They now share one account.

## Wallets and mixing

- **Wallets that were open when Ashigaru closed open again on launch, so mixing resumes after a
  restart.** The "Load recent wallets" setting promised this but Ashigaru only listed the wallets as
  locked, so mixing stopped after every restart, update or crash until each wallet was unlocked by
  hand. Wallets without a password now open by themselves. Password-protected wallets ask for their
  password at launch, one at a time; press Cancel to leave a wallet locked. A wallet you lock before
  quitting stays locked, and turning "Load recent wallets" off stops wallets reopening.

## Servers

- **No unsigned default server.** The four unsigned mainnet presets are gone. On a first mainnet run
  Ashigaru connects to no third-party server and asks you to choose a Dojo from Dojo Bay or your own
  Private Electrum server. There is no silent failover between operators.
- **Dojo Bay endpoints are verified before you connect.** Dojo Bay is browsed over Tor, and each
  Dojo's Electrum endpoint is checked against its operator's BIP47 signature. A Dojo that cannot be
  verified is dimmed and cannot be chosen.
- **Electrum servers over SSL need a valid certificate that matches their name.** A server of your
  own with a self-signed certificate shows its SHA-256 fingerprint once and asks whether to trust it.
  Yes pins that exact certificate, and a later change is warned about; No remembers nothing.
- **Pasting a full server address into the private Electrum server host field works.** An address
  such as `tcp://example.onion:50001` used to fail with "Electrum server URL not specified". It is
  now split into the host, port and SSL setting, as is Electrum's `host:port:s` form.

## Watch-only wallets

- **Importing a watch-only wallet from a bare zpub works.** It used to fail with "Could not save
  wallet". Output descriptors without a key origin, such as `wpkh(zpub…)`, work too.
- **A Postmix zpub is recorded as the Postmix account** rather than as account 0.
- **Keys Ashigaru can't watch are refused with a reason** before you import them: other script
  types such as a ypub or a Taproot descriptor, multisig descriptors and private keys.

## Tools

- **Pair with Sentinel, in the wallet's three-dot menu.** It shows a QR that Sentinel (the Dojo Bay edition) scans to
  watch this wallet, and three one-time words (from the EFF word list, as Samourai and Ashigaru phones do) that it asks
  for before it can read the QR. The QR holds the Deposit BIP44, BIP49 and BIP84 keys, Premix, Postmix and Bad Bank, and
  the wallet fingerprint: public keys only (XPUB, YPUB and ZPUB), never a seed or private key. The BIP44 and BIP49 Deposit keys are worked out
  from the seed, so an encrypted wallet asks for its password once, and the open copy is wiped straight away; if
  the seed alone does not give the wallet's own key (a BIP39 passphrase), those two are left out rather than guessed.
  Keys the wallet does not have (a watch-only wallet, or one with no Whirlpool accounts) are left out and the window
  says which. New words and a fresh QR are made each time the window opens or you press New words, nothing is saved
  or logged, and nothing is sent anywhere. Anyone who has both the QR and the words can see the accounts' addresses and
  balances. The window lists the four steps (pair Sentinel with a Dojo you control or trust, tap NEW, scan the QR code or
  paste the pairing text, type the 3 pairing words with their hyphens and tap DECRYPT) above the words, and links to
  Sentinel on GitHub (https://github.com/Sentinel-Watch-OSP/sentinel-android/releases) for anyone who does not have it; the link
  opens through the Leaving Tor window. Also: **Copy pairing text** for Sentinel's paste box.

- **Tools has a Sign tab, the counterpart of the Verifier.** Choose an open wallet, enter a message (a challenge
  someone gave you, or a statement), and Sign Message gives you the signed block to send. It is signed as that
  wallet's BIP47 payment code, so the Verifier on the other end, with your payment code, answers "Signature
  verified". The payment code and its notification address are shown first, so you can see which identity signs.
  A line naming your payment code is added to the message by default (a box turns it off) and the screen says
  exactly what will be added. Signing is offline and asks for no password, because an open wallet already holds this
  key (it is what signs an Auth47 login). Watch-only and hardware wallets have no payment code and are not listed.
  Before showing the block, Ashigaru reads it back the way the Verifier does and checks the signature against your
  payment code, so a block that would not verify is never handed out. A message that contains `-----BEGIN` or
  `-----END` signature markers is refused, as it would break the block.

## Window and typography

- **The interface typeface is Roboto**, at 14 pixels for anything you need to understand and 13 for
  supporting detail. Nikkyou Sans is kept for titles and key headings, and Roboto Mono for
  amounts, addresses and transaction ids. Labels smaller than 13 pixels were raised, apart from small
  uppercase headings.
- **The window opens at 1280 x 800 and cannot be made smaller than that**, both capped at
  your screen (on a smaller screen the window fits the screen instead). Swaps sits beside two menus, and the offers table needs room to be read. On a
  smaller screen the table folds the maker and rate under the amount.

## Security

- **Bug-hunt fixes in swaps.** Turning swaps off while the engine was still starting left the new engine running, dialling makers over Tor,
  while Settings said Off; it is now shut down when it finishes starting. A damaged swap identity file no longer replaces the identity under unfinished
  swaps: each identity's seed is also kept in its own swap folder and recovered from there, and starting is refused if swap data exists and no seed can be
  recovered (the engine derives every swap's keys from that seed, so losing it can cost the locked BTC). The swap log no longer carries a full XMR address next to the
  exact BTC amount, and the Logs redaction now covers Monero addresses (95 and 106 characters), so a shared log cannot tie them together. The lock's amount and fee must be
  the ones agreed when the swap started, the amount swapped is checked against the maker's limits at that moment, a stop event of an old swap no longer clears the swap being set up, the XMR price is only fetched
  with a Tor client, and a swap record missing a field no longer crashes the list.
- **Second round of swap hardening.** Identity recovery only takes the identity named beside the identity file (never "the newest"), refuses when swap data is left and none can be recovered, and does not replace the
  identity in a run that recovered it. Seeds of identities whose swaps are all finished are deleted; the rest are owner-only on every platform (an access list on Windows). Raw engine lines no longer put a full XMR address or lock
  transaction id in `ashigaru.log`, and the swap-start line leaves out the amount, wallet and maker address. The final approval only accepts the lock Ashigaru built (same amount and same network fee) and shows the fee of that transaction.
  A Tor restart in the middle of setting up a swap no longer restarts the engine under it. When swaps are off or the engine is down while a swap is unfinished, the Swaps light turns red and says how many. The XMR price is fetched with a client built from
  the Tor proxy that was checked. A native swap engine library can only be chosen from how Ashigaru is started (`-Dashigaru.swap.engine` or `ASHIGARU_SWAP_ENGINE`), not from the config file. Tools → Sign refuses a message that contains an `auth47://` login challenge.
  The Rust engine's configuration and swap request no longer print their seed or addresses in Debug output.
- **Releases build and attest the swap engine.** The release workflow now builds the engine for all four platforms, bundles it into every package and lists the library files as release assets
  with the checksums and build attestation; it used to ship packages without it. Every action in every workflow is pinned to a commit, the engine build uses no caches in a release, and the macOS DMG check now fails
  when it finds no DMG instead of passing. A release will not build until `swap-engine/Cargo.lock.overlay` (the reviewed, locked Rust dependencies) is committed; see `docs/ReproducibleBuilds.md`.
- **Third round: seed cleanup fails safe, Tor moves are followed once a swap is set up, release asset names.** An earlier identity's seed is now only retired when the engine read
  that identity's own swap database and found every swap in it finished, decided folder by folder: a database that cannot be opened keeps its seed. A retired seed is moved aside
  (`seed.retired` in the same owner-only folder) instead of deleted. The engine waits for a Tor restart only while a swap is being set up (until its lock is signed or the keys held for
  it are wiped), not for the whole swap, so a swap whose lock is out reconnects through the new Tor instead of sitting on a dead proxy while its timelocks run. Release asset names are
  limited to letters, digits, `.`, `_` and `-` before `SHA256SUMS` is written, so the Windows engine's `libstdc++-6.dll` keeps a matching checksum line.
- **Swap fixes from the third review.** Every line written to `ashigaru.log` and every stack trace is now redacted where it is written (by the log
  appender), not only the lines the swap service redacted itself, and swap lines also have their amounts redacted; so does the swaps part of the shared diagnostics.
  The swap light no longer gives a false all-clear: it says the count is unknown when swap data is there but the list of unfinished swaps is not, it turns red
  for unfinished swaps of an earlier identity (which the running engine does not work on), and a swap whose deposit the maker still holds counts as unfinished.
  An identity file restored from a backup cannot put an older identity in charge of a newer one's swaps. A failed attempt to take a fresh identity no longer
  shuts down the running engine. Files in the swaps folder written by older versions are made owner-only on the next start, leftover temporary seed files are
  removed, and on Windows the owner-only access list is inherited by files the engine creates and no longer inherits from the parent folder.
  Every workflow job now has a timeout.
- **Exact build tools.** The build uses exactly Temurin 21.0.13.1+2 instead of the newest Temurin 21, and the current releases of the GitHub
  checkout, cache and Java setup actions, pinned to their commits.
- **Nothing goes around Tor.** A clearnet Electrum server is reached through Tor (testnet4 starts on an onion server); Bitcoin Core through a
  proxy, update checks, Auth47 and LNURL logins never look a host name up on this computer; and logins are not sent in offline mode or without Tor.
- **Online and offline say what is true.** "Go offline" works while connecting or after a failed connection, the pill says "Online · not connected"
  instead of "Offline" when that is the case, and a swap engine that finishes starting after you went offline is stopped.
- **Quieter logs.** A wallet last opened in a newer Sparrow is noted once per run instead of on every open, swap engine lines no longer each
  interrupt the screen, and failed maker connections are logged with the reason. Makers found later are tried at their onion address first.
- **Onion makers can be reached.** The swap engine gave every connection 10 seconds, including the wait for its turn through Tor, so most onion makers
  could never connect. Each connection now has 60 seconds from its turn, one address per maker is tried at a time (onion addresses first), a maker that keeps
  failing is tried at most every ten minutes, and the log keeps one line per maker every ten minutes instead of one per failed attempt.
- **Onion names are never looked up outside Tor.** Connections to an onion Electrum server or Dojo, Tools → Stats and PayNym avatars handed the onion name
  to the computer's own DNS before reaching Tor; every name reached through a proxy now goes to the proxy unresolved.
- **No clearnet fallbacks; offline means offline.** Tools → Stats, fee rates from mempool.space and the PayNym directory and avatars are only reached at their
  onion addresses through Tor: without Tor they show nothing rather than connecting directly, and in offline mode they are not fetched at all. Going offline now
  stops Tor and the swap engine, Tor that stops by itself is not revived in offline mode, and only a Tor restart you ask for turns Ashigaru online again. The Swaps
  tool fetches no XMR price offline.
- **A proxy set in Settings must be marked as Tor.** Settings → Server has a "Proxy is Tor" switch: swaps and the XMR price only use a proxy from Settings when it
  is marked as a Tor SocksPort and also answers through Tor, it is checked again every ten minutes while swaps run, and through it the engine only uses onion (or
  local) Bitcoin servers and Monero nodes. A failed swap engine restart no longer reports a failure after swaps were turned off.
- **Dojo listings are tagged.** A Dojo directory listing must start with the line "Dojo node listing v1"; untagged listings are accepted until 30 June 2027.
  Tools → Sign will not sign text that starts with that line.
- **Offline mode stays offline.** A first run with Ashigaru already set to offline no longer switches it online, connects to the default server or starts
  Tor, and swaps do not start in offline mode. A swap engine restart that fails is now shown as not running (it used to say On).
- **Fourth review.** A proxy set in Settings is only used for swaps and the XMR price once it is shown to be Tor (the Tor Project's check and its onion
  service, through that proxy; asked again every ten minutes), and the swap status no longer calls it Tor before then. A failed engine restart (Tor moved,
  the server or nodes changed) keeps the engine that was running. If a backup put an older swap identity back, the identity whose swaps are unfinished is put
  back in charge, and no fresh identity is taken while earlier ones have unfinished swaps. PayNym login tokens, Tools → Sign messages, Auth47 logins and
  Dojo listings can no longer be passed off as one another. On Windows, icacls is run from System32 by its full path. The release's own workflow check now
  runs (it failed every Linux release build), clippy denies warnings, and the engine build uses Rust 1.92.0 exactly with build paths kept out of the library.
- **Tools → Sign signs what Ashigaru Mobile signs; the XMR price checks its proxy is Tor.** A message of two or more words, or more than one line, is
  signed exactly as written, so the same text and payment code give the same signed bytes in Desktop and Mobile. A single word, the only kind of
  text that could pass as the PayNym directory's login token, which the same key signs, starts with the line "Ashigaru BIP47 signed message:". Sign
  refuses Auth47 challenges and Dojo pairings, which are signed by their own tools.
  When Ashigaru's own Tor is not running, the XMR price is only fetched through the proxy in Settings once the Tor Project's check confirms the proxy is Tor.
  Release workflows use fixed macOS runners, a pinned `cargo-audit`, record their build package versions, and check themselves before a release is built.
- **Pair with Sentinel clears the clipboard.** Words or pairing text copied from the window are removed from the clipboard after a minute, if the clipboard still holds them.
  **View seed words** wipes its decrypted copy when the window closes.

- **Release files carry a build attestation, and the README says what each check proves.** From the next release, every file also has a
  GitHub build attestation (`gh attestation verify <file> --repo linkinparkrulz/ashigaru-desktop`) showing which workflow and commit built it, in
  addition to the release signature. The README now states who publishes these builds and what the signature and the attestation do and do not
  show. The release file names and the `MESSAGE.txt` fields that other tools verify are fixed in `docs/ReleaseFormat.md` and tested.

- **The packages are built with the patched Java runtime.** Every Ashigaru package bundles the Java runtime it was built with,
  and builds used Temurin 21.0.7. Oracle's November 2026 Java 21 vulnerability (CVE-2026-114938, a memory-corruption flaw in the
  Java compiler, rated 8.1 out of 10) is addressed by the out-of-cycle Temurin 21.0.13.1 (released the day the advisory appeared; its own notes say only that it is an official
  release, so confirm the fix against Adoptium's and Oracle's notes). The build now uses the newest released Temurin 21 and stops
  unless it is 21.0.13.1 or newer. Ashigaru has no listening server, so an attack would need a hostile or intercepted server to reach it,
  but builds made before this carry the old runtime, so update when a build with this note is available.

## Tester fixes

- **A guided tour steps aside when you go somewhere else.** Clicking outside what the step is about, such as an account, Settings or
  another tab in Tools, closes the tour and leaves you where you clicked. Clicks on the control or page the step is about leave it up.
- **A wrong wallet password says so in plain words.** Starting a swap, viewing the seed and pairing with Sentinel used to
  show the cipher's own message ("Could not decrypt bytes") and, for a swap, then repeated it in a second banner. They now
  say "That is not the password for <wallet>. Nothing was unlocked, locked or sent. Try again." once, and cancelling the
  password window shows only a quiet "Swap setup cancelled".
- **One small password window.** View seed, Pair with Sentinel and starting a swap used Sparrow's large fixed-size
  password dialog; they now use the same compact window as opening a wallet.
- **The top bar goes back to "Ready".** A message such as "Updating to new block height" or "Requested new Tor circuits" stayed
  until a wallet happened to finish syncing. Messages now expire after their time (20 seconds), and "Syncing" counts the
  wallets that are syncing and clears if a sync's end is never reported.
- **Two lights in the top bar.** **Coordinator** (shown while the open wallet can mix): online, connecting, unreachable, or
  idle when nothing is mixing; **Swaps** (shown while swaps are on): on, starting, or not running. Hover either for why. They
  are worked out from what Ashigaru already knows (mixing progress and start-up, and the swap engine's own status), so
  neither asks the coordinator or a maker anything.
- **Offers say "worse than market" and show the refund.** "−3.4% vs market" is now "3.4% worse than market" (or "better"),
  because a bare minus read as a discount to some people. The column that said what the maker may keep now leads with
  the share that comes back, as eigenwallet's own screen does: "98% refund" (or "100% refund"), with what the maker may keep
  underneath.
- **"Could not list offers" is a calm sentence and goes away by itself.** It now reads "Could not load the offer list. Ashigaru
  will try again in a few seconds." with the technical reason only in the log, and the next good list takes it off the screen
  (it used to stay until you tried a swap). With no coin chosen the card says "Go to Badbank, tick one coin and press Swap to XMR."
- **The review's note points the right way.** It said the fee breakdown and address were below; they are above the Approve bar.

- **The wallet's picture is now its PayNym robot.** The picture beside the wallet name was meant to be the
  wallet's PayNym avatar when PayNyms were on, but nothing in Settings turned them on, so it was always a picture
  drawn from the fingerprint. It is now the real PayNym robot, fetched from paynym.rs through Tor a few seconds after
  the server connects (once per wallet per launch; a failed fetch is tried again when the server reconnects), with the
  fingerprint picture shown until it arrives and kept if it cannot be fetched. **This tells paynym.rs your wallet's payment code**, and so links the wallet to its
  PayNym. With no Tor and no proxy nothing is asked and the fingerprint picture stays. The fingerprint is still
  shown under the name, and a watch-only wallet shows a small eye.

- **Style classes on five more screens were never applied.** The same comma mistake as the Verifier was on the
  Deposit/Mix buttons, the Tx0 total row and the Statistics pool badges. Start Mixing is now the red primary
  button, Mix To... and Preview Tx0 are the neutral buttons, the Tx0 total is emphasised, and the pool-size
  badges are pills. These buttons are now a uniform 140px wide, as their stylesheet always intended. A test now
  fails the build on any space-separated `styleClass`.
- **Preview Tx0 turns green once a Deposit coin is ticked**, so the next step is easy to find.
- **The "?" beside a passphrase (and every other help mark) now answers a click.** It used to show its text only
  after hovering for half a second, so it looked broken. Click it for the help; click again to close it.
- **The Tx0 caption is no longer cut off,** and says where the change goes (Badbank, kept apart from Postmix).
- **Every amount in the Tx0 flow has eight decimals,** so the Anti-Sybil fee reads 0.00125000 beside the other
  amounts, in the ribbon and in the window beside it.
- **The wallet's "..." button no longer runs over the sidebar's divider** when the wallet has a picture. The wallet
  selector can now shrink to make room.
- **Swaps say which Monero nodes they use, and the nodes lock while swaps are on.** With your own node ticked,
  only your own node is used and any public nodes ticked beside it are ignored: the status now says so
  ("Using your own Monero node only; the 3 public nodes you ticked are not used"), and so does Settings. As with
  the Bitcoin server, the Monero node settings are greyed out while swaps are on; "Edit nodes" turns swaps off so
  they can be changed, unless a swap is running. "Who learns what" names your own node when it is the one used.
- **The Verifier is simpler and fits the window.** Paste the whole signed message into one box and it is
  read as you paste: there is no Parse button, and the message and signature boxes (now under "Enter the
  message and signature separately") fill themselves. Pasting a second block now replaces the first; before,
  the first message could silently outvote it. The answer is a card beside the inputs, so Verify and the
  result are on screen at the minimum window size; it goes blank when you change anything, says
  what went wrong in plain words and puts the cursor in the right box, and shows copyable addresses.
  Ctrl+Enter verifies, Tab moves between boxes, and there are Paste and Clear buttons. A check was added:
  if the message names a BIP47 payment code, it must be the one you are verifying.
- **The Verifier's cards, step labels and the Verify button had no styling at all.** FXML separates style
  classes with commas, and this screen separated them with spaces, so no stylesheet rule matched them. The
  Verifier now uses commas and looks like the other Tools tabs.
- **The diagnostics block says what Tor was actually given.** When Tor's listener comes up, Ashigaru
  asks the running daemon for its version, its pid and its `CompiledProofOfWorkHash` setting over the
  control connection. The answer is in the log and in the diagnostics block from Settings → Logs. On a
  Mac the setting should read `0 (set)`, which shows the daemon took the interpreted proof of work
  Ashigaru asks for; anything else means the request never reached it. Tor is given its configuration
  on stdin, so no file on disk can show this.
- **Ashigaru starts when Sparrow Wallet, or anything else, holds the single-instance lock.** Ashigaru
  used the same lock name as Sparrow Wallet and kept the lock file in the shared temp folder. If
  Sparrow (or a process left over from a crash) was holding it, Ashigaru took itself for a second copy
  and quit about a second after launch, with no window and no message. Linux Mint testers saw
  exactly this. The lock file now lives in Ashigaru's own folder and needs a per-run token (since
  the security hardening after 1.5.1), and Ashigaru has its own lock name.
- **The window's X closes the "Leaving Tor" dialog.** It used to do nothing; the only way out was Copy
  link. There is now a Cancel button as well.
- **The dots on a coin explain themselves.** Hover over them for what this coin's count means and a
  key from no dots to four. They show completed mixes; they do not show a number of bits of entropy,
  which Ashigaru does not calculate.
- **A coin waiting for Whirlpool says "awaiting a round"**, not "in a round", on the Whirlpool view.
- **The amber note on Badbank (and the Whirlpool and syncing notes) no longer gets cut off** when it
  needs more than one line.

## Removed

- **The hardware-wallet file importers.** The 18 importers for Coldcard, Keystone, Passport, Jade,
  Cobo Vault, BlueWallet, Specter Desktop, Specter DIY, SeedSigner, Krux, Gordian Seed Tool, AirGap
  Vault and Caravan. Nothing in the app called them any more, and the wallet-creation flow did not use
  them. Ashigaru Desktop is receive-only; spending happens on mobile.
- **The terminal interface** (lanterna) and `javafx.swing`, with the libraries they needed.
- **All webcam and camera code.**
- **The unsigned mainnet server presets** (see Servers).
- **Payjoin plumbing, historical exchange-rate lookups and the bitcoinfees fee source.** A saved
  bitcoinfees setting now reads as mempool.space.
- **Unused code.** 151,401 lines deleted and 80,109 added since 1.5.1, counted by git across 1,505
  files: unused native binaries, assets and old Sparrow dependencies; Spring STOMP, replaced by a fixed
  allowlist of Whirlpool message types; 56 unused event classes and 45 unused control classes; and 61
  unreachable files in the bundled bitcoinj/Whirlpool library. The app's own jar went from 909 to 769
  classes.

## Downloads

- **Linux on 64-bit Arm gets its own AppImage**, `Ashigaru-<version>-aarch64.AppImage`, for a
  Raspberry Pi 4 or 5 or another Arm computer, with the swap engine inside like the x86_64 one. The
  updater offers each Linux computer the AppImage for its architecture. Ashigaru 1.5.1 and earlier
  may mark the Arm AppImage as the match on an x86_64 computer: pick the `-x86_64` one there.

| Platform | Package |
|---|---|
| Windows 10+ | `Ashigaru-2.0.0.exe` |
| macOS Apple Silicon, 11.0+ | `Ashigaru-2.0.0-aarch64.dmg` |
| macOS Intel, 11.0+ | `Ashigaru-2.0.0-x86_64.dmg` |
| Linux x86_64 | `Ashigaru-2.0.0-x86_64.AppImage` |
| Linux 64-bit Arm | `Ashigaru-2.0.0-aarch64.AppImage` |

Every package bundles the swap engine; its library files for all five targets are also release assets.
macOS builds are ad-hoc signed and not notarized: the README explains how to open them.

## Verifying this release

Every release carries `SHA256SUMS`, `MESSAGE.txt` and `RELEASE-BIP47-SIGNATURE.txt`, and every file
has a GitHub build attestation.

```bash
sha256sum -c SHA256SUMS --ignore-missing
```

```bash
gh attestation verify <file> --repo linkinparkrulz/ashigaru-desktop
```

Check `SHA256(SHA256SUMS)` in `MESSAGE.txt` against `sha256sum SHA256SUMS`, then in **Tools → Verifier**
choose **Use Release Signing Code** and paste all of `RELEASE-BIP47-SIGNATURE.txt`: the signer must be
`1K8CDoBYWBuaeAhejLAk5hiACAgbbPnDCJ`. **Settings → Update** does these checks for you and refuses
anything that fails.

# Ashigaru Desktop 1.5.1

*Released 2026-10-29*

A fix for Tor, which stopped connecting for everyone on 2026-10-28.

## Tor

- **Tor connects again.** Ashigaru bundled Tor 0.4.7. On 2026-10-28 the Tor network began
  requiring the `Desc=3` and `Microdesc=3` protocols, which Tor releases before 0.4.9 lack. They
  read the network's consensus, find a protocol they cannot speak and shut down, so Ashigaru
  could not connect at all. The bundled Tor is now 0.4.9.5. The Tor binaries Ashigaru unpacked
  before are deleted the first time the new version starts.
- **Linux ARM64 uses the same Tor as every other platform.** It used to need a separately
  built Tor binary.

# Ashigaru Desktop 1.5.0

*Released 2026-10-23*

Fixes for the window on Linux desktops, restoring wallets made with a short passphrase or none, a
way to restart Tor without restarting the app, and a much shorter list of downloads.

## Window and layout

- **The window can be maximized and tiled again.** Its minimum height was 760 pixels. On screens
  where a panel takes up part of that height, window managers greyed out maximize, refused to tile
  the window and let the panel cover its bottom edge. The window's minimum and starting sizes now
  never exceed the usable screen area. The sidebar scrolls instead of holding the window open.
- **Narrow windows scroll instead of cutting content off.** Tools, the wallet view and Settings
  used to lose whatever lay past the right edge. They now scroll sideways.
- **No more "…" buttons.** Buttons, toggles and checkboxes keep their full labels. The Logs toolbar
  wraps onto more rows when the window is narrow, and wrapped text no longer ends in an ellipsis.
- **No white flash while resizing.** The area a resize uncovers was painted white before the app
  redrew it. It is now the app's background colour.

## Restoring a wallet

- **Any passphrase is accepted when restoring, including none.** Typing in an existing seed went
  through the steps meant for a new wallet. You were told your passphrase was too short, and an
  empty one was refused outright, so a wallet created with no passphrase could not be restored.
  A seed you type in is now treated as a restore and takes its passphrase as it is. A seed
  generated in the app still gets the dice-first passphrase steps. The terminal interface behaves
  the same way.

## Tor

- **Restart Tor and New Tor Identity.** Right-click the connection status in the bottom right, or
  use the new **Restart Tor** button in **Settings → Server**. New Tor Identity asks Tor for fresh
  circuits. Restart Tor shuts the bundled Tor down, starts a fresh one and reconnects. Until now,
  Tor only stopped when the app quit.
- **A stuck Tor no longer leaves a second Tor running.** If Tor had not finished starting when a
  retry or restart happened, a new Tor was launched while the first kept running. The first one
  still held Tor's data folder, so the new one failed. The unfinished one is now shut down first.

## Downloads

- **One package per platform.** Releases now contain the Windows `.exe` installer, a macOS `.dmg`
  for each chip type (Apple Silicon and Intel), and the Linux `.AppImage`. The `.msi`, the zips,
  the `.deb`, the `.rpm`, the tarballs and the headless server builds are gone.
- **Upgrading from an old package.** If you installed 1.4.x from a `.deb` or `.rpm`, the updater
  offers the AppImage. If you used the `.msi`, it offers the `.exe`. Once 1.5.0 is running, you can
  uninstall the old package. Your wallets in `~/.ashigaru` (or `%APPDATA%\Ashigaru`) are not
  affected.

## Cleanup

- **"Sparrow" no longer appears in Ashigaru's own text.** Messages, the Whirlpool text, the
  `--version` output, the name the app reports to Electrum servers and the help links now say
  Ashigaru or point at this repository. Internal names that existing wallets and setups depend on
  are unchanged.
- **Restarting from the terminal interface works.** It looked for a launcher called `sparrow`,
  which the build never creates.

---

# Ashigaru Desktop 1.4.5

*Released 2026-08-30*

Everything since 1.1.2. Versions 1.3.0, 1.4.0 and 1.4.1 exist in the repository but were never
announced, so this covers the whole span in one document — a guided tour and dice-based
passphrases, hardening of how Dojo nodes are verified, a Logs tool, in-app update checking, and a
typeface of its own.

**You will need to download this one by hand.** In-app updating did not exist before 1.3.0, so if
you are on 1.1.2 there is nothing to check for it. And 1.3.0's updater cannot reach GitHub at all —
see the first item below — so it will not find this release either. From 1.4.5 onward, in-app
updates work.

## Connectivity

- **Published builds could not make an HTTPS connection.** Anything reaching a normal `https://`
  address failed with `Received fatal alert: handshake_failure` — the update check most visibly, but
  the cause was general. The packaged runtime is assembled with `jlink`, and it was being built
  without `jdk.crypto.ec`, the module providing the SunEC security provider. SunEC is a *service*
  provider, so nothing in the module graph `requires` it and `jlink` had no reason to include it.
  Without it the runtime cannot complete the elliptic-curve key exchange that essentially every
  modern server needs.

  Two things hid it. Onion addresses were unaffected, since onion HTTP is not TLS, so mixing, fee
  rates and server connections all kept working. And running from source was unaffected, because that
  uses the full JDK — the fault only ever existed in the builds published here.

## Updates

- **Ashigaru checks for new releases.** A new **Settings → Update** screen shows the version you
  are running and the latest published release, and can check on demand or once a day. Checking is
  off until you say yes: you are asked once, on first run, and the request goes through your proxy
  when one is configured. It reveals only that someone asked for a version number, never anything
  about your wallets.
- **Downloads are verified before you are offered them.** Choosing an update fetches it and then
  checks four things in order, showing each as it passes: the release message was signed by the
  Ashigaru release key, the published checksums match what that signed message commits to, the
  release is the one being offered and is newer than the one you run, and the file you downloaded
  matches its published checksum. These are the same checks the README asks you to perform by hand.
- **A failed check deletes the download.** If any link in that chain does not hold, the file is
  removed rather than left somewhere it could be opened by accident, and the screen says which
  check failed. A release published without its signature is refused outright rather than trusted.
- **Then you install it.** Ashigaru does not update itself. On Windows and macOS it hands the
  verified file to the system installer and steps aside; on Linux it shows you the file, since
  package installs need root and the right format depends on your distribution. The package
  matching how you installed is preselected, with the rest available if the guess is wrong.
- **The portable Windows build is offered.** The updater only ever offered `.exe` and `.msi`, so
  anyone running the portable `.zip` was shown an installer instead of the build they actually use.

## Getting started

- **Guided tour.** A new in-app tour walks you through the app by pointing at the real controls —
  the wallet selector, opening and creating wallets, your balance and accounts, receiving, mixing,
  and the Settings screens. It appears on first launch and is available any time from
  **Tools → Guided Tour**, so you can replay it whenever you like.
- **The tour waits for you.** Start it before you have a wallet and it covers what it can, then
  picks up automatically with the wallet-specific steps as soon as you open your first wallet.
- **Every step looks the same, and Back works.** The tour bubbles took on the styling of whatever
  control they happened to point at, so the "Your balance" step rendered oversized and the Settings
  steps came out a different colour from the rest. Each bubble is now styled in its own right,
  independent of where it is anchored, and stepping back through the tour behaves.

## Creating a wallet

- **Dice-first passphrase creation.** When adding a passphrase to a new wallet, Ashigaru can now
  walk you through generating one with physical dice, using the EFF large wordlist. Rolling real
  dice takes the entropy out of the computer's hands entirely — useful if you would rather not
  trust software randomness for the one secret that is never written to your wallet file.
- **Weak-passphrase warning.** The passphrase step now tells you when what you have typed is weak,
  at the point where you can still do something about it.
- **Dice passphrases are joined with dashes.** A rolled passphrase reads
  `abandon-ability-able-…` rather than using spaces. The passphrase has to be copied off the screen by
  hand and typed back in later, possibly into another wallet, and a space is the one separator you
  cannot verify you reproduced: one space or two look identical on paper, and a trailing one is
  invisible. The advisory now says the dashes are part of the passphrase, and explains that the
  master fingerprint is how you check you typed it back correctly.

  Existing wallets are unaffected — you type your own passphrase when restoring, and nothing
  re-derives it.
- **The setup dialogs are the right size again.** Every step of **+ New / Restore** had grown far
  taller than its content, in some cases running off the bottom of the screen with the second option
  out of reach. They size to their content properly now.

## Dojo discovery and security

- **Signatures are verified before Ashigaru authenticates.** Discovery previously authenticated to
  every reachable Dojo — spending its apikey and building an onion circuit — and only checked the
  signed block afterwards. Verification is pure local cryptography with no network I/O, so it now
  happens first: only listings whose signature verifies are contacted at all.
- **Signed identity is bound to the advertised payment code.** A valid signature on its own only
  proves a block is self-consistent. Without binding, a hostile directory could display an honest
  operator's identity while embedding a block validly signed by the attacker's own payment code.
  Verification now requires the advertised payment code to resolve to the same notification address
  as the embedded one.
- **Simpler, quieter discovery.** Per-Dojo `/auth/login` and `/support/services` authentication is
  gone, along with the thread pool, per-node timeouts, version gate and reachability probe. The only
  network request is the single directory fetch; the indexer endpoint is taken from the directory
  listing directly.
- **Discovered servers are ephemeral.** Dojo Electrum servers and explorers are now cleared at
  shutdown and again at startup, and repopulated by a fresh, verified discovery once you connect.
  Stale or removed nodes no longer linger, and their onion addresses are not left on disk while the
  app is closed.

## Mixing

- **Deleting a wallet stops its mixing.** The Whirlpool engine for a deleted wallet was left running
  indefinitely, against a wallet file that no longer existed, with no way to see it or stop it again
  — and without unlinking it from any other wallet that had it configured as a **Mix To**
  destination. Deleting a wallet now shuts its engine down and clears those links. Locking a wallet
  is deliberately unchanged: remixing continues while a wallet is locked, so the anonymity set keeps
  building.
- **The mixing button no longer sticks.** Start/Stop Mixing could sit on "Starting…" or "Stopping…"
  indefinitely — most easily by starting a mix with nothing currently eligible, or after a start that
  failed. It now follows the mixing state directly rather than waiting for an event that may never
  arrive, and recovers on its own.
- **Fewer Tor circuit rotations.** A sustained coordinator outage used to force a new Tor circuit on
  every single failed connection. Ashigaru now changes identity on the first failure and then every
  third, resetting once a connection succeeds.
- **Accurate retry logging.** During a coordinator outage, mix sessions reported their retry delay
  in milliseconds while labelling it seconds — "retrying in 90000s". The delay itself was always
  correct; now the log says so too.

## Startup

- **A second launch no longer starts a second Ashigaru.** Opening the app while it was already
  running started a whole second process. Both then pointed Tor at the same data directory, which Tor
  refuses — `It looks like another Tor process is running with the same data directory` — and the
  second window died during startup. Launching again now brings the running window to the front and
  exits, which is what it always appeared to do. Opening a `.psbt` or a `bitcoin:` link while
  Ashigaru is running is unchanged.
- **The window opens where you can reach it.** The title bar could land above the top of the screen,
  leaving no way to click minimise or maximise without dragging the window down first. It is now
  pulled inside the usable area of whichever screen it opens on.
- **The splash reports real progress.** It used to show a bar that spun regardless and one of four
  fixed messages. It now follows the startup as it happens — Tor, then the server connection, then
  wallet loading — marking each step as it completes, and moving with Tor's own reported percentage
  during bootstrap. A Tor bootstrap that fails or a server that cannot be reached is marked failed
  with the reason kept on screen, rather than leaving a bar spinning until something times out.

## Tools

- **Logs.** A new **Tools → Logs** screen shows recent application activity without leaving the
  app. Filter to warnings or errors, or search the text; either way stack traces stay attached to
  the entry they belong to rather than being cut in half.
- **Safe to share.** Bitcoin addresses, extended public keys, BIP47 payment codes, transaction ids,
  onion hostnames, derivation paths and the names of your open wallets are replaced with
  placeholders before anything is shown. That is the default, so the text you are looking at is
  already the text that is safe to send. A **Show raw log** toggle turns redaction off and tells
  you what it exposes.
- **Built for bug reports.** **Copy** and **Save** emit exactly what is on screen, with a short
  header carrying the version, operating system, Java version, network and whether a proxy is
  active — the things a developer asks for first, and nothing about your wallets. **Open Folder**
  takes you to the log directory if you would rather handle the file yourself.
- **The BIP47 verifier takes a PayNym handle.** Enter `+linkinparkrulz` and press **Look up** to
  fill in the payment code, instead of pasting 116 characters from somewhere. The lookup goes over
  Tor when it is configured, runs only when you press the button, and shows the name it resolved
  rather than changing the field silently. For checking an Ashigaru release, **Use Release Signing
  Code** remains the button to press — it uses the code compiled into the app and depends on nothing
  external. The payment code field is a single line rather than a three-row box.
- The sidebar reads Guided Tour, Verifier, Statistics and Logs, so the four entries scan as a list.

## Settings

- **The settings file can no longer be left half written.** `config` was saved by truncating it and
  writing over the top, so a crash — or a second process writing at the same moment — could leave it
  cut off mid-value. Ashigaru would then fail to read it at the next start, fall back to defaults, and
  overwrite it, losing every setting. It is now written alongside the real file and moved into place
  in one step.
- **An unreadable settings file is kept** as `config.corrupt-<date>` rather than silently
  overwritten, with the log naming the path, so the settings can still be recovered by hand.

## Appearance

- **A typeface of its own.** Ashigaru is set in Nikkyou Sans, a display face drawn from wartime
  propaganda poster lettering. Anything that has to line up or be read character by character —
  amounts, addresses, transaction ids, the log view, typed input — stays monospaced.
- **The icons are drawn.** None of the Font Awesome icons in the app were rendering: the fonts ship
  with the application but were never registered as providers of the glyph service, so every icon
  that asked for one came out as empty space. Separately, the Statistics icon had been drawn from an
  older icon set whose character position is empty in the font actually loaded. Both are fixed, so
  the sidebars, buttons and status indicators show their icons.
- **Text wraps instead of disappearing.** Wizard subtitles, body copy and hints, the public-server
  warning in Server Settings, and the help text behind every **?** were clipping to an ellipsis or
  running off the side of the screen rather than wrapping. They now show in full at any window size.
- **Bundled fonts are attributed.** Roboto Mono and the two Font Awesome faces had shipped inside
  every release without appearing in `THIRD_PARTY_NOTICES.md`, though both licences ask for their
  notices to travel with the binaries. They are recorded now, along with the new typeface.

## Packages

- **`.rpm` packages are published.** The download table has listed `.rpm` for Linux since well before
  this release and it was never actually built — Fedora, RHEL and openSUSE users were quietly left
  with the tarball. Both the desktop and headless builds now produce one.
- **`.msi` installers are published.** Same story on Windows: advertised, never built. The `.exe`
  installer remains the recommended route, with the `.msi` alongside it.
- **Both Linux tarballs ship.** The desktop and headless Linux builds were producing tarballs with
  the same filename, so only one of the two ever reached the release page. The headless build is
  now published as `Ashigaru-server-…`, matching the naming already used for its `.deb` and `.rpm`
  packages.
- **The Linux launcher shows its icon.** The desktop entry asked for the icon by bare name, which
  only resolves if the icon has been installed into the system icon theme — it is not, so app
  menus, docks and launchers showed a placeholder or nothing at all. It now points at the file
  where the package actually puts it. Thanks to 91xTx93x3 for the fix.

## Under the hood

- **The log file no longer grows forever.** `ashigaru.log` was written to indefinitely and could
  reach any size given enough time. It now rolls at 10 MB, keeping three files and 40 MB at most.
- **The heap is bounded.** Without an explicit limit the JVM sizes its maximum heap from the
  machine's RAM — a quarter of it — which read as heavy memory use in system monitors regardless of
  what Ashigaru was actually holding. Both the packaged launcher and a run from source now cap it.

## Project

- **Published security policy.** The repository carries a `SECURITY.md` setting out coordinated
  disclosure: report vulnerabilities privately by email or through GitHub's Security Advisory form —
  **not** through public issues or pull requests, since this is Bitcoin wallet software and early
  disclosure puts funds and privacy at risk. It also documents which versions receive security
  updates, what to include in a report, what response to expect, and how to verify releases.
- **The build is pinned and tested.** The Java toolchain is fixed to a single version rather than
  whatever the machine happens to have, and the test suite runs on every push and pull request.

## Verifying releases

- **`SHA256SUMS` now lists the release files.** Every release up to and including 1.1.2 carried a
  `SHA256SUMS` containing exactly one line: a hash of nothing, naming the file itself. Running the
  `sha256sum -c SHA256SUMS` check documented in the README could therefore never confirm a
  download. It now lists every published file under the name you download it as, so the documented
  check works as written. Thanks to the user who reported it.

To check a download:

```bash
sha256sum -c SHA256SUMS --ignore-missing
sha256sum SHA256SUMS   # compare with SHA256(SHA256SUMS) in MESSAGE.txt
```

The signature in `RELEASE-BIP47-SIGNATURE.txt` must recover to `1K8CDoBYWBuaeAhejLAk5hiACAgbbPnDCJ`,
the notification address of the release signing payment code published in the README.
**Tools → Verifier** does this for you, and from this release **Settings → Update** checks the
whole chain automatically.
