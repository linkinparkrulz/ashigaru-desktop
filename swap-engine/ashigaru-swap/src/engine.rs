//! Assembles eigenwallet's taker from its public parts, the way its own `Context` does
//! (`swap/src/cli/api.rs`), but with Ashigaru's Tor in place of the embedded one and Ashigaru's
//! Badbank in place of eigenwallet's internal Bitcoin wallet.

use std::collections::{HashMap, HashSet};
use std::panic::AssertUnwindSafe;
use std::path::{Path, PathBuf};
use std::str::FromStr;
use std::sync::Arc;
use std::time::{Duration, Instant};

use anyhow::{Context, Result, bail};
use futures::FutureExt as _;
use libp2p::core::muxing::StreamMuxerBox;
use libp2p::core::transport::{Boxed, Transport as _};
use libp2p::core::upgrade::Version;
use libp2p::{Multiaddr, PeerId, Swarm, identity, noise, websocket, yamux};
use serde::Deserialize;
use rust_decimal::Decimal;
use serde_json::{Value, json};
use swap::cli::api::tauri_bindings::{ReserveProofProblem, TauriEmitter as _, TauriHandle, TauriSwapProgressEvent};
use swap::cli::{Behaviour, EventLoop, EventLoopHandle, QuoteWithAddress, verify_reserve_proof};
use swap::database::{AccessMode, open_db};
use swap::monero::wallet::witness::DaemonWitness;
use swap::monero::{Daemon, Wallets};
use swap::network::quote::BidQuote;
use swap::network::rendezvous::XmrBtcNamespace;
use swap::protocol::bob::{self, AcceptedQuoteTerms, BobState};
use swap::protocol::{Database, State};
use swap::seed::Seed;
use swap_env::env::{Config as EnvConfig, GetConfig, Mainnet};
use swap_p2p::libp2p_ext::MultiAddrVecExt;
use swap_p2p::protocols::tor_dial_filter::TorDialFilter;
use tokio::sync::Mutex;
use tokio::task::JoinHandle;
use uuid::Uuid;

use crate::events::AshigaruSink;
use crate::forward;
use crate::socks::{MAX_PENDING_DIALS, SlotLimited, Socks5Transport};
use crate::wallet::{HybridWallet, QuoteOnlyWallet};

/// Matches eigenwallet's CLI swarm (`swap/src/network/swarm.rs`)
const IDLE_CONNECTION_TIMEOUT: Duration = Duration::from_secs(60 * 2);
/// eigenwallet allows 15 seconds to connect to a maker and set up the session; building a circuit to
/// an onion maker through Tor often takes longer than that. Counted from the moment a dial gets one
/// of the [`MAX_PENDING_DIALS`] slots ([`SlotLimited`]), and it is the only limit: the swarm is built
/// with `Swarm::new`, since libp2p's `SwarmBuilder::build` wraps the transport in a fixed 10 s timeout
/// that overrode this one and also had to cover the wait for a slot.
const CONNECT_TIMEOUT: Duration = Duration::from_secs(60);
/// As in eigenwallet's `swap/src/network/transport.rs`
const MAX_NUM_STREAMS: usize = 5;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EngineConfig {
    /// Swap database and state live here, one directory per engine identity
    pub data_dir: PathBuf,
    /// Ashigaru's Tor SOCKS5 proxy. Required: there is no direct-connection mode.
    pub socks_host: String,
    pub socks_port: u16,
    /// 32-byte engine identity, hex. Ashigaru picks it at random and keeps a copy in the swap
    /// data directory. Each swap's secret keys are derived from it (and the swap id), so an unfinished
    /// swap cannot complete or be refunded without the seed it started with.
    pub seed_hex: String,
    /// Rendezvous points to discover makers through. Empty uses eigenwallet's defaults.
    #[serde(default)]
    pub rendezvous_points: Vec<String>,
    /// Swapping needs both of these. Without them the engine only fetches quotes.
    #[serde(default)]
    pub swap: Option<SwapConfig>,
    /// The data directories of earlier identities. Ashigaru takes a new identity once no swap is
    /// unfinished, so a finished swap's record stays behind in its identity's directory; these are
    /// read once, read-only, so past swaps stay in the list.
    #[serde(default)]
    pub past_data_dirs: Vec<PathBuf>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SwapConfig {
    /// Electrum servers, e.g. `tcp://host.onion:50001`. Reached through the SOCKS proxy.
    pub electrum_urls: Vec<String>,
    /// Monero nodes `host:port`, reached through the SOCKS proxy over plain HTTP: onion nodes.
    /// The first is the engine's node; every other one is a witness that must agree the maker's
    /// XMR is locked before the engine releases its side.
    pub monero_nodes: Vec<String>,
    /// The certificate Ashigaru's own wallet connection trusts for a TLS server, DER in hex, by host: the
    /// user's own (often self-signed) server, pinned the first time the wallet connected. Such a server must
    /// show exactly that certificate. An onion server is never checked (its address proves who it is), and
    /// any other is checked against the public certificate authorities.
    #[serde(default)]
    pub electrum_certificates: HashMap<String, String>,
}

/// Seconds an Electrum request may take through Tor. The first circuit to an onion server can take longer than
/// eigenwallet's 15, which read as "Resource temporarily unavailable" and a server that cannot be reached.
const ELECTRUM_TOR_TIMEOUT_SECS: u8 = 60;
/// Seconds for a server on the user's own network, reached directly
const ELECTRUM_DIRECT_TIMEOUT_SECS: u8 = 15;

/// The pinned certificates of [`SwapConfig::electrum_certificates`], decoded, with host names in lower case
pub fn pinned_certificates(certificates: &HashMap<String, String>) -> Result<HashMap<String, Vec<u8>>> {
    certificates
        .iter()
        .map(|(host, der)| {
            let bytes = hex::decode(der.trim()).with_context(|| format!("The certificate for {host} is not hex"))?;
            Ok((host.to_ascii_lowercase(), bytes))
        })
        .collect()
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StartSwap {
    pub peer_id: String,
    pub multiaddr: String,
    pub btc_sats: u64,
    pub tx_lock_fee_sats: u64,
    pub xmr_address: String,
    /// A Badbank address: receives the lock's change and any refund
    pub refund_address: String,
    /// The price of one XMR in the offer the user chose, in sats. The engine stops the swap if the maker's
    /// final terms give more than `MAX_OFFER_DIFFERENCE_TO_QUOTE_PERCENT` percent less XMR than this implies.
    pub quoted_price_sats: u64,
    /// The anti-spam deposit ratio of that offer's refund policy, as a decimal string; "0" for a full refund
    pub anti_spam_deposit_ratio: String,
}

// Debug is written by hand, not derived: a derived one prints every field, and these carry the engine's seed and the user's addresses,
// which must not reach a log by a stray `{:?}` or a panic message.
impl std::fmt::Debug for EngineConfig {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("EngineConfig")
            .field("data_dir", &self.data_dir)
            .field("socks_host", &self.socks_host)
            .field("socks_port", &self.socks_port)
            .field("seed_hex", &"[redacted]")
            .field("rendezvous_points", &self.rendezvous_points)
            .field("swap", &self.swap)
            .field("past_data_dirs", &self.past_data_dirs)
            .finish()
    }
}

impl std::fmt::Debug for StartSwap {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("StartSwap")
            .field("peer_id", &self.peer_id)
            .field("multiaddr", &self.multiaddr)
            .field("btc_sats", &self.btc_sats)
            .field("tx_lock_fee_sats", &self.tx_lock_fee_sats)
            .field("xmr_address", &"[redacted]")
            .field("refund_address", &"[redacted]")
            .field("quoted_price_sats", &self.quoted_price_sats)
            .field("anti_spam_deposit_ratio", &self.anti_spam_deposit_ratio)
            .finish()
    }
}

