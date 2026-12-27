//! Short phone sentences that mean one command and nothing else ("lock the browser", "read slower"). The voice model kept
//! doing something else with them, or nothing (voice tests of 22 and 23 Dec 2026: "Lock the browser on my laptop" handed on
//! a request from a call six days old; "Read a little slower" got "I don't have a tool"). Here the sentence decides: the
//! tool gate runs its command whatever the model asked for, and the call runs it when the model called nothing. Only a
//! whole sentence counts, so "open the browser and find me a heater" is never taken for one of these. No AI.
//! 24 Dec 2026: questions about what waits, an agent or a company too ("do I have any decisions to make" read the morning
//! brief and answered with pull requests). `mochi-now` has the answer, and it is said, not "Done."

use std::time::{Duration, Instant};

/// Names December can ask about ("what is Samir doing", "JiguBites status"): how it is said, and its id for `mochi-now about`.
static NAMES: std::sync::Mutex<Vec<(String, String)>> = std::sync::Mutex::new(Vec::new());

/// What speech recognition makes of names it doesn't know.
const MISHEARD: &[(&str, &str)] = &[
    ("jigu bites", "jigubites"), ("jiggu bites", "jigubites"), ("jiggy bites", "jigubites"), ("jigo bites", "jigubites"),
    ("jigubite", "jigubites"), ("jigu bite", "jigubites"), ("gigabytes", "jigubites"), ("giga bites", "jigubites"),
    ("sameer", "samir"), ("sammir", "samir"),
];

/// Learns the agents and companies there are, when a call starts (a new one needs no new engine).
pub(crate) fn learn(workspace_dir: &std::path::Path) {
    let mut names = Vec::new();
    for file in std::fs::read_dir(workspace_dir.join("voice-agents")).into_iter().flatten().flatten() {
        let name = file.file_name().to_string_lossy().to_lowercase();
        if let Some(id) = name.strip_suffix(".md") {
            names.push((id.replace(['-', '_'], " "), id.to_string()));
            let text = std::fs::read_to_string(file.path()).unwrap_or_default();
            if let Some(display) = text.lines().find_map(|l| l.strip_prefix("display:")) {
                names.push((display.trim().to_lowercase(), id.to_string()));
            }
        }
    }
    if let Some(home) = workspace_dir.parent() {
        for folder in std::fs::read_dir(home.join("projects/companies")).into_iter().flatten().flatten() {
            let id = folder.file_name().to_string_lossy().to_lowercase();
            if folder.path().is_dir() && !id.starts_with('.') {
                names.push((id.replace(['-', '_'], " "), id));
            }
        }
    }
    for (said, id) in MISHEARD {
        if names.iter().any(|(_, known)| known == id) {
            names.push((said.to_string(), id.to_string()));
        }
    }
    *NAMES.lock().unwrap_or_else(|e| e.into_inner()) = names;
}

/// "Where am I?": only the name of the place comes back, never the numbers.
const WHERE: &str = "mochi-phone location --place";

/// Whether this command's output is an answer to say, not something that was done.
pub(crate) fn answers(command: &str) -> bool {
    command.starts_with("mochi-now ") || command == WHERE
}

