//! What the call says about Mochi's work has to be what is true right now (2026-12-16 23:44: "I'm waiting for your
//! approval" twice after December had tapped Allow, then "opening the website" while the page had been read for half a
//! minute, then a second answer once the check had run). Two mechanisms, no AI:
//!
//! - [`message_seen`] / [`take_approval`] / [`stale_ask`]: the approval is noted where the engine receives it, so the
//!   call hears at once, and an answer written before the tap ("approve it here…") is never read out after it. The
//!   old way looked for the approval in the chat when Claude's next turn started, and never fired.
//! - [`StatusHold`]: when December asks how the work is going, the voice's guess is held back, the server looks
//!   (`mochi-ask --status`) and the voice answers once, from that.

use std::sync::Mutex;
use std::time::{Duration, Instant};

struct Approval {
    thread: String,
    message: String,
    told: bool,
    /// It came while Claude's turn was still running: that turn's answer doesn't know about it.
    stale_turn: bool,
    at: Instant,
}

static APPROVALS: Mutex<Vec<Approval>> = Mutex::new(Vec::new());
const APPROVAL_KEEPS: Duration = Duration::from_secs(600);

/// A message for Claude reached the engine. `queued`: a turn was running, so it waits for that one to end.
pub(crate) fn message_seen(client_id: &str, thread_id: &str, message: &str, queued: bool, now: Instant) {
    if client_id != "mochi-ask" || !message.trim_start().starts_with("(December allowed") {
        return;
    }
    let mut held = APPROVALS.lock().unwrap_or_else(|e| e.into_inner());
    held.retain(|a| now.duration_since(a.at) < APPROVAL_KEEPS);
    // a queued message comes through here again when its turn starts: the call has heard about it
    if !queued && held.iter().any(|a| a.thread == thread_id && a.message == message) {
        return;
    }
    held.retain(|a| a.thread != thread_id);
    held.push(Approval { thread: thread_id.into(), message: message.into(), told: false, stale_turn: queued, at: now });
}

/// Whether December approved something in this chat that the call hasn't been told about yet (once).
pub(crate) fn take_approval(thread_id: &str) -> bool {
    let mut held = APPROVALS.lock().unwrap_or_else(|e| e.into_inner());
    held.iter_mut().find(|a| a.thread == thread_id && !a.told).map(|a| a.told = true).is_some()
}

/// Claude's turn ended with this answer: is it a request for an approval December gave while it was being written?
pub(crate) fn stale_ask(thread_id: &str, answer: &str) -> bool {
    let mut held = APPROVALS.lock().unwrap_or_else(|e| e.into_inner());
    let during = held.iter_mut().find(|a| a.thread == thread_id).is_some_and(|a| std::mem::take(&mut a.stale_turn));
    during && asks_approval(answer)
}

/// The answer (or note) carries an approval link.
pub(crate) fn asks_approval(text: &str) -> bool {
    text.contains("/approve/")
}

/// How long the voice's guess is held back at most: a check that hangs must not leave December in silence.
pub(crate) const HOLD_MAX: Duration = Duration::from_secs(5);
/// After the true status was said, the "you didn't check" reminder isn't needed.
const STATUS_COVERS: Duration = Duration::from_secs(30);

/// Holds the voice's guess back while the server checks how the work is going.
#[derive(Debug, Default)]
pub(crate) struct StatusHold {
    since: Option<Instant>,
    /// Checked for this turn already.
    asked: bool,
    sent_at: Option<Instant>,
    /// The note went out and the guess hasn't ended yet.
    sent: bool,
    guess_over: bool,
}

impl StatusHold {
    /// The voice is held back now.
    pub(crate) fn on(&self) -> bool {
        self.since.is_some()
    }

    /// December asked how it's going and work is running. True: check now (once a turn).
    pub(crate) fn start(&mut self, asks_status: bool, busy: bool, now: Instant) -> bool {
        if self.asked || !asks_status || !busy {
            return false;
        }
        *self = Self { since: Some(now), asked: true, ..Self::default() };
        true
    }

    /// The voice checks by itself: its words after that are from the check, and the server's isn't needed.
    pub(crate) fn voice_checks(&mut self) {
        self.since = None;
    }

    /// The check is back. True: send its note now. False: too late, or the voice checked itself.
    pub(crate) fn checked(&mut self, now: Instant) -> bool {
        if self.since.is_none() {
            return false;
        }
        self.sent = true;
        self.sent_at = Some(now);
        if self.guess_over {
            self.since = None;
        }
        true
    }

    /// The check failed: the voice goes on as before (the reminder still follows).
    pub(crate) fn failed(&mut self) {
        self.since = None;
    }

    /// The model's turn ended or was cut off by the note.
    pub(crate) fn turn_over(&mut self, complete: bool) {
        if self.sent {
            self.since = None;
            self.sent = false;
        } else if self.on() {
            self.guess_over = true;
        }
        if complete && !self.on() {
            self.asked = false;
        }
    }

    /// About once a second: gives up after [`HOLD_MAX`].
    pub(crate) fn tick(&mut self, now: Instant) {
        if self.since.is_some_and(|at| now.duration_since(at) >= HOLD_MAX) {
            self.since = None;
            self.sent = false;
        }
    }

    /// The status was looked up for December's question: no "you answered without checking".
    pub(crate) fn covers(&self, now: Instant) -> bool {
        self.on() || self.sent_at.is_some_and(|at| now.duration_since(at) < STATUS_COVERS)
    }
}

/// What the voice gets to answer December's "how is it going" from.
pub(crate) fn status_note(result: &str) -> String {
    let result: String = result.trim().chars().take(1500).collect();
    format!("(Server note, not December speaking: December just asked how the work is going. This was looked up now and \
             is what's true: \"{result}\" Answer them from this only, in the language they just spoke, in one short sentence (if it's finished, its main \
             point). Forget anything you were about to say about it; don't run a command for it, and never say it's \
             waiting for their approval unless this says so.)")
}

/// An answer one of the agents gave (December: "ask SY…"): it is said as theirs. Failed: December hears that, not an answer in
/// their place (24 Dec 2026 18:10: "I can ask SY directly", and Mochi answered from SY's files without a word about it).
pub(crate) fn from_agent(note: &str, who: &str, failed: bool) -> String {
    if failed {
        return format!("(Server note, not December speaking: {who} couldn't be reached, so there is no answer from {who}. Tell December \
                        exactly that, in one short sentence, with the reason below if it helps. Never answer in {who}'s place.)\n{note}");
    }
    format!("(Server note, not December speaking: December asked {who}, and this is {who}'s own answer. Begin with \"{who} says\" and tell it \
             as {who}'s, not as yours; here you do name who said it.)\n{note}")
}

/// The same note, saying which task it is: more than one was running.
pub(crate) fn which_task(note: &str, title: &str, still_running: usize) -> String {
    format!("(Server note, not December speaking: this is about ONE of the things December asked for: \"{title}\". Name it \
             in a few words when you tell them. {still_running} more still running: their answers come separately; never \
             say those are done.)\n{note}")
}

#[cfg(test)]
#[path = "truth_tests.rs"]
mod tests;
