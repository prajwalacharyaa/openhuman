//! Telling a long answer to the end on a call. The server holds the text, gives the voice one part at a time, checks that the
//! part was really said, and goes on by itself. Left to the voice it stopped: it told a whole day's plan as one line and "there's
//! more" (24 Dec 2026 18:34), and a cough or an "okay" while it read ended the reading. Plain code, no model.

use std::time::{Duration, Instant};

/// A part has about this many words: one long reply speeds up and sounds out of breath.
const PART_WORDS: usize = 110;
/// After a sound, an "okay" or nothing at all: go on.
const GO_ON: Duration = Duration::from_secs(2);
/// December asked something in between: the voice answers it first...
const ANSWER_FIRST: Duration = Duration::from_secs(8);
/// ...and after its answer there is time for a follow-up.
const AFTER_A_QUESTION: Duration = Duration::from_secs(5);
/// In every part's note (what the voice says then is in the chat already).
pub(crate) const PART_MARK: &str = "the server gives it to you part by part";
/// The turn of the command that asked for a text ends first.
const SETTLE: Duration = Duration::from_millis(1500);
/// A part that was sent and never spoken is sent again.
const NEVER_SPOKEN: Duration = Duration::from_secs(12);
/// ...this often, then it waits until December asks for it.
const TRIES: u8 = 3;

/// What December's words while something is told mean for it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Words {
    /// "Okay", "mm", "yes", "go on": keep telling.
    GoOn,
    Stop,
    Other,
}

pub(crate) fn meant(text: &str) -> Words {
    let clean: String = text.to_lowercase().replace('\u{2019}', "'").chars().map(|c| if matches!(c, ',' | '.' | '!' | '?' | '…' | '।' | '-') { ' ' } else { c }).collect();
    let w: Vec<&str> = clean.split_whitespace().collect();
    const NODS: &[&str] = &["okay", "ok", "yes", "yeah", "yep", "ya", "yup", "mm", "mmm", "mhm", "hmm", "hm", "uh", "huh", "um", "ah", "oh", "aha", "right", "good", "nice",
        "great", "cool", "sure", "alright", "fine", "continue", "go", "on", "ahead", "carry", "keep", "going", "reading", "next", "more", "and", "then", "please", "mochi",
        "got", "it", "i", "see", "the", "rest", "read", "हो", "अँ", "हजुर", "ठिक", "ठीक", "छ", "ल", "अनि", "ओके", "हस्", "हुन्छ", "भन", "पढ"];
    const STOPS: &[&str] = &["stop", "enough", "wait", "pause", "quiet", "later", "रोक", "पुग्यो", "पर्ख", "बन्द"];
    if w.is_empty() || w.len() <= 6 && w.iter().all(|x| NODS.contains(x)) {
        Words::GoOn
    } else if w.len() <= 6 && (w.iter().any(|x| STOPS.contains(x)) || w.starts_with(&["hold", "on"])) {
        Words::Stop
    } else {
        Words::Other
    }
}

/// December asks to hear the rest.
fn wants_the_rest(text: &str) -> bool {
    let text = text.to_lowercase();
    ["continue", "go on", "go ahead", "carry on", "keep going", "keep reading", "the rest", "and then"].iter().any(|w| text.contains(w))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum State {
    /// The next part goes out once it is quiet for this long since then.
    Ready(Instant, Duration),
    /// A part went out.
    Telling(Instant),
    /// December said stop, or wants something else done: until they ask for the rest.
    Held,
}

#[derive(Debug, Clone)]
struct Sentence {
    text: String,
    ends_paragraph: bool,
}

#[derive(Debug)]
pub(crate) struct Reader {
    /// What is left to tell; the first `part` of them are being told.
    left: Vec<Sentence>,
    part: usize,
    who: Option<String>,
    said: String,
    now: String,
    state: State,
    started: bool,
    /// A part went out and its turn isn't over.
    out: bool,
    /// The part was sent a second time, for what was left out.
    again: bool,
    /// December asked something in between.
    asked: bool,
    /// Things they said since the last whole part that aren't about it.
    others: u8,
    tries: u8,
    /// "Stop" so far: the sentence may still become "wait, what time was that?".
    stopping: bool,
    /// Word for word (a book, "read it to me").
    exact: bool,
    /// The command that gives what comes after this text (a book).
    next: Option<String>,
    /// What the answer has besides this part: offered after it, in one line.
    rest: Option<String>,
}

/// A text to tell, and what comes after it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Text {
    pub(crate) text: String,
    pub(crate) exact: bool,
    pub(crate) next: Option<String>,
    /// From the top, not on from where it stopped.
    pub(crate) from_start: bool,
}

