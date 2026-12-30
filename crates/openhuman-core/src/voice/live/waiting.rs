//! The wait while Claude works on what the call handed it (2026-12-02, from December's calls: "Looking that up…",
//! then 15 to 35 seconds of silence, and December wondered whether Mochi was still there). At most two short lines
//! per request: after 15 s and after 40 s of no answer, only while the line has been quiet for a few seconds. Claude's
//! own tool steps don't reach the call (the CLI runs them itself), but a step it writes ("Let me check the GitHub
//! topic page.") does, and then the line says what it is doing.

use std::time::{Duration, Instant};

/// When the lines are due, after the hand-on started.
const LINES_AT: [Duration; 2] = [Duration::from_secs(15), Duration::from_secs(40)];
/// A long job: then what it is doing is looked up and said (2026-12-16: a search ran ten minutes after the last line).
const UPDATES_AT: [Duration; 4] =
    [Duration::from_secs(120), Duration::from_secs(300), Duration::from_secs(600), Duration::from_secs(1200)];
/// How long the line must have been quiet (nobody talking) first.
const QUIET_FOR: Duration = Duration::from_secs(4);
/// How Claude starts a step it is about to take.
const STEP_LEADS: &[&str] = &["Let me ", "Now let me ", "First, let me ", "First let me ", "I'll check ", "I'll look ",
    "I'll verify ", "I'll search ", "Checking ", "Looking "];

#[derive(Debug, Default)]
pub(crate) struct Waiting {
    since: Option<Instant>,
    lines: usize,
    updates: usize,
    text: String,
    step: Option<String>,
    sound_at: Option<Instant>,
}

impl Waiting {
    /// Claude started on a request this call handed it.
    pub(crate) fn handed(&mut self, now: Instant) {
        if self.since.is_some() {
            return; // a later round of the same request
        }
        *self = Self { since: Some(now), sound_at: self.sound_at, ..Self::default() };
    }

    /// Someone is talking (December's words or Mochi's audio).
    pub(crate) fn sound(&mut self, now: Instant) {
        self.sound_at = Some(now);
    }

    /// Claude's written words as they stream: a finished sentence that is a step becomes what the line can say.
    pub(crate) fn claude_text(&mut self, delta: &str) {
        if self.since.is_none() {
            return;
        }
        self.text.push_str(delta);
        while let Some(end) = self.text.find(['.', '\n', '!', '\u{2026}']) {
            let sentence = self.text[..end].trim().to_string();
            let cut = end + self.text[end..].chars().next().map_or(1, char::len_utf8);
            self.text.replace_range(..cut, "");
            if STEP_LEADS.iter().any(|lead| sentence.starts_with(lead)) && sentence.chars().count() <= 160 {
                self.step = Some(sentence);
            }
        }
        if self.text.len() > 2000 {
            self.text.clear();
        }
    }

    /// Claude's answer (or its failure) arrived: nothing more to fill.
    pub(crate) fn answered(&mut self) {
        self.since = None;
    }

    /// What the task list says, once a second. The engine's "started" event never came for Claude's turns (30 Dec 2026: in none of
    /// 1,216 recorded runs), so no call ever heard one of these lines: 25 minutes of silence, then a made-up answer.
    pub(crate) fn work_runs(&mut self, runs: bool, now: Instant) {
        match (runs, self.is_waiting()) {
            (true, false) => self.handed(now),
            (false, true) => self.answered(),
            _ => {}
        }
    }

    pub(crate) fn is_waiting(&self) -> bool {
        self.since.is_some()
    }

    /// A long job's update is due (seconds so far): look up what it is doing.
    pub(crate) fn update_due(&mut self, now: Instant) -> Option<u64> {
        let waited = now.duration_since(self.since?);
        if waited < *UPDATES_AT.get(self.updates)? || self.sound_at.is_some_and(|s| now.duration_since(s) < QUIET_FOR) {
            return None;
        }
        // December was talking over more than one of them: one update, not two in a row
        self.updates = UPDATES_AT.iter().filter(|at| waited >= **at).count();
        Some(waited.as_secs())
    }

    /// The line to fill the wait with, when one is due.
    pub(crate) fn due(&mut self, now: Instant) -> Option<String> {
        let since = self.since?;
        let at = *LINES_AT.get(self.lines)?;
        if now.duration_since(since) < at || self.sound_at.is_some_and(|s| now.duration_since(s) < QUIET_FOR) {
            return None;
        }
        self.lines += 1;
        Some(still_working_note(self.step.take(), now.duration_since(since).as_secs()))
    }
}

pub(crate) fn still_working_note(step: Option<String>, secs: u64) -> String {
    let what = match step {
        Some(step) => format!(" Its latest step, in its words: \"{step}\". Say what it's doing now in a few of your own \
                               words (\"it's reading the GitHub page now\")."),
        None => " Say in a few natural words that it's still on it.".to_string(),
    };
    format!("(Server note, not December speaking: the request you handed on is still being worked on ({secs} s so far), \
             no answer yet.{what} One short line, worded differently from anything you said before, no question and \
             no guess at the answer, then stop and wait.)")
}

pub(crate) fn long_job_note(found: &str, secs: u64) -> String {
    let found: String = found.chars().take(1200).collect();
    format!("(Server note, not December speaking: the request you handed on has been running for {} minutes. Looked up now, \
             this is true: \"{found}\" Tell December in one short sentence, in the language they last spoke, what it's doing, from this only, then stop. \
             No question, no guess at the answer or at how long it will take.)", (secs / 60).max(1))
}

#[cfg(test)]
#[path = "waiting_tests.rs"]
mod tests;
