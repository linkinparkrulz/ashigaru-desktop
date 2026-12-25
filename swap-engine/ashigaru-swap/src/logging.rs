//! Forwards the engine's own log to Ashigaru.
//!
//! eigenwallet reports what it is doing, and above all why a swap stopped, through `tracing`. With
//! no subscriber installed all of that is lost, which leaves a stalled swap unexplained. This layer
//! passes the useful part - INFO and above from the swap's own crates - to Ashigaru as `log`
//! notifications, where it lands in the swap log and Ashigaru's log file. Routine chatter, marked
//! `quiet`, goes to the log file only.

use std::collections::HashMap;
use std::fmt::Write as _;
use std::sync::{Mutex, Once};
use std::time::{Duration, Instant};

use serde_json::json;
use tracing::field::{Field, Visit};
use tracing::span::{Attributes, Id};
use tracing::{Event, Level, Subscriber};
use tracing_subscriber::layer::{Context, Layer, SubscriberExt};
use tracing_subscriber::registry::LookupSpan;

use crate::bridge;

/// The crates whose messages are worth showing: the swap protocol, its wallets and our own
const TARGETS: &[&str] = &["swap", "monero", "bitcoin_wallet", "electrum", "ashigaru_swap"];

pub fn install() {
    static INSTALL: Once = Once::new();
    INSTALL.call_once(|| {
        let subscriber = tracing_subscriber::registry().with(Forward);
        // Fails only when the host process already installed one; then its log is used instead
        let _ = tracing::subscriber::set_global_default(subscriber);
    });
}

/// Lines that matter only when digging into a problem: wallet2's own log, the coming and going of
/// maker connections, dozens of which time out over Tor in normal use, and the fee floor note the
/// Bitcoin wallet repeats for every estimate while fees are low, and rendezvous retries. The reserve check's own
/// lines carry the swap's amount, which must stay out of the swap log because users share it: the log file redacts
/// amounts, and the swap's progress and its error say how the check went.
pub fn quiet(target: &str, message: &str) -> bool {
    target.starts_with("monero_cpp")
        || target == "swap::cli::reserve_proof"
        || [
            "Connected to peer",
            "Lost connection to peer",
            "Outgoing connection error to peer",
            "Recommended fee rate is below the absolute minimum relay fee",
            "Failed to discover peers at rendezvous node",
        ]
            .iter()
            .any(|prefix| message.starts_with(prefix))
}

/// eigenwallet logs every failed dial to every maker, with libp2p's full error for each of its
/// addresses: over Tor that is hundreds of long lines an hour for makers that are simply offline.
/// Per peer, the first failure is kept, then at most one line per [`CONNECTION_ERROR_WINDOW`] that
/// says how many it stands for. The error text is cut short; the count says the rest.
const CONNECTION_ERROR: &str = "Outgoing connection error to peer";
const CONNECTION_ERROR_WINDOW: Duration = Duration::from_secs(10 * 60);
/// How much of the end of the error text is kept: libp2p nests the innermost cause (the kind of
/// failure) at the end, after every address it tried, so the tail says why and the head does not
const CONNECTION_ERROR_TAIL_CHARS: usize = 200;

/// Most peers the digest remembers. Makers come and go (and rendezvous points hand out new ones), so without a cap the map grew for as
/// long as the engine ran. Past it, peers whose window has passed go first (they would be let through anyway), then the longest quiet.
const MAX_DIGEST_PEERS: usize = 512;

#[derive(Default)]
struct ConnectionErrorDigest {
    /// Per peer: when its last line was let through, and how many failures were held back since
    peers: HashMap<String, (Instant, u32)>,
}

impl ConnectionErrorDigest {
    /// None to hold this failure back; otherwise how many earlier ones were held back since the last line
    fn admit(&mut self, peer: &str, now: Instant) -> Option<u32> {
        match self.peers.get_mut(peer) {
            Some((last, held)) if now.duration_since(*last) < CONNECTION_ERROR_WINDOW => {
                *held += 1;
                None
            }
            Some((last, held)) => {
                let earlier = *held;
                *last = now;
                *held = 0;
                Some(earlier)
            }
            None => {
                if self.peers.len() >= MAX_DIGEST_PEERS {
                    self.make_room(now);
                }
                self.peers.insert(peer.to_string(), (now, 0));
                Some(0)
            }
        }
    }
}