/// A question `mochi-now` answers. `said`: the sentence without its politeness, in lower case.
fn question_for(said: &str) -> Option<String> {
    let mut s = format!(" {said} ").replace(" what's ", " what is ").replace(" how's ", " how is ").replace(" who's ", " who is ");
    for tail in [" right now ", " right ", " today ", " at the moment ", " currently "] {
        if s.ends_with(tail) && s.trim() != "what changed today" && s.trim() != "what is new today" && s.trim() != "what happened today" {
            s.truncate(s.len() - tail.len() + 1);
        }
    }
    let s = s.trim();
    match s {
        "show me around" | "give me a tour" | "take me around" | "give me the tour" | "what changed today" | "what is new today"
        | "what happened today" | "show me what changed today" | "show me what changed" | "tell me what changed today" => return Some("mochi-now tour".into()),
        "put me back" | "bring me back" | "take me back" | "put me back where i was" | "bring me back where i was"
        | "take me back where i was" | "bring me back to where i was" | "put me back to where i was" | "take me back to where i was"
        | "bring the ui back" | "put the ui back" | "bring the page back" | "put the page back" => return Some("mochi-now back".into()),
        "what needs me" | "what needs my attention" | "does anything need me" | "does anything need my attention"
        | "is there anything important" | "anything important" | "is anything important" | "is something important"
        | "is there anything i need to know" | "anything i need to know" | "is there anything i should know" | "anything i should know"
        | "is anything urgent" | "is there anything urgent" | "anything urgent" | "what did i miss" | "did i miss anything" => return Some("mochi-now attention".into()),
        // "for me" is gone already (`bare`)
        "what is waiting" | "what is waiting on me" | "what waits" | "is anything waiting" | "anything waiting" | "is there anything waiting"
        | "is something waiting" => return Some("mochi-now decisions".into()),
        "what is this decision about" | "what is that decision about" | "tell me about this decision" | "tell me more about this decision"
        | "explain this decision" | "explain that decision" | "why this decision" => return Some("mochi-now why".into()),
        _ => {}
    }
    let words: Vec<&str> = s.split(' ').collect();
    // "do I have any decisions to make", "does anything need my approval", "what do I have to decide"
    let about = words.iter().any(|w| matches!(*w, "decision" | "decisions" | "decide" | "approval" | "approvals" | "approve"));
    let else_ = words.iter().any(|w| matches!(*w, "and" | "then" | "did" | "made" | "github" | "pull" | "if" | "why" | "don't" | "not" | "yes" | "no" | "should" | "yesterday"));
    let asks = ["do i have", "do we have", "have i got", "does anything need", "is there any", "are there any", "is there a", "any ", "what needs", "what is there", "what decisions",
        "which decisions", "what do i have to", "what do i need to", "what is waiting", "what are my", "what are the", "tell me my", "tell me the", "tell me about my", "read me my",
        "read me the", "is anything waiting", "how many", "check my", "check the", "check if i have"].iter().any(|start| s.starts_with(start));
    if about && !else_ && asks && words.len() <= 12 {
        return Some("mochi-now decisions".into());
    }
    let mut names = NAMES.lock().unwrap_or_else(|e| e.into_inner()).clone();
    names.push(("the server".into(), String::new()));
    names.push(("server".into(), String::new()));
    // 25 Dec 2026: "is Hermes finished?" got the status of Mochi's own job, twice wrong. The workshop keeps its own records.
    for said in ["hermes", "openmochi", "open mochi", "the workshop", "the openmochi workshop"] {
        names.push((said.into(), "hermes".into()));
    }
    for said in ["my shares", "my portfolio", "my holdings"] {
        names.push((said.into(), "shares".into()));
    }
    names.sort_by_key(|(name, _)| std::cmp::Reverse(name.len()));
    for (name, id) in names {
        let shape = format!(" {s} ").replace(&format!(" {name}'s "), " X ").replace(&format!(" {name} "), " X ");
        if !shape.contains(" X ") {
            continue;
        }
        let known = matches!(shape.trim(), "what is X doing" | "what is X working on" | "what is X up to" | "what X is doing" | "show me what X is doing"
            | "tell me what X is doing" | "X status" | "status of X" | "what is X status" | "what is the X status" | "what is the status of X" | "tell me X status"
            | "show me X status" | "show me the status of X" | "tell me the status of X" | "how is X" | "how is X doing" | "how is X going"
            | "what is happening with X" | "what is happening in X" | "what is happening at X" | "what is happening on X" | "what is going on with X"
            | "what is going on in X" | "what is going on at X" | "is X ok" | "is X okay" | "is X fine" | "is X up" | "is X down" | "is X working" | "is X running"
            | "X errors" | "X logs" | "show me X errors" | "show me X logs" | "show me the X logs" | "show me the X errors" | "any errors on X" | "any errors in X"
            | "are there any errors on X" | "are there any errors in X");
        // 24 Dec 11:53: "I'll check JiguBites site and tell me the log. Are there any recent log?" started a watch and heard "nothing new"
        let has = |list: &[&str]| words.iter().any(|w| list.contains(w));
        // "log into JiguBites" is signing in, not its log
        let sign_in = words.windows(2).any(|w| w[0] == "log" && matches!(w[1], "in" | "into" | "out" | "on" | "onto" | "me"));
        let logs = !sign_in && has(&["log", "logs", "error", "errors"]) && has(&["check", "tell", "show", "any", "what", "open", "read", "see", "look", "is", "are"])
            && !has(&["fix", "when", "if", "why", "watch", "send", "mail", "delete", "clear", "save", "write", "add", "yesterday"]);
        // "what ideas does Samir have for MNBBL", "open Samir's latest idea"
        let ideas = has(&["idea", "ideas"]) && has(&["what", "which", "any", "open", "show", "tell", "read"]) && !has(&["you", "i", "my", "new", "ask", "give", "think"]);
        // "has Hermes finished the clothing store website", "how far is Hermes": a question, not work to pass on
        let finished = id == "hermes" && words.len() <= 14
            && ["is ", "has ", "did ", "how ", "what ", "when will ", "any ", "tell me if ", "check if ", "check whether "].iter().any(|start| s.starts_with(start))
            && has(&["finished", "finish", "done", "complete", "completed", "ready", "progress", "far", "update", "updates", "doing", "status", "working", "still"])
            && !has(&["ask", "and", "then", "make", "add", "send", "why", "you", "should"]);
        let worth = id == "shares" && matches!(shape.trim(), "how are X" | "how are X doing" | "how are X today" | "what are X worth" | "what is X worth" | "how much are X worth"
            | "how much is X worth" | "anything about X" | "is there anything i need to know about X" | "is there anything i should know about X");
        let known = known || finished || worth || words.len() <= 18 && (logs || ideas);
        return known.then(|| if id.is_empty() { "mochi-now server".to_string() } else { format!("mochi-now about {id}") });
    }
    None
}

