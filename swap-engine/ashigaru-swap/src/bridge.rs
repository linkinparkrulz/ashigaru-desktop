//! Calls from the engine into Ashigaru.
//!
//! Ashigaru registers one C callback. The engine calls it with a request id, a kind and a JSON
//! payload; Ashigaru handles it on its own thread and answers later through `as_respond` with the
//! same id. Nothing blocks on the Java side, and no memory crosses the boundary in either direction
//! beyond the call itself. A request that is not answered in time fails, and every caller treats a
//! failure as "no": no funding, no signature, no approval.

use std::collections::HashMap;
use std::ffi::{CString, c_char};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::mpsc::{self, RecvTimeoutError, SyncSender, TrySendError};
use std::sync::{Mutex, MutexGuard, OnceLock};
use std::time::Duration;

use anyhow::{Context, Result, anyhow, bail};
use serde_json::{Value, json};
use tokio::sync::oneshot;

/// `request_id`, `kind`, `payload_json`. Both strings are only valid for the duration of the call.
pub type RequestCallback = extern "C" fn(u64, *const c_char, *const c_char);

/// Notifications waiting for the forwarder thread. Log lines beyond it are dropped (and counted); swap events wait for room.
const NOTIFY_QUEUE: usize = 1024;

/// Where an answer goes: an `ask` awaiting it, or an `ask_blocking` waiting on its thread
enum Reply {
    Async(oneshot::Sender<Result<Value, String>>),
    Blocking(SyncSender<Result<Value, String>>),
}

impl Reply {
    fn send(self, result: Result<Value, String>) {
        match self {
            Reply::Async(sender) => {
                let _ = sender.send(result);
            }
            Reply::Blocking(sender) => {
                let _ = sender.try_send(result);
            }
        }
    }
}

struct Notification {
    kind: CString,
    payload: CString,
}

struct Bridge {
    callback: Mutex<Option<RequestCallback>>,
    pending: Mutex<HashMap<u64, Reply>>,
    next_id: AtomicU64,
    notifications: OnceLock<SyncSender<Notification>>,
    /// Log lines dropped because the queue was full, reported with the next line that gets through
    dropped: AtomicU64,
}

fn bridge() -> &'static Bridge {
    static BRIDGE: OnceLock<Bridge> = OnceLock::new();
    BRIDGE.get_or_init(|| Bridge {
        callback: Mutex::new(None),
        pending: Mutex::new(HashMap::new()),
        next_id: AtomicU64::new(1),
        notifications: OnceLock::new(),
        dropped: AtomicU64::new(0),
    })
}

/// The locks guard plain maps and a function pointer, which a panic cannot leave half changed
fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

fn callback() -> Option<RequestCallback> {
    *lock(&bridge().callback)
}

/// Registers Ashigaru's callback, or with None takes it away. Taking it away fails every request still waiting for an answer, as no
/// answer can come.
pub fn set_callback(callback: Option<RequestCallback>) {
    *lock(&bridge().callback) = callback;
    if callback.is_none() {
        // Dropping each reply ends its wait as "dropped"
        lock(&bridge().pending).clear();
    }
}

/// The notification queue, and the one thread that hands its notifications to Ashigaru in the order they were sent. Engine code
/// calls `notify` on its async workers (every log line does); crossing into the JVM there held a worker for as long as Java took.
fn notifications() -> &'static SyncSender<Notification> {
    bridge().notifications.get_or_init(|| {
        let (sender, receiver) = mpsc::sync_channel::<Notification>(NOTIFY_QUEUE);
        std::thread::Builder::new()
            .name("ashigaru-swap-notify".to_string())
            .spawn(move || {
                for notification in receiver {
                    let dropped = bridge().dropped.swap(0, Ordering::Relaxed);
                    if dropped > 0 {
                        let note = json!({
                            "level": "WARN",
                            "target": "ashigaru_swap::bridge",
                            "message": format!("{dropped} engine log lines were dropped: Ashigaru was not keeping up"),
                            "quiet": false,
                        });
                        if let (Ok(kind), Ok(payload)) = (CString::new("log"), CString::new(note.to_string())) {
                            deliver(&Notification { kind, payload });
                        }
                    }
                    deliver(&notification);
                }
            })
            .expect("the notification thread to start");
        sender
    })
}

fn deliver(notification: &Notification) {
    if let Some(callback) = callback() {
        callback(0, notification.kind.as_ptr(), notification.payload.as_ptr());
    }
}

