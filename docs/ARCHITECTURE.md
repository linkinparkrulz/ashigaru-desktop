# Ashigaru Desktop — Architecture

A technical breakdown of how Ashigaru Desktop works, with a deep dive into the Whirlpool
coinjoin architecture. Ashigaru Desktop is a fork of [Sparrow Wallet](https://sparrowwallet.com)
re-oriented around a single purpose: providing a full Whirlpool coinjoin experience on desktop,
backed by the Ashigaru Terminal ecosystem.

Updated for `v1.5.1` (the version in `build.gradle`), against commit `12c1975`. Sections 1, 2, 3, 4, 7, 9, 10, 11, 12 and 13 were
checked against the code in that update; the Whirlpool deep dive (§8) describes the vendored client and was only edited to remove
references to features that are no longer in the repository.

---

## Table of Contents

1. [Module Layout](#1-module-layout)
2. [Application Lifecycle](#2-application-lifecycle)
3. [UI Architecture](#3-ui-architecture)
4. [Event-Driven Architecture](#4-event-driven-architecture)
5. [Wallet Model (drongo)](#5-wallet-model-drongo)
6. [Persistence](#6-persistence)
7. [Network Layer](#7-network-layer)
8. [Whirlpool Architecture (Deep Dive)](#8-whirlpool-architecture-deep-dive)
9. [Swap Engine (Badbank → XMR)](#9-swap-engine-badbank--xmr)
10. [Other Privacy Features](#10-other-privacy-features)
11. [Build & Packaging](#11-build--packaging)
12. [darkjar: Dependencies & Provenance](#12-darkjar-dependencies--provenance)
13. [Notable Observations](#13-notable-observations)

---

## 1. Module Layout

The Gradle build has three modules (`settings.gradle`), plus the Rust swap engine in `swap-engine/`, which Gradle does not build
(see [§9](#9-swap-engine-badbank--xmr)):

| Module | Path | Role |
|---|---|---|
| `sparrow` (root) | `src/` | The application: JavaFX GUI, Ashigaru-specific UI layer, Electrum connectivity, Tor, Whirlpool integration glue, the swap-engine host (`swap/`) |
| `drongo` | `drongo/` | Bitcoin library: keys, scripts, transactions, PSBT, wallet model, BIP39/32/47, descriptors |
| `darkjar` | `darkjar/` | Forked Samourai libraries: the Whirlpool client (`com.samourai.whirlpool.*`), the parts of `extlibj` it needs (`com.samourai.wallet.*`), a vendored bitcoinj, and the `nightjar` HTTP/STOMP/Tor service wrappers |

Dependency direction: `sparrow → drongo` and `sparrow → darkjar`. The darkjar Whirlpool client
knows nothing about Sparrow's wallet model — the `sparrow` module adapts between the two via
bridge classes (see [§8.7](#87-the-sparrowdarkjar-bridge)).

```
┌─────────────────────────────────────────────────────────┐
│ sparrow (app)                                           │
│  gui/ (Ashigaru UI)   whirlpool/ (bridges)   net/ (Tor, │
│  event/ (EventBus)    swap/ (engine host)    Electrum)  │
│  paynym/                                                │
└───────────┬─────────────────────────┬───────────────────┘
            │                         │
   ┌────────▼────────┐      ┌─────────▼──────────────────┐
   │ drongo          │      │ darkjar                    │
   │ wallet model,   │      │ whirlpool-client, bip47,   │
   │ crypto, PSBT,   │      │ bitcoinj, nightjar         │
   │ BIP32/39/47     │      │ (http/stomp/tor services)  │
   └─────────────────┘      └────────────────────────────┘
```

---

## 2. Application Lifecycle

**Entry point:** `AshigaruTerminal.main()`
(`src/main/java/com/sparrowwallet/sparrow/AshigaruTerminal.java:33`)

- Parses CLI args with JCommander (`Args`: help, version, log level, home directory, network).
- Enforces single-instance via a custom `Instance extends InstanceList`
  (`AshigaruTerminal.java:189`) — a second launch forwards file URIs to the running instance
  and exits.
- Sets `Interface.set(Interface.DESKTOP)` and launches the JavaFX `AshigaruGui` with the `SparrowWalletPreloader` splash
  (`AshigaruTerminal.java:123-126`). There is no terminal or server interface in the launcher; if no display is available it
  logs that the application is not built to run headless and exits.

**Desktop lifecycle:** `AshigaruGui`
(`src/main/java/com/sparrowwallet/sparrow/gui/AshigaruGui.java:37`) extends
`javafx.application.Application`:

- `init()` — installs the uncaught exception handler, calls `AppServices.initialize(this)`,
  registers with the `EventManager`.
- `start()` — loads `ashigaru-main.fxml`, builds the main scene, shows a splash
  (`SparrowWalletPreloader`), and reveals the main window once Tor is up (`StartupGate`), while the
  server is still connecting.

`AppServices` is the application-level service locator: it owns the `ConnectionService`
(Electrum polling), rate/fee services, the shared `HttpClientService`, Tor state, and
per-window wallet registries.

**Data directory:** `~/.ashigaru` (Linux/macOS) or `%APPDATA%\Ashigaru` (Windows) (`Storage.SPARROW_DIR`,
`WINDOWS_SPARROW_DIR`), overridden by `--dir` / the `sparrow.home` property. It holds `config` (JSON app settings),
`wallets/`, `backup/`, `certs/`, and the swap engine's `swaps/` folder (see [§9](#9-swap-engine-badbank--xmr)).

---

## 3. UI Architecture

Ashigaru replaces Sparrow's multi-tab, per-wallet-window UI with a single-window,
Whirlpool-centric layout. The Ashigaru-specific UI lives in
`src/main/java/com/sparrowwallet/sparrow/gui/` with FXML under
`src/main/resources/com/sparrowwallet/sparrow/gui/`.

| Screen | Controller | Notes |
|---|---|---|
| Main window | `AshigaruMainController` | Wallet selector ComboBox, account sidebar with four toggles (**Deposit / Premix / Postmix / Badbank**), wallet actions (delete, view seed, import/export BIP-329 labels, lock) |
| Wallet panel | `AshigaruWalletController` | UTXO table (with custom `AshigaruMixesCell` mix-count renderer and MixStage column), transaction table behind a UTXOs/Transactions toggle, mix controls (`startMixBtn`, `mixToBtn`, `mixSelectedBtn`), Badbank info label |
| Receive dialog | `AshigaruReceiveController` | Deposit-only; fresh address via `wallet.getFreshNode(KeyPurpose.RECEIVE)` |
| Tx0 dialog | `AshigaruTx0Controller` | Pool selection, fee target, Tx0 preview + broadcast |
| Mix To dialog | `AshigaruMixToController` | Select an external wallet as the postmix destination |
| Tools | `ToolsController`, `Bip47MessageVerifierController` | Whirlpool stats; BIP47 message verification (derives the notification address from a payment code, recovers the pubkey from the signature, compares) |

Deliberately absent relative to upstream Sparrow: no general send/spend UI (the README's "Receive only" positioning;
spending happens on mobile), and no address list or advanced wallet settings screens. This shrinks the attack surface. The
only spends the desktop app builds are Whirlpool Tx0s and mixes, and the BTC lock transaction of a swap
([§9](#9-swap-engine-badbank--xmr)). The Swaps screens are `SwapsToolController`, `SwapOffersPane`, `SwapReviewPane` and
`SwapDashboardPane` in `gui/`.

---

## 4. Event-Driven Architecture

Components communicate through a Guava `EventBus` singleton
(`src/main/java/com/sparrowwallet/sparrow/EventManager.java`). Controllers register in
`initialize()` and receive events via `@Subscribe` methods; anything can `post()`.

About 130 event classes live in `src/main/java/com/sparrowwallet/sparrow/event/`. The load-bearing
groups:

- **Wallet:** `WalletHistoryChangedEvent`, `WalletAddressesChangedEvent`,
  `WalletUtxoMixesChangedEvent`, `WalletLockEvent`/`WalletUnlockEvent`
- **Connection:** `ConnectionStartEvent`, `ConnectionEvent`, `ConnectionFailedEvent`,
  `DisconnectionEvent`
- **Whirlpool:** `WhirlpoolMixEvent`, `WhirlpoolMixSuccessEvent`,
  `WhirlpoolIndexHighFrequencyEvent`

This bus is also the seam where the Whirlpool client's own event system
(`WhirlpoolEventService`, darkjar) is re-published into the UI: `Whirlpool`/`WhirlpoolServices`
subscribe to darkjar mix events and re-post Sparrow events that the wallet panel consumes to
animate mix progress per UTXO.

---

## 5. Wallet Model (drongo)

`drongo/src/main/java/com/sparrowwallet/drongo/wallet/Wallet.java` is the core model:

- `policyType` + `scriptType` define the wallet policy (Ashigaru wallets are single-sig P2WPKH).
- `keystores` hold BIP32 xprv/xpub material, the BIP39 seed, and the wallet's **BIP47 payment
  code**.
- `purposeNodes` is the tree of derived `WalletNode` addresses (receive/change chains).
- `childWallets` — the Whirlpool accounts are modeled as *child wallets* of the master (deposit)
  wallet, sharing its seed but derived at different hardened account indices.
- `utxoMixes` (`Map<Sha256Hash, UtxoMixData>`) persists per-UTXO mix counters inside the wallet
  file itself.
- `MixConfig` stores coinjoin settings (SCODE, mix-on-startup, mix-to wallet, min mixes).

**Whirlpool accounts** are first-class members of the `StandardAccount` enum
(`drongo/src/main/java/com/sparrowwallet/drongo/wallet/StandardAccount.java:40-42`):

| Account | Hardened index | Script type | Gap limit |
|---|---|---|---|
| Deposit (`ACCOUNT_0`) | `0'` | wallet's own | default |
| `WHIRLPOOL_BADBANK` | `2147483644'` | forced P2WPKH | default |
| `WHIRLPOOL_PREMIX` | `2147483645'` | forced P2WPKH | default |
| `WHIRLPOOL_POSTMIX` | `2147483646'` | forced P2WPKH | 2× default lookahead |

So for a standard BIP84 wallet the full paths are `m/84'/0'/2147483645'/0/i` (premix), etc. —
the same layout as Samourai/Ashigaru mobile, which is what makes the wallet portable between
desktop and mobile. `MIXABLE_ACCOUNTS` (`StandardAccount.java:45`) defines which accounts can
feed a Tx0: Deposit and Badbank (plus Postmix for remixing via the mix accounts list).

The darkjar side has its own mirror of this in `WhirlpoolAccount`
(`darkjar/.../whirlpool/client/wallet/beans/WhirlpoolAccount.java`): `DEPOSIT`, `PREMIX`
(`Integer.MAX_VALUE - 2`), `POSTMIX` (`Integer.MAX_VALUE - 1`), `BADBANK`, with
premix/postmix/badbank pinned to `AddressType.SEGWIT_NATIVE`.

---

## 6. Persistence

`src/main/java/com/sparrowwallet/sparrow/io/Storage.java` fronts wallet file I/O:

- **Formats:** legacy JSON and the current **H2 database** (`.mv.db`), selected by the
  `PersistenceType` enum; legacy files are auto-migrated. `DbPersistence` uses JDBI3 for
  mapping, Flyway for schema migrations, HikariCP for pooling.
- **Encryption:** password → Argon2 key derivation → ECIES encryption keyed by an `ECKey`.
- **App config:** `Config.java` — a JSON singleton for server type/URL, network, Tor proxy
  settings, unit/format preferences, and Whirlpool-adjacent flags (`usePayNym`,
  `sameAppMixing`).

Whirlpool mix state (per-UTXO `mixsDone`, wallet indices) is deliberately **not** kept in
separate files as upstream whirlpool-client does — it is persisted into the Sparrow wallet
storage through the `SparrowDataPersister` bridge (see §8.7), so wallet file + seed is a
complete backup.

---

## 7. Network Layer

### 7.1 Tor

- **Embedded Tor** via **kmp-tor** (`src/main/java/com/sparrowwallet/sparrow/net/Tor.java`),
  managed by `TorService` (a JavaFX `ScheduledService` with a 5-minute startup timeout).
  Control port is auto-negotiated; the SOCKS proxy defaults to 9050 and auto-increments if
  taken.
- `TorUtils.changeIdentity()` sends the `NEWNYM` control signal to rotate circuits — Whirlpool
  uses this between mix identities (see §8.5).
- Users may alternatively point Ashigaru at an external SOCKS proxy via `Config`. Swaps do not take such a proxy on trust; see
  [§7.4](#74-tor-only-networking) and [§9](#9-swap-engine-badbank--xmr).

### 7.2 Electrum connectivity

`src/main/java/com/sparrowwallet/sparrow/net/ElectrumServer.java` is the blockchain data
facade:

- **Transports** are layered via the `Protocol` enum (TCP/SSL): `TcpTransport`,
  `TcpOverTlsTransport`, `ProxyTcpOverTlsTransport`, and Tor-specific `TorTcpTransport` /
  `TorTcpOverTlsTransport` — `.onion` hosts are automatically routed through the Tor SOCKS
  proxy.
- **TLS trust** (`TcpOverTlsTransport`): a pinned certificate (configured, or saved for the host) is the only one trusted. With
  no pin, an onion server's certificate is not checked against authorities (the onion address authenticates it); a clearnet
  server's must chain to a recognised authority and match the host name. Otherwise the connection fails with
  `UnknownCertificateException`, and the user is shown the certificate's SHA-256 fingerprint and asked whether to trust it.
  A certificate is saved only when the user answers Yes (trust on first use), or when they configured a cert file themselves.
  A successful CA-checked handshake is not pinned: those certificates renew often, and a silent pin would treat every renewal as
  a change. Approving a self-signed certificate pins that exact one; later connections require it and warn if it changes.
- **RPC** is JSON-RPC 2.0 (`SimpleElectrumServerRpc` / `BatchedElectrumServerRpc`, the latter
  batching with retry: 5 attempts, 1s delay).
- **Subscriptions:** script-hash subscriptions feed `WalletHistoryChangedEvent`s;
  `WalletForm.refreshHistory()` diffs server history against the local model.
- **Preset servers** (`PublicElectrumServer`) are privacy-vetted defaults (Foundation Devices,
  SethForPrivacy, etc., mostly onion endpoints). Upstream's Blockstream server and the OXT fee
  source were removed.
- Bitcoin Core can be used directly via the Cormorant bridge (server type `BITCOIN_CORE`).

### 7.3 HTTP client abstraction (nightjar)

The darkjar Whirlpool client consumes a provider-agnostic `IHttpClient`
(`com.samourai.http.client`). The implementation is Jetty-based:

- `JavaHttpClient` / `JavaHttpClientService`
  (`darkjar/src/main/java/com/sparrowwallet/nightjar/http/`) pool one Jetty client per
  `HttpUsage` (e.g. `COORDINATOR_REST`, output registration), route through a `Socks4Proxy`
  when a Tor proxy is set, suppress the User-Agent header, and support identity-scoped
  restarts (`changeIdentityRest()`).
- The `sparrow` module wraps one `JavaHttpClientService` as `HttpClientService`
  (`src/main/java/com/sparrowwallet/sparrow/net/HttpClientService.java`, 120 s timeout), which `AppServices` holds and the
  exchange-rate and broadcast sources, PayNym avatars and Whirlpool statistics use. Each `Whirlpool` instance creates its own
  `JavaHttpClientService` and `JavaStompClientService` (`Whirlpool.java:90-91`).
- STOMP-over-WebSocket (for the mix protocol) is provided by `JavaStompClientService` on the
  same stack; see below.

**`JavaStompClient`** (`darkjar/src/main/java/com/sparrowwallet/nightjar/stomp/JavaStompClient.java`) is a small SockJS +
STOMP 1.2 client written directly on Jetty's `WebSocketClient`. It implements the Whirlpool client's `IStompClient`
interface, and is what `MixSession` obtains from `IStompClientService.newStompClient()`.

- **Transport:** it wraps the shared Jetty `HttpClient` of the `HttpUsage.COORDINATOR_WEBSOCKET` client (the one
  `JavaHttpClientService` configured, with the Socks4 proxy when a Tor proxy is set), and sends the Whirlpool client's
  `User-Agent`. It connects to `ws://` or `wss://` at `<base>/<3-digit server id>/<8-char session id>/websocket`, the SockJS
  WebSocket path, with random ids.
- **Framing:** each STOMP frame (`StompFrame`) is sent as a one-element JSON array of strings, as SockJS expects.
  `SUBSCRIBE` frames get a numeric subscription id; `SEND` frames carry the payload as JSON with a `content-length`.
- **Timeouts and heartbeats:** the connect waits up to 60 s. Heartbeat intervals come from the server's `heart-beat` header with a
  20 s minimum, run on a scheduler from `JavaStompClientService`, and the session is closed with a transport error when nothing
  has been received for twice the receive interval.
- **Validation of what the coordinator sends:** the `messageType` header of a `MESSAGE` frame is never used to load a class.
  `WhirlpoolStompPayloadTypes` holds a fixed, receive-only map of the nine payload types the client expects
  (`SubscribePoolResponse`, `ConfirmInputResponse`, `ErrorResponse` and the six concrete `*MixStatusNotification` classes); any
  other type is refused with a short log line and `onError("unknown message type")`. `StompFrame.decode` caps a frame at
  8 KiB of headers and 248 KiB of body, and a SockJS text message at the frame cap plus 4 KiB; a malformed or oversized frame
  closes the connection.

### 7.4 Tor-only networking

Anything Ashigaru sends to a third party goes through Tor, and a missing proxy is an error, not a reason to connect directly.
Three small classes in `src/main/java/com/sparrowwallet/sparrow/net/` carry this rule:

- **`TorOnly`** is the gate. `TorOnly.refusal(mode, torProxy)` returns a reason not to make a request: Ashigaru is in offline
  mode (`Mode.OFFLINE`), or there is no Tor proxy ("Tor is not running, and Ashigaru does not connect to this service
  directly"). `TorOnly.require(service)` throws an `IOException` with that reason. It is called before the Whirlpool statistics
  (`StatsController`), the fee-rate source (`FeeRatesSource`), the PayNym directory and avatars (`PayNymService`,
  `PayNymAvatar`), Auth47 and LNURL-auth (`Auth47`, `LnurlAuth`), and the node check in Settings → Swaps
  (`SwapsPreferencesController`).
- **`ProxiedHttp`** is a small HTTP/1.1 client for requests through a SOCKS proxy. `java.net.HttpURLConnection` looks the host up
  on the local computer even when it is given a SOCKS proxy; `ProxiedHttp` connects to an *unresolved* address, so the SOCKS
  request carries the name and Tor resolves it. It refuses to send without a SOCKS proxy (`"…only goes through a SOCKS proxy
  (Tor)"`), does TLS itself (a caller-supplied socket factory for certificate pinning, otherwise the default with hostname
  verification), uses one request per connection (`Connection: close`), follows at most 5 redirects for GET and never from
  https to http (more than 5 is an error), drops `Authorization` and `Cookie` on a redirect to another origin, refuses CR/LF in
  the request line, refuses negative lengths and chunk sizes and more than 256 header or trailer lines, and caps every response
  body (16 MiB by default). Its callers are `ReleaseFetcher` (update checks),
  `PayNymService`, `Auth47`, `LnurlAuth` and `BitcoindTransport`.
- **`SocketTargets`** makes the unresolved socket address `ProxiedHttp` uses, and refuses to look an onion name up in the system
  DNS when no proxy is given.

For Whirlpool, `Whirlpool.computeWhirlpoolWalletConfig()` and `Whirlpool.setTorProxy` both pass only the onion coordinator URL
(§8.6), including when there is no proxy. Without a proxy, `Whirlpool.TorRequiredHttpClientService` hands out clients that refuse
every request and websocket, and `WhirlpoolServices.startWhirlpool` does not start Whirlpool ("Whirlpool not started: Tor is not
running"); a later connection event retries. The exchange-rate sources (`ExchangeSource` Coinbase and CoinGecko), third-party
broadcast (`BroadcastSource`) and the Dojo Bay directory (`DojoBayDirectory.fetch`, and its button) also check `TorOnly` first.
For swaps, the engine
only starts when `swap/TorRoute` has shown that the proxy is Tor: Ashigaru's own Tor is trusted, and a proxy set in Settings
must pass a check through the Tor Project first (§9).

---

## 8. Whirlpool Architecture (Deep Dive)

Whirlpool is a **ZeroLink-style, coordinator-based, equal-output coinjoin**. Every mix
transaction has 5+ inputs and 5+ outputs of exactly one pool denomination, so any output is
unlinkable to any particular input within the mix (and unlinkability compounds with remixing).
The coordinator matches participants and assembles transactions but — by construction of the
protocol — *cannot* link a participant's input to their output, and never touches funds.

The implementation is split across three layers:

```
┌──────────────────────────────────────────────────────────────────┐
│ sparrow: UI + glue                                               │
│   AshigaruWalletController / AshigaruTx0Controller (UI)          │
│   WhirlpoolServices (per-wallet lifecycle)                       │
│   Whirlpool (facade)                                             │
│   dataSource/, dataPersister/, tor/ (bridges)                    │
├──────────────────────────────────────────────────────────────────┤
│ darkjar: whirlpool-client                                        │
│   WhirlpoolWallet ── MixOrchestrator ── MixClient/MixProcess     │
│   Tx0Service / Tx0ParamService        ClientCryptoService (RSA)  │
│   ServerApi (REST) / MixSession (STOMP over WebSocket)           │
├──────────────────────────────────────────────────────────────────┤
│ network: Tor (kmp-tor) → coordinator onion endpoints             │
└──────────────────────────────────────────────────────────────────┘
```

### 8.1 Core concepts

**Pools** (`darkjar/.../whirlpool/client/whirlpool/beans/Pool.java`): a pool is a fixed
denomination (e.g. 0.5, 0.05, 0.01 BTC) with coordinator-published parameters:

- `denomination` — the exact output value of every mix output
- `feeValue` — the flat coordinator fee, paid **once at Tx0**, not per mix
- `mustMixBalanceMin/Max` — acceptable premix input range (denomination + fee headroom)
- `minAnonymitySet`, `minMustMix` — round formation constraints
- `tx0MaxOutputs` — cap on premix outputs a single Tx0 may create

**Mustmix vs liquidity:** a fresh premix UTXO (balance > denomination, carrying miner-fee
headroom) is a *mustmix*; an already-mixed UTXO (balance == denomination) re-entering as a
free remixer is a *liquidity* input. Remixing is free — miner fees for the mix tx are paid by
the mustmix inputs' overspend. This is the economic core of Whirlpool: your anonymity set keeps
growing at no cost as long as you leave postmix UTXOs available for remixing.

**Accounts:** the four hardened accounts (§5) partition coin state:

```
 Deposit ──Tx0──► Premix ──mix──► Postmix ──remix──► Postmix ...
    │                                  │
    └──Tx0 change──► Badbank           └──Mix To──► external wallet
```

Badbank holds Tx0 change ("doxxic change" — still linked to your deposit history). It is
quarantined by design and can only re-enter Whirlpool via a new Tx0 into a smaller pool, never
merged with mixed coins.

### 8.2 UTXO state machine

Every tracked UTXO is wrapped in a `WhirlpoolUtxo` with a `WhirlpoolUtxoStatus`
(`darkjar/.../wallet/beans/WhirlpoolUtxoStatus.java`):

```
READY → TX0 → TX0_SUCCESS / TX0_FAILED
READY → MIX_QUEUE → MIX_STARTED → MIX_SUCCESS / MIX_FAILED → (requeue)
                                   STOP (user)
```

`UtxoConfig` carries the persisted `mixsDone` counter, surfaced in the UI's "Mixes" column.

### 8.3 Tx0: entering the pool

Tx0 is the pool-entry transaction that splits a deposit UTXO into uniform premix outputs. Built
by `Tx0Service` (`darkjar/.../whirlpool/client/tx0/Tx0Service.java`) with parameters from
`Tx0ParamService`/`Tx0Param`:

```
inputs:  deposit UTXO(s)
outputs: fee output            → coordinator (address derived from the coordinator's
                                 BIP47 payment code in Tx0Data; OP_RETURN-adjacent
                                 fee payload identifies pool/partner)
         N × premix outputs    → PREMIX account, value = denomination + overspend
         change output         → BADBANK account
```

- The client first fetches `Tx0Data` from the coordinator (`POST /api/tx0`): per-pool
  `feePaymentCode`, `feeValue`, and a Z85-encoded `feePayload64` (fee address index + partner
  SCODE payload). Ashigaru identifies itself with partner ID `"ashigaruterminal"`
  (`src/.../whirlpool/Whirlpool.java:58,114`); SCODEs can discount the coordinator fee.
- **Premix overspend** pre-pays each output's share of future mix miner fees:
  `premixValue = denomination + mixFeeEstimate/minMustMix`, clamped to
  `[mustMixBalanceMin, mustMixBalanceMax]`.
- `nbPremix` is computed to fit as many premix outputs as the input balance allows, up to
  `tx0MaxOutputs`.
- **Strict mode** (`tx0StrictMode`, default on) validates against address reuse server-side and
  retries with fresh indices up to `tx0MaxRetry` (5).
- Fee targets are selectable (`Tx0FeeTarget`, `BLOCKS_2`…`BLOCKS_24`); Ashigaru defaults both
  Tx0 and mix targets to `BLOCKS_4` (`Whirlpool.java:74-75`).

Sparrow-side flow: `AshigaruTx0Controller` → `Whirlpool.getTx0Previews()` (previews across all
eligible pools) → user picks pool → `Whirlpool.broadcastTx0()` → `WhirlpoolWallet.tx0()`
(`Whirlpool.java:142-160`). The Tx0 change account is hardcoded to `BADBANK`
(`Whirlpool.java:163`).

### 8.4 The mix protocol (blind-signature round)

The per-round protocol is driven by `MixClient`/`MixProcess`
(`darkjar/.../whirlpool/client/mix/`) over a STOMP WebSocket session (`MixSession`,
`dialog/MixSession.java`). The cryptographic centerpiece is an **RSA blind signature**
(Chaumian ecash style) implemented in `ClientCryptoService`
(`darkjar/.../whirlpool/client/utils/ClientCryptoService.java`) with BouncyCastle
(`PSSSigner`/`RSABlindingEngine`, SHA-256):

```
      INPUT IDENTITY (Tor circuit A)            OUTPUT IDENTITY (Tor circuit B)
 ┌────────────────────────────────────┐   ┌─────────────────────────────────────┐
 │ 1. REGISTER_INPUT                  │   │                                     │
 │    utxo + sig(poolId) + liquidity? │   │                                     │
 │                                    │   │                                     │
 │ 2. CONFIRM_INPUT                   │   │                                     │
 │    blind(bordereau) w/ round RSA   │   │                                     │
 │    pubkey + userHash               │   │                                     │
 │                                    │   │                                     │
 │ 3. ← signed(blind(bordereau))      │   │                                     │
 │    client unblinds locally         │   │                                     │
 │                                    │   │ 4. REGISTER_OUTPUT (REST, new       │
 │                                    │   │    circuit): bordereau + unblinded  │
 │                                    │   │    coordinator sig + postmix addr   │
 │ 5. SIGNING                         │   │                                     │
 │    verify own output in tx,        │   │                                     │
 │    sign own input (BIP143)         │   │                                     │
 │                                    │   │                                     │
 │ 6. SUCCESS (tx broadcast)          │   │                                     │
 └────────────────────────────────────┘   └─────────────────────────────────────┘
```

Why the coordinator can't link input → output:

1. At **CONFIRM_INPUT** the client generates a random *bordereau* (a one-time token), blinds it
   against the round's RSA public key, and submits it from the same identity that registered
   the input. The coordinator signs the blinded value — it never sees the bordereau itself.
2. The client unblinds the signature locally (only it knows the blinding factor).
3. At **REGISTER_OUTPUT** the client connects with a **fresh network identity** — a different
   Tor circuit, a separate HTTP client (`HttpUsage`-scoped), and even a *different onion
   endpoint* (`WhirlpoolServer.serverUrlOutputReg`) — and presents the bordereau plus its
   now-valid coordinator signature alongside a fresh postmix address. The signature proves
   "this output belongs to *some* registered input of this round" without revealing which.
4. **SIGNING**: the coordinator distributes the assembled transaction; each client verifies its
   postmix address is present with the exact denomination before signing its own input
   (BIP143 segwit sighash). Any discrepancy → refuse to sign, round fails safely.
5. `REVEAL_OUTPUT` exists as a blame phase for failed rounds (identify the participant who
   registered an input but no output) so the round can be retried without them.

Supporting details:

- Round integrity: clients receive a SHA-512 `inputsHash` of the sorted input set at
  confirmation, preventing the coordinator from swapping inputs after the fact.
- `userHash` (SHA-256 over mixId + premix address hash) prevents duplicate/confused client
  registrations without giving the coordinator linkage material.
- Protocol version `0.23` is enforced via STOMP headers
  (`darkjar/.../whirlpool/protocol/WhirlpoolProtocol.java`).
- Each `MixClient` is single-use (one round); reconnection/retry logic lives above it.

### 8.5 Client orchestration

`WhirlpoolWallet` (`darkjar/.../whirlpool/client/wallet/WhirlpoolWallet.java`) is the
long-running per-wallet engine, with lifecycle `open() → start() → stop() → close()`. It owns:

- **`MixOrchestratorImpl`** (`.../wallet/orchestrator/MixOrchestratorImpl.java`) — a polling
  loop managing a pool of concurrent `WhirlpoolClient`s: up to `maxClients` (5 on desktop)
  with at most **1 client per pool** at a time, `clientDelay` (30s) between connection
  attempts. Auto-mix re-queues eligible premix/postmix UTXOs; postmix UTXOs join as free
  liquidity. Listener chain: `MixProcess → MixClient → MixOrchestrator → WhirlpoolWallet →
  WhirlpoolEventService → (Sparrow EventManager → UI)`.
- **`AutoTx0Orchestrator`** — optional automatic Tx0 creation from deposit balance (60s poll);
  not driven by the Ashigaru UI, which keeps Tx0 an explicit user action.
- **Suppliers** — `UtxoSupplier`, `PoolSupplier` (`ExpirablePoolSupplier`, periodic refresh),
  `MinerFeeSupplier`, `ChainSupplier`, `WalletStateSupplier` — all fed by the `DataSource`
  (which in Ashigaru is the Sparrow bridge, §8.7).
- **`PostmixIndexService`** — reconciles the postmix derivation index with the coordinator to
  prevent postmix address reuse when the same seed mixes from multiple devices (relevant here:
  desktop + mobile sharing a wallet). `postmixIndexAutoFix` recovers from detected reuse;
  Ashigaru sets `IndexRange.FULL` (`Whirlpool.java:115`).
- **Tor identity rotation** — `SparrowTorClientService`
  (`src/.../whirlpool/tor/SparrowTorClientService.java`) maps whirlpool-client's
  `changeIdentity()` calls onto Tor `NEWNYM`, so each mix (and each identity within a mix)
  rides a fresh circuit.

### 8.6 Coordinator communication

Two channels, both Tor-only in practice:

1. **REST** (`ServerApi`, `darkjar/.../whirlpool/client/whirlpool/ServerApi.java`): `/api/pools`
   (pool list), `/api/tx0` (fee data), `/api/tx0/notify`, and — on the *separate output
   identity* — `/api/output/check` and `/api/output/register`.
2. **STOMP over WebSocket** (`MixSession`): the interactive mix round — subscribe to a private
   reply queue, exchange `RegisterInputRequest` / `ConfirmInputRequest` /
   `SigningRequest` messages against coordinator round notifications.

Endpoints are baked into the `WhirlpoolServer` enum
(`darkjar/.../wallet/beans/WhirlpoolServer.java`): per network a clearnet URL, a primary onion
URL, and a **distinct onion for output registration**. `Whirlpool.computeWhirlpoolWalletConfig()`
passes `getServerUrl(true)` unconditionally (`Whirlpool.java:108`) — coordinator traffic always
targets the onion endpoint, making Tor effectively mandatory for mixing.

The mix protocol is the classic REST + STOMP design. The STOMP-over-WebSocket client is `JavaStompClient` (§7.3).

### 8.7 The Sparrow↔darkjar bridge

whirlpool-client was designed for Samourai's backend (Dojo). Ashigaru Desktop instead feeds it
from Sparrow's Electrum-based wallet model through adapter implementations in
`src/main/java/com/sparrowwallet/sparrow/whirlpool/`:

| darkjar interface | Sparrow implementation | What it does |
|---|---|---|
| `DataSource` | `dataSource/SparrowDataSource.java` | Converts the drongo `Wallet` (master + whirlpool children) into whirlpool-client's `WalletResponse` shape: UTXOs per account, tx history, receive/change indices. Listens for `WalletHistoryChangedEvent` and refreshes the `UtxoSupplier`. |
| `DataPersister` | `dataPersister/SparrowDataPersister.java` | Persists mix state through Sparrow's wallet storage instead of standalone JSON files (10s poll → persist on change). |
| `MinerFeeSupplier` | `dataSource/SparrowMinerFeeSupplier.java` | Feeds Sparrow's Electrum fee estimates into Tx0/mix fee math. |
| `WalletStateSupplier` | `dataSource/SparrowWalletStateSupplier.java` | Wallet-level indices/state backed by Sparrow persistence. |
| `IPostmixHandler` | `SparrowPostmixHandler` | Derives the next postmix receive address — from the local postmix account or, with **Mix To**, from an external wallet's account. |
| `TorClientService` | `tor/SparrowTorClientService.java` | Bridges `changeIdentity()` to the embedded Tor's NEWNYM. |

Lifecycle glue: `WhirlpoolServices`
(`src/.../whirlpool/WhirlpoolServices.java`) keeps a map of wallet-id → `Whirlpool` instance,
starts/stops them on `ConnectionEvent`/`DisconnectionEvent`, honors `MixConfig.mixOnStartup`,
and re-wires the Tor proxy on changes. `Whirlpool` (`src/.../whirlpool/Whirlpool.java`) is the
per-wallet facade: it converts the Sparrow keystore/seed into a darkjar `HD_Wallet`, opens the
`WhirlpoolWallet` via `WhirlpoolWalletService`, and exposes `broadcastTx0()`, `mix()`,
`mixStop()`, and pool/preview queries to the UI. JavaFX `BooleanProperty`s
(`startingProperty`, `mixingProperty`, …) let the UI bind directly to engine state.

**Mix To:** postmix outputs can be directed at a *different* wallet (open in the same app, or
an offline/watch-only one), with `DEFAULT_MIXTO_MIN_MIXES = 3` and a randomization factor to
avoid a deterministic hop count. This gives a clean break between the mixing wallet and
long-term cold storage.

### 8.8 Configuration summary

`WhirlpoolWalletConfig` (darkjar) — key knobs as configured by Ashigaru:

| Setting | Value | Meaning |
|---|---|---|
| `maxClients` | 5 | concurrent mix clients (desktop) |
| `maxClientsPerPool` | 1 | never two simultaneous mixes in one pool |
| `clientDelay` | 30s | spacing between client connections |
| `autoMix` | on | re-queue eligible UTXOs automatically while mixing |
| `tx0StrictMode` / `tx0MaxRetry` | on / 5 | address-reuse defense on Tx0 |
| `partner` | `ashigaruterminal` | fee-payload partner tag |
| `indexRangePostmix` | `FULL` | postmix index range strategy |

---

## 9. Swap Engine (Badbank → XMR)

Swaps let the user trade a Badbank coin, or a coin on the Postmix change chain left over from their own spend, for Monero
(`FEATURES.md` describes the screens). The work is done by the **swap engine**, a Rust library that embeds eigenwallet's swap
taker. Ashigaru loads it through JNA and talks to it over a small C interface. It is mainnet-only
(`SwapService.isAvailable()` requires `Network.MAINNET`).

```
┌───────────────────────────────────────────────────────────────────────────┐
│ sparrow (Java), src/main/java/com/sparrowwallet/sparrow/swap/             │
│   SwapService      the app's one engine: when it runs, Tor/server checks  │
│   SwapEngine       JNA wrapper, JSON in and out, one engine at a time     │
│   SwapHost         what the engine may ask of Ashigaru                    │
│   WalletSwapHost   answers it for one coin of one wallet                  │
│   SwapIdentity     the engine's seed and data folder                      │
├────────────────────────── C ABI, UTF-8 JSON ─────────────────────────────┤
│ libashigaru_swap (Rust), swap-engine/ashigaru-swap/                       │
│   lib.rs  as_* exports   bridge.rs  engine → Ashigaru requests            │
│   engine.rs / wallet.rs  eigenwallet's taker with an Ashigaru-backed wallet│
│   socks.rs / forward.rs  every connection goes through Ashigaru's Tor     │
└───────────────────────────────────────────────────────────────────────────┘
```

### 9.1 The C interface (FFI)

`SwapEngineLibrary` (`swap/SwapEngineLibrary.java`) is the JNA interface to the exports of `swap-engine/ashigaru-swap/src/lib.rs`.
Every call takes and returns UTF-8 JSON; a result is `{"ok": …}` or `{"error": "…"}`, every returned string is released with
`as_free_string`, and panics are caught at the boundary so they come back as errors instead of ending the JVM.

| Export | `SwapEngine` method | Purpose |
|---|---|---|
| `as_set_callback` | `start` (with a host) | Registers the one callback through which the engine asks Ashigaru for things |
| `as_respond` | (internal) | Answers a request from the engine, by its id |
| `as_init` | `start` | Starts the engine from a JSON config |
| `as_shutdown` | `shutdown` | Stops the engine; unfinished swaps resume when an engine with the same data folder starts |
| `as_list_quotes` | `listQuotes` | Quotes from the makers discovered so far |
| `as_start_swap` | `startSwap` | Starts a swap with a chosen quote and returns its id |
| `as_resume_all` | `resumeAll` | Resumes every unfinished swap |
| `as_list_swaps` | `listSwaps` | Swaps in the engine's database(s), including earlier identities' |
| `as_cancel_refund` | `cancelAndRefund` | Takes the BTC back after the cancel timelock |
| `as_check_nodes` | `checkNodes` | Asks each Monero node for its height through Tor |
| `as_free_string` | (internal) | Releases a returned string |

**`SwapEngine`** (`swap/SwapEngine.java`) loads the library with `SwapEngine.loadBundled()` (JNA finds
`libashigaru_swap.so` / `.dylib` / `ashigaru_swap.dll` under the `<os>-<arch>/` folder of the class path; a build without it
reports "This build does not include the swap engine") or `SwapEngine.load(file)` for a developer-supplied library. On Windows
it first loads the MinGW runtime DLLs shipped beside the engine. `start(...)` builds the JSON config: the data directory, the
Tor SOCKS host and port, the 32-byte seed (hex), the data directories of past identities, and, when there is a host and both
Electrum and Monero node lists, a `swap` section with the Electrum URLs, the Monero nodes and the certificates the wallet trusts
for each Electrum server. Calls block, so callers run them off the JavaFX thread. It keeps a reference to the JNA callback for as
long as the engine lives, because a collected callback crashes the JVM.

**Engine → Ashigaru requests.** The engine calls the registered callback with a request id, a kind and a JSON payload.
Id 0 is a notification that needs no answer; any other id is answered with `as_respond` (`{"ok": …}` or `{"error": …}`). Requests
run on a worker thread of `SwapEngine` and are handed to the `SwapHost`. A request that fails, or is never answered, is a refusal
("no funding, no signature, no approval", `bridge.rs`).

- `SwapHost.handle(kind, payload)` kinds: `wallet_info`, `fund_lock`, `sign`, `max_giveable`, `fee_rate`, `approve`;
  `WalletSwapHost` also answers `prove`. Any other kind is refused ("Unknown request").
- `SwapHost.onNotification(kind, payload)` kinds: `event` (swap progress) and `swap_stopped`.

### 9.2 `SwapService`: when the engine runs

`SwapService` (`swap/SwapService.java`, a singleton from `SwapService.get()`) owns the one engine and decides when it runs. Its rule
is `wanted(screenOpen, swapActive, unfinished)` = `screenOpen || swapActive || unfinished != 0`: the engine runs while the Swaps
screen is open (`screenOpened()` / `screenClosed()`), while a swap is running or being set up (`isSwapActive()`), and while any swap
is unfinished, because only a running engine can finish or refund one. An unfinished count that is not known is negative, so it
counts as unfinished. Otherwise it stops (`stopIdle()`) and leaves Tor alone; the reason in the code is that every dial the
engine makes costs a Tor circuit and some ask for a proof of work. The unfinished swaps are kept in `UnfinishedSwaps`, stored under
`<home>/swaps`, so the top bar can warn about them while the engine is stopped.

`startIfEnabled()` starts the engine only when swaps are enabled in settings, Ashigaru is not offline, something needs the engine,
and `problem()` finds none: mainnet, an Electrum server (not Bitcoin Core) is configured, Monero nodes are selected, and Tor is up.
`start(...)` then:

1. Takes one look at Tor with `TorRoute.current()`. Ashigaru's own Tor is trusted; a proxy from Settings must first be shown to be
   Tor (through it, the Tor Project says the request left through Tor *and* an onion service answers), otherwise the start fails
   with `NotTorException`. Through a Settings proxy only onion (or local-network) Electrum servers and Monero nodes are allowed.
2. Loads the identity (`SwapIdentity`), starts the engine, and calls `resumeAll()` and `listSwaps()`; unfinished swaps are
   recorded, and an identity that was used with nothing left to finish is replaced.
3. Restarts the engine when Tor comes back on another port or the Bitcoin server or nodes change, but not under a running swap.

Tor dying shortly after the engine started is counted; twice in a row pauses swaps ("Swaps paused: Tor stopped right after the swap
engine started") until swaps are turned off and on in Settings. The engine library can be replaced for development with the
`ashigaru.swap.engine` system property or `ASHIGARU_SWAP_ENGINE`; a `swapEngineLibrary` entry in the config file is ignored on
purpose (`engineOverride`).

### 9.3 `WalletSwapHost`: the wallet's part

`WalletSwapHost` (`swap/WalletSwapHost.java`) answers the engine for **one swap of one coin** of a Badbank or Postmix-change
account (`SwapSource`). The lock transaction spends exactly that coin and pays all of it into the lock, less the network fee: no
change. The wallet password is asked once, when the swap starts, because eigenwallet 5 wants proof during setup that the taker
controls the coin. The decrypted keys are held only until the lock is signed or the swap fails, and never longer than 15 minutes.
They are used for two things: an ownership proof for that one coin (a signature over a challenge that can never be a transaction),
and the signature of the one lock transaction this host built (`funded` holds those by txid; nothing else is signed). Nothing is
published until the user approves the maker's final terms, which are checked against the offer the user chose and shown in a review
(`SwapReview`, `ReviewPresenter`) that the engine waits for up to 85 s (`APPROVAL_SECS`). Anything not recognised is refused. All
wallet work happens on the JavaFX thread. After the lock is signed the engine finishes or refunds the swap with keys of its own.

### 9.4 `SwapIdentity`: the engine's seed and data

`SwapIdentity` (`swap/SwapIdentity.java`) is the identity makers see and the seed of the engine's own keys. It belongs to the app,
not to a wallet, and is replaced whenever no swap is unfinished, so makers cannot link one swap to the next. The engine derives each
swap's keys from this seed and the swap id and keeps the swap's records in a database (`sqlite`) in the identity's own folder under
`<home>/swaps/` (named by the first 16 hex characters of the SHA-256 of the seed). An unfinished swap needs both the seed and the
database to complete or be refunded, so:

- the seed is also kept inside that folder (`seed`), the folder is never deleted, and the current folder's name is written beside the
  identity file (`identity.folder`);
- if the `identity` file is damaged or missing, exactly the identity named in `identity.folder` is recovered from its own seed copy,
  never "the newest one"; if that is not possible and swap data that is not marked `retired` remains, starting is refused;
- an identity whose swaps were all read from its database and are all finished is retired: its seed is moved to `seed.retired`, a
  `retired` marker is written, and nothing is deleted;
- every file is readable by its owner only (on Windows via `icacls`, run by full path from `System32`).

### 9.5 The Rust crate and Tor-only operation

`swap-engine/ashigaru-swap` assembles eigenwallet's taker from its public parts with Ashigaru's Tor in place of the embedded one, and
Ashigaru's Badbank in place of eigenwallet's internal Bitcoin wallet (`engine.rs`, `wallet.rs`). `socks.rs` is a libp2p transport
that dials every peer through the SOCKS5 proxy and has no clearnet fallback; `forward.rs` relays the Monero node traffic through the
same proxy via a localhost forwarder. How the library is built and bundled is in [NativeBinaries.md](NativeBinaries.md).

---

## 10. Other Privacy Features

- **BIP47 / PayNym** — payment code crypto lives in
  `drongo/.../bip47/PaymentCode.java` (80-byte payload, notification address at `m/…/0`,
  ECDH + outpoint-masked blinding for notification transactions). `paynym/PayNymService`
  integrates the PayNym directory (following/followers, segwit-capable code variants). Release
  binaries are themselves signed with the maintainer's BIP47 notification key, verifiable with
  the built-in **BIP47 Message Verifier** tool (`gui/Bip47MessageVerifierController.java`).

---

## 11. Build & Packaging

- Gradle + **jlink/jpackage**, JDK 21, main class `AshigaruTerminal`, module
  `com.sparrowwallet.sparrow` (`build.gradle`: `application` at line 150, `jlink` at line 198).
- Key dependencies (`build.gradle`): JavaFX 21, Guava (EventBus), Gson, H2 2.1 + JDBI3 + Flyway + HikariCP, BouncyCastle (via
  drongo and darkjar), kmp-tor (the embedded Tor), JNA (the swap engine), and, in darkjar, Jetty `websocket-client`
  (nightjar HTTP/STOMP).
- Released packages (`release.yaml`, `README.md`): Windows `.exe` installer, macOS `.dmg` per chip (ad-hoc signed, not notarized),
  and the Linux `.AppImage` (`./gradlew packageAppImage`). One package per platform since 1.5.0; the `.deb`, `.rpm`, `.tar.gz`,
  `.msi`, zip and headless-server packages of 1.4.x are no longer built or published (see `RELEASE_NOTES.md`). The `jpackage` block
  in `build.gradle` still sets `installerType = 'deb'` on Linux, so `./gradlew jpackage` makes a `.deb` locally (and is the
  image the AppImage is made from), but no workflow publishes it.
- The swap engine is built outside Gradle by `.github/workflows/swap-engine.yaml` and bundled into the jar by the package
  workflows; see [NativeBinaries.md](NativeBinaries.md).
- On macOS the build ad-hoc signs the app bundle with `Ashigaru.entitlements` and the Tor daemon with its own, minimal `Tor.entitlements` (`signTorDaemon`).
- Reproducible-build flags (`preserveFileTimestamps=false`, `reproducibleFileOrder=true`);
  see `docs/ReproducibleBuilds.md`. Releases ship `SHA256SUMS`, `MESSAGE.txt` and a BIP47-signed `RELEASE-BIP47-SIGNATURE.txt`.

---

## 12. darkjar: Dependencies & Provenance

The Whirlpool client is **not** consumed as a Maven artifact — all of it is vendored source
inside `darkjar` (353 Java and Kotlin files: 351 `.java`, 6 of them `package-info.java`, and 2 `.kt`), compiled to a single jar that the root build re-badges as
the Java module `com.sparrowwallet.nightjar` version `0.2.41`. That
version/name impersonates the original `nightjar` Maven artifact upstream Sparrow depended on,
so Sparrow-side imports (`com.sparrowwallet.nightjar.http/stomp`) work unchanged.

**Vendored source trees** (`darkjar/src/main/java/`):

| Package | Files | Origin |
|---|---|---|
| `com.samourai.whirlpool.client` / `.protocol` | 155 | Samourai's `whirlpool-client` + `whirlpool-protocol` libraries |
| `com.samourai.wallet.*` (api, bip47, client, crypto, hd, segwit, send, util) | 72 | The parts of Samourai's `extlibj` the client needs — includes `SendFactoryGeneric` and `BoltzmannUtil` |
| `com.samourai.http/stomp/tor` | 10 | Samourai's transport abstraction interfaces (`IHttpClient`, `IStompClient`, …) |
| `org.bitcoinj` | 104 | A vendored, Samourai-patched **bitcoinj** — the whirlpool client's own Bitcoin stack |
| `com.sparrowwallet.nightjar.*` | 9 | Craig Raw's nightjar glue (`JavaHttpClient`, `JavaHttpClientService`, `JavaStompClient`) on Jetty |
| `com.zeroleak.throwingsupplier` | 3 | Tiny checked-exception-supplier helper lib |

Classes nothing reaches (from the app, drongo or any test) were removed in T11: 60 files, among them the
`JettyWebsocket*` wrappers, `WhirlpoolTorClientService`, the `com.samourai.websocket` interfaces, unused backend beans,
pairing/explorer helpers and unused bitcoinj utilities.

**Maven dependencies** (`darkjar/build.gradle`): BouncyCastle 1.87 (RSA blinding, EC crypto), Jetty 12.1 `jetty-client` and
`jetty-websocket-jetty-client` (the HTTP and WebSocket client under `JavaHttpClientService` and `JavaStompClient`), Jackson
`databind` 2.21, `org.json`, RxJava 2, Guava, commons-codec, commons-lang3, slf4j and logback. All come from Maven Central and
are checked against `gradle/verification-metadata.xml` (SHA-256) on every build.

**Provenance chain:** Samourai Wallet's open-source client libraries → bundled by Sparrow's
author as `nightjar` (so upstream Sparrow could do Whirlpool) → forked and vendored in-tree by
Ashigaru as `darkjar` (single squashed "Initial commit"). Ashigaru's own changes to this layer
are thin — `PARTNER_ID_ASHIGARU` in `WhirlpoolProtocol`, config tweaks — while the
`com.samourai.*` namespaces, protocol version (0.23), and even the Samourai-era coordinator
endpoints remain as inherited.

**No server code ships in this repo.** The coordinator (`whirlpool-server`) is an external
service; the client merely implements the wire protocol against the onion endpoints in
`WhirlpoolServer`.

**Two Bitcoin stacks coexist in the app:** drongo (Sparrow's own library) drives the wallet
model, PSBTs, and Electrum sync, while the vendored bitcoinj drives Whirlpool transaction
construction and signing. The `SparrowDataSource` bridge (§8.7) is what keeps them consistent,
converting drongo UTXOs/transactions into the bitcoinj-shaped structures whirlpool-client
expects.

**Where the boundary is.** darkjar does not depend on drongo, and no app class imports `org.bitcoinj`: the vendored bitcoinj
is reached only through darkjar's own `com.samourai.*` types. The app crosses into darkjar in these places only:
- `whirlpool/` (`Whirlpool`, `WhirlpoolServices`, `dataSource/*`, `dataPersister/*`, `tor/SparrowTorClientService`): the
  §8.7 bridge. `Whirlpool` hands the wallet's seed words, passphrase and network to a darkjar `HD_Wallet` (bitcoinj keys
  and `NetworkParameters` from then on); `SparrowDataSource` turns drongo UTXOs and transactions into whirlpool-client's
  `WalletResponse`/`UnspentOutput` beans.
- `net/HttpClientService` (implements darkjar's `IHttpClient`/`HttpUsage` for the client's REST calls).
- Read-only use of darkjar beans for display: `wallet/UtxoEntry`, `wallet/WalletUtxosEntry`, `event/WhirlpoolMix*Event`,
  and the `gui/Ashigaru*` controllers (`MixStep`, `MixProgress`, `Pool`, `Tx0` previews).
- `gui/SentinelPairing` (darkjar's `AESUtil`/`CharSequenceX` for the pairing payload).

Everything else in the app (wallet model, PSBTs, signing outside Whirlpool, Electrum sync, the swap engine host) is
drongo only. Coins and transactions cross the boundary as txid strings and output indexes (for example
`findUtxo(utxo.getHashAsString(), index)` and `Sha256Hash.wrap(tx0.getTxid())` in `Whirlpool`), never as bitcoinj objects.

---

## 13. Notable Observations

Things worth knowing that aren't obvious from the code's surface:

1. **Coordinator endpoints are inherited Samourai-era constants.** `WhirlpoolServer` still
   lists `pool.whirl.mx` clearnet URLs and the historical onion addresses. Since the main API
   path always uses the onion URL (`Whirlpool.java:108`), the clearnet entries are effectively
   dead config. Whoever operates the coordinator behind those onions today (post-Samourai,
   the Ashigaru project) is a code-external fact — the client protocol is unchanged.
2. **Network support mismatch.** `Whirlpool.WHIRLPOOL_NETWORKS` includes `TESTNET4`
   (`Whirlpool.java:60`), but the `WhirlpoolServer` enum has no `TESTNET4` entry —
   `WhirlpoolServer.valueOf("TESTNET4")` (`Whirlpool.java:89`) would throw. Whirlpool is
   practically MAINNET/TESTNET only.
3. **The dual-identity design is the protocol's soul.** Everything privacy-critical hangs on
   the input identity and output identity being unlinkable: separate Tor circuits, separate
   HTTP clients, separate onion endpoints, blind signature in between. The
   `changeIdentity()` plumbing through `SparrowTorClientService` is not an optional nicety.
4. **Mix state rides in the wallet file.** Unlike upstream whirlpool-client's standalone JSON
   persistence, `SparrowDataPersister` folds mix counters and indices into Sparrow's encrypted
   wallet storage — a single-file backup story, at the cost of coupling mix state to wallet
   persistence.
5. **No general spend path.** There is no send screen; the desktop app's job is deposit → Tx0 → mix → (Mix To), plus swapping a
   Badbank or Postmix-change coin to Monero. Spending mixed coins is delegated to Ashigaru mobile. The one other transaction
   desktop signs is a swap's BTC lock, by `WalletSwapHost`, for the single coin the user chose and only after they approve the
   maker's final terms (§9.3).
6. **Swaps follow the Swaps screen.** The swap engine only runs while the Swaps screen is open, a swap is running, or a swap is
   unfinished (`SwapService.wanted`), and never without a Tor proxy that has been shown to be Tor (§7.4, §9.2).
7. **Known TODOs in code:** `BasicUtxoSupplier.java:155` ("zeroleak revert change index") and two TODOs in `PremixHandler`.
