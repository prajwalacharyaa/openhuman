//! Optional per-turn timing for live voice sessions (no audio, no words).
//!
//! Turned on with `OPENHUMAN_VOICE_TIMING=1`. For each turn it measures, from
//! the server's point of view:
//! - `heard_ms`: the user's last loud audio frame → the provider's transcript
//!   of it (how long end-of-speech detection + transcription took)
//! - `tool_ms`: each tool call's duration
//! - `reply_ms`: the user's last loud frame → the first reply audio
//! - `barge_in_ms`: the user starting to talk over a reply → the provider
//!   interrupting it
//! - `TalkOver`, once per reply: how much mic audio arrived while the model
//!   spoke and how loud it was, next to the user's own level when the model
//!   is quiet, and whether the provider stopped. Shows whether the phone's
//!   echo cancelling erases the user's voice while the model talks (2026-12-12:
//!   no call had an interruption, while Gemini stops on a 30 dB quieter voice
//!   in `tiny-setup/scripts/turn-probe`).
//!
//! Loudness comes from the 16-bit PCM the client already streams. Records are
//! returned to the caller, which logs them, so this stays a pure state machine.

use std::collections::HashMap;
use std::time::Instant;

/// Environment variable that turns timing records on.
pub(crate) const TIMING_ENV: &str = "OPENHUMAN_VOICE_TIMING";

/// RMS above which a PCM16 frame counts as the user speaking.
const SPEECH_RMS: f64 = 600.0;

/// RMS above which a frame is more than a quiet room (counted as `soft_ms` below [`SPEECH_RMS`]).
const SOFT_RMS: f64 = 150.0;

/// One timing measurement.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum TimingRecord {
    Heard { heard_ms: u128 },
    Tool { name: String, tool_ms: u128 },
    Reply { reply_ms: u128 },
    BargeIn { barge_in_ms: u128 },
    /// One reply: `mochi_ms` long; `mic_ms` of mic audio arrived meanwhile, `loud_ms` of it at speech level,
    /// `soft_ms` above a quiet room but below speech; `mic_peak` its loudest frame (RMS) next to `normal_peak`,
    /// the user's loudest frame while the model was quiet before it.
    TalkOver {
        mochi_ms: u128,
        mic_ms: u128,
        loud_ms: u128,
        soft_ms: u128,
        mic_peak: u32,
        normal_peak: u32,
        interrupted: bool,
    },
}

/// What the timing tracker needs to know about a session event.
pub(crate) enum TimingEvent<'a> {
    UserTranscript,
    ToolStarted { call_id: &'a str },
    ToolFinished { call_id: &'a str, name: &'a str },
    AgentAudio,
    Interrupted,
}

/// Whether `OPENHUMAN_VOICE_TIMING` asks for timing records.
pub(crate) fn enabled_from(raw: Option<&str>) -> bool {
    matches!(raw.map(str::trim), Some("1" | "true" | "yes" | "on"))
}

/// RMS loudness of a little-endian PCM16 buffer.
pub(crate) fn pcm16_rms(pcm: &[u8]) -> f64 {
    let samples = pcm.len() / 2;
    if samples == 0 {
        return 0.0;
    }
    let sum: f64 = pcm
        .chunks_exact(2)
        .map(|b| f64::from(i16::from_le_bytes([b[0], b[1]])).powi(2))
        .sum();
    (sum / samples as f64).sqrt()
}

/// Per-session timing state.
#[derive(Debug, Default)]
pub(crate) struct VoiceTiming {
    last_loud: Option<Instant>,
    heard_logged: bool,
    awaiting_reply: bool,
    agent_speaking: bool,
    talk_over_since: Option<Instant>,
    tools: HashMap<String, Instant>,
    /// When the current reply's first audio arrived; `None` while the model is quiet.
    reply_since: Option<Instant>,
    over: Over,
    /// Loudest frame while the model was quiet, since its last reply.
    quiet_peak: f64,
    normal_peak: f64,
    /// Mic bytes per millisecond (PCM16 mono: 2 × rate / 1000); 0 means 16 kHz.
    bytes_per_ms: usize,
}

/// The mic during one reply.
#[derive(Debug, Default)]
struct Over {
    mic_ms: u128,
    loud_ms: u128,
    soft_ms: u128,
    peak: f64,
}

/// December's words come 1 to 2 seconds after they are spoken: this soon after a loud sound, they may be on their way.
const WORDS_COMING: std::time::Duration = std::time::Duration::from_millis(2_500);