/// Fire-and-forget notification, e.g. a swap progress event. Queued for the forwarder thread: a log line is dropped when the queue is
/// full, any other notification (a swap's progress or outcome) waits for room.
pub fn notify(kind: &str, payload: &Value) {
    if callback().is_none() {
        return;
    }
    let (Ok(kind_c), Ok(payload)) = (CString::new(kind), CString::new(payload.to_string())) else {
        return;
    };
    let notification = Notification { kind: kind_c, payload };
    if kind == "log" {
        if let Err(TrySendError::Full(_)) = notifications().try_send(notification) {
            bridge().dropped.fetch_add(1, Ordering::Relaxed);
        }
    } else {
        let _ = notifications().send(notification);
    }
}

/// A request waiting for its answer. Dropping it (an answer, a timeout, an error, or the asking task being cancelled) removes it, so
/// no path leaves an entry behind.
struct Pending(u64);

impl Pending {
    fn register(reply: Reply) -> Self {
        let id = bridge().next_id.fetch_add(1, Ordering::Relaxed);
        lock(&bridge().pending).insert(id, reply);
        Pending(id)
    }
}

impl Drop for Pending {
    fn drop(&mut self) {
        lock(&bridge().pending).remove(&self.0);
    }
}

fn outcome(kind: &str, answer: Result<Value, String>) -> Result<Value> {
    answer.map_err(|message| anyhow!("Ashigaru declined {kind}: {message}"))
}

/// Asks Ashigaru for something and waits for its answer.
pub async fn ask(kind: &str, payload: Value, timeout: Duration) -> Result<Value> {
    let callback = callback().context("Ashigaru has not registered its callback")?;
    let kind_c = CString::new(kind)?;
    let payload_c = CString::new(payload.to_string())?;
    let (sender, receiver) = oneshot::channel();
    let pending = Pending::register(Reply::Async(sender));
    let id = pending.0;

    // The callback only queues the request on the Java side, but it still crosses into the JVM, so
    // keep it off the async worker threads.
    tokio::task::spawn_blocking(move || callback(id, kind_c.as_ptr(), payload_c.as_ptr()))
        .await
        .context("Callback into Ashigaru failed")?;

    let answer = tokio::time::timeout(timeout, receiver).await;
    drop(pending);
    match answer {
        Ok(Ok(answer)) => outcome(kind, answer),
        Ok(Err(_)) => bail!("Ashigaru dropped the {kind} request"),
        Err(_) => bail!("Ashigaru did not answer the {kind} request in time"),
    }
}

/// `ask` for code that cannot await: calls into Ashigaru on this thread and waits on it, needing nothing from the async runtime (no
/// worker, no blocking-pool thread, no timer). Call it only where blocking is allowed: a plain thread, or inside `block_in_place`.
pub fn ask_blocking(kind: &str, payload: Value, timeout: Duration) -> Result<Value> {
    let callback = callback().context("Ashigaru has not registered its callback")?;
    let kind_c = CString::new(kind)?;
    let payload_c = CString::new(payload.to_string())?;
    let (sender, receiver) = mpsc::sync_channel(1);
    let pending = Pending::register(Reply::Blocking(sender));
    callback(pending.0, kind_c.as_ptr(), payload_c.as_ptr());

    let answer = receiver.recv_timeout(timeout);
    drop(pending);
    match answer {
        Ok(answer) => outcome(kind, answer),
        Err(RecvTimeoutError::Disconnected) => bail!("Ashigaru dropped the {kind} request"),
        Err(RecvTimeoutError::Timeout) => bail!("Ashigaru did not answer the {kind} request in time"),
    }
}

/// Delivers Ashigaru's answer: `{"ok": value}` or `{"error": message}`.
pub fn respond(id: u64, answer: &str) -> Result<()> {
    let body: Value = serde_json::from_str(answer).context("Answer is not JSON")?;
    let result = match (body.get("ok"), body.get("error")) {
        (_, Some(error)) => Err(error.as_str().unwrap_or("declined").to_string()),
        (Some(value), None) => Ok(value.clone()),
        (None, None) => Err("empty answer".to_string()),
    };
    let reply = lock(&bridge().pending)
        .remove(&id)
        .context("No such request, or it already timed out")?;
    reply.send(result);
    Ok(())
}

