//! Short phone sentences that mean one command and nothing else ("lock the browser", "read slower"). The voice model kept
//! doing something else with them, or nothing (voice tests of 22 and 23 Dec 2026: "Lock the browser on my laptop" handed on
//! a request from a call six days old; "Read a little slower" got "I don't have a tool"). Here the sentence decides: the
//! tool gate runs its command whatever the model asked for, and the call runs it when the model called nothing. Only a
//! whole sentence counts, so "open the browser and find me a heater" is never taken for one of these. No AI.

use std::time::{Duration, Instant};

/// The command a whole sentence means, or `None`.
pub(crate) fn command_for(words: &str) -> Option<&'static str> {
    let clean: String = words.to_lowercase().chars().map(|c| if c.is_alphanumeric() || c == '\'' { c } else { ' ' }).collect();
    let mut w: Vec<&str> = clean.split_whitespace().collect();
    loop {
        let before = w.len();
        for start in [&["can", "you"][..], &["could", "you"], &["hey"], &["ok"], &["okay"], &["mochi"], &["please"], &["now"], &["just"]] {
            if w.starts_with(start) {
                w.drain(..start.len());
            }
        }
        for end in [&["please"][..], &["now"], &["mochi"], &["for", "me"]] {
            if w.ends_with(end) {
                w.truncate(w.len() - end.len());
            }
        }
        if w.len() == before {
            break;
        }
    }
    Some(match w.join(" ").as_str() {
        "go to the home screen" | "go to home screen" | "go to my home screen" | "go to the home screen on my phone"
        | "go to my phone's home screen" | "close the browser app on my phone" | "close the browser app on the phone" => "mochi-phone home",
        "lock the browser" | "lock my browser" | "lock the browser on my laptop" | "lock the browser on the laptop"
        | "lock the laptop browser" | "lock my laptop browser" | "lock my laptop's browser" => "mochi-phone lock-browser",
        "open the browser link on my phone" | "open the browser link on the phone" | "show the browser on my phone"
        | "show me the browser on my phone" => "mochi-phone show-browser",
        "show me the book" | "show me the book while you read" | "show the book while you read" | "show me the book on the screen"
        | "show me the book on my phone" => "mochi-phone book show",
        "read slower" | "speak slower" | "talk slower" | "read more slowly" | "speak more slowly" => "mochi-phone speed 0.85",
        "read a little slower" | "read a bit slower" | "speak a little slower" | "speak a bit slower" | "talk a little slower"
        | "talk a bit slower" => "mochi-phone speed 0.9",
        "read faster" | "speak faster" | "talk faster" | "read a little faster" | "read a bit faster" | "speak a little faster"
        | "speak a bit faster" => "mochi-phone speed 1.1",
        _ => return None,
    })
}

struct Asked {
    thread: String,
    command: &'static str,
    /// When its command ran.
    ran: Option<Instant>,
}

static ASKED: std::sync::Mutex<Vec<Asked>> = std::sync::Mutex::new(Vec::new());

/// The final words of a sentence can arrive after its command ran: they are the same request, not a second one.
const SAME: Duration = Duration::from_secs(8);

/// December's words of this turn so far. A sentence that goes on ("lock the browser and ...") takes the command back.
pub(crate) fn heard(thread: &str, words: &str, now: Instant) {
    let command = command_for(words);
    let mut asked = ASKED.lock().unwrap_or_else(|e| e.into_inner());
    if asked.iter().any(|a| a.thread == thread && Some(a.command) == command && a.ran.is_none_or(|at| now.duration_since(at) < SAME)) {
        return;
    }
    asked.retain(|a| a.thread != thread);
    if let Some(command) = command {
        asked.push(Asked { thread: thread.to_string(), command, ran: None });
    }
}

/// The command waiting to run in this call, if any.
pub(crate) fn waiting(thread: &str) -> Option<&'static str> {
    ASKED.lock().unwrap_or_else(|e| e.into_inner()).iter().find(|a| a.thread == thread && a.ran.is_none()).map(|a| a.command)
}

/// Takes it, for the one who runs it: the command once, then `None`.
pub(crate) fn take(thread: &str, now: Instant) -> Option<&'static str> {
    let mut asked = ASKED.lock().unwrap_or_else(|e| e.into_inner());
    let waiting = asked.iter_mut().find(|a| a.thread == thread && a.ran.is_none())?;
    waiting.ran = Some(now);
    Some(waiting.command)
}

/// The command that just ran for December's sentence: anything else the voice tries in that turn wasn't asked for.
pub(crate) fn just_ran(thread: &str, now: Instant) -> Option<&'static str> {
    ASKED.lock().unwrap_or_else(|e| e.into_inner()).iter()
        .find(|a| a.thread == thread && a.ran.is_some_and(|at| now.duration_since(at) < SAME)).map(|a| a.command)
}

/// What the voice hears after the server ran the command itself (it called nothing).
pub(crate) fn note(command: &str, failed: Option<&str>) -> String {
    match failed {
        None => format!("(Server, not December speaking: no command ran, so the server ran what December asked for: {command}. It is \
                         done. If you just said you can't, that was wrong. Say only \"Done.\")"),
        Some(why) => format!("(Server, not December speaking: December's request was tried ({command}) and didn't work: {why}. Tell \
                              them that in one short sentence.)"),
    }
}

/// The call ended.
pub(crate) fn clear(thread: &str) {
    ASKED.lock().unwrap_or_else(|e| e.into_inner()).retain(|a| a.thread != thread);
}

#[cfg(test)]
#[path = "phrases_tests.rs"]
mod tests;