/// Without the marks nobody says ("**", "## ", "- ").
fn spoken(line: &str) -> String {
    let line = line.trim().trim_start_matches(['#', '>']).trim_start();
    let line = line.strip_prefix("- ").or_else(|| line.strip_prefix("* ")).unwrap_or(line);
    let line = line.replace("**", "").replace('`', "");
    if line.chars().any(char::is_alphanumeric) { line } else { String::new() }
}

fn words(text: &str) -> usize {
    text.split_whitespace().count()
}

/// The text's sentences, and which end a paragraph.
fn sentences(text: &str) -> Vec<Sentence> {
    let mut out: Vec<Sentence> = Vec::new();
    for line in text.lines().map(spoken).filter(|l| !l.is_empty()) {
        let line = line.as_str();
        let (mut from, chars) = (0, line.char_indices().collect::<Vec<_>>());
        for (n, (at, c)) in chars.iter().enumerate() {
            let last_word = line[from..*at].rsplit(' ').next().unwrap_or_default();
            // not in "8.30", nor after "1." or "p.m."
            let ends = matches!(c, '.' | '!' | '?' | '।') && chars.get(n + 1).is_some_and(|(_, next)| next.is_whitespace())
                && !(*c == '.' && (line[from..*at].trim().chars().all(|x| x.is_ascii_digit()) || last_word.contains('.') || last_word.chars().all(char::is_alphabetic) && last_word.len() == 1));
            if ends {
                let end = at + c.len_utf8();
                out.push(Sentence { text: line[from..end].trim().to_string(), ends_paragraph: false });
                from = end;
            }
        }
        if !line[from..].trim().is_empty() {
            out.push(Sentence { text: line[from..].trim().to_string(), ends_paragraph: false });
        }
        if let Some(last) = out.last_mut() {
            last.ends_paragraph = true;
        }
    }
    out
}

fn stems(text: &str) -> Vec<String> {
    text.to_lowercase().split(|c: char| !c.is_alphanumeric()).filter(|w| w.chars().count() >= 4 || w.chars().any(|c| c.is_ascii_digit()))
        .map(|w| w.chars().take(4).collect()).collect()
}

/// Whether `said` has what this sentence says: most of the words that carry something.
fn has(said: &[String], sentence: &str) -> bool {
    let own = stems(sentence);
    own.iter().filter(|w| said.contains(w)).count() * 2 >= own.len()
}

impl Reader {
    /// `None` when there is nothing to tell. `who`: the agent whose answer it is.
    pub(crate) fn new(text: &str, who: Option<String>, now: Instant) -> Option<Self> {
        let left = sentences(text);
        (!left.is_empty()).then(|| Self { left, part: 0, who, said: String::new(), now: String::new(), state: State::Ready(now, Duration::ZERO), started: false,
            out: false, again: false, asked: false, others: 0, tries: 0, stopping: false, exact: false, next: None, rest: None })
    }

    /// An agent's answer: its first part told as it stands, the rest offered. 1 Jan 2027: Samir wrote that HE can't advise, and the
    /// voice, left to its own words, told December that THEY can't buy or sell, and left the dividend's risk out. `None` when the
    /// answer has no first part of its own.
    pub(crate) fn first_part(answer: &str, who: Option<String>, now: Instant) -> Option<Self> {
        let (first, rest) = answer.split_once("(more, only if asked)")?;
        let mut reader = Self::new(first, who, now)?;
        reader.rest = Some(rest.trim().chars().take(4000).collect::<String>()).filter(|r| !r.is_empty());
        Some(reader)
    }

    /// A text the voice asked for with a command: once that command's own turn is over.
    pub(crate) fn of(asked: Text, now: Instant) -> Option<Self> {
        let mut reader = Self::new(&asked.text, None, now)?;
        reader.state = State::Ready(now, SETTLE);
        reader.exact = asked.exact;
        reader.next = asked.next;
        Some(reader)
    }

    /// What was asked for is told: the command that gives what follows it (once).
    pub(crate) fn take_next(&mut self) -> Option<String> {
        if self.done() && self.state != State::Held { self.next.take() } else { None }
    }

    /// What follows, from that command. A stop said meanwhile stays.
    pub(crate) fn follow(&mut self, more: Text, now: Instant) {
        self.left.extend(sentences(&more.text));
        self.next = more.next;
        self.ready(now, Duration::ZERO);
    }

    /// The connection dropped: what the next session goes on with. `None` when it was over or stopped.
    pub(crate) fn rest(&self) -> Option<Text> {
        let text: String = self.left.iter().map(|s| format!("{}{}", s.text, if s.ends_paragraph { "\n" } else { " " })).collect();
        (self.state != State::Held && !self.done()).then(|| Text { text, exact: self.exact, next: self.next.clone(), from_start: true })
    }

    pub(crate) fn telling(&self) -> bool {
        self.out
    }

    /// Everything there is was told.
    pub(crate) fn done(&self) -> bool {
        self.left.is_empty()
    }

