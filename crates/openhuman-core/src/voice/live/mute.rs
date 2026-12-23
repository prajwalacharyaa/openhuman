//! The voice's own silence marker is never heard (2026-12-23, December: "I am getting `<no speech>{pause}`"). Told to
//! say nothing, Gemini sometimes makes a second or two of sound anyway, and its transcript is "<no speech>{pause}",
//! "<no speech detected>" or "<!-- silence -->" (11 times since 2026-11-17). Asking it not to doesn't hold, so the
//! sound is dropped here: where silence is expected (a request was just handed on, an approval was just passed on)
//! the sound waits for its first words; anywhere else a marker cuts what is left and clears the phone's speaker.

use std::time::{Duration, Instant};

use bytes::Bytes;

/// Sound is held for its words at most this long: a real sentence is never kept from December.
const HOLD: Duration = Duration::from_millis(1500);

/// What a transcript of the voice's turn so far is.
#[derive(Debug, PartialEq, Eq, Clone, Copy)]
pub(crate) enum Words {
    /// Nothing yet.
    None,
    /// Only a marker such as "<no speech>{pause}", whole or still arriving.
    Marker,
    /// Something was said.
    Speech,
}

/// Takes `<…>` and `{…}` out (an unclosed one at the start is a marker still arriving) and looks at what is left.
pub(crate) fn words(text: &str) -> Words {
    let mut rest = text.trim().to_string();
    let mut marked = false;
    for (open, close) in [('<', '>'), ('{', '}')] {
        while let Some(from) = rest.find(open) {
            match rest[from..].find(close) {
                Some(len) => rest.replace_range(from..from + len + close.len_utf8(), " "),
                None if rest[..from].chars().any(char::is_alphanumeric) => break, // "2 < 3"
                None => rest.truncate(from),
            }
            marked = true;
        }
    }
    if rest.chars().any(char::is_alphanumeric) {
        Words::Speech
    } else if marked {
        Words::Marker
    } else {
        Words::None
    }
}

/// One call's gate on the voice's sound.
#[derive(Default)]
pub(crate) struct Mute {
    held: Option<(Instant, Vec<Bytes>)>,
    dropped: bool,
    sounded: bool,
}

/// What a transcript changes: held sound that may be heard now, and whether the phone must clear what it has.
#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct Verdict {
    pub(crate) release: Vec<Bytes>,
    pub(crate) clear: bool,
}

impl Mute {
    /// The voice was just told to say nothing: what it sounds next waits for its words.
    pub(crate) fn expect_silence(&mut self, now: Instant) {
        if self.held.is_none() {
            self.held = Some((now, Vec::new()));
        }
    }

    /// The sound to send for this piece of sound.
    pub(crate) fn audio(&mut self, pcm: Bytes, now: Instant) -> Vec<Bytes> {
        if self.dropped {
            return Vec::new();
        }
        if let Some((since, held)) = &mut self.held {
            if held.is_empty() {
                *since = now; // the clock runs from the first sound
            }
            held.push(pcm);
            if now.duration_since(*since) < HOLD {
                return Vec::new();
            }
            self.sounded = true;
            return self.held.take().map(|(_, held)| held).unwrap_or_default();
        }
        self.sounded = true;
        vec![pcm]
    }

    /// The voice's transcript of its turn so far.
    pub(crate) fn transcript(&mut self, text: &str) -> Verdict {
        match words(text) {
            Words::None => Verdict::default(),
            Words::Speech => {
                self.dropped = false;
                let release = self.held.take().map(|(_, held)| held).unwrap_or_default();
                self.sounded |= !release.is_empty();
                Verdict { release, clear: false }
            }
            Words::Marker => {
                self.held = None;
                let clear = self.sounded && !self.dropped;
                self.dropped = true;
                Verdict { release: Vec::new(), clear }
            }
        }
    }

    /// Whether the voice's lines are its marker now: not shown, not kept.
    pub(crate) fn dropping(&self) -> bool {
        self.dropped
    }

    /// December spoke or the turn ended: the next sound is heard at once.
    pub(crate) fn end(&mut self) {
        *self = Self::default();
    }
}

#[cfg(test)]
#[path = "mute_tests.rs"]
mod tests;
