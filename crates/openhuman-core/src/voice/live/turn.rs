//! Has December finished talking? (2026-12-06)
//!
//! Gemini ends December's turn after a fixed stretch of silence. 700 ms cut them off when they paused mid-sentence
//! ("Check my…" -> "What was that?", 5 times in a week); 1000 ms made every answer slower. A timer can't tell a
//! thinking pause from the end of a sentence. Smart Turn (pipecat-ai/smart-turn, BSD-2) can: it listens to how the
//! last words were said. It runs on this server as `mochi-turn` (127.0.0.1:3152, no AI service, nothing leaves the
//! server).
//!
//! With [`URL_ENV`] set, Gemini's own timer is lengthened to [`FALLBACK_SILENCE_MS`] and this module ends the turn
//! sooner: once December has been quiet for [`ASK_AFTER`] it sends the turn's audio (the last 8 s) to mochi-turn; a
//! surely complete turn ([`SURE`]) is ended at once, a likely one after the old second (`audioStreamEnd`, tested 2026-12-06: replies in 0.45-1.4 s against 2.3 s
//! on the timer), an unfinished one waits for more words or for Gemini's timer. Its start-of-speech detection
//! (barge-in, the tuned sensitivity) stays Gemini's.
//!
//! That December spoke is told from the audio itself ([`SPOKE`] of loud audio): Gemini's transcript of their words
//! comes only after its own timer ended the turn (median 1.5 s after the last loud audio on calls since 12-01; the
//! first version waited for it and never asked, 2026-12-07 test).
//!
//! Nepali turns keep the old timing ([`OLD_END`] of quiet): the model wasn't trained on Nepali and judged unfinished
//! Nepali sentences finished in the test. A turn counts as Nepali when December's last transcribed words were (the
//! current turn's come too late). What the model would have said is logged, to decide later. If mochi-turn fails
//! or is slow, the turn ends after [`OLD_END`] too: never worse than before.

use std::collections::VecDeque;
use std::time::{Duration, Instant};

/// Where mochi-turn listens, e.g. `http://127.0.0.1:3152`. Unset or empty: off, calls behave as before.
pub(crate) const URL_ENV: &str = "OPENHUMAN_SMART_TURN_URL";
/// Gemini's own end-of-turn silence while this is on: the turn an unfinished verdict leaves open still ends.
pub(crate) const FALLBACK_SILENCE_MS: u64 = 2000;
/// Quiet before the model is asked (shorter gaps are inside words).
pub(crate) const ASK_AFTER: Duration = Duration::from_millis(250);
/// The old timing (Gemini's silenceDurationMs before 2026-12-06), for Nepali turns and when mochi-turn fails.
pub(crate) const OLD_END: Duration = Duration::from_millis(1000);
/// How long a check may take before it counts as failed.
pub(crate) const ASK_TIMEOUT: Duration = Duration::from_millis(700);
/// The model's chance at or above which the turn counts as finished (its own threshold): ended after the old
/// second of quiet, as before this module.
pub(crate) const FINISHED: f32 = 0.5;
/// Sure enough to end the turn at once. 2026-12-09 turn-test: a trailing-off "So the thing is, I want to..." scored
/// 0.62 and was cut off at 0.5; finished sentences scored 0.70-0.99. Between the two the old timing holds, never
/// worse than before.
pub(crate) const SURE: f32 = 0.8;
/// Loud audio in a turn before it counts as December speaking (Gemini itself wants 400 ms, 50-voice.conf).
pub(crate) const SPOKE: Duration = Duration::from_millis(300);
/// Audio kept for a check: the model looks at the last 8 s.
const KEEP_SECONDS: usize = 8;
/// A chunk counts as speech when it's this much louder than the room (about +10 dB) ...
const LOUD_OVER_FLOOR: f32 = 3.0;
/// ... and at least this loud (PCM16 RMS), so a silent line's tiny floor doesn't make hiss "speech".
const MIN_LOUD_RMS: f32 = 150.0;

/// mochi-turn's address from the environment, or None (off).
pub(crate) fn url() -> Option<String> {
    std::env::var(URL_ENV).ok().map(|u| u.trim().trim_end_matches('/').to_string()).filter(|u| !u.is_empty())
}

/// What the call loop should do now.
#[derive(Debug, PartialEq)]
pub(crate) enum Action {
    /// Send this audio (PCM16 little-endian at the call's rate) to mochi-turn; the answer comes back with `id`.
    Ask { id: u64, pcm: Vec<u8> },
    /// End December's turn now (Gemini answers).
    End(Why),
}

#[derive(Debug, PartialEq, Clone, Copy)]
pub(crate) enum Why {
    /// The model judged the turn finished.
    Finished { p: f32 },
    /// A Nepali turn after the old silence.
    Nepali,
    /// mochi-turn failed or was slow: the old silence.
    NoVerdict,
}

/// One call's view of December's turn. Fed with the phone's audio and Gemini's events; returns [`Action`]s.
pub(crate) struct Turn {
    rate: u32,
    audio: VecDeque<i16>,
    floor: Option<f32>,
    last_loud: Option<Instant>,
    /// Loud audio in this turn so far.
    loud_for: Duration,
    /// December's last transcribed words were Nepali.
    nepali: bool,
    /// Mochi is replying: its turn, not December's (Gemini handles talking over it).
    agent_speaking: bool,
    /// This turn was ended here: nothing more until the next one.
    ended: bool,
    /// The check for the current quiet stretch: its id, and its verdict once in (None inside = failed).
    asked: Option<u64>,
    verdict: Option<Option<f32>>,
    next_id: u64,
}