/// How far below the XMR that the chosen offer implies the maker's final terms may be. eigenwallet's own GUI
/// uses 5; Ashigaru warns earlier (at 2) and the engine is the hard stop.
pub const MAX_OFFER_DIFFERENCE_TO_QUOTE_PERCENT: u32 = 5;

/// The chosen offer as the reserve check needs it: the price the user saw, and the proof the maker last sent. With no
/// proof at hand (the maker has dropped off the list since) the check asks the maker for a new quote.
fn chosen_quote(quotes: &[QuoteWithAddress], maker: PeerId, price_sats: u64) -> BidQuote {
    BidQuote {
        price: bitcoin::Amount::from_sat(price_sats),
        reserve_proof: quotes
            .iter()
            .find(|quote| quote.peer_id == maker)
            .and_then(|quote| quote.quote.reserve_proof.clone()),
        ..BidQuote::ZERO
    }
}

/// Why a swap was not started, for the user. Ashigaru adds that nothing was locked.
fn reserve_refusal(problem: ReserveProofProblem) -> &'static str {
    match problem {
        ReserveProofProblem::MoneroNodeUnreachable => {
            "The maker's XMR reserve could not be checked, because the Monero node did not answer. Check the Monero nodes in Settings → Swaps, then try again."
        }
        ReserveProofProblem::MakerUnreachable => {
            "The maker's XMR reserve could not be checked, because the maker did not answer over Tor. Try again, or choose another maker."
        }
        ReserveProofProblem::ProofMissing => {
            "The maker did not prove that it holds the XMR for this swap, so the swap was not started. Choose another maker."
        }
        ReserveProofProblem::ProofInvalid => {
            "The maker's proof that it holds the XMR for this swap is not valid, so the swap was not started. Choose another maker."
        }
        ReserveProofProblem::ReserveTooSmall => {
            "The maker does not hold enough XMR for this swap, so the swap was not started. Choose another maker, or swap a smaller coin."
        }
    }
}

struct SwapParts {
    bitcoin_wallet: Arc<dyn bitcoin_wallet::BitcoinWallet>,
    monero_wallets: Arc<Wallets>,
    monero_witnesses: Vec<Arc<DaemonWitness>>,
    /// The configured `host:port` of each node, in the same order: main first, then witnesses
    monero_nodes: Vec<String>,
}

/// Longest a node check waits for one node
const NODE_CHECK_TIMEOUT: Duration = Duration::from_secs(60);

/// How long a stop waits for the old engine to let go of its Monero wallet, and a start for the wallet's file to be free
const RELEASE_WAIT: Duration = Duration::from_secs(30);
const RELEASE_POLL: Duration = Duration::from_millis(100);

/// Tasks the engine started: the event loop and the Tor relays. Aborted when dropped, so a start that fails part way (the Monero
/// wallet would not open, a bad rendezvous address, ...) does not leave the relays it already started running with nothing using them.
#[derive(Default)]
struct Tasks(Vec<JoinHandle<()>>);

impl Tasks {
    fn push(&mut self, task: JoinHandle<()>) {
        self.0.push(task);
    }

    fn abort_all(&self) {
        self.0.iter().for_each(JoinHandle::abort);
    }

    fn all_finished(&self) -> bool {
        self.0.iter().all(JoinHandle::is_finished)
    }
}

impl Drop for Tasks {
    fn drop(&mut self) {
        self.abort_all();
    }
}

/// Overwrites secret bytes in place. Volatile writes, so the compiler cannot drop them as dead stores before the memory is freed.
pub(crate) fn wipe(bytes: &mut [u8]) {
    for byte in bytes.iter_mut() {
        // SAFETY: a valid, aligned, exclusive reference to a u8
        unsafe { std::ptr::write_volatile(byte, 0) };
    }
    std::sync::atomic::compiler_fence(std::sync::atomic::Ordering::SeqCst);
}

/// [`wipe`] for a string: zero bytes are valid UTF-8, so the string stays a string (of NULs)
pub(crate) fn wipe_string(text: &mut str) {
    // SAFETY: only zeros are written, which keeps the contents valid UTF-8
    wipe(unsafe { text.as_bytes_mut() });
}

impl Drop for EngineConfig {
    /// The seed's hex leaves no copy behind in freed memory
    fn drop(&mut self) {
        wipe_string(&mut self.seed_hex);
    }
}

pub struct Engine {
    /// The engine identity's seed: each swap's secret keys and the Apollo key are derived from it
    seed: Seed,
    event_loop: Mutex<EventLoopHandle>,
    db: Arc<dyn Database + Send + Sync>,
    env_config: EnvConfig,
    handle: TauriHandle,
    swap: Option<SwapParts>,
    running: Mutex<HashMap<Uuid, JoinHandle<()>>>,
    /// Swaps recorded under earlier identities, as `list_swaps` entries
    past_swaps: Vec<Value>,
    /// This identity's data directory, named in each of its `list_swaps` entries
    data_dir: PathBuf,
    /// The event loop and the Tor relays, stopped with the engine
    tasks: Tasks,
}

impl Drop for Engine {
    /// Stops everything the engine started, so a new engine (a new identity) can take its place.
    /// A swap stopped here resumes from its database the next time an engine with that database starts.
    fn drop(&mut self) {
        for task in self.running.get_mut().values() {
            task.abort();
        }
        self.tasks.abort_all();
        // Seed has no wipe of its own; overwrite it with a zero seed. Volatile, so it is not optimised away as a dead store.
        // SAFETY: `self.seed` is a valid, exclusive place; Seed owns only a byte array, so not dropping the old value leaks nothing
        unsafe { std::ptr::write_volatile(&mut self.seed, Seed::from([0u8; 32])) };
        std::sync::atomic::compiler_fence(std::sync::atomic::Ordering::SeqCst);
    }
}