/// "Ask SY why ...": one of the agents is to answer, not to come on the line ("ask Samir to talk to me").
pub(crate) fn asks_agent(words: &str) -> bool {
    let said = format!(" {} ", bare(words));
    if [" talk ", " speak ", " phone ", " pass ", " put ", " line ", " don't ask ", " not ask ", " never ask "].iter().any(|w| said.contains(w)) {
        return false;
    }
    NAMES.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|(name, _)| said.contains(&format!(" ask {name} ")))
}

/// The command a whole sentence means, or `None`.
pub(crate) fn command_for(words: &str) -> Option<String> {
    let said = bare(words);
    phone_command(&said).map(str::to_string).or_else(|| question_for(&said))
}

/// The sentence in lower case, without "can you", "please", "for me" and the like.
fn bare(words: &str) -> String {
    let clean: String = words.to_lowercase().replace('\u{2019}', "'").chars().map(|c| if c.is_alphanumeric() || c == '\'' { c } else { ' ' }).collect();
    let mut w: Vec<&str> = clean.split_whitespace().collect();
    loop {
        let before = w.len();
        for start in [&["can", "you"][..], &["could", "you"], &["hey"], &["ok"], &["okay"], &["mochi"], &["please"], &["now"], &["just"], &["so"], &["and"]] {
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
    w.join(" ")
}

fn phone_command(said: &str) -> Option<&'static str> {
    Some(match said {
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
        // 26 Dec 2026: "nothing is running right now", and the page stayed shut
        "show me what you are working on" | "show me what you're working on" | "show me what you are working on right" /* "right now", `bare` */
        | "show me what you're working on right" | "show me what you are doing" | "show me what you're doing" | "show me what you are doing right"
        | "show me what you're doing right" | "show me your work" | "show your work" | "show me the work you are doing"
        | "show me the work you're doing" => "mochi-phone screen doing",
        // 26 Dec 2026: "I don't have access to your GPS", every time, with the phone right there
        "where am i" | "where am i right" /* "right now", `bare` */ | "where am i at" | "where am i at the moment" | "where am i currently" | "what's my location"
        | "what is my location" | "what's my current location" | "what is my current location" | "tell me where i am" | "do you know where i am"
        | "which place am i in" | "which place is this where i am" => WHERE,
        _ => return None,
    })
}

/// Going through the decisions: "next", "later" and "why" mean something only shortly after one was read out.
static WALK: std::sync::Mutex<Vec<(String, Instant)>> = std::sync::Mutex::new(Vec::new());
const WALK_FOR: Duration = Duration::from_secs(180);

/// Reading out a decision opens the walk for the next words.
fn walk_on(thread: &str, command: &str, now: Instant) {
    let step = matches!(command, "mochi-now decisions" | "mochi-now next" | "mochi-now later" | "mochi-now why");
    let mut walk = WALK.lock().unwrap_or_else(|e| e.into_inner());
    if step || answers(command) {
        walk.retain(|(t, _)| t != thread);
    }
    if step {
        walk.push((thread.to_string(), now));
    }
}

/// The voice (or the server for it) runs this command now. True: the very same question was just looked up, so it is not
/// run again (24 Dec 2026 18:08: a reminder and December's words came together, each got its own full answer).
pub(crate) fn ran(thread: &str, command: &str, now: Instant) -> bool {
    walk_on(thread, command, now);
    if !answers(command) {
        return false;
    }
    let mut asked = ASKED.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(a) = asked.iter_mut().find(|a| a.thread == thread && a.command == command) {
        let fresh = a.ran.is_some_and(|at| now.duration_since(at) < AGAIN);
        if fresh && a.started && !matches!(command, "mochi-now next" | "mochi-now later") {
            return true;
        }
        a.own |= a.ran.is_some() && !fresh;
        a.started = true;
        a.ran = Some(now);
    } else if !asked.iter().any(|a| a.thread == thread && a.ran.is_none()) {
        // the voice was quicker than its transcript: December's words come after the lookup they asked for, and must not
        // ask for it again (13:54: "do I have any decisions to make?" was answered twice)
        asked.retain(|a| a.thread != thread);
        asked.push(Asked { thread: thread.to_string(), command: command.to_string(), ran: Some(now), own: true, started: true });
    }
    false
}

/// What the voice hears instead of the second lookup.
pub(crate) const LOOKED_UP: &str = "Not run: this was looked up a moment ago and nothing has changed. If you have told December the answer, say nothing now, \
not one word; if you haven't, say it once.";

/// What the voice has said since December's last words. When it answered a question without the lookup it means, the
/// server looks it up and speaks only if the voice missed it or had it wrong (24 Dec 2026 14:09: every answer came twice).
#[derive(Default)]
pub(crate) struct Said {
    whole: String,
    now: String,
    over: bool,
}

impl Said {
    /// December's words. The final ones come after the voice's answer, so only a finished turn makes them a new request.
    pub(crate) fn december(&mut self) {
        if std::mem::take(&mut self.over) {
            self.whole.clear();
            self.now.clear();
        }
    }

    pub(crate) fn mochi(&mut self, text: &str, last: bool) {
        self.now = text.to_string();
        if last {
            self.whole.push(' ');
            self.whole.push_str(&std::mem::take(&mut self.now));
        }
    }

    pub(crate) fn turn_over(&mut self) {
        let now = std::mem::take(&mut self.now);
        self.whole.push(' ');
        self.whole.push_str(&now);
        self.over = true;
    }

    /// Still answering: what is missing can only be judged at the end.
    pub(crate) fn speaking(&self) -> bool {
        !self.over && !(self.whole.trim().is_empty() && self.now.trim().is_empty())
    }

    pub(crate) fn words(&self) -> String {
        format!("{} {}", self.whole, self.now).trim().to_string()
    }
}

/// Whether what the voice `said` already is what the server `found`: most of its own words that carry something are in it.
pub(crate) fn already_said(found: &str, said: &str) -> bool {
    const EMPTY: &[&str] = &["about", "after", "also", "another", "are", "everything", "first", "have", "just", "more", "other", "others", "regarding", "right",
        "second", "should", "some", "that", "them", "there", "these", "they", "this", "today", "whether", "which", "will", "with", "would", "your", "you've", "you"];
    let none = |text: &str| format!(" {} ", bare(text)).replace(" nothing else ", " ").split(' ').any(|w| matches!(w, "nothing" | "none")) || bare(text).contains("no decisions");
    fn stems(text: &str) -> Vec<String> {
        let mut out: Vec<String> = Vec::new();
        for w in text.to_lowercase().replace('\u{2019}', "'").split(|c: char| !c.is_alphanumeric() && c != '\'') {
            let w = w.trim_end_matches("'s");
            if (w.chars().count() >= 4 || w.chars().any(|c| c.is_ascii_digit())) && !EMPTY.contains(&w) {
                let stem: String = w.chars().take(4).collect();
                if !out.contains(&stem) {
                    out.push(stem);
                }
            }
        }
        out
    }
    let (theirs, ours) = (stems(found), stems(said));
    let same = ours.iter().filter(|w| theirs.contains(w)).count();
    let first = found.split("Detail:").next().unwrap_or(found);
    none(first) == none(said) && same >= 3.min(theirs.len()).max(1) && same * 2 >= ours.len()
}

fn walk_command(thread: &str, words: &str, now: Instant) -> Option<String> {
    if !WALK.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|(t, at)| t == thread && now.duration_since(*at) < WALK_FOR) {
        return None;
    }
    let command = match bare(words).as_str() {
        "next" | "next one" | "the next one" | "next decision" | "the next decision" | "go to the next one" | "go on" | "what's next" | "what is next"
        | "next please" => "mochi-now next",
        "later" | "leave it for later" | "leave it" | "skip" | "skip it" | "skip this" | "skip this one" | "not" /* "not now", `bare` */ | "do it later" | "i'll do it later"
        | "leave that for later" | "remind me later" | "maybe later" => "mochi-now later",
        "why" | "but why" | "why is that" | "why so" | "tell me why" | "what's the reason" | "what is the reason" | "tell me more" | "explain it"
        | "explain that" => "mochi-now why",
        _ => return None,
    };
    Some(command.to_string())
}