impl ConnectionErrorDigest {
    fn make_room(&mut self, now: Instant) {
        self.peers.retain(|_, (last, _)| now.duration_since(*last) < CONNECTION_ERROR_WINDOW);
        while self.peers.len() >= MAX_DIGEST_PEERS {
            let Some(oldest) = self.peers.iter().min_by_key(|(_, (last, _))| *last).map(|(peer, _)| peer.clone()) else {
                break;
            };
            self.peers.remove(&oldest);
        }
    }
}

/// The value of `name=` in a line's fields, up to the next space
fn field<'a>(fields: &'a str, name: &str) -> Option<&'a str> {
    let start = fields.find(&format!(" {name}="))? + name.len() + 2;
    fields[start..].split(' ').next()
}

/// The line to log for a failed dial, or None to hold it back: see [`CONNECTION_ERROR_WINDOW`]
fn digest_connection_error(digest: &mut ConnectionErrorDigest, text: &str, fields: &str, now: Instant) -> Option<String> {
    let peer = field(fields, "peer_id").unwrap_or("unknown");
    let earlier = digest.admit(peer, now)?;
    let mut line = format!("{CONNECTION_ERROR} peer_id={peer} addresses={}", address_kinds(text));
    let count = text.chars().count();
    let tail: String = text.chars().skip(count.saturating_sub(CONNECTION_ERROR_TAIL_CHARS)).collect();
    let _ = write!(line, " error={}{tail}", if count > CONNECTION_ERROR_TAIL_CHARS { "…" } else { "" });
    if earlier > 0 {
        let _ = write!(line, " ({earlier} more failures to this peer since the last such line)");
    }
    Some(line)
}

/// Which kinds of address a failed dial tried, from the multiaddrs in its error: "onion", "dns", "ip",
/// with a count when there were several of a kind, or "unknown"
fn address_kinds(text: &str) -> String {
    let count = |marker: &str| text.matches(marker).count();
    let kinds = [
        ("onion", count("/onion3/")),
        ("dns", count("/dns/") + count("/dns4/") + count("/dns6/")),
        ("ip", count("/ip4/") + count("/ip6/")),
    ];
    let named: Vec<String> = kinds
        .iter()
        .filter(|(_, n)| *n > 0)
        .map(|(kind, n)| if *n == 1 { kind.to_string() } else { format!("{n} {kind}") })
        .collect();
    if named.is_empty() { "unknown".to_string() } else { named.join(",") }
}

static CONNECTION_ERRORS: Mutex<Option<ConnectionErrorDigest>> = Mutex::new(None);

pub fn wanted(level: &Level, target: &str) -> bool {
    // In tracing, more verbose levels compare greater: keep INFO, WARN and ERROR
    *level <= Level::INFO && TARGETS.iter().any(|prefix| target.starts_with(prefix))
}

struct Forward;

/// A span's fields as text. eigenwallet names the maker in spans (`swap_setup{peer=..}`), not in
/// the events inside them, so they are kept to say which maker an error came from.
struct SpanFields(String);

impl<S: Subscriber + for<'a> LookupSpan<'a>> Layer<S> for Forward {
    fn on_new_span(&self, attrs: &Attributes<'_>, id: &Id, ctx: Context<'_, S>) {
        record_span_fields(attrs, id, &ctx);
    }

    fn on_event(&self, event: &Event<'_>, ctx: Context<'_, S>) {
        let metadata = event.metadata();
        if !wanted(metadata.level(), metadata.target()) {
            return;
        }
        let message = compose(event, &ctx);
        let mut text = message.text();
        if message.message.starts_with(CONNECTION_ERROR) {
            let Ok(mut digest) = CONNECTION_ERRORS.lock() else { return };
            match digest_connection_error(digest.get_or_insert_with(Default::default), &text, &message.fields, Instant::now()) {
                Some(line) => text = line,
                None => return,
            }
        }
        bridge::notify(
            "log",
            &json!({
                "level": metadata.level().as_str(),
                "target": metadata.target(),
                "message": text,
                "quiet": quiet(metadata.target(), &message.message),
            }),
        );
    }
}

