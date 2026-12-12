//! December hunting for a word ("the, um, what's it called?"): Mochi offers its guess at once (2026-12-12, December:
//! "it didn't reply like room heater right, but waited for my whole thing to finish").
//!
//! Gemini sends December's words only after the whole turn, so the engine streams the call's audio to `mochi-words`
//! (a small speech model on this server, no AI service, nothing kept) and gets the words back live. When they end in
//! a word hunt and December pauses ([`PAUSE`] to [`LATE`]), the turn ends right there: Gemini answers what was said
//! so far, and VOICE.md says to answer a word hunt with just the guess ("Room heater?"). If December carries on, they
//! simply talk over it. English phrases only (the model is English). Off unless [`ADDR_ENV`] is set.

use std::sync::OnceLock;
use std::time::Duration;

/// Where mochi-words listens, e.g. `127.0.0.1:3153`. Unset or empty: off, calls behave as before.
pub(crate) const ADDR_ENV: &str = "OPENHUMAN_WORDS_ADDR";
/// Quiet before the guess (shorter gaps are inside words).
pub(crate) const PAUSE: Duration = Duration::from_millis(300);
/// Gemini's own end of turn (1000 ms) is near: it answers anyway.
pub(crate) const LATE: Duration = Duration::from_millis(900);
/// Talking since Mochi last spoke before a hunt counts (a lone "what's it called?" is a plain question).
pub(crate) const TALKED: Duration = Duration::from_millis(1000);

/// mochi-words' address, or None (off).
pub(crate) fn addr() -> Option<String> {
    std::env::var(ADDR_ENV).ok().map(|a| a.trim().to_string()).filter(|a| !a.is_empty())
}

/// Do these words (lowercase, as mochi-words writes them) end in a word hunt?
pub(crate) fn is_hunt(words: &str) -> bool {
    static HUNT: OnceLock<regex::Regex> = OnceLock::new();
    HUNT.get_or_init(|| {
        regex::Regex::new(concat!(
            r"(?:",
            // what's it called / what is that called / what was it call(ed) / what it's called
            r"\bwhat(?:'s| is| was)? (?:\w+'?s? )?call(?:ed)?",
            // what do you call it / what do they call that (the model sometimes hears "do" as "are")
            r"|\bwhat (?:\w+ )?(?:you|they|we|people) call (?:it|that|this|them)",
            // what's the word / what is the name
            r"|\bwhat(?:'s| is| was) the (?:word|name|term)",
            r")(?: (?:again|uh|um|ah|er|hmm|like|you know|the|a))*$"
        ))
        .expect("valid regex")
    })
    .is_match(words.trim())
}

/// Stream this call's audio (PCM16 at `rate`) to mochi-words; its lines (the words so far) go to `words`. The
/// returned sender takes the audio; dropping it ends the stream.
pub(crate) async fn listen(
    addr: &str,
    rate: u32,
    words: tokio::sync::mpsc::Sender<String>,
) -> Result<tokio::sync::mpsc::Sender<Vec<u8>>, String> {
    use tokio::io::{AsyncBufReadExt, AsyncWriteExt};
    let stream = tokio::time::timeout(Duration::from_secs(1), tokio::net::TcpStream::connect(addr))
        .await
        .map_err(|_| "no answer in 1 s".to_string())?
        .map_err(|e| e.to_string())?;
    let (read, mut write) = stream.into_split();
    write.write_all(format!("rate={rate}\n").as_bytes()).await.map_err(|e| e.to_string())?;
    let (audio_tx, mut audio_rx) = tokio::sync::mpsc::channel::<Vec<u8>>(64);
    tokio::spawn(async move {
        while let Some(pcm) = audio_rx.recv().await {
            if write.write_all(&pcm).await.is_err() {
                break;
            }
        }
    });
    tokio::spawn(async move {
        let mut lines = tokio::io::BufReader::new(read).lines();
        while let Ok(Some(line)) = lines.next_line().await {
            if words.send(line).await.is_err() {
                break;
            }
        }
    });
    Ok(audio_tx)
}

/// One call's word-hunt state: the live words and whether this hunt already got its guess.
#[derive(Default)]
pub(crate) struct Hunt {
    words: String,
    guessed: Option<String>,
}

impl Hunt {
    /// mochi-words' latest words (an empty line: a new stretch of talk started).
    pub(crate) fn words(&mut self, words: String) {
        self.words = words;
    }

    /// The words so far end in a word hunt (no listening sound then: the guess is coming).
    pub(crate) fn hunting(&self) -> bool {
        is_hunt(&self.words)
    }

    /// `pause`: how long December has been quiet after talking at least [`TALKED`] since Mochi last spoke (None:
    /// Mochi is talking, or December hasn't said enough). True once per hunt: end the turn now.
    pub(crate) fn check(&mut self, pause: Option<Duration>) -> bool {
        let Some(pause) = pause else { return false };
        if pause < PAUSE || pause >= LATE || self.guessed.as_deref() == Some(self.words.as_str()) || !is_hunt(&self.words) {
            return false;
        }
        self.guessed = Some(self.words.clone());
        true
    }
}

#[cfg(test)]
#[path = "hunt_tests.rs"]
mod tests;