/// What December points at on the web page of this call, and since when (`ClientFrame::Point`).
static POINTS: std::sync::Mutex<Vec<(String, Instant)>> = std::sync::Mutex::new(Vec::new());
const POINTS_FOR: Duration = Duration::from_secs(300);

pub(crate) fn point(thread: &str, on: bool, now: Instant) {
    let mut points = POINTS.lock().unwrap_or_else(|e| e.into_inner());
    points.retain(|(t, _)| t != thread);
    if on {
        points.push((thread.to_string(), now));
    }
}

/// Reads what is pointed at.
pub(crate) const THIS: &str = "mochi-now this";

/// Told once in a call, when December first points at something: that they do, never what. It is not answered.
pub(crate) const POINT_NOTE: &str = "(Server, only for you to know, not December speaking: say nothing about this. December has Mochi's page open \
and their mouse is on something there. When they ask about \"this\", an error or what they see, run mochi-now this first: it reads what they \
point at. Never say you can't see it, and don't ask for the camera or for them to read it out, before you have run it.)";

/// "What is this?", "what does that error mean?", "why is it so high?" while something is pointed at.
fn pointed_command(thread: &str, words: &str, now: Instant) -> Option<String> {
    if !POINTS.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|(t, at)| t == thread && now.duration_since(*at) < POINTS_FOR) {
        return None;
    }
    // "can't you see this error?" (24 Dec 18:13: answered with "I can't see your screen" right after the error was explained)
    let sees = bare(words);
    let sees = ["can't you ", "cannot you ", "don't you ", "do you ", "didn't you ", "couldn't you "].iter().find_map(|s| sees.strip_prefix(s)).unwrap_or(&sees);
    if let Some(what) = sees.strip_prefix("see ").or_else(|| sees.strip_prefix("read ")) {
        let w: Vec<&str> = what.split_whitespace().collect();
        if w.len() <= 5 && (matches!(w[0], "this" | "that" | "these" | "those" | "it") || matches!(w[..], ["the", "error" | "message" | "warning" | "card" | "number"]))
            && !w.iter().any(|x| matches!(*x, "movie" | "song" | "video" | "tonight" | "tomorrow" | "to"))
        {
            return Some(THIS.to_string());
        }
    }
    let said = format!("{} ", bare(words)).replace("what's ", "what is ").replace("why's ", "why is ");
    // "so here in the screen I am seeing, what is this error about?" (24 Dec 13:55: it tried the camera instead)
    let said = ["what is this ", "what is that ", "what does this ", "what does that "].iter().filter_map(|q| said.find(&format!(" {q}"))).min()
        .filter(|_| ["screen", "page", "seeing", "see", "looking", "here"].iter().any(|w| said.split(' ').any(|x| x == *w)))
        .map_or(said.clone(), |at| said[at + 1..].to_string());
    let w: Vec<&str> = said.split_whitespace().collect();
    let this = w.iter().any(|x| matches!(*x, "this" | "that" | "these" | "those"));
    let it = said.starts_with("what is it ") || said.starts_with("what does it mean ") || said.starts_with("explain it ") || said.starts_with("why is it ");
    let asks = ["what is ", "what are ", "what does ", "what do ", "what about ", "why is ", "why are ", "why does ", "why did ", "explain ", "tell me about ",
        "tell me what ", "tell me more about ", "how is ", "how bad is ", "how do i fix ", "is this ", "is that ", "are these ", "are those ", "should i worry about "]
        .iter().any(|start| said.starts_with(start));
    // "what is that song you told me about": more than a pointed finger
    let talk = w.iter().any(|x| matches!(*x, "you" | "we" | "he" | "she" | "they" | "yesterday" | "song" | "and" | "then"));
    ((this && asks || it) && !talk && w.len() <= 12).then(|| THIS.to_string())
}