/// Keeps a new span's fields, for `compose` to add to the events inside it
fn record_span_fields<S: Subscriber + for<'a> LookupSpan<'a>>(attrs: &Attributes<'_>, id: &Id, ctx: &Context<'_, S>) {
    let mut fields = Message::default();
    attrs.record(&mut fields);
    if let Some(span) = ctx.span(id) {
        span.extensions_mut().insert(SpanFields(fields.text()));
    }
}

/// The event's message and fields, then the fields of the spans it happened in
fn compose<S: Subscriber + for<'a> LookupSpan<'a>>(event: &Event<'_>, ctx: &Context<'_, S>) -> Message {
    let mut message = Message::default();
    event.record(&mut message);
    if let Some(scope) = ctx.event_scope(event) {
        for span in scope.from_root() {
            if let Some(SpanFields(fields)) = span.extensions().get::<SpanFields>()
                && !fields.is_empty()
            {
                let _ = write!(message.fields, " {fields}");
            }
        }
    }
    message
}

/// The event's message followed by its other fields as `name=value`
#[derive(Default)]
struct Message {
    message: String,
    fields: String,
}

impl Message {
    fn text(&self) -> String {
        if self.fields.is_empty() {
            self.message.clone()
        } else if self.message.is_empty() {
            self.fields.trim_start().to_string()
        } else {
            format!("{}{}", self.message, self.fields)
        }
    }
}

impl Visit for Message {
    fn record_debug(&mut self, field: &Field, value: &dyn std::fmt::Debug) {
        if field.name() == "message" {
            let _ = write!(self.message, "{value:?}");
        } else {
            let _ = write!(self.fields, " {}={:?}", field.name(), value);
        }
    }

