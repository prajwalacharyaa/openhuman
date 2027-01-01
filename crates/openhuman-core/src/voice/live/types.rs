//! Wire types for live voice sessions: RPC payloads and WebSocket frames.

use serde::{Deserialize, Deserializer, Serialize};

pub use crate::config::schema::voice_live::{
    ElevenLabsLiveSettings, GeminiLiveSettings, LiveVoiceConfig, SarvamLiveSettings,
};

/// How a provider is reached.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum LiveProviderKind {
    /// Through the TinyHumans backend; no user key.
    Hosted,
    /// With the user's own API key.
    Byok,
}

/// One live provider, as the settings UI shows it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LiveProviderInfo {
    /// Stable id (`gemini-hosted`, `elevenlabs-hosted`, `gemini`, `sarvam`).
    pub id: String,
    /// Display label.
    pub label: String,
    /// Hosted or bring-your-own-key.
    pub kind: LiveProviderKind,
    /// Whether the provider can be used right now (a key is stored, or the
    /// backend is reachable with a credential).
    pub configured: bool,
    /// The `provider:<slug>` key a BYOK provider reads, if any.
    pub key_slug: Option<String>,
    /// Voices the provider offers.
    pub voices: Vec<String>,
    /// Languages the provider speaks.
    pub languages: Vec<String>,
}

/// `voice.live_providers` result.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LiveProvidersResponse {
    pub default_provider: String,
    pub providers: Vec<LiveProviderInfo>,
}

/// `voice.live_settings_set` params: any subset of the settings.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct LiveSettingsPatch {
    #[serde(default)]
    pub default_provider: Option<String>,
    #[serde(default)]
    pub gemini: Option<GeminiLiveSettingsPatch>,
    #[serde(default)]
    pub sarvam: Option<SarvamLiveSettingsPatch>,
    #[serde(default)]
    pub elevenlabs: Option<ElevenLabsLiveSettingsPatch>,
}

/// A provider patch distinguishes an omitted field from an explicit `null`.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct GeminiLiveSettingsPatch {
    #[serde(default, deserialize_with = "deserialize_double_option")]
    pub model: Option<Option<String>>,
    #[serde(default, deserialize_with = "deserialize_double_option")]
    pub voice: Option<Option<String>>,
    #[serde(default, deserialize_with = "deserialize_double_option")]
    pub language: Option<Option<String>>,
}

/// A provider patch distinguishes an omitted field from an explicit `null`.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SarvamLiveSettingsPatch {
    #[serde(default, deserialize_with = "deserialize_double_option")]
    pub language: Option<Option<String>>,
    #[serde(default, deserialize_with = "deserialize_double_option")]
    pub speaker: Option<Option<String>>,
    #[serde(default, deserialize_with = "deserialize_double_option")]
    pub model: Option<Option<String>>,
}

/// A provider patch distinguishes an omitted field from an explicit `null`.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct ElevenLabsLiveSettingsPatch {
    #[serde(default, deserialize_with = "deserialize_double_option")]
    pub voice_id: Option<Option<String>>,
}

fn deserialize_double_option<'de, D, T>(deserializer: D) -> Result<Option<Option<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Ok(Some(Option::<T>::deserialize(deserializer)?))
}

/// `voice.live_test_provider` result.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LiveTestResult {
    pub ok: bool,
    pub latency_ms: Option<u64>,
    pub error: Option<String>,
}

fn default_image_mime() -> String {
    "image/jpeg".to_string()
}

/// The most a camera frame may be (decoded): the phone sends 640 px JPEGs of ~30-60 KB.
pub const MAX_FRAME_BYTES: usize = 400 * 1024;

/// A camera frame's picture, if it is one Gemini can take: (mime, bytes).
pub fn camera_frame(mime: &str, data: &str) -> Option<(String, Vec<u8>)> {
    use base64::Engine as _;
    if !matches!(mime, "image/jpeg" | "image/png") || data.len() > MAX_FRAME_BYTES * 4 / 3 + 4 {
        return None;
    }
    let bytes = base64::engine::general_purpose::STANDARD.decode(data).ok()?;
    (!bytes.is_empty() && bytes.len() <= MAX_FRAME_BYTES).then(|| (mime.to_string(), bytes))
}

/// A JSON frame the client sends on `/ws/live-voice`. Audio travels as binary
/// frames (PCM16 little-endian mono at `input_sample_rate`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ClientFrame {
    /// Opens the session; must be the first frame.
    Start {
        #[serde(default)]
        provider: Option<String>,
        #[serde(default)]
        thread_id: Option<String>,
        /// The UI client approval prompts should be routed to.
        #[serde(default)]
        client_id: Option<String>,
        #[serde(default = "default_input_rate")]
        input_sample_rate: u32,
        /// One of Mochi's agents to talk with ("mark"): its spoken persona and voice instead of Mochi's.
        #[serde(default)]
        agent: Option<String>,
        /// A test call (mochi-voice-test): tools are named and checked by the voice gate but never run, and
        /// nothing goes to memory. How a rule file's test sentence is replayed without doing anything.
        #[serde(default)]
        dry_run: bool,
        /// The same call coming back after a dropped connection: it keeps the voice it started with.
        #[serde(default)]
        reconnect: bool,
        /// December chose "read long answers in full" in the app: Claude's answers are read whole, part by part.
        #[serde(default)]
        long_answers: bool,
    },
    /// A typed user message.
    Text { text: String },
    /// Stop the agent's current reply.
    Interrupt,
    /// Stranger mode heard other voices nearby (on) or none for a while (off): see `table.rs`.
    Table { on: bool },
    /// December points at something on the web page (on), or no longer (off): "what is this" then means it. The words of
    /// what is pointed at stay with mochi-ring (`mochi-now this`).
    Point { on: bool },
    /// December had their fingerprint read on the call screen: the guest's turn on the phone is over. Never by voice:
    /// anybody can say "it's me" (1 Jan 2027).
    GuestOver,
    /// End the session.
    Stop,
    /// A camera frame December is showing Mochi (base64 JPEG, about one a second). The phone sends these only while
    /// its camera sheet is open and Mochi was asked to look; nothing is stored.
    Video {
        #[serde(default = "default_image_mime")]
        mime: String,
        data: String,
    },
}

fn default_input_rate() -> u32 {
    16_000
}

/// Who a transcript belongs to.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TranscriptRole {
    User,
    Agent,
}

/// A JSON frame the core sends. Agent audio travels as binary frames
/// (PCM16 little-endian mono at `output_sample_rate`).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ServerFrame {
    Ready {
        session_id: Option<String>,
        provider: String,
        output_sample_rate: u32,
        thread_id: Option<String>,
    },
    Transcript {
        role: TranscriptRole,
        text: String,
        #[serde(rename = "final")]
        is_final: bool,
    },
    ToolStarted {
        call_id: String,
        name: String,
    },
    ToolFinished {
        call_id: String,
        name: String,
        ok: bool,
        cancelled: bool,
    },
    Interrupted,
    TurnComplete,
    /// A guest has the phone (their name), or no longer (`None`): the call screen shows "I'm back".
    Guest { name: Option<String> },
    /// December paused mid-thought: the phone plays a short listening sound ("mm-hmm", nod.rs).
    Backchannel,
    Error {
        code: String,
        message: String,
        fatal: bool,
    },
    Closed {
        reason: String,
    },
}

#[cfg(test)]
#[path = "types_tests.rs"]
mod tests;