struct Asked {
    thread: String,
    command: String,
    /// When its command ran.
    ran: Option<Instant>,
    /// The voice looked it up by itself, before December's words were there: it may look up more in the same breath.
    own: bool,
    /// Its command has really been started, not only chosen (`take`).
    started: bool,
}

static ASKED: std::sync::Mutex<Vec<Asked>> = std::sync::Mutex::new(Vec::new());

/// What else the voice tries this soon after a command ran belongs to the same sentence.
const SAME: Duration = Duration::from_secs(8);
/// The same lookup this soon after itself is the same question.
const AGAIN: Duration = Duration::from_secs(6);
/// Words of a sentence still coming in right after its command ran are the same request, not a second one.
const STILL_COMING: Duration = Duration::from_secs(3);

fn any_command(thread: &str, words: &str, now: Instant) -> Option<String> {
    walk_command(thread, words, now).or_else(|| pointed_command(thread, words, now)).or_else(|| command_for(words))
}

/// December's words of this turn so far. A sentence that goes on ("lock the browser and ...") takes the command back.
pub(crate) fn heard(thread: &str, words: &str, now: Instant) {
    let command = any_command(thread, words, now);
    let mut asked = ASKED.lock().unwrap_or_else(|e| e.into_inner());
    if asked.iter().any(|a| a.thread == thread && Some(&a.command) == command.as_ref() && a.ran.is_none_or(|at| now.duration_since(at) < STILL_COMING)) {
        return;
    }
    asked.retain(|a| a.thread != thread);
    if let Some(command) = command {
        asked.push(Asked { thread: thread.to_string(), command, ran: None, own: false, started: false });
    }
}

