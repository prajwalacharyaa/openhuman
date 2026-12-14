//! Has the voice spoken in a call's chat since December last did? The call loop (`live::ws`) marks and resets it;
//! the voice tool gate reads it, so a mochi-ask request in a turn the voice already announced gets `--said` and no
//! second "I'm looking that up" (2026-12-14: 34 of 103 hand-ons were said twice; December heard the voice change
//! on that second line). Always compiled: the tool gate is built with or without the voice feature.

static SPOKE: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());

/// The voice said something in this chat's call.
pub(crate) fn mark(thread_id: &str) {
    let mut spoke = SPOKE.lock().unwrap_or_else(|e| e.into_inner());
    if !spoke.iter().any(|t| t == thread_id) {
        spoke.push(thread_id.to_string());
    }
}

/// December spoke (or the session ended): the voice hasn't said anything since.
pub(crate) fn reset(thread_id: &str) {
    SPOKE.lock().unwrap_or_else(|e| e.into_inner()).retain(|t| t != thread_id);
}

/// Has the voice spoken in this chat since December's last words?
pub(crate) fn since_december(thread_id: &str) -> bool {
    SPOKE.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|t| t == thread_id)
}