    /// What the voice says (each transcript holds the turn's words so far).
    pub(crate) fn mochi(&mut self, text: &str, last: bool) {
        if !self.telling() {
            return;
        }
        self.now = text.to_string();
        self.started = true;
        self.tries = 0;
        if last {
            self.said.push(' ');
            self.said.push_str(&std::mem::take(&mut self.now));
        }
    }

    pub(crate) fn december(&mut self, text: &str, last: bool, now: Instant) {
        if !self.started {
            return; // said while it hadn't begun: not about it
        }
        match meant(text) {
            Words::Stop => {
                self.stopping = !last && (self.stopping || self.state != State::Held);
                self.state = State::Held;
            }
            Words::GoOn => {
                if self.state == State::Held && wants_the_rest(text) {
                    self.state = State::Ready(now, GO_ON);
                    self.others = 0;
                }
            }
            Words::Other => {
                self.asked = true;
                if std::mem::take(&mut self.stopping) || matches!(self.state, State::Ready(..)) {
                    self.state = State::Ready(now, ANSWER_FIRST);
                }
                if last {
                    self.others += 1;
                    if self.others >= 2 {
                        self.state = State::Held; // they are talking about something else now
                    }
                }
            }
        }
    }

    /// Another answer was said in between.
    pub(crate) fn aside(&mut self) {
        self.asked = self.started;
    }

    /// Next once it is quiet for `wait`, unless December stopped it.
    fn ready(&mut self, now: Instant, wait: Duration) {
        if self.state != State::Held {
            self.state = State::Ready(now, wait);
        }
    }

    pub(crate) fn go_on(&mut self, now: Instant) {
        self.state = State::Ready(now, Duration::ZERO);
        self.others = 0;
        self.tries = 0;
        self.asked = false;
    }

    /// The voice's turn ended (`complete`) or was cut off: what was said is taken off what is left.
    pub(crate) fn turn_over(&mut self, complete: bool, now: Instant) {
        let wait = match (self.asked, complete) { (true, true) => AFTER_A_QUESTION, (true, false) => ANSWER_FIRST, _ => GO_ON };
        if !self.out {
            if let State::Ready(..) = self.state {
                self.state = State::Ready(now, wait);
            }
            return;
        }
        let said = format!("{} {}", std::mem::take(&mut self.said), std::mem::take(&mut self.now));
        if said.trim().is_empty() && complete {
            return; // the end of something it said before
        }
        self.out = false;
        let heard = stems(&said);
        let told: Vec<bool> = self.left[..self.part].iter().map(|s| has(&heard, &s.text)).collect();
        if complete {
            let size: usize = self.left[..self.part].iter().map(|s| words(&s.text)).sum();
            let missing: usize = self.left[..self.part].iter().zip(&told).filter(|(_, told)| !**told).map(|(s, _)| words(&s.text)).sum();
            // shortened: what was left out is told after all, once (in another language the words can't be compared: its length counts)
            if !self.again && missing * 3 > size && words(&said) * 5 < size * 4 {
                self.again = true;
                let mut n = 0;
                self.left.retain(|_| { n += 1; n > told.len() || !told[n - 1] });
                self.part = told.iter().filter(|t| !**t).count();
            } else {
                self.again = false;
                self.left.drain(..self.part);
                self.part = 0;
            }
            self.others = 0;
            self.ready(now, if self.asked { wait } else { Duration::ZERO });
        } else {
            // cut off: on from the last sentence it had begun
            let reached = match told.iter().any(|t| *t) {
                // a word that comes again further on isn't how far it got: two sentences not said end it
                true => (0..told.len()).take_while(|n| *n < 2 || told[*n] || told[n - 1] || told[n - 2]).filter(|n| told[*n]).last().unwrap_or(0),
                false => { // told in another language: by its length
                    let mut size = 0;
                    self.left[..self.part].iter().take_while(|s| { size += words(&s.text); size < words(&said) }).count().min(self.part.saturating_sub(1))
                }
            };
            self.left.drain(..reached);
            self.part = 0;
            self.again = false;
            self.ready(now, wait);
        }
    }

