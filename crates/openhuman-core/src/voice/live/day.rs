//! A quiet moment on a call: Mochi may ask about December's day ("Did you get to the meeting with Prabesh?";
//! 2026-12-26). This only knows when the line is quiet; what to ask, whether to, and never the same thing twice is
//! mochi-ring's (`mochi-now check`, then `mochi-now asked`), so nothing here keeps count.

use std::time::{Duration, Instant};

/// A call begins with what December called for.
const FIRST: Duration = Duration::from_secs(40);
/// Nobody talking and nothing being worked on for this long.
const QUIET_FOR: Duration = Duration::from_secs(9);
/// December said something this recently: later they may have put the phone down.
const THERE: Duration = Duration::from_secs(180);
/// How often the server is asked whether there is something.
const LOOK_EVERY: Duration = Duration::from_secs(45);

#[derive(Debug)]
pub(crate) struct DayCheck {
    began: Instant,
    quiet_since: Option<Instant>,
    heard_at: Option<Instant>,
    looked_at: Option<Instant>,
}

impl DayCheck {
    pub(crate) fn new(now: Instant) -> Self {
        Self { began: now, quiet_since: None, heard_at: None, looked_at: None }
    }

    /// December said something.
    pub(crate) fn heard(&mut self, now: Instant) {
        self.heard_at = Some(now);
        self.quiet_since = None;
    }

    /// Someone talks, or something is under way.
    pub(crate) fn busy(&mut self) {
        self.quiet_since = None;
    }

    /// The line has been quiet long enough and December is there.
    pub(crate) fn quiet(&self, now: Instant) -> bool {
        self.quiet_since.is_some_and(|at| now.duration_since(at) >= QUIET_FOR)
            && self.heard_at.is_some_and(|at| now.duration_since(at) < THERE)
    }

    /// Called about once a second with whether the line is quiet now: true when it is time to look for a question.
    pub(crate) fn due(&mut self, now: Instant, quiet_now: bool) -> bool {
        if !quiet_now {
            self.busy();
            return false;
        }
        self.quiet_since.get_or_insert(now);
        if now.duration_since(self.began) < FIRST || !self.quiet(now)
            || self.looked_at.is_some_and(|at| now.duration_since(at) < LOOK_EVERY)
        {
            return false;
        }
        self.looked_at = Some(now);
        true
    }
}

#[cfg(test)]
#[path = "day_tests.rs"]
mod tests;