impl Engine {
    /// Stops this engine and waits until it is gone, so the next engine can open the same Monero wallet. Dropping the engine only asks
    /// its swaps and tasks to stop: each lets go of the Monero wallet when the runtime next polls it, and a call still running (a list,
    /// a node check) holds the engine until it returns. Meanwhile the wallet stays open and its keys file locked, and a new engine
    /// opening it at once was refused: "internal error: ".../monero/main.keys" is opened by another wallet program". So this waits,
    /// up to RELEASE_WAIT, for the tasks to end and for every other hold on the engine to go, then drops it here: closing the Monero
    /// wallet, which waits for the wallet's own thread to store and close it, happens before this returns.
    pub async fn shut_down(engine: Arc<Engine>) {
        {
            let running = engine.running.lock().await;
            running.values().for_each(JoinHandle::abort);
            engine.tasks.abort_all();
            let deadline = Instant::now() + RELEASE_WAIT;
            while !(running.values().all(JoinHandle::is_finished) && engine.tasks.all_finished()) {
                if Instant::now() >= deadline {
                    tracing::warn!("Some of the old swap engine's tasks had not stopped after {} s", RELEASE_WAIT.as_secs());
                    break;
                }
                tokio::time::sleep(RELEASE_POLL).await;
            }
        }
        let deadline = Instant::now() + RELEASE_WAIT;
        let mut engine = engine;
        loop {
            match Arc::try_unwrap(engine) {
                Ok(last) => {
                    drop(last);
                    return;
                }
                Err(shared) => {
                    if Instant::now() >= deadline {
                        tracing::warn!("A call was still using the old swap engine after {} s; it closes when that call returns", RELEASE_WAIT.as_secs());
                        return;
                    }
                    engine = shared;
                    tokio::time::sleep(RELEASE_POLL).await;
                }
            }
        }
    }

    /// Mainnet only: Ashigaru has no swap testing network.
    pub async fn start(config: EngineConfig) -> Result<Self> {
        // Decoded straight into a fixed array, not a Vec that would be freed with the seed still in it; the array is wiped once copied
        let mut seed_bytes = [0u8; 32];
        let decoded = hex::decode_to_slice(config.seed_hex.trim(), &mut seed_bytes);
        if let Err(e) = decoded {
            wipe(&mut seed_bytes);
            return Err(match e {
                hex::FromHexError::InvalidStringLength | hex::FromHexError::OddLength => anyhow::anyhow!("Swap seed must be 32 bytes"),
                _ => anyhow::anyhow!("Swap seed is not hex"),
            });
        }
        let seed = Seed::from(seed_bytes);
        wipe(&mut seed_bytes);
        let socks_proxy = format!("{}:{}", config.socks_host, config.socks_port);

        std::fs::create_dir_all(&config.data_dir).context("Could not create swap data directory")?;
        let sqlite = open_db(config.data_dir.join("sqlite"), AccessMode::ReadWrite, None)
            .await
            .context("Could not open swap database")?;

        let env_config = Mainnet::get_config();
        let handle = TauriHandle::embedded(Arc::new(AshigaruSink));

        // Dropped, and so aborted, if anything below fails
        let mut tasks = Tasks::default();
        let swap = match &config.swap {
            Some(swap_config) => {
                Some(Self::swap_parts(swap_config, &config.data_dir, &socks_proxy, env_config, &mut tasks).await?)
            }
            None => None,
        };
        let wallet: Arc<dyn bitcoin_wallet::BitcoinWallet> = match &swap {
            Some(parts) => parts.bitcoin_wallet.clone(),
            None => Arc::new(QuoteOnlyWallet),
        };

        let rendezvous_addresses: Vec<Multiaddr> = if config.rendezvous_points.is_empty() {
            swap_env::defaults::default_rendezvous_points()
        } else {
            config
                .rendezvous_points
                .iter()
                .map(|a| a.parse().with_context(|| format!("Bad rendezvous address {a}")))
                .collect::<Result<_>>()?
        };
        let rendezvous_points = rendezvous_addresses.extract_peer_addresses();
        let rendezvous_peer_ids: Vec<PeerId> = rendezvous_points.iter().map(|(p, _)| *p).collect();

        let identity = seed.derive_libp2p_identity();

        // Websocket addresses (/wss) are unwrapped by WsConfig and dialled through the same proxy
        let socks = Socks5Transport::new(&config.socks_host, config.socks_port);
        let transport = websocket::WsConfig::new(socks.clone())
            .or_transport(socks)
            .boxed();
        let transport = authenticate_and_multiplex(transport, &identity)?;
        // Six connections set up through Tor at once, each with CONNECT_TIMEOUT from its turn
        let transport = SlotLimited::new(transport, MAX_PENDING_DIALS, CONNECT_TIMEOUT).boxed();

        // What SwarmBuilder's with_relay_client and build do, without build's fixed 10 s timeout. Relay
        // dials go over an existing connection, so they take no slot, only the same limit.
        let local_peer_id = identity.public().to_peer_id();
        let (relay_transport, relay_behaviour) = libp2p::relay::client::new(local_peer_id);
        let relay_transport = relay_transport
            .upgrade(Version::V1Lazy)
            .authenticate(noise::Config::new(&identity)?)
            .multiplex(yamux::Config::default())
            .timeout(CONNECT_TIMEOUT)
            .map(|(peer, muxer), _| (peer, StreamMuxerBox::new(muxer)));
        let transport = relay_transport
            .or_transport(transport)
            .map(|either, _| either.into_inner())
            .boxed();

        let behaviour = Behaviour::new(
            env_config,
            wallet,
            identity.clone(),
            relay_behaviour,
            XmrBtcNamespace::Mainnet,
            rendezvous_peer_ids,
            sqlite.clone(),
            // No arti dial limiter here: dials go through the SOCKS proxy and SlotLimited
            None,
        );
        // Every dial goes through Tor's SOCKS proxy, so onion addresses are always dialable
        let behaviour = TorDialFilter::new(behaviour, true);
        // One address of a peer at a time: dialling all of a maker's addresses at once would take that many
        // slots for one maker, and its onion address (added first, below) is the one most likely to work
        let swarm_config = libp2p::swarm::Config::with_tokio_executor()
            .with_idle_connection_timeout(IDLE_CONNECTION_TIMEOUT)
            .with_dial_concurrency_factor(std::num::NonZeroU8::MIN);
        let mut swarm = Swarm::new(transport, behaviour, local_peer_id, swarm_config);

        for (peer_id, addrs) in rendezvous_points {
            for addr in onion_first(addrs) {
                swarm.add_peer_address(peer_id, addr);
            }
        }
        let db: Arc<dyn Database + Send + Sync> = sqlite;
        for (peer_id, addrs) in db
            .get_all_peer_addresses()
            .await
            .context("Could not read known maker addresses")?
        {
            for addr in onion_first(addrs) {
                swarm.add_peer_address(peer_id, addr);
            }
        }

        // Reads the makers of past swaps from the database: only their wormholes (direct addresses) are dialled
        let (event_loop, event_loop_handle) =
            EventLoop::new(swarm, db.clone(), Some(handle.clone()), None).await?;
        tasks.push(tokio::spawn(event_loop.run()));

        let past_swaps = read_past_swaps(&config.past_data_dirs, &config.data_dir).await;

        Ok(Self {
            seed,
            event_loop: Mutex::new(event_loop_handle),
            db,
            env_config,
            handle,
            swap,
            running: Mutex::new(HashMap::new()),
            past_swaps,
            data_dir: config.data_dir.clone(),
            tasks,
        })
    }