    /// The note with the next part, when it is time (`idle`: nobody speaks and nothing else waits).
    pub(crate) fn due(&mut self, now: Instant, idle: bool) -> Option<String> {
        if !idle || self.left.is_empty() {
            return None;
        }
        match self.state {
            State::Ready(at, wait) if now.duration_since(at) >= wait => {}
            State::Telling(at) if now.duration_since(at) >= NEVER_SPOKEN && self.said.is_empty() && self.now.is_empty() => {}
            _ => return None,
        }
        if self.tries >= TRIES {
            self.state = State::Held;
            return None;
        }
        self.tries += 1;
        if self.part == 0 {
            let mut size = 0;
            for s in &self.left {
                self.part += 1;
                size += words(&s.text);
                if size >= PART_WORDS || size * 3 >= PART_WORDS * 2 && s.ends_paragraph {
                    break;
                }
            }
        }
        let part: String = self.left[..self.part].iter().map(|s| format!("{}{}", s.text, if s.ends_paragraph { "\n" } else { " " })).collect();
        let lead = if self.again {
            "You left the lines below out. Say them now too, going straight on.".to_string()
        } else if !self.started {
            match &self.who {
                Some(who) => format!("This is {who}'s own answer: begin with \"{who} says\" and tell it as theirs."),
                None => "Start right with it, without an opening line.".to_string(),
            }
        } else if std::mem::take(&mut self.asked) {
            "You were telling them this before they spoke: come back to it in two or three words (\"so, back to it\") and go on.".to_string()
        } else {
            "Go straight on from where you were, without an opening line.".to_string()
        };
        let last = self.part == self.left.len() && self.next.is_none();
        let rest = self.rest.as_ref().filter(|_| last).map(|rest| format!("\n\n(more, only if asked) {rest}")).unwrap_or_default();
        let end = if !rest.is_empty() {
            "After it, one short line that names what the rest below is about, above all a risk, a deadline or money (\"there's more on the risk, and the \
             date, if you want it\"), then stop. Their questions: answer from the rest. All of it wanted: run mochi-ask --read --start."
        } else if last { "This is the end of it: after it, stop." } else {
            "After it stop talking; the next part comes by itself, so don't ask whether to go on and don't say there is more." };
        let how = if self.exact {
            "word for word, at an easy, even pace with a short pause at each full stop"
        } else {
            "the way you'd explain it to a friend, calmly: every step, time, number and name stays, and who can or can't do something stays exactly as written (\"I can't advise\" is never \"you can't sell\"); nothing shortened or summed up"
        };
        self.asked = false;
        self.state = State::Telling(now);
        self.out = true;
        Some(format!("(Server note, not December speaking: December wants all of this, told properly, and {PART_MARK}. Say ALL of the part below now, to its last \
                      sentence, {how}. {lead} {end} Run no command for it.)\n\n{}{rest}", part.trim()))
    }
}

/// `mochi-ask --read` printed this in front of a text: the server tells it, not the voice.
pub(crate) const READ_MARK: &str = "READ ALOUD:\n";
/// What the voice gets back for that command.
pub(crate) const READ_NOTE: &str = "The server gives you the text part by part, starting in a moment. Say nothing now.";

/// The text in what `mochi-ask --read` or `mochi-books read` printed; `None` when it isn't one (an error, "nothing to read").
pub(crate) fn from_result(command: &str, result: &str) -> Option<Text> {
    if command.contains("mochi-ask") {
        let text = result.trim_start().strip_prefix(READ_MARK)?.to_string();
        return Some(Text { text, exact: true, next: None, from_start: command.contains("--start") });
    }
    if !command.contains("mochi-books") {
        return None;
    }
    let (head, rest) = result.split_once("Read this part aloud")?;
    let (note, body) = rest.split_once("\n\n")?;
    // the book's own id, as mochi-books names it for the next part
    let id = note.split_once("mochi-books read \"").and_then(|(_, r)| r.split('"').next())
        .filter(|id| !id.is_empty() && id.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_')));
    let next = id.filter(|_| !body.contains("(End of the book")).map(|id| format!("mochi-books read {id} --next"));
    let head = if head.contains("continuing") { "" } else { head.trim() };
    Some(Text { text: format!("{head}\n{}", body.trim()), exact: true, next, from_start: true })
}

/// Texts waiting for their call to pick them up: asked for with a command, or left over when the connection dropped.
static ASKED: std::sync::Mutex<Vec<(String, Text, Instant)>> = std::sync::Mutex::new(Vec::new());
/// Older than this it isn't started by itself any more (it is in the chat).
const KEEPS: Duration = Duration::from_secs(600);

pub(crate) fn ask(thread: &str, text: Text, now: Instant) {
    let mut asked = ASKED.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    asked.retain(|(t, _, at)| t != thread && now.saturating_duration_since(*at) < KEEPS);
    asked.push((thread.to_string(), text, now));
}

pub(crate) fn asked(thread: &str, now: Instant) -> Option<Text> {
    let mut asked = ASKED.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let at = asked.iter().position(|(t, _, _)| t == thread)?;
    let (_, text, since) = asked.remove(at);
    (now.saturating_duration_since(since) < KEEPS).then_some(text)
}

/// A text waits for this chat's next session.
pub(crate) fn pending(thread: &str) -> bool {
    ASKED.lock().unwrap_or_else(std::sync::PoisonError::into_inner).iter().any(|(t, _, _)| t == thread)
}

#[cfg(test)]
#[path = "reader_tests.rs"]
mod tests;