impl VoiceTiming {
    /// December is speaking, or just did and the words aren't here yet: nothing of the server's may be sent to the voice.
    pub(crate) fn words_coming(&self, now: Instant) -> bool {
        !self.heard_logged && self.last_loud.is_some_and(|at| now.duration_since(at) < WORDS_COMING)
    }

    /// A client audio frame arrived at `now`.
    pub(crate) fn on_client_audio(&mut self, pcm: &[u8], now: Instant) {
        let rms = pcm16_rms(pcm);
        if self.reply_since.is_some() {
            let ms = (pcm.len() / if self.bytes_per_ms == 0 { 32 } else { self.bytes_per_ms }) as u128;
            self.over.mic_ms += ms;
            self.over.peak = self.over.peak.max(rms);
            if rms >= SPEECH_RMS {
                self.over.loud_ms += ms;
            } else if rms >= SOFT_RMS {
                self.over.soft_ms += ms;
            }
        } else {
            self.quiet_peak = self.quiet_peak.max(rms);
        }
        if rms < SPEECH_RMS {
            return;
        }
        self.last_loud = Some(now);
        self.heard_logged = false;
        self.awaiting_reply = true;
        if self.agent_speaking && self.talk_over_since.is_none() {
            self.talk_over_since = Some(now);
        }
    }

    /// The mic's sample rate (default 16 kHz).
    pub(crate) fn set_rate(&mut self, rate: u32) {
        self.bytes_per_ms = (rate as usize * 2 / 1000).max(1);
    }

    /// The model's reply ended at `now` (turn complete, or `interrupted`): the [`TimingRecord::TalkOver`] for it.
    pub(crate) fn reply_done(&mut self, interrupted: bool, now: Instant) -> Option<TimingRecord> {
        // The reply is over either way: the model is no longer speaking, and talk-over measured during it ends
        // here (2026-12-14: only `Interrupted` cleared these, so after a reply that ended normally the user's
        // next ordinary sentence counted as talking over it, and a later barge-in was timed from that).
        // The caller reports `Interrupted` to `on_event` first, so a real barge-in is already recorded.
        self.agent_speaking = false;
        self.talk_over_since = None;
        let since = self.reply_since.take()?;
        let over = std::mem::take(&mut self.over);
        Some(TimingRecord::TalkOver {
            mochi_ms: now.duration_since(since).as_millis(),
            mic_ms: over.mic_ms,
            loud_ms: over.loud_ms,
            soft_ms: over.soft_ms,
            mic_peak: over.peak.round() as u32,
            normal_peak: self.normal_peak.round() as u32,
            interrupted,
        })
    }

    /// A session event at `now`; returns a record when it completes a measurement.
    pub(crate) fn on_event(&mut self, event: TimingEvent<'_>, now: Instant) -> Option<TimingRecord> {
        let since_loud = |t: Option<Instant>| t.map(|t| now.duration_since(t).as_millis());
        match event {
            TimingEvent::UserTranscript if !self.heard_logged => {
                self.heard_logged = true;
                since_loud(self.last_loud).map(|heard_ms| TimingRecord::Heard { heard_ms })
            }
            TimingEvent::UserTranscript => None,
            TimingEvent::ToolStarted { call_id } => {
                self.tools.insert(call_id.to_string(), now);
                None
            }
            TimingEvent::ToolFinished { call_id, name } => {
                self.tools.remove(call_id).map(|start| TimingRecord::Tool {
                    name: name.to_string(),
                    tool_ms: now.duration_since(start).as_millis(),
                })
            }
            TimingEvent::AgentAudio => {
                self.agent_speaking = true;
                if self.reply_since.is_none() {
                    self.reply_since = Some(now);
                    if self.quiet_peak > 0.0 {
                        self.normal_peak = self.quiet_peak;
                    }
                    self.quiet_peak = 0.0;
                }
                if !self.awaiting_reply {
                    return None;
                }
                self.awaiting_reply = false;
                since_loud(self.last_loud).map(|reply_ms| TimingRecord::Reply { reply_ms })
            }
            TimingEvent::Interrupted => {
                self.agent_speaking = false;
                since_loud(self.talk_over_since.take())
                    .map(|barge_in_ms| TimingRecord::BargeIn { barge_in_ms })
            }
        }
    }
}

#[cfg(test)]
#[path = "timing_tests.rs"]
mod tests;
