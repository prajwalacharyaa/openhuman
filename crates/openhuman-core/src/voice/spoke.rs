//! Has the voice spoken in a call's chat since December last did? The call loop (`live::ws`) marks and resets it;
//! the voice tool gate reads it, so a mochi-ask request in a turn the voice already announced gets `--said` and no
//! second "I'm looking that up" (2026-12-14: 34 of 103 hand-ons were said twice; December heard the voice change
//! on that second line). Always compiled: the tool gate is built with or without the voice feature.

static SPOKE: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());

/// What December asked for in their laptop or browser this turn, by chat, and whether the gate handed it on already.
/// The voice can't browse, so a search or a file read is the wrong tool for it (2026-12-17: the trading brief, then a
/// web search, then "I'm not able to search the laptop browser from here", before the server handed it on).
static BROWSER_ASKED: std::sync::Mutex<Vec<(String, String, bool)>> = std::sync::Mutex::new(Vec::new());

/// December's words of this turn ask for the browser (`Some`), or the turn is over or about something else (`None`).
pub(crate) fn browser_asked(thread_id: &str, words: Option<&str>) {
    let mut asked = BROWSER_ASKED.lock().unwrap_or_else(|e| e.into_inner());
    let handed = asked.iter().any(|(t, _, handed)| t == thread_id && *handed);
    asked.retain(|(t, _, _)| t != thread_id);
    if let Some(words) = words {
        asked.push((thread_id.to_string(), words.trim().to_string(), handed));
    }
}

/// Is a browser request open in this chat's turn?
pub(crate) fn browser_open(thread_id: &str) -> bool {
    BROWSER_ASKED.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|(t, _, _)| t == thread_id)
}

/// The open browser request: December's words the first time, `Some(None)` once they were taken (handed on).
pub(crate) fn browser_take(thread_id: &str) -> Option<Option<String>> {
    let mut asked = BROWSER_ASKED.lock().unwrap_or_else(|e| e.into_inner());
    let (_, words, handed) = asked.iter_mut().find(|(t, _, _)| t == thread_id)?;
    Some((!std::mem::replace(handed, true)).then(|| words.clone()))
}

/// The same for a question December wants an agent to answer ("ask SY why ..."): the voice passed them the phone instead, or
/// looked up who is on the team, and said "Done" (26 Dec 2026).
static AGENT_ASKED: std::sync::Mutex<Vec<(String, String, bool)>> = std::sync::Mutex::new(Vec::new());

/// December's words of this turn ask an agent something (`Some`), or the turn is over or about something else (`None`).
pub(crate) fn agent_asked(thread_id: &str, words: Option<&str>) {
    let mut asked = AGENT_ASKED.lock().unwrap_or_else(|e| e.into_inner());
    let handed = asked.iter().any(|(t, _, handed)| t == thread_id && *handed);
    asked.retain(|(t, _, _)| t != thread_id);
    if let Some(words) = words {
        asked.push((thread_id.to_string(), words.trim().to_string(), handed));
    }
}

/// Is a question for an agent open in this chat's turn?
pub(crate) fn agent_open(thread_id: &str) -> bool {
    AGENT_ASKED.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|(t, _, _)| t == thread_id)
}

/// The open question: December's words the first time, `Some(None)` once it was handed on.
pub(crate) fn agent_take(thread_id: &str) -> Option<Option<String>> {
    let mut asked = AGENT_ASKED.lock().unwrap_or_else(|e| e.into_inner());
    let (_, words, handed) = asked.iter_mut().find(|(t, _, _)| t == thread_id)?;
    Some((!std::mem::replace(handed, true)).then(|| words.clone()))
}

/// Chats whose open request (above) is a plan. The voice met "plan my day" by opening the calendar again and again, made up a few
/// lines itself, or never ended its turn, so no reminder came (25 Dec 2026): the first such lookup hands the request on instead.
static PLAN_ASKED: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());

/// December's words of this turn (`None`: it is over): what they ask for that only Mochi's working part can do.
pub(crate) fn work_asked(thread_id: &str, words: &str, browser: bool, plan: bool) {
    browser_asked(thread_id, (browser || plan).then_some(words));
    agent_asked(thread_id, crate::voice::phrases::asks_agent(words).then_some(words));
    let mut plans = PLAN_ASKED.lock().unwrap_or_else(|e| e.into_inner());
    plans.retain(|t| t != thread_id);
    if plan {
        plans.push(thread_id.to_string());
    }
}

/// The model ended a turn. Gemini sometimes ends one BEFORE the command it leads to (28 Dec 2026: "ask SY ..." was forgotten
/// there, and the phone was passed on), so a browser request or a plan stays open until the voice has said something, and a
/// question for an agent until December speaks again ([`new_words`]).
pub(crate) fn turn_over(thread_id: &str) {
    if since_december(thread_id) {
        browser_asked(thread_id, None);
        PLAN_ASKED.lock().unwrap_or_else(|e| e.into_inner()).retain(|t| t != thread_id);
    }
}

/// December starts a new turn (or the call ended): nothing they asked before is open.
pub(crate) fn new_words(thread_id: &str) {
    work_asked(thread_id, "", false, false);
}

/// Is a plan asked for in this chat's turn?
pub(crate) fn plan_open(thread_id: &str) -> bool {
    PLAN_ASKED.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|t| t == thread_id)
}

/// The voice said something in this chat's call.
pub(crate) fn mark(thread_id: &str) {
    let mut spoke = SPOKE.lock().unwrap_or_else(|e| e.into_inner());
    if !spoke.iter().any(|t| t == thread_id) {
        spoke.push(thread_id.to_string());
    }
}

/// How often each command ran in a chat's call since December last spoke.
static REPEATS: std::sync::Mutex<Vec<(String, String, u32)>> = std::sync::Mutex::new(Vec::new());

/// The same command this many times without a word from December in between is a loop, not work.
pub(crate) const SAME_COMMAND: u32 = 3;

/// Is this command the same one again and again? On 26 Dec 2026 the voice wrote and undid one made-up note 45 times in a
/// minute, and its undo ended up taking December's dinner out of the calendar.
pub(crate) fn going_round(thread_id: &str, command: &str) -> bool {
    let command = command.split_whitespace().collect::<Vec<_>>().join(" ");
    let mut ran = REPEATS.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(seen) = ran.iter_mut().find(|(t, c, _)| t == thread_id && *c == command) {
        seen.2 += 1;
        return seen.2 > SAME_COMMAND;
    }
    ran.push((thread_id.to_string(), command, 1));
    false
}

/// December spoke (or the session ended): the voice hasn't said anything since.
pub(crate) fn reset(thread_id: &str) {
    REPEATS.lock().unwrap_or_else(|e| e.into_inner()).retain(|(t, _, _)| t != thread_id);
    SPOKE.lock().unwrap_or_else(|e| e.into_inner()).retain(|t| t != thread_id);
}

/// Has the voice spoken in this chat since December's last words?
pub(crate) fn since_december(thread_id: &str) -> bool {
    SPOKE.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|t| t == thread_id)
}