impl Turn {
    pub(crate) fn new(rate: u32) -> Self {
        Self {
            rate: rate.max(1),
            audio: VecDeque::new(),
            floor: None,
            last_loud: None,
            loud_for: Duration::ZERO,
            nepali: false,
            agent_speaking: false,
            ended: false,
            asked: None,
            verdict: None,
            next_id: 0,
        }
    }

    fn new_turn(&mut self) {
        self.audio.clear();
        self.last_loud = None;
        self.loud_for = Duration::ZERO;
        self.ended = false;
        self.asked = None;
        self.verdict = None;
    }

    /// A chunk of December's audio (PCM16 little-endian).
    pub(crate) fn audio(&mut self, pcm: &[u8], now: Instant) -> Option<Action> {
        let samples: Vec<i16> = pcm.chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])).collect();
        if samples.is_empty() {
            return None;
        }
        let rms = (samples.iter().map(|&s| f64::from(s) * f64::from(s)).sum::<f64>() / samples.len() as f64).sqrt() as f32;
        let floor = self.floor.unwrap_or(rms);
        // the room's level: follows quiet at once, loud only slowly (speech doesn't become the floor)
        self.floor = Some(if rms < floor { rms } else { floor + (rms - floor) * 0.002 });
        if rms > (floor * LOUD_OVER_FLOOR).max(MIN_LOUD_RMS) {
            if self.ended && !self.agent_speaking {
                self.new_turn(); // talking again after the turn was ended here and no reply came: a new turn
            }
            self.last_loud = Some(now);
            self.loud_for += Duration::from_millis(samples.len() as u64 * 1000 / u64::from(self.rate));
            // December went on: the verdict on the last pause no longer holds
            self.asked = None;
            self.verdict = None;
        }
        self.audio.extend(samples);
        let keep = KEEP_SECONDS * self.rate as usize;
        if self.audio.len() > keep {
            let extra = self.audio.len() - keep;
            self.audio.drain(..extra);
        }
        self.decide(now)
    }

    /// December's words as Gemini transcribed them (late: they set the language of the next turns).
    pub(crate) fn heard(&mut self, text: &str) {
        if text.chars().any(char::is_alphabetic) {
            self.nepali = text.chars().any(|c| ('\u{0900}'..='\u{097F}').contains(&c));
        }
    }

    /// Mochi's reply audio: December's turn is over.
    pub(crate) fn agent_audio(&mut self) {
        if !self.agent_speaking {
            self.agent_speaking = true;
            self.new_turn();
        }
    }

    /// Mochi's reply ended or was cut off by December: listening again.
    pub(crate) fn agent_done(&mut self) {
        self.agent_speaking = false;
    }

    /// mochi-turn's answer to check `id` (None: it failed or was too slow).
    pub(crate) fn verdict(&mut self, id: u64, p: Option<f32>, now: Instant) -> Option<Action> {
        if self.asked != Some(id) {
            return None; // December spoke again since: a newer pause gets its own check
        }
        self.verdict = Some(p);
        self.decide(now)
    }

    /// Whether this turn is in Nepali (for the log).
    pub(crate) fn is_nepali(&self) -> bool {
        self.nepali
    }

    fn decide(&mut self, now: Instant) -> Option<Action> {
        if self.agent_speaking || self.ended || self.loud_for < SPOKE {
            return None;
        }
        let quiet = now.duration_since(self.last_loud?);
        if quiet < ASK_AFTER {
            return None;
        }
        if self.asked.is_none() {
            self.next_id += 1;
            self.asked = Some(self.next_id);
            let pcm = self.audio.iter().flat_map(|s| s.to_le_bytes()).collect();
            return Some(Action::Ask { id: self.next_id, pcm });
        }
        let end = if self.nepali {
            (quiet >= OLD_END).then_some(Why::Nepali)
        } else {
            match self.verdict {
                Some(Some(p)) if p >= SURE => Some(Why::Finished { p }),
                Some(Some(p)) if p >= FINISHED && quiet >= OLD_END => Some(Why::Finished { p }),
                Some(None) if quiet >= OLD_END => Some(Why::NoVerdict),
                _ => None,
            }
        };
        if end.is_some() {
            self.ended = true;
        }
        end.map(Action::End)
    }
}

/// Asks mochi-turn; Some(chance the turn is finished) or None on any failure (logged by the caller).
pub(crate) async fn ask(client: &reqwest::Client, url: &str, rate: u32, pcm: Vec<u8>) -> Result<f32, String> {
    let reply = client
        .post(format!("{url}/turn?rate={rate}"))
        .timeout(ASK_TIMEOUT)
        .body(pcm)
        .send()
        .await
        .map_err(|e| e.to_string())?;
    if !reply.status().is_success() {
        return Err(format!("HTTP {}", reply.status()));
    }
    let body: serde_json::Value = reply.json().await.map_err(|e| e.to_string())?;
    body.get("p").and_then(serde_json::Value::as_f64).map(|p| p as f32).ok_or_else(|| "no p in reply".to_string())
}

/// The Gemini setup with its end-of-turn silence lengthened to [`FALLBACK_SILENCE_MS`] (this module ends turns
/// sooner itself).
pub(crate) fn lengthen_silence(setup: &mut serde_json::Value) {
    if !setup.is_object() {
        *setup = serde_json::json!({});
    }
    let detection = &mut setup["realtimeInputConfig"]["automaticActivityDetection"];
    if !detection.is_object() {
        *detection = serde_json::json!({});
    }
    detection["silenceDurationMs"] = serde_json::json!(FALLBACK_SILENCE_MS);
}

#[cfg(test)]
#[path = "turn_tests.rs"]
mod tests;