    async fn swap_parts(
        config: &SwapConfig,
        data_dir: &std::path::Path,
        socks_proxy: &str,
        env_config: EnvConfig,
        tasks: &mut Tasks,
    ) -> Result<SwapParts> {
        if config.electrum_urls.is_empty() {
            bail!("No Electrum server configured");
        }
        // Tor refuses to connect to a private address ("Rejecting SOCKS request for anonymous connection
        // to private address"), so a server on the user's own network (a Dojo or Electrum server at
        // 192.168.x.x, or on this computer) is reached directly. Nothing leaves the user's own network
        // that way. Any other server is reached through Tor and nothing else.
        // The certificate check follows the wallet's own: an onion server unchecked, the user's own server by the
        // certificate the wallet pinned, any other by the public authorities (patch 0009)
        let pinned = pinned_certificates(&config.electrum_certificates)?;
        let electrum = if config.electrum_urls.iter().all(|url| is_local_server(url)) {
            tracing::info!("The Electrum server is on this network or this computer: connecting directly, not through Tor");
            bitcoin_wallet::Client::new_with_tls(
                &config.electrum_urls,
                env_config.bitcoin_sync_interval(),
                None,
                pinned,
                ELECTRUM_DIRECT_TIMEOUT_SECS,
            )
            .await
            .context("Could not connect to the Electrum server on your network")?
        } else {
            bitcoin_wallet::Client::new_with_tls(
                &config.electrum_urls,
                env_config.bitcoin_sync_interval(),
                Some(socks_proxy.to_string()),
                pinned,
                ELECTRUM_TOR_TIMEOUT_SECS,
            )
            .await
            .context("Could not connect to the Electrum server through Tor")?
        };
        let bitcoin_wallet = Arc::new(HybridWallet::new(
            Arc::new(electrum),
            env_config.bitcoin_finality_confirmations,
        ));

        // The Monero wallet code cannot use a proxy, so each node is reached through a local relay
        // into Tor
        if config.monero_nodes.is_empty() {
            bail!("No Monero node configured");
        }
        let mut relays = Vec::new();
        for node in &config.monero_nodes {
            let (node_host, node_port) = node.rsplit_once(':').context("Monero node must be host:port")?;
            let node_port: u16 = node_port.parse().context("Monero node port is not a number")?;
            let (relay, task) =
                forward::start_tcp_relay(socks_proxy.to_string(), node_host.to_string(), node_port).await?;
            tasks.push(task);
            relays.push(relay);
        }
        let relay = relays[0];
        let monero_witnesses = relays[1..]
            .iter()
            .map(|witness| Arc::new(DaemonWitness::new(format!("http://{witness}"))))
            .collect();
        let daemon = Daemon {
            hostname: relay.ip().to_string(),
            port: relay.port(),
            ssl: false,
        };
        let monero_dir = data_dir.join("monero");
        std::fs::create_dir_all(&monero_dir).context("Could not create Monero wallet directory")?;
        wait_until_wallet_free(&monero_dir.join(format!("{MAIN_WALLET}.keys"))).await?;
        let monero_wallets = Arc::new(
            Wallets::new(
                monero_dir,
                MAIN_WALLET.to_string(),
                daemon,
                env_config.monero_network,
                false,
                None,
                None,
                env_config.monero_lock_construction_cooldown,
            )
            .await
            .context("Could not open the Monero wallet")?,
        );

        Ok(SwapParts {
            bitcoin_wallet,
            monero_wallets,
            monero_witnesses,
            monero_nodes: config.monero_nodes.clone(),
        })
    }

    fn parts(&self) -> Result<&SwapParts> {
        self.swap.as_ref().context("The engine was started for quotes only")
    }

    /// Quotes from every maker discovered so far. Discovery runs continuously in the background, so
    /// the list fills in over the first minute or two after start.
    pub async fn quotes(&self) -> Vec<QuoteWithAddress> {
        self.event_loop.lock().await.cached_quotes().borrow().clone()
    }

