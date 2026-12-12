//! A listening sound ("mm-hmm") while December talks (2026-12-12, December: "like how ChatGPT answers me in
//! between with hmm, hm").
//!
//! When December has talked a while ([`TALKED`]) and pauses ([`PAUSE`]), the last seconds of their audio go to
//! Smart Turn (`mochi-turn`, on this server, no AI service). Only when it is sure they are *not* finished
//! ([`UNFINISHED`]) and they are still quiet does the phone get a `backchannel` frame: it plays a short sound in
//! Mochi's voice (made once by `tiny-setup/scripts/make-nods`), on the call's own speaker line so echo cancelling
//! keeps it out of the mic. Never while Mochi talks, at most one per [`GAP`]. Nothing here ends or changes
//! December's turn: Gemini still decides that. Off unless [`URL_ENV`] is set.

use std::collections::VecDeque;
use std::time::{Duration, Instant};

/// Where mochi-turn listens, e.g. `http://127.0.0.1:3152`. Unset or empty: no listening sounds.
pub(crate) const URL_ENV: &str = "OPENHUMAN_NOD_URL";
/// Loud audio since Mochi last spoke before a pause can get a sound (a short answer needs none).
pub(crate) const TALKED: Duration = Duration::from_millis(2500);
/// Quiet before asking (shorter gaps are inside words).
pub(crate) const PAUSE: Duration = Duration::from_millis(300);
/// Quiet after which a sound is too late: Gemini's own end of turn (1000 ms) is near, its answer may be coming.
pub(crate) const LATE: Duration = Duration::from_millis(850);
/// At most one sound this often.
pub(crate) const GAP: Duration = Duration::from_secs(6);
/// Smart Turn's chance of "finished" below which December is surely mid-thought.
pub(crate) const UNFINISHED: f32 = 0.3;
const KEEP_SECONDS: usize = 8;
const LOUD_OVER_FLOOR: f32 = 3.0;
const MIN_LOUD_RMS: f32 = 150.0;

/// mochi-turn's address for listening sounds, or None (off).
pub(crate) fn url() -> Option<String> {
    std::env::var(URL_ENV).ok().map(|u| u.trim().trim_end_matches('/').to_string()).filter(|u| !u.is_empty())
}

/// One call's listening-sound state. Fed with the phone's audio and Gemini's events.
pub(crate) struct Nod {
    rate: u32,
    audio: VecDeque<i16>,
    floor: Option<f32>,
    last_loud: Option<Instant>,
    loud_for: Duration,
    agent_speaking: bool,
    asked: Option<u64>,
    next_id: u64,
    last_nod: Option<Instant>,
}

impl Nod {
    pub(crate) fn new(rate: u32) -> Self {
        Self {
            rate: rate.max(1),
            audio: VecDeque::new(),
            floor: None,
            last_loud: None,
            loud_for: Duration::ZERO,
            agent_speaking: false,
            asked: None,
            next_id: 0,
            last_nod: None,
        }
    }

    /// A chunk of December's audio (PCM16 little-endian): Some((id, last seconds)) when it's time to ask Smart Turn.
    pub(crate) fn audio(&mut self, pcm: &[u8], now: Instant) -> Option<(u64, Vec<u8>)> {
        let samples: Vec<i16> = pcm.chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])).collect();
        if samples.is_empty() {
            return None;
        }
        let rms = (samples.iter().map(|&s| f64::from(s) * f64::from(s)).sum::<f64>() / samples.len() as f64).sqrt() as f32;
        let floor = self.floor.unwrap_or(rms);
        // the room's level: follows quiet at once, loud only slowly (speech doesn't become the floor)
        self.floor = Some(if rms < floor { rms } else { floor + (rms - floor) * 0.002 });
        if rms > (floor * LOUD_OVER_FLOOR).max(MIN_LOUD_RMS) {
            self.last_loud = Some(now);
            self.loud_for += Duration::from_millis(samples.len() as u64 * 1000 / u64::from(self.rate));
            self.asked = None; // talking again: the next pause gets its own check
        }
        self.audio.extend(samples);
        let keep = KEEP_SECONDS * self.rate as usize;
        if self.audio.len() > keep {
            let extra = self.audio.len() - keep;
            self.audio.drain(..extra);
        }
        if self.agent_speaking || self.asked.is_some() || self.loud_for < TALKED || self.too_soon(now) {
            return None;
        }
        let quiet = now.duration_since(self.last_loud?);
        if quiet < PAUSE || quiet >= LATE {
            return None;
        }
        self.next_id += 1;
        self.asked = Some(self.next_id);
        Some((self.next_id, self.audio.iter().flat_map(|s| s.to_le_bytes()).collect()))
    }

    /// Smart Turn's answer `p` to check `id`: true when the phone should play a sound now.
    pub(crate) fn verdict(&mut self, id: u64, p: Option<f32>, now: Instant) -> bool {
        if self.asked != Some(id) || self.agent_speaking || self.too_soon(now) {
            return false;
        }
        let still_quiet = self.last_loud.is_some_and(|t| now.duration_since(t) < LATE);
        if !still_quiet || !p.is_some_and(|p| p < UNFINISHED) {
            return false;
        }
        self.last_nod = Some(now);
        true
    }

    /// Mochi's reply audio: December's stretch of talking is over.
    pub(crate) fn agent_audio(&mut self) {
        self.agent_speaking = true;
        self.loud_for = Duration::ZERO;
        self.audio.clear();
        self.asked = None;
    }

    /// Mochi's reply ended or was cut off: listening again.
    pub(crate) fn agent_done(&mut self) {
        self.agent_speaking = false;
    }

    /// How long December has been quiet after talking at least `talked` since Mochi last spoke; None while Mochi
    /// talks or before they've said that much (hunt.rs: a word hunt gets its guess in this pause).
    pub(crate) fn pause(&self, talked: Duration, now: Instant) -> Option<Duration> {
        if self.agent_speaking || self.loud_for < talked {
            return None;
        }
        Some(now.duration_since(self.last_loud?))
    }

    /// Mochi is about to answer (a word hunt's guess): no listening sound in this pause.
    pub(crate) fn hush(&mut self, now: Instant) {
        self.last_nod = Some(now);
    }

    fn too_soon(&self, now: Instant) -> bool {
        self.last_nod.is_some_and(|t| now.duration_since(t) < GAP)
    }
}

#[cfg(test)]
#[path = "nod_tests.rs"]
mod tests;
