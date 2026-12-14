//! Live voice agents: realtime, two-way speech with the agent, including tool
//! calls.
//!
//! - [`providers`]: the four live providers (Gemini Live via TinyHumans,
//!   ElevenLabs via TinyHumans, Gemini with a Google key, Sarvam) and the
//!   ticket / signed-URL minting the hosted ones need.
//! - [`session`]: starts a session for a chat thread. Tools come from the
//!   orchestrator's session host and run through approvals and tool policy
//!   (`agent::tinyagents::live_harness`) via `tinyagents-live`.
//! - [`ws`]: the `/ws/live-voice` WebSocket that carries audio and events
//!   (`http-server` builds only).
//! - [`persist`]: final transcripts are saved into the thread.
//! - [`timing`]: optional per-turn timing records (`OPENHUMAN_VOICE_TIMING=1`).
//! - [`turn`]: ends December's turn when Smart Turn (mochi-turn) says they finished (`OPENHUMAN_SMART_TURN_URL`).
//! - [`ops`] / [`schemas`]: the `voice.live_*` RPCs (catalogue, settings,
//!   provider test).
//!
//! Provider protocols live in `tinyliveagents`; nothing here speaks a
//! provider's wire format.

mod embedder;
mod error;
#[cfg(feature = "http-server")]
mod handoff;
mod link;
pub mod ops;
mod persist;
mod providers;
pub mod schemas;
mod session;
mod table;
mod turn;
mod hunt;
mod nod;
mod quiet;
#[cfg(feature = "http-server")]
mod waiting;
#[cfg(feature = "http-server")]
mod timing;
pub mod types;
#[cfg(feature = "http-server")]
pub mod ws;

pub use schemas::{live_controller_schemas, live_registered_controllers, live_schemas};

/// Has the voice spoken in this call's chat since December's last words? (`--said` for mochi-ask; the call loop
/// that knows exists only in `http-server` builds: elsewhere nothing has been said.)
pub(crate) fn spoke_since_december(thread_id: &str) -> bool {
    #[cfg(feature = "http-server")]
    {
        handoff::spoke_since_december(thread_id)
    }
    #[cfg(not(feature = "http-server"))]
    {
        let _ = thread_id;
        false
    }
}