    /// Starts a swap with the chosen maker. Ashigaru has already picked the amount, worked out the
    /// lock transaction's fee and the user has chosen where the XMR goes; the engine asks for the
    /// lock transaction, its approval and its signature as the swap progresses.
    pub async fn start_swap(&self, request: StartSwap) -> Result<Uuid> {
        let parts = self.parts()?;
        if !self.running_swaps().await.is_empty() {
            bail!("A swap is already running; one at a time");
        }

        let peer_id: PeerId = request.peer_id.parse().context("Bad maker peer id")?;
        let multiaddr: Multiaddr = request.multiaddr.parse().context("Bad maker address")?;
        let xmr_address = swap::monero::Address::from_str_with_unchecked_network(request.xmr_address.trim())
            .context("Not a Monero address")?;
        let refund_address = request
            .refund_address
            .parse::<bitcoin::Address<bitcoin::address::NetworkUnchecked>>()
            .context("Bad refund address")?
            .require_network(bitcoin::Network::Bitcoin)?;
        let monero_receive_pool = swap::monero::MoneroAddressPool::from(xmr_address);
        monero_receive_pool
            .assert_network(self.env_config.monero_network)
            .context("The Monero address is not a mainnet address")?;

        let swap_id = Uuid::new_v4();
        self.db.insert_peer_id(swap_id, peer_id).await?;
        self.db.insert_address(peer_id, multiaddr.clone()).await?;
        self.db.insert_monero_address_pool(swap_id, monero_receive_pool.clone()).await?;

        let mut event_loop = self.event_loop.lock().await;
        event_loop.queue_peer_address(peer_id, multiaddr).await?;
        let swap_handle = event_loop.swap_handle(peer_id, swap_id).await?;
        // The check below can take minutes, so it gets a handle of its own rather than holding the lock
        let mut quote_handle = event_loop.clone();
        drop(event_loop);
        let quote = chosen_quote(&quote_handle.cached_quotes().borrow(), peer_id, request.quoted_price_sats);

        // What the user chose, kept with the swap: the engine refuses final terms that are much worse
        // (more than a few percent less XMR, or a different refund policy)
        let accepted_quote_terms = AcceptedQuoteTerms {
            quoted_price: bitcoin::Amount::from_sat(request.quoted_price_sats),
            max_offer_difference_to_quote_percent: MAX_OFFER_DIFFERENCE_TO_QUOTE_PERCENT,
            anti_spam_deposit_ratio: Decimal::from_str(request.anti_spam_deposit_ratio.trim())
                .context("The offer's anti-spam deposit ratio is not a number")?,
        };

        let swap = bob::Swap::new(
            self.db.clone(),
            swap_id,
            parts.bitcoin_wallet.clone(),
            parts.monero_wallets.clone(),
            self.env_config,
            swap_handle,
            monero_receive_pool,
            self.seed.derive_apollo_encryption_key(),
            self.seed.derive_swap_secret_keys(swap_id),
            refund_address,
            bitcoin::Amount::from_sat(request.btc_sats),
            bitcoin::Amount::from_sat(request.tx_lock_fee_sats),
            // Ashigaru never turns Apollo (on-chain backup) on: no Apollo output, and nothing extra paid
            None,
            Some(accepted_quote_terms),
        )
        .with_event_emitter(Some(self.handle.clone()))
        .with_monero_witnesses(parts.monero_witnesses.clone());

        // As eigenwallet's `buy_xmr` does: nothing is asked of the maker until it has shown that it holds the XMR
        let monero_wallets = parts.monero_wallets.clone();
        let handle = Some(self.handle.clone());
        let btc_amount = bitcoin::Amount::from_sat(request.btc_sats);
        self.run(swap_id, async move {
            if let Err(problem) =
                verify_reserve_proof(&monero_wallets, &mut quote_handle, &handle, swap_id, peer_id, &quote, btc_amount).await
            {
                handle.emit_swap_progress_event(swap_id, TauriSwapProgressEvent::ReserveProofVerificationFailed { problem });
                bail!("{}", reserve_refusal(problem));
            }
            bob::run(swap).await
        })
        .await;
        Ok(swap_id)
    }

    /// Picks every unfinished swap back up, e.g. after Ashigaru restarted. Swaps with timelocks
    /// running must not be left alone, so this is called whenever the engine starts.
    pub async fn resume_all(&self) -> Result<Vec<Uuid>> {
        let parts = self.parts()?;
        let mut resumed = Vec::new();
        for (peer_id, swap_id, state) in self.db.all().await? {
            let State::Bob(bob_state) = state else { continue };
            if bob::is_swap_complete(&bob_state) || self.is_running(swap_id).await {
                continue;
            }

            match self.close_stale_lock(swap_id, &bob_state).await {
                Ok(false) => {}
                Ok(true) => continue,
                Err(e) => {
                    // Skipping the swap could orphan one whose lock is public, and with it the refund,
                    // so a swap that cannot be judged resumes as it always did
                    tracing::warn!(%swap_id, "Could not tell whether a late Bitcoin lock was published, so the swap resumes: {e:#}");
                }
            }

            let mut event_loop = self.event_loop.lock().await;
            for address in self.db.get_addresses(peer_id).await? {
                event_loop.queue_peer_address(peer_id, address).await?;
            }
            let swap_handle = event_loop.swap_handle(peer_id, swap_id).await?;
            drop(event_loop);

            let monero_receive_pool = self.db.get_monero_address_pool(swap_id).await?;
            let swap = bob::Swap::from_db(
                self.db.clone(),
                swap_id,
                parts.bitcoin_wallet.clone(),
                parts.monero_wallets.clone(),
                self.env_config,
                swap_handle,
                monero_receive_pool,
                self.seed.derive_apollo_encryption_key(),
                self.seed.derive_swap_secret_keys(swap_id),
            )
            .await?
            .with_event_emitter(Some(self.handle.clone()))
            .with_monero_witnesses(parts.monero_witnesses.clone());

            self.run(swap_id, bob::run(swap)).await;
            resumed.push(swap_id);
        }
        Ok(resumed)
    }

    /// A swap that stopped while publishing its Bitcoin lock republishes the lock whenever the engine
    /// next starts, however late. The maker stops waiting for it after about ten minutes, so by then
    /// the lock would only tie up the BTC until the cancel timelock and cost network fees. When the
    /// deadline is past and the Bitcoin servers have never seen the lock, nobody can have it, so the
    /// swap is closed instead. Returns true when it was; an error means the servers could not say, and the
    /// swap is then resumed like any other.
    async fn close_stale_lock(&self, swap_id: Uuid, state: &BobState) -> Result<bool> {
        let BobState::BtcLockReadyToPublish {
            btc_lock_tx_signed,
            publish_deadline: Some(deadline),
            ..
        } = state
        else {
            return Ok(false);
        };
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|elapsed| elapsed.as_secs() as i64)
            .unwrap_or(0);
        if now <= *deadline {
            return Ok(false);
        }

        let lock_txid = btc_lock_tx_signed.compute_txid();
        let seen = self
            .parts()?
            .bitcoin_wallet
            .get_raw_transaction(lock_txid)
            .await
            .context("Could not ask the Bitcoin server whether the lock was published")?;
        if seen.is_some() {
            // It is public after all, so the swap carries on and refunds if it must
            return Ok(false);
        }