/// The turn's final words. They come after the voice has answered, a minute later for a tour: never a second request.
pub(crate) fn heard_final(thread: &str, words: &str, now: Instant) {
    let command = any_command(thread, words, now);
    let known = command.is_some()
        && ASKED.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|a| a.thread == thread && Some(&a.command) == command.as_ref());
    if !known {
        heard(thread, words, now);
    }
}

/// The command waiting to run in this call, if any.
pub(crate) fn waiting(thread: &str) -> Option<String> {
    ASKED.lock().unwrap_or_else(|e| e.into_inner()).iter().find(|a| a.thread == thread && a.ran.is_none()).map(|a| a.command.clone())
}

/// Takes it, for the one who runs it: the command once, then `None`.
pub(crate) fn take(thread: &str, now: Instant) -> Option<String> {
    let mut asked = ASKED.lock().unwrap_or_else(|e| e.into_inner());
    let waiting = asked.iter_mut().find(|a| a.thread == thread && a.ran.is_none())?;
    waiting.ran = Some(now);
    waiting.started = false;
    let command = waiting.command.clone();
    drop(asked);
    walk_on(thread, &command, now);
    Some(command)
}

/// The command that just ran for December's sentence: anything else the voice tries in that turn wasn't asked for.
pub(crate) fn just_ran(thread: &str, now: Instant) -> Option<String> {
    ASKED.lock().unwrap_or_else(|e| e.into_inner()).iter()
        .find(|a| a.thread == thread && !a.own && a.ran.is_some_and(|at| now.duration_since(at) < SAME)).map(|a| a.command.clone())
}

