//! C interface Ashigaru Desktop loads through JNA.
//!
//! Every call takes and returns UTF-8 JSON. A result is either `{"ok": <value>}` or
//! `{"error": "<message>"}`, and every returned string must be released with `as_free_string`.
//! Panics are caught at this boundary so they surface as errors instead of aborting the JVM.
//!
//! The engine calls back into Ashigaru through the single callback registered with
//! `as_set_callback`; Ashigaru answers each request with `as_respond` (see `bridge`).

mod bridge;
mod engine;
mod events;
mod forward;
mod logging;
mod socks;
mod wallet;

use std::ffi::{CStr, CString, c_char};
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::{Arc, Mutex, OnceLock};

use anyhow::{Context, Result, anyhow};
use serde_json::{Value, json};

use crate::engine::{Engine, EngineConfig, StartSwap};

fn runtime() -> &'static tokio::runtime::Runtime {
    static RUNTIME: OnceLock<tokio::runtime::Runtime> = OnceLock::new();
    RUNTIME.get_or_init(|| {
        logging::install();
        // eigenwallet's binaries do this first thing; without it the Monero RPC client's TLS setup
        // panics. Fails only when the host already installed one, which then serves as well.
        let _ = rustls::crypto::ring::default_provider().install_default();
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .max_blocking_threads(8)
            .enable_all()
            .thread_name("ashigaru-swap")
            .build()
            .expect("tokio runtime to start")
    })
}

static ENGINE: Mutex<Option<Arc<Engine>>> = Mutex::new(None);

/// Starting and stopping the engine take turns. Ashigaru can stop an engine on one thread while it starts the next on another (the
/// Swaps screen closed and opened again quickly): without turns, the new engine opened the Monero wallet while the old one was still
/// closing it, and the Monero code refused it as "opened by another wallet program".
static LIFECYCLE: Mutex<()> = Mutex::new(());

fn engine() -> Result<Arc<Engine>> {
    ENGINE
        .lock()
        .map_err(|_| anyhow!("Engine lock poisoned"))?
        .clone()
        .context("Swap engine is not started")
}

fn respond(result: std::thread::Result<Result<Value>>) -> *mut c_char {
    let body = match result {
        Ok(Ok(value)) => json!({ "ok": value }),
        Ok(Err(e)) => json!({ "error": format!("{e:#}") }),
        Err(panic) => json!({ "error": format!("The swap engine hit an internal error: {}", panic_message(&*panic)) }),
    };
    CString::new(body.to_string())
        .expect("JSON never contains NUL")
        .into_raw()
}

/// The text a panic was raised with, for the error Ashigaru shows
pub(crate) fn panic_message(panic: &(dyn std::any::Any + Send)) -> String {
    panic
        .downcast_ref::<&str>()
        .map(|s| s.to_string())
        .or_else(|| panic.downcast_ref::<String>().cloned())
        .unwrap_or_else(|| "no details".to_string())
}

fn call(f: impl FnOnce() -> Result<Value>) -> *mut c_char {
    respond(catch_unwind(AssertUnwindSafe(f)))
}

fn read_str(ptr: *const c_char) -> Result<String> {
    if ptr.is_null() {
        return Err(anyhow!("Missing argument"));
    }
    // SAFETY: the caller passes a NUL-terminated string that outlives this call
    let s = unsafe { CStr::from_ptr(ptr) };
    Ok(s.to_str().context("Argument is not UTF-8")?.to_owned())
}

/// Registers Ashigaru's request callback. Must be called before `as_init` when swapping. A null callback (None) takes the
/// registered one away and fails every request still waiting for an answer.
#[unsafe(no_mangle)]
pub extern "C" fn as_set_callback(callback: Option<bridge::RequestCallback>) -> *mut c_char {
    call(|| {
        bridge::set_callback(callback);
        Ok(Value::Null)
    })
}

/// Ashigaru's answer to a request made through the callback: `{"ok": ...}` or `{"error": ...}`.
#[unsafe(no_mangle)]
pub extern "C" fn as_respond(request_id: u64, answer_json: *const c_char) -> *mut c_char {
    call(|| {
        bridge::respond(request_id, &read_str(answer_json)?)?;
        Ok(Value::Null)
    })
}