        tracing::warn!(%swap_id, %lock_txid, "The Bitcoin lock was never published and is too late now, so the swap is closed and no BTC is locked");
        self.db
            .insert_latest_state(swap_id, State::Bob(BobState::SafelyAborted))
            .await?;
        crate::bridge::notify(
            "swap_stopped",
            &json!({ "swapId": swap_id, "state": BobState::SafelyAborted.to_string() }),
        );
        Ok(true)
    }

    async fn is_running(&self, swap_id: Uuid) -> bool {
        self.running_swaps().await.contains(&swap_id)
    }

    /// The swaps whose task is still running. Finished tasks are pruned on the way, so the map only ever holds live swaps.
    async fn running_swaps(&self) -> HashSet<Uuid> {
        let mut running = self.running.lock().await;
        prune_finished(&mut running);
        running.keys().copied().collect()
    }

    /// Runs a swap in the background and reports how it ended
    async fn run(&self, swap_id: Uuid, swap: impl Future<Output = Result<BobState>> + Send + 'static) {
        let task = tokio::spawn(async move {
            // Ashigaru shows how the swap ended, so the reason travels with the notification
            // A panic deep in eigenwallet would otherwise end the task without a word
            let outcome = match AssertUnwindSafe(swap).catch_unwind().await {
                Err(panic) => {
                    let error = format!("The swap engine hit an internal error: {}", crate::panic_message(&*panic));
                    tracing::error!(%swap_id, "{error}");
                    json!({ "swapId": swap_id, "error": error })
                }
                Ok(Ok(state)) => {
                    tracing::info!(%swap_id, %state, "Swap finished");
                    json!({ "swapId": swap_id, "state": state.to_string() })
                }
                Ok(Err(e)) => {
                    tracing::error!(%swap_id, "Swap stopped with an error: {e:#}");
                    json!({ "swapId": swap_id, "error": format!("{e:#}") })
                }
            };
            crate::bridge::notify("swap_stopped", &outcome);
        });
        let mut running = self.running.lock().await;
        prune_finished(&mut running);
        running.insert(swap_id, task);
    }

    /// Asks each Monero node for its height through its Tor relay, so a dead or unreachable node is
    /// found before a swap depends on it
    pub async fn check_nodes(&self) -> Value {
        let Ok(parts) = self.parts() else {
            return json!([]);
        };
        let main = async {
            match tokio::time::timeout(NODE_CHECK_TIMEOUT, parts.monero_wallets.direct_rpc_block_height()).await {
                Ok(Ok(height)) => json!({ "ok": true, "height": height }),
                Ok(Err(e)) => json!({ "ok": false, "error": format!("{e:#}") }),
                Err(_) => json!({ "ok": false, "error": "No answer within 60 seconds" }),
            }
        };
        let witnesses = futures::future::join_all(parts.monero_witnesses.iter().map(|witness| async move {
            match tokio::time::timeout(NODE_CHECK_TIMEOUT, witness.block_height()).await {
                Ok(Ok(height)) => json!({ "ok": true, "height": height }),
                Ok(Err(e)) => json!({ "ok": false, "error": format!("{e:#}") }),
                Err(_) => json!({ "ok": false, "error": "No answer within 60 seconds" }),
            }
        }));
        // The Bitcoin server is where the lock is published and watched. A swap that cannot reach it
        // stops at the worst moment (after the user approved), so it is checked first
        let bitcoin = async {
            match tokio::time::timeout(NODE_CHECK_TIMEOUT, parts.bitcoin_wallet.health_check()).await {
                Ok(Ok(())) => json!({ "ok": true }),
                Ok(Err(e)) => json!({ "ok": false, "error": format!("{e:#}") }),
                Err(_) => json!({ "ok": false, "error": "No answer within 60 seconds" }),
            }
        };
        let (bitcoin, main, witnesses) = tokio::join!(bitcoin, main, witnesses);
        let mut results: Vec<Value> = vec![{
            let mut result = bitcoin;
            result["node"] = json!("Bitcoin server (Electrum)");
            result
        }];
        results.extend(
            std::iter::once(main)
                .chain(witnesses)
                .zip(&parts.monero_nodes)
                .map(|(mut result, node)| {
                    result["node"] = json!(node);
                    result
                }),
        );
        Value::Array(results)
    }

    pub async fn list_swaps(&self) -> Result<Value> {
        // Which swaps run, read once: the lock is not held over the database reads below, which a start, a resume or a stop would
        // otherwise wait behind
        let running = self.running_swaps().await;
        let mut swaps = Vec::new();
        for (peer_id, swap_id, state) in self.db.all().await? {
            let State::Bob(bob_state) = state else { continue };
            let running = running.contains(&swap_id);
            swaps.push(swap_entry(self.db.as_ref(), peer_id, swap_id, &bob_state, running, false, &self.data_dir).await);
        }
        for past in &self.past_swaps {
            if !swaps.iter().any(|swap| swap["swapId"] == past["swapId"]) {
                swaps.push(past.clone());
            }
        }
        Ok(Value::Array(swaps))
    }

    /// Takes the BTC back once the cancel timelock has expired. Fails before then.
    pub async fn cancel_and_refund(&self, swap_id: Uuid) -> Result<String> {
        let parts = self.parts()?;
        if self.is_running(swap_id).await {
            bail!("The swap is still running; it refunds by itself once the timelock allows");
        }
        let state: BobState =
            swap::cli::cancel_and_refund(swap_id, parts.bitcoin_wallet.clone(), self.db.clone()).await?;
        Ok(state.to_string())
    }
}

/// Drops the handles of swaps whose task has ended
fn prune_finished(running: &mut HashMap<Uuid, JoinHandle<()>>) {
    running.retain(|_, task| !task.is_finished());
}

/// A peer's addresses with its onion addresses first, otherwise in the order given. They are handed
/// to the swarm in this order; which one is dialled first is then up to the behaviour that keeps them.
fn onion_first(mut addrs: Vec<Multiaddr>) -> Vec<Multiaddr> {
    addrs.sort_by_key(|addr| !addr.iter().any(|p| matches!(p, libp2p::core::multiaddr::Protocol::Onion3(_))));
    addrs
}

/// eigenwallet's `swap::network::transport::authenticate_and_multiplex`. Its time limit is
/// [`SlotLimited`]'s, which starts when the dial gets its slot, so none is added here.
fn authenticate_and_multiplex<T>(transport: Boxed<T>, identity: &identity::Keypair) -> Result<Boxed<(PeerId, StreamMuxerBox)>>
where
    T: futures::AsyncRead + futures::AsyncWrite + Unpin + Send + 'static,
{
    let mut multiplex = yamux::Config::default();
    multiplex.set_max_num_streams(MAX_NUM_STREAMS);
    Ok(transport
        .upgrade(Version::V1)
        .authenticate(noise::Config::new(identity)?)
        .multiplex(multiplex)
        .map(|(peer, muxer), _| (peer, StreamMuxerBox::new(muxer)))
        .boxed())
}

/// One `list_swaps` entry. `past` marks a swap recorded under an earlier identity: it can only be
/// shown, as no engine holds its database for writing. `dataDir` is the directory whose database
/// the entry was read from: a directory is only known to have finished swaps when its database was
/// read, so one that could not be read has no entries and keeps its seed.
async fn swap_entry(
    db: &(dyn Database + Send + Sync),
    peer_id: PeerId,
    swap_id: Uuid,
    state: &BobState,
    running: bool,
    past: bool,
    data_dir: &std::path::Path,
) -> Value {
    json!({
        "swapId": swap_id,
        "peerId": peer_id.to_string(),
        "state": state.to_string(),
        "complete": bob::is_swap_complete(state),
        "running": running,
        "past": past,
        "dataDir": data_dir.display().to_string(),
        "startedAt": db.get_swap_start_date(swap_id).await.ok(),
    })
}