    fn record_str(&mut self, field: &Field, value: &str) {
        if field.name() == "message" {
            self.message.push_str(value);
        } else {
            let _ = write!(self.fields, " {}={}", field.name(), value);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_swap_info_and_above_only() {
        assert!(wanted(&Level::INFO, "swap::protocol::bob::swap"));
        assert!(wanted(&Level::ERROR, "ashigaru_swap::engine"));
        assert!(wanted(&Level::WARN, "monero_wallet::wallets"));
        assert!(!wanted(&Level::DEBUG, "swap::protocol::bob::swap"));
        assert!(!wanted(&Level::INFO, "libp2p_swarm"));
        assert!(!wanted(&Level::INFO, "hyper::client"));
    }

    #[test]
    fn span_fields_name_the_maker() {
        use std::sync::{Arc, Mutex};
        use tracing_subscriber::layer::SubscriberExt;

        // Does what Forward does, but collects the lines instead of sending them to Ashigaru:
        // bridge's own tests listen on the callback at the same time
        struct Capture(Arc<Mutex<Vec<String>>>);
        impl<S: Subscriber + for<'a> LookupSpan<'a>> Layer<S> for Capture {
            fn on_new_span(&self, attrs: &Attributes<'_>, id: &Id, ctx: Context<'_, S>) {
                record_span_fields(attrs, id, &ctx);
            }

            fn on_event(&self, event: &Event<'_>, ctx: Context<'_, S>) {
                self.0.lock().unwrap().push(compose(event, &ctx).text());
            }
        }

        let lines = Arc::new(Mutex::new(Vec::new()));
        let subscriber = tracing_subscriber::registry().with(Capture(lines.clone()));
        tracing::subscriber::with_default(subscriber, || {
            let span = tracing::info_span!("swap_setup", peer = "12D3KooWmaker");
            let _entered = span.enter();
            tracing::warn!(error = "closed", "Swap setup failed");
        });
        assert_eq!(lines.lock().unwrap().as_slice(), ["Swap setup failed error=closed peer=12D3KooWmaker"]);
    }

    #[test]
    fn connection_errors_are_digested_per_peer() {
        let mut digest = ConnectionErrorDigest::default();
        let t0 = Instant::now();
        let fields = " peer_id=12D3KooWA connection_id=7 error=Transport([..])";
        let text = format!("{CONNECTION_ERROR}{fields}");
        // The first failure to a peer is kept, the next ones in the window are held back
        let first = digest_connection_error(&mut digest, &text, fields, t0).unwrap();
        assert!(first.starts_with("Outgoing connection error to peer peer_id=12D3KooWA addresses=unknown error=Outgoing"), "{first}");
        assert_eq!(digest_connection_error(&mut digest, &text, fields, t0 + Duration::from_secs(20)), None);
        assert_eq!(digest_connection_error(&mut digest, &text, fields, t0 + Duration::from_secs(40)), None);
        // Another peer has its own count
        let other = " peer_id=12D3KooWB connection_id=8 error=x";
        assert!(digest_connection_error(&mut digest, &format!("{CONNECTION_ERROR}{other}"), other, t0 + Duration::from_secs(41)).is_some());
        // After the window, one line says how many it stands for
        let line = digest_connection_error(&mut digest, &text, fields, t0 + CONNECTION_ERROR_WINDOW).unwrap();
        assert!(line.ends_with("(2 more failures to this peer since the last such line)"), "{line}");
    }

    #[test]
    fn the_digest_remembers_a_bounded_number_of_peers() {
        let mut digest = ConnectionErrorDigest::default();
        let t0 = Instant::now();
        for n in 0..MAX_DIGEST_PEERS * 3 {
            digest.admit(&format!("peer{n}"), t0 + Duration::from_millis(n as u64));
        }
        assert!(digest.peers.len() <= MAX_DIGEST_PEERS);
        // The most recent peer is still held back within its window
        let last = format!("peer{}", MAX_DIGEST_PEERS * 3 - 1);
        assert_eq!(digest.admit(&last, t0 + Duration::from_secs(1)), None);
        // Once every window has passed, the stale peers make room before anyone recent is dropped
        let later = t0 + CONNECTION_ERROR_WINDOW + Duration::from_secs(60);
        digest.admit("fresh", later);
        assert_eq!(digest.peers.len(), 1);
    }

    #[test]
    fn a_long_connection_error_keeps_the_peer_the_address_kinds_and_the_innermost_cause() {
        let mut digest = ConnectionErrorDigest::default();
        let error = format!(
            "Transport([(/onion3/3xl2zfur4tpebogsrgn3l7l2illzkhwi3755jplmycmn4q77nxsrl6qd:9939, {}), (/dns4/maker.example/tcp/9939, x), (/ip4/203.0.113.7/tcp/9939, x)]) Custom {{ kind: TimedOut, error: \"connection not set up within 60 s of its turn\" }}",
            "x".repeat(2000)
        );
        let fields = format!(" peer_id=12D3KooWC connection_id=3 error={error}");
        let text = format!("{CONNECTION_ERROR}{fields}");
        let line = digest_connection_error(&mut digest, &text, &fields, Instant::now()).unwrap();
        assert!(line.starts_with("Outgoing connection error to peer peer_id=12D3KooWC addresses=onion,dns,ip error=…"), "{line}");
        assert!(line.ends_with("kind: TimedOut, error: \"connection not set up within 60 s of its turn\" }"), "{line}");
        assert!(line.chars().count() < 400, "{}", line.chars().count());
        assert_eq!(address_kinds("(/onion3/a:1) (/onion3/b:2) (/ip4/1.2.3.4/tcp/1)"), "2 onion,ip");
        assert_eq!(address_kinds("no addresses"), "unknown");
    }

    #[test]
    fn marks_routine_chatter_quiet() {
        assert!(quiet("monero_cpp", "Generating SSL certificate"));
        assert!(quiet("swap::cli::event_loop", "Outgoing connection error to peer"));
        assert!(quiet("swap::cli::event_loop", "Connected to peer"));
        assert!(quiet("swap_p2p::protocols::rendezvous", "Failed to discover peers at rendezvous node, scheduling retry"));
        assert!(quiet("bitcoin_wallet", "Recommended fee rate is below the absolute minimum relay fee. Falling back to: 1000 sats"));
        assert!(quiet("swap::cli::reserve_proof", "The reserve of the maker does not cover the swap"));
        assert!(!quiet("swap::protocol::bob::swap", "Checking Monero node connectivity"));
    }
}