/// Starts the engine. Calling it again replaces a running engine: the old one is stopped first.
#[unsafe(no_mangle)]
pub extern "C" fn as_init(config_json: *const c_char) -> *mut c_char {
    call(|| {
        // The config carries the seed's hex: the copy read here is wiped as soon as it is parsed (EngineConfig wipes its own)
        let mut text = read_str(config_json)?;
        let config: Result<EngineConfig, _> = serde_json::from_str(&text);
        engine::wipe_string(&mut text);
        let config = config.context("Bad engine config")?;
        let _turn = lifecycle_turn();
        stop_engine()?;
        let engine = runtime().block_on(Engine::start(config))?;
        *ENGINE.lock().map_err(|_| anyhow!("Engine lock poisoned"))? = Some(Arc::new(engine));
        Ok(Value::Null)
    })
}

/// Stops the engine, e.g. when swaps are turned off or before it takes a new identity. Unfinished
/// swaps stop where they are and resume from their database when an engine using it starts again.
#[unsafe(no_mangle)]
pub extern "C" fn as_shutdown() -> *mut c_char {
    call(|| {
        let _turn = lifecycle_turn();
        stop_engine()?;
        Ok(Value::Null)
    })
}

/// Waits for the turn to start or stop the engine. The lock guards no data, so a start that panicked while holding it (caught at
/// the boundary) leaves nothing half done for the next turn to see.
fn lifecycle_turn() -> std::sync::MutexGuard<'static, ()> {
    LIFECYCLE.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

/// Stops the running engine, if any, and returns once it has closed its Monero wallet (or given up waiting: see `Engine::shut_down`).
/// Called only with the LIFECYCLE turn held.
fn stop_engine() -> Result<()> {
    let old = ENGINE.lock().map_err(|_| anyhow!("Engine lock poisoned"))?.take();
    if let Some(old) = old {
        runtime().block_on(Engine::shut_down(old));
    }
    Ok(())
}

/// Quotes discovered so far, as eigenwallet's `QuoteWithAddress` list.
#[unsafe(no_mangle)]
pub extern "C" fn as_list_quotes() -> *mut c_char {
    call(|| {
        let engine = engine()?;
        Ok(serde_json::to_value(runtime().block_on(engine.quotes()))?)
    })
}

/// Starts a swap; returns its id. The swap then runs in the background and reports through the
/// callback.
#[unsafe(no_mangle)]
pub extern "C" fn as_start_swap(request_json: *const c_char) -> *mut c_char {
    call(|| {
        let request: StartSwap =
            serde_json::from_str(&read_str(request_json)?).context("Bad swap request")?;
        let engine = engine()?;
        let swap_id = runtime().block_on(engine.start_swap(request))?;
        Ok(json!(swap_id))
    })
}

/// Resumes every unfinished swap; returns their ids.
#[unsafe(no_mangle)]
pub extern "C" fn as_resume_all() -> *mut c_char {
    call(|| {
        let engine = engine()?;
        Ok(json!(runtime().block_on(engine.resume_all())?))
    })
}

#[unsafe(no_mangle)]
pub extern "C" fn as_list_swaps() -> *mut c_char {
    call(|| {
        let engine = engine()?;
        runtime().block_on(engine.list_swaps())
    })
}

/// Refunds a swap whose cancel timelock has expired. Blocks until the refund is published.
#[unsafe(no_mangle)]
pub extern "C" fn as_cancel_refund(swap_id: *const c_char) -> *mut c_char {
    call(|| {
        let swap_id = read_str(swap_id)?.parse().context("Bad swap id")?;
        let engine = engine()?;
        Ok(json!(runtime().block_on(engine.cancel_and_refund(swap_id))?))
    })
}

/// Asks every Monero node for its block height through Tor: `[{node, ok, height | error}]`. The
/// first node is the engine's own, the rest its witnesses.
#[unsafe(no_mangle)]
pub extern "C" fn as_check_nodes() -> *mut c_char {
    call(|| {
        let engine = engine()?;
        Ok(runtime().block_on(engine.check_nodes()))
    })
}

/// Releases a string returned by any `as_*` call.
///
/// # Safety
///
/// `ptr` must be null or a string returned by an `as_*` call that has not been freed yet; it must
/// not be used afterwards.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn as_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        // SAFETY: ptr came from CString::into_raw in `respond` and is freed exactly once
        drop(unsafe { CString::from_raw(ptr) });
    }
}