#[cfg(test)]
fn pending_count() -> usize {
    lock(&bridge().pending).len()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::ffi::CStr;
    use std::sync::mpsc;

    static REQUESTS: Mutex<Option<mpsc::Sender<(u64, String, String)>>> = Mutex::new(None);

    extern "C" fn record(id: u64, kind: *const c_char, payload: *const c_char) {
        // SAFETY: the bridge passes valid NUL-terminated strings for the duration of the call
        let (kind, payload) = unsafe {
            (
                CStr::from_ptr(kind).to_str().unwrap().to_owned(),
                CStr::from_ptr(payload).to_str().unwrap().to_owned(),
            )
        };
        if let Some(sender) = REQUESTS.lock().unwrap().as_ref() {
            let _ = sender.send((id, kind, payload));
        }
    }

    /// One test, so the process-wide callback is not shared between tests running in parallel
    #[tokio::test(flavor = "multi_thread")]
    async fn requests_are_answered_declined_or_time_out() {
        let (sender, receiver) = mpsc::channel();
        *REQUESTS.lock().unwrap() = Some(sender);
        set_callback(Some(record));
        // Notifications go through their own queue, so a later request can overtake them: the test waits for them before asking again
        let (notified, all_notified) = mpsc::channel();

        // Answered from another thread, as Ashigaru does
        let answerer = std::thread::spawn(move || {
            let (id, kind, payload) = receiver.recv().unwrap();
            assert_eq!(kind, "fee_rate");
            assert_eq!(payload, "{\"x\":1}");
            respond(id, r#"{"ok":{"satPerVb":7}}"#).unwrap();

            let (id, kind, _) = receiver.recv().unwrap();
            assert_eq!(kind, "sign");
            respond(id, r#"{"error":"user cancelled"}"#).unwrap();

            // The third request is never answered
            let (late_id, _, _) = receiver.recv().unwrap();

            // A blocking ask, answered the same way
            let (id, kind, _) = receiver.recv().unwrap();
            assert_eq!(kind, "prove");
            respond(id, r#"{"ok":[1,2]}"#).unwrap();

            // Notifications arrive with id 0, in the order they were sent
            let mut seen = Vec::new();
            while seen.len() < 50 {
                let (id, kind, payload) = receiver.recv().unwrap();
                assert_eq!(id, 0);
                assert_eq!(kind, "progress");
                seen.push(payload);
            }
            let expected: Vec<String> = (0..50).map(|n| format!("{{\"n\":{n}}}")).collect();
            assert_eq!(seen, expected);
            notified.send(()).unwrap();

            // Taken away while a request waits: the request learns at once
            let (_, kind, _) = receiver.recv().unwrap();
            assert_eq!(kind, "approve");
            set_callback(None);
            late_id
        });

        let answer = ask("fee_rate", serde_json::json!({"x": 1}), Duration::from_secs(5)).await.unwrap();
        assert_eq!(answer["satPerVb"], 7);

        let declined = ask("sign", serde_json::json!({}), Duration::from_secs(5)).await;
        assert!(declined.unwrap_err().to_string().contains("user cancelled"));

        let unanswered = ask("approve", serde_json::json!({}), Duration::from_millis(200)).await;
        assert!(unanswered.unwrap_err().to_string().contains("in time"));
        assert_eq!(pending_count(), 0, "a timed out request leaves nothing behind");

        // A request that cannot be sent leaves nothing behind either
        assert!(ask("bad\0kind", serde_json::json!({}), Duration::from_secs(5)).await.is_err());
        assert_eq!(pending_count(), 0);

        let proofs = tokio::task::block_in_place(|| ask_blocking("prove", serde_json::json!({}), Duration::from_secs(5))).unwrap();
        assert_eq!(proofs, serde_json::json!([1, 2]));

        for n in 0..50 {
            notify("progress", &serde_json::json!({ "n": n }));
        }
        tokio::task::block_in_place(|| all_notified.recv_timeout(Duration::from_secs(10))).unwrap();

        let dropped = ask("approve", serde_json::json!({}), Duration::from_secs(30)).await;
        assert!(dropped.unwrap_err().to_string().contains("dropped"));
        assert_eq!(pending_count(), 0);

        // A late answer after the timeout is refused rather than delivered to anyone
        let late_id = answerer.join().unwrap();
        assert!(respond(late_id, r#"{"ok":true}"#).is_err());

        // A cancelled ask (its swap task aborted) removes its entry too. Nothing listens any more, so record must not send
        *REQUESTS.lock().unwrap() = None;
        set_callback(Some(record));
        let cancelled = tokio::spawn(async { ask("sign", serde_json::json!({}), Duration::from_secs(60)).await });
        while pending_count() == 0 {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        cancelled.abort();
        let _ = cancelled.await;
        assert_eq!(pending_count(), 0);
        set_callback(None);
    }
}