/// Reads the swaps in earlier identities' databases. A directory that cannot be read is skipped:
/// the list is for showing, and the current swaps must not depend on it.
async fn read_past_swaps(dirs: &[PathBuf], current: &std::path::Path) -> Vec<Value> {
    let mut swaps = Vec::new();
    for dir in dirs {
        let sqlite = dir.join("sqlite");
        // open_db creates a missing database, so only open one that exists
        if dir == current || !sqlite.exists() {
            continue;
        }
        let db = match open_db(&sqlite, AccessMode::ReadOnly, None).await {
            Ok(db) => db,
            Err(e) => {
                tracing::warn!(dir = %dir.display(), "Could not read past swaps: {e:#}");
                continue;
            }
        };
        match db.all().await {
            Ok(all) => {
                for (peer_id, swap_id, state) in all {
                    let State::Bob(bob_state) = state else { continue };
                    swaps.push(swap_entry(db.as_ref(), peer_id, swap_id, &bob_state, false, true, dir).await);
                }
            }
            Err(e) => tracing::warn!(dir = %dir.display(), "Could not read past swaps: {e:#}"),
        }
    }
    swaps
}

/// True when an Electrum URL (`tcp://host:port`, `ssl://host:port`) names a machine on the user's own
/// network or this computer: `localhost`, a `.local` name, or a loopback, private or link-local address.
/// Onion and ordinary internet hosts are not local.
pub fn is_local_server(url: &str) -> bool {
    use std::net::IpAddr;

    let rest = url.split_once("://").map_or(url, |(_, rest)| rest);
    let authority = rest.split(['/', '?']).next().unwrap_or(rest);
    let authority = authority.rsplit_once('@').map_or(authority, |(_, host)| host);
    let host = match authority.strip_prefix('[') {
        // [::1]:50001
        Some(bracketed) => bracketed.split(']').next().unwrap_or(bracketed),
        None => authority.rsplit_once(':').map_or(authority, |(host, _)| host),
    }
    .to_ascii_lowercase();

    if host == "localhost" || host.ends_with(".local") || host.ends_with(".localhost") {
        return true;
    }
    match host.parse::<IpAddr>() {
        Ok(IpAddr::V4(ip)) => ip.is_loopback() || ip.is_private() || ip.is_link_local(),
        Ok(IpAddr::V6(ip)) => {
            let first = ip.segments()[0];
            ip.is_loopback() || (first & 0xfe00) == 0xfc00 || (first & 0xffc0) == 0xfe80
        }
        Err(_) => false,
    }
}

/// The Monero wallet the engine keeps open, in its identity's monero folder
const MAIN_WALLET: &str = "main";

/// Waits, up to RELEASE_WAIT, until the Monero wallet's keys file is free. The Monero wallet code locks that file while the wallet is
/// open, and refuses to open a wallet whose file is locked; a stop waits for the old engine's wallet to close (`Engine::shut_down`), so
/// this only waits for what that could not: another copy of Ashigaru with the wallet open, or an old engine still finishing a call.
/// The lock taken here to look is the Monero code's own kind (flock, or LockFileEx on Windows), and it is let go at once.
async fn wait_until_wallet_free(keys: &Path) -> Result<()> {
    if !keys.exists() {
        return Ok(());
    }
    let deadline = Instant::now() + RELEASE_WAIT;
    loop {
        if wallet_file_free(keys)? {
            return Ok(());
        }
        if Instant::now() >= deadline {
            bail!(
                "The swap engine's Monero wallet is still open in another program, most likely another copy of Ashigaru. Close any other \
                 copy of Ashigaru, or quit and reopen Ashigaru, then try again. ({} is in use)",
                keys.display()
            );
        }
        tokio::time::sleep(RELEASE_POLL).await;
    }
}

/// Whether nothing holds the wallet's lock now
fn wallet_file_free(keys: &Path) -> Result<bool> {
    let file = match std::fs::File::open(keys) {
        Ok(file) => file,
        // On Windows the Monero code opens the file for itself alone, so while it is open, opening it again is a sharing violation
        Err(e) if cfg!(windows) && e.raw_os_error() == Some(32) => return Ok(false),
        Err(e) => return Err(e).with_context(|| format!("Could not read the Monero wallet file {}", keys.display())),
    };
    match file.try_lock() {
        Ok(()) => Ok(true),
        Err(std::fs::TryLockError::WouldBlock) => Ok(false),
        Err(std::fs::TryLockError::Error(e)) => {
            // Locks not supported here (some network drives): nothing to wait for, and the Monero code decides for itself
            tracing::debug!(error = %e, "Could not check the Monero wallet's lock");
            Ok(true)
        }
    }
}

#[cfg(test)]
mod electrum_certificate_tests {
    use super::{SwapConfig, pinned_certificates};

    #[test]
    fn the_wallets_pinned_certificates_are_read_by_host() {
        let config: SwapConfig = serde_json::from_str(
            r#"{"electrumUrls":["ssl://192.168.1.20:50002"],"moneroNodes":["a.onion:18081"],"electrumCertificates":{"192.168.1.20":"3082010a"}}"#,
        )
        .unwrap();
        let pinned = pinned_certificates(&config.electrum_certificates).unwrap();
        assert_eq!(pinned.get("192.168.1.20"), Some(&vec![0x30, 0x82, 0x01, 0x0a]));
    }

    #[test]
    fn a_config_without_certificates_still_reads() {
        // Ashigaru before pinning sent none
        let config: SwapConfig =
            serde_json::from_str(r#"{"electrumUrls":["ssl://x.onion:50002"],"moneroNodes":["a.onion:18081"]}"#).unwrap();
        assert!(pinned_certificates(&config.electrum_certificates).unwrap().is_empty());
    }

    #[test]
    fn a_certificate_that_is_not_hex_is_refused_by_name() {
        let mut certificates = std::collections::HashMap::new();
        certificates.insert("Node.Local".to_string(), "not hex".to_string());
        let error = pinned_certificates(&certificates).unwrap_err();
        assert!(format!("{error:#}").contains("Node.Local"), "{error:#}");
        certificates.insert("Node.Local".to_string(), "00ff".to_string());
        assert!(pinned_certificates(&certificates).unwrap().contains_key("node.local"), "host names are matched in lower case");
    }
}

#[cfg(test)]
mod local_server_tests {
    use super::is_local_server;

    #[test]
    fn servers_on_the_users_own_network_are_local() {
        for url in [
            "tcp://127.0.0.1:50001",
            "ssl://localhost:50002",
            "tcp://192.168.1.20:50001",
            "ssl://10.0.0.5:50002",
            "tcp://172.16.4.2:50001",
            "tcp://[::1]:50001",
            "tcp://[fd12:3456::1]:50001",
            "tcp://169.254.1.9:50001",
            "ssl://dojo.local:50002",
            "tcp://user@192.168.0.2:50001",
            "192.168.1.20:50001",
        ] {
            assert!(is_local_server(url), "{url} is local");
        }
    }