/// Runs a phrase's command: what it printed, or why it failed.
pub(crate) async fn run(command: &str) -> Result<String, String> {
    let mut words = command.split(' ');
    let ran = tokio::time::timeout(Duration::from_secs(30), tokio::process::Command::new(words.next().unwrap_or_default())
        .args(words).kill_on_drop(true).output()).await;
    match ran {
        Ok(Ok(out)) if out.status.success() => Ok(String::from_utf8_lossy(&out.stdout).trim().to_string()),
        Ok(Ok(out)) => Err(String::from_utf8_lossy(&out.stderr).trim().chars().take(200).collect()),
        _ => Err("no answer".to_string()),
    }
}

/// What the voice hears after the server ran the command itself (it called nothing).
pub(crate) fn note(command: &str, ran: Result<&str, &str>) -> String {
    match ran {
        Ok(found) if answers(command) => format!("(Server, not December speaking: the server looked up what December just asked ({command}). \
                         Tell them this now in your own short words, the point first; if you said something else, this is right and that was \
                         wrong:\n{found})"),
        Ok(_) => format!("(Server, not December speaking: no command ran, so the server ran what December asked for: {command}. It is \
                         done. If you just said you can't, that was wrong. Say only \"Done.\")"),
        Err(why) => format!("(Server, not December speaking: December's request was tried ({command}) and didn't work: {why}. Tell \
                              them that in one short sentence.)"),
    }
}

/// The call ended.
pub(crate) fn clear(thread: &str) {
    ASKED.lock().unwrap_or_else(|e| e.into_inner()).retain(|a| a.thread != thread);
    WALK.lock().unwrap_or_else(|e| e.into_inner()).retain(|(t, _)| t != thread);
    point(thread, false, Instant::now());
}

/// Sent when a call has begun, something matters and December has said nothing yet.
pub(crate) const OPEN_NOTE: &str = "(Server, not December speaking: the call has just begun and December hasn't said anything yet. Greet \
them in two or three words, then tell them what matters right now (it is in your instructions), the most urgent first, in one or two \
short sentences. Then stop and listen.)";

/// The part of the call's instructions with what matters now (`mochi-now start`).
pub(crate) fn opening_block(found: &str) -> String {
    format!("What matters right now, from the server's records (not said to December yet):\n{found}\nBring it up once, early in this call, \
             the most urgent first, in one or two short sentences. If December opens with a request, do that first. For more about a decision: \
             mochi-now decisions. Only December's own finger answers one: never say it is approved, sent or done.")
}

#[cfg(test)]
#[path = "phrases_tests.rs"]
mod tests;