    #[test]
    fn onion_and_internet_servers_are_not_local() {
        for url in [
            "tcp://abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwx.onion:50001",
            "ssl://electrum.blockstream.info:50002",
            "tcp://8.8.8.8:50001",
            "tcp://172.32.0.1:50001",
            "tcp://[2001:db8::1]:50001",
            "ssl://localhost.example.com:50002",
            "",
        ] {
            assert!(!is_local_server(url), "{url} is not local");
        }
    }
}

#[cfg(test)]
mod onion_first_tests {
    use super::onion_first;
    use libp2p::Multiaddr;

    #[test]
    fn onion_addresses_come_first_and_the_rest_keep_their_order() {
        let addrs: Vec<Multiaddr> = [
            "/dns4/maker.example/tcp/9939",
            "/onion3/3xl2zfur4tpebogsrgn3l7l2illzkhwi3755jplmycmn4q77nxsrl6qd:8888",
            "/ip4/203.0.113.7/tcp/9939",
            "/onion3/vww6ybal4bd7szmgncyruucpgfkqahzddi37ktceo3ah7ngmcopnpyyd:9939",
        ]
        .iter()
        .map(|a| a.parse().unwrap())
        .collect();
        let sorted: Vec<String> = onion_first(addrs).iter().map(|a| a.to_string()).collect();
        assert!(sorted[0].starts_with("/onion3/3xl2") && sorted[1].starts_with("/onion3/vww6"));
        assert_eq!(sorted[2], "/dns4/maker.example/tcp/9939");
        assert_eq!(sorted[3], "/ip4/203.0.113.7/tcp/9939");
    }
}

#[cfg(test)]
mod debug_redaction_tests {
    use super::{EngineConfig, StartSwap};

    const SEED: &str = "9f3a6c1e5b7d4a2c8e0f1b3d5a7c9e2f4b6d8a0c1e3f5a7b9d2c4e6f8a0b1c3d";
    const XMR: &str = "4q2Dkq6ozw8yQ3t9g3QygMp3xMYfnw6f2mr16unD8uzXkyQBS7As25AhCje1UdemiPgTYu21LugRY98q6ZvjEKvdgq2mtVY";
    const REFUND: &str = "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq";

    #[test]
    fn the_seed_never_appears_in_the_debug_output_of_the_config() {
        let config: EngineConfig = serde_json::from_value(serde_json::json!({
            "dataDir": "/tmp/swaps/abc",
            "socksHost": "127.0.0.1",
            "socksPort": 9050,
            "seedHex": SEED,
        }))
        .expect("config");
        let shown = format!("{config:?}");
        assert!(!shown.contains(SEED), "{shown}");
        assert!(shown.contains("[redacted]"), "{shown}");
        assert!(shown.contains("9050"), "the rest is still shown: {shown}");
    }

    #[test]
    fn the_addresses_never_appear_in_the_debug_output_of_a_swap_request() {
        let request: StartSwap = serde_json::from_value(serde_json::json!({
            "peerId": "12D3KooWMaker",
            "multiaddr": "/ip4/10.0.0.1/tcp/9939",
            "btcSats": 4998760,
            "txLockFeeSats": 1240,
            "xmrAddress": XMR,
            "refundAddress": REFUND,
            "quotedPriceSats": 33000000,
            "antiSpamDepositRatio": "0.02",
        }))
        .expect("request");
        let shown = format!("{request:?}");
        assert!(!shown.contains(XMR) && !shown.contains(REFUND), "{shown}");
        assert!(shown.contains("btc_sats"), "{shown}");
    }
}

#[cfg(test)]
mod wallet_lock_tests {
    use super::*;

    /// The Monero code holds the keys file as here: opened read-write and locked whole. Another open of it, even in this process, is refused
    fn hold(keys: &Path) -> std::fs::File {
        let file = std::fs::OpenOptions::new().read(true).write(true).open(keys).expect("the keys file to open");
        file.lock().expect("the keys file to lock");
        file
    }

    fn keys_file(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("ashigaru-swap-{name}-{}", std::process::id()));
        std::fs::create_dir_all(&dir).expect("a temporary folder");
        let keys = dir.join("main.keys");
        std::fs::write(&keys, b"keys").expect("the keys file to be written");
        keys
    }

    #[test]
    fn a_held_wallet_is_seen_as_in_use() {
        let keys = keys_file("held");
        assert!(wallet_file_free(&keys).unwrap());
        let holder = hold(&keys);
        assert!(!wallet_file_free(&keys).unwrap());
        drop(holder);
        assert!(wallet_file_free(&keys).unwrap(), "free again once let go");
    }

    #[tokio::test]
    async fn a_start_waits_for_the_old_wallet_to_close() {
        let keys = keys_file("wait");
        let holder = hold(&keys);
        let closing = std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(500));
            drop(holder);
        });
        let started = Instant::now();
        wait_until_wallet_free(&keys).await.unwrap();
        assert!(started.elapsed() >= Duration::from_millis(400));
        closing.join().unwrap();
    }

    #[tokio::test]
    async fn no_wallet_yet_needs_no_wait() {
        let keys = keys_file("none").with_file_name("absent.keys");
        wait_until_wallet_free(&keys).await.unwrap();
    }
}

#[cfg(test)]
mod reserve_check_tests {
    use super::*;
    use swap::network::quote::ReserveProofWithAddress;

    const ADDRESS: &str = "44Ato7HveWidJYUAVw5QffEcEtSH1DwzSP3FPPkHxNAS4LX9CqgucphTisH978FLHE34YNEx7FcbBfQLQUU8m3NUC4VqsRa";

    fn offer(peer_id: PeerId, proof: &str) -> QuoteWithAddress {
        QuoteWithAddress {
            multiaddr: "/ip4/203.0.113.7/tcp/9939".parse().unwrap(),
            peer_id,
            quote: BidQuote {
                reserve_proof: Some(ReserveProofWithAddress {
                    address: swap::monero::Address::from_str_with_unchecked_network(ADDRESS).unwrap(),
                    proof: proof.to_string(),
                    message: peer_id.to_string(),
                }),
                ..BidQuote::ZERO
            },
            version: None,
        }
    }

    #[test]
    fn the_check_uses_the_chosen_makers_proof_and_the_price_the_user_saw() {
        let (chosen, other) = (PeerId::random(), PeerId::random());
        let quotes = [offer(other, "other"), offer(chosen, "chosen")];
        let quote = chosen_quote(&quotes, chosen, 330_000);
        assert_eq!(quote.price.to_sat(), 330_000);
        assert_eq!(quote.reserve_proof.unwrap().proof, "chosen");
    }

    #[test]
    fn a_maker_no_longer_listed_has_no_proof() {
        let quotes = [offer(PeerId::random(), "other")];
        assert!(chosen_quote(&quotes, PeerId::random(), 330_000).reserve_proof.is_none());
    }
}
