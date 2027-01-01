//! Catches the live model saying it handed work to Claude without doing it.
//!
//! Voice hands work it can't do (GitHub projects, code, server files) to
//! Claude by running `mochi-ask` with its shell tool (the server's command
//! that posts the request into the typed chat). A realtime model sometimes only *says*
//! "Claude is on it" and never makes the call, so the user waits for an answer
//! that will never come. This tracks each turn: when the model's words claim a
//! handoff and the turn completes with no handoff call, it returns a short
//! correction for the caller to send to the model, once per turn.
//!
//! [`LookupCheck`] does the same for turns that needed a tool and ran none: a
//! question about something current (news, prices, weather, "the latest")
//! answered from the model's own knowledge, which is about a year old, and
//! giving in to a pushback ("you're right, I stand corrected") without checking.
//!
//! It also brings Claude's answer back: when the typed-chat turn `mochi-ask`
//! started for this call's thread finishes, [`claude_reply_note`] is the note
//! that makes the live model say the answer without being asked. The same goes
//! for what December types into this chat during the call (a pasted CV, say):
//! the live model never sees typed messages, so it's told one arrived (not its
//! text, which may hold personal details) and then hears Claude's answer.

use std::time::{Duration, Instant};

use crate::web_chat::WebChannelEvent;

/// Tools a handoff runs through. The event carries no arguments, so any shell
/// call in a turn that claims a handoff counts as the `mochi-ask` call.
const HANDOFF_TOOLS: &[&str] = &["shell", "spawn_async_subagent"];

/// Sent to the live model when it claimed a handoff it didn't make.
pub(crate) const NUDGE: &str = "(Server check, not December speaking: you said you're on it, but you did not \
run mochi-ask, so nothing was handed on and nobody is working on it. Run mochi-ask now with your shell tool, \
with December's full request and the context it needs, then say only \"On it.\" and never who does it. If you already \
handed this same request on earlier in this call, don't call it again, and say nothing about it.)";

/// The web-chat `client_id` `mochi-ask` (tiny-setup) sends its requests as.
pub(crate) const ASK_CLIENT: &str = "mochi-ask";

/// Most of Claude's answer passed into the call; the rest stays in the chat.
const MAX_ANSWER_CHARS: usize = 12000;

/// Sent when December starts a typed turn in this call's chat.
pub(crate) const TYPED_NOTE: &str = "(Server note, not December speaking: December just typed or pasted a \
message into this chat, and it's being worked on. Its text didn't reach you: if December asks about it, hand \
that question on with mochi-ask (Claude sees the chat). Say only \"Got it.\"; never say you can't \
see the chat, and never ask December to say or paste it again. The answer will come to you.)";

/// Told to the call when Claude starts on something December just approved on their phone (a browser task): the
/// voice had no way to know and said "I'm still waiting for your approval" after the tap (2026-12-12 22:12).
pub(crate) const APPROVED_NOTE: &str = "(Server note, not December speaking: December just approved it on their \
phone and it's being done now. Say nothing about it now (no \"it's underway\", no \"I'll update you\"): the \
result comes by itself. Never say you're still waiting for their approval; if they ask, say it's under way.)";

/// The most of a typed message passed into the call.
const MAX_TYPED_CHARS: usize = 600;

/// Sent when December types into this call's chat, with what they typed (2026-11-21: December pasted their
/// LinkedIn link in the chat and asked the voice to check it; the voice, told it couldn't see the text, said three
/// times it "can't access the chat"). Phone numbers are taken out first: they never go to Gemini.
pub(crate) fn typed_text_note(typed: &str) -> String {
    let typed: String = strip_phone_numbers(typed.trim()).chars().take(MAX_TYPED_CHARS).collect();
    format!(
        "(Server note, not December speaking: December just typed or pasted this into the chat, and it's being \
         worked on: \"{typed}\". You can see it now: use it when December asks about it (a link, a name, a \
         number). Say only \"Got it.\"; never say you can't see the chat, and never ask December to \
         say or paste it again. The answer will come to you.)"
    )
}

/// What the app itself sends as text when the phone is picked up or passed on ("(December was just handed over to you on
/// this call. ..."): a direction for the voice, not December's words. 1 Jan 2027: it was handed to Claude as Samir's request.
pub(crate) fn is_stage_direction(text: &str) -> bool {
    text.trim_start().starts_with("(December ")
}

/// Words in a writing December never speaks (Japanese, Korean, Chinese, Thai, Arabic, Russian, Hebrew, Ethiopic...): a noise in the
/// room that was turned into words (1 Jan 2027: a Japanese and a Korean line in a Nepali call). One Latin or Devanagari
/// letter and it counts as speech.
pub(crate) fn is_noise(text: &str) -> bool {
    let mut letters = text.chars().filter(|c| c.is_alphabetic()).peekable();
    letters.peek().is_some()
        && letters.all(|c| matches!(c as u32, 0x0400..=0x07FF | 0x0E00..=0x0E7F | 0x1100..=0x139F | 0x3040..=0x30FF | 0x3130..=0x318F
            | 0x3400..=0x4DBF | 0x4E00..=0x9FFF | 0xAC00..=0xD7AF))
}

/// The answer for a guest is a how-to in numbered steps: told one at a time (`mochi-ask --step`), not as a speech.
pub(crate) fn in_steps(answer: &str) -> bool {
    let has = |n: &str| answer.lines().any(|l| l.trim_start_matches(['#', '*', ' ']).starts_with(n));
    has("1.") && has("2.")
}

pub(crate) const STEPS_NOTE: &str = "(Server note, not December speaking: what your guest asked for is ready, in written steps. \
Run mochi-ask --step next now and say only the step it gives you; the next one only after they say this one is done.)";

pub(crate) const BACK_NOTE: &str = "(Server note, not December speaking: December is back, their fingerprint was read on this phone. \
The guest's turn is over: everything of December's is yours to use and to talk about again, and your commands work. Say hello in a \
few words, then listen.)";

/// Digits that look like a phone number (eight or more, with spaces, dashes, dots or a leading +) become
/// "[number]": December's phone data never goes to the voice model. Dates (2026-11-21) stay.
pub(crate) fn strip_phone_numbers(text: &str) -> String {
    static NUMBER: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    static DATE: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    let number = NUMBER.get_or_init(|| regex::Regex::new(r"\+?\d(?:[\s.\-()]*\d){7,}").expect("valid regex"));
    let date = DATE.get_or_init(|| regex::Regex::new(r"^\d{4}-\d{1,2}-\d{1,2}$").expect("valid regex"));
    number
        .replace_all(text, |found: &regex::Captures| {
            if date.is_match(&found[0]) { found[0].to_string() } else { "[number]".to_string() }
        })
        .into_owned()
}

/// The note that makes the live model tell December how a `mochi-ask`
/// request for this thread ended, or that December typed into this chat (and
/// what Claude answered); `None` for every other chat event.
pub(crate) fn claude_reply_note(event: &WebChannelEvent, thread_id: &str) -> Option<String> {
    if event.thread_id != thread_id {
        return None;
    }
    if event.client_id != ASK_CLIENT {
        return typed_turn_note(event);
    }
    match event.event.as_str() {
        "chat_done" => {
            let answer = from_in_short(event.full_response.as_deref().unwrap_or_default().trim());
            if answer.is_empty() {
                return None;
            }
            let answer: String = without_labels(answer).chars().take(MAX_ANSWER_CHARS).collect();
            // 2026-11-21: December kept getting summaries when they needed all of it, and didn't know more was
            // there. A long answer now ends with an offer; "yes" reads it all (mochi-ask --read).
            // 2026-12-02: every retelling ended "Do you want to hear the full details?", the same stock line, even
            // when there was nothing more: an offer only when there is more, and it names what the rest is about.
            let offer = if has_more(&answer) {
                " There is more than that part: end with one short, natural line that names what the rest is about, \
                 in your own words (like \"there's more on the costs if you want it\"), never a stock question \
                 like \"do you want the full details?\". On a yes, run mochi-ask --read --start and read out what it \
                 gives you, part by part."
            } else {
                " That is all of it: don't offer more or ask whether December wants details."
            };
            Some(format!(
                "(Server note, not December speaking: Claude finished the request you handed it. \
                 Tell December now, without waiting to be asked, as yourself (never name Claude): say only its \
                 first part, the lines before \"(more, only if asked)\", in your own words (or, without that mark, \
                 its main point in one or two sentences), then stop. Who can or can't do something, every number, date and \
                 warning stay as written (\"I can't advise\" is never \"you can't sell\"). Never say \"in short\". Keep the \
                 rest: when December asks for more (\"more\", \"why\", \"which ones\"), answer from it, without \
                 handing anything on again. If December asks for all of it, run mochi-ask --read --start. \
                 If it asks December to decide something, name each choice and ask; never drop a choice or a \
                 warning.{offer})\n\n{answer}"
            ))
        }
        // 2026-11-12: an approved task stopped by a newer message came out as "I wasn't able to complete that"
        "chat_error" if event.error_type.as_deref() == Some("cancelled") => Some(
            "(Server note, not December speaking: the request you handed on was stopped before it finished, so \
             it is NOT done. If December asked you to stop it, just confirm it's stopped. Otherwise (a newer \
             message stopped it) tell December that plainly in one sentence and ask whether to run it again.)"
                .to_string(),
        ),
        "chat_error" => Some(format!(
            "(Server note, not December speaking: Claude couldn't finish the request you handed it{}. \
             Tell December briefly, with the reason.)",
            event.message.as_deref().map(|m| format!(": {m}")).unwrap_or_default()
        )),
        _ => None,
    }
}

/// The answer from its "In short:" line on: Claude's narration before its tool steps ("Graph exists. Let me query
/// it.") isn't part of it, and was read out as if it were (2026-11-14). Without that line, the narration sentences
/// it starts with are left out (2026-11-19: "Let me check the actual site flow in the repo before giving Prabesh
/// exact steps, so I don't invent UI details" was read out to a guest, joined to the answer with no space).
pub(crate) fn from_in_short(answer: &str) -> &str {
    if let Some(at) = answer.find("In short:") {
        return &answer[at..];
    }
    const NARRATION: &[&str] = &[
        "Let me ", "Now let me ", "First, let me ", "First let me ", "I'll check ", "I'll look ", "I'll verify ",
    ];
    let mut rest = answer.trim_start();
    while NARRATION.iter().any(|lead| rest.starts_with(lead)) {
        let Some((end, stop)) = rest.char_indices().find(|(_, c)| matches!(c, '.' | '!' | '\n' | '\u{2026}')) else {
            break;
        };
        rest = rest[end + stop.len_utf8()..].trim_start();
    }
    if rest.is_empty() { answer } else { rest }
}

/// The answer without its "In short:" / "Detail:" labels, which were read out word for word (2026-11-22: "In
/// short, YouTube is open on your phone now"): the short part first, then the rest under a mark the voice keeps.
pub(crate) fn without_labels(answer: &str) -> String {
    let body = answer.trim().strip_prefix("In short:").map_or(answer.trim(), str::trim_start);
    match body.split_once("Detail:") {
        Some((short, rest)) if !rest.trim().is_empty() => {
            format!("{}\n\n(more, only if asked) {}", short.trim(), rest.trim())
        }
        Some((short, _)) => short.trim().to_string(),
        None => body.to_string(),
    }
}

/// Whether an answer has much more than its "In short" part (worth offering the rest).
pub(crate) fn has_more(answer: &str) -> bool {
    let short = match answer.find("Detail:").or_else(|| answer.find("(more, only if asked)")) {
        Some(at) => answer[..at].chars().count(),
        None => answer.split_inclusive(['.', '!', '?']).take(2).map(|s| s.chars().count()).sum(),
    };
    answer.chars().count() > short + 400
}

/// The whole answer as it is told (voice/reader.rs): its labels off, the short part first.
pub(crate) fn whole_answer(answer: &str) -> String {
    without_labels(from_in_short(answer.trim())).replace("(more, only if asked) ", "")
}

/// How December asks for all of something (lowercased): the full news, the whole answer, read it out.
const FULL_ASKED: &[&str] = &[
    "full", "whole", "everything", "all of it", "in detail", "details", "detail", "word by word", "read it",
    "read me", "read out", "read that", "the complete", "पूरा", "पुरा", "सबै", "विस्तार", "डिटेल", "फुल",
];
/// ...unless they want it short ("explain it simply", "just the summary").
const SHORT_ASKED: &[&str] = &["simpl", "short", "brief", "summar", "quick", "छोटो", "सजिलो", "सारांश"];

/// Whether December's words ask for all of it, not a summary.
pub(crate) fn asks_full(text: &str) -> bool {
    let text = text.to_lowercase();
    FULL_ASKED.iter().any(|w| text.contains(w)) && !SHORT_ASKED.iter().any(|w| text.contains(w))
}

/// December wants a plan worked out ("make a plan for me", "plan my day"), not one asked about ("what's the plan?").
pub(crate) fn asks_plan(text: &str) -> bool {
    const PLAN: &[&str] = &["make a plan", "make me a plan", "make the plan", "make a proper plan", "give me a plan", "create a plan", "need a plan", "want a plan",
        "proper plan", "plan my", "plan our", "plan the", "plan this", "plan it", "plan for me", "make a schedule", "make me a schedule", "make a routine",
        "make me a routine", "योजना बना", "प्लान बना"];
    const NOT: &[&str] = &["did you", "have you", "did i", "don't make", "don't plan", "don't need", "don't want", "do not"];
    let text = text.to_lowercase().replace('\u{2019}', "'");
    PLAN.iter().any(|w| text.contains(w)) && !NOT.iter().any(|w| text.contains(w))
}

/// December wants it told properly: a plan, an explanation, the steps. Its answer is told whole.
pub(crate) fn asks_told(text: &str) -> bool {
    let lower = text.to_lowercase();
    asks_full(text) || asks_plan(text)
        || ["explain", "step by step", "step-by-step", "the steps", "बुझाऊ", "बुझाइ"].iter().any(|w| lower.contains(w)) && !SHORT_ASKED.iter().any(|w| lower.contains(w))
}

/// Whether a note carries Claude's finished answer (the model's next words retell it: they aren't saved
/// again, the answer is already in the chat).
pub(crate) fn is_answer_note(note: &str) -> bool {
    [ANSWER_MARK, EARLIER_ANSWER_MARK, TYPED_ANSWER_MARK, crate::voice::reader::PART_MARK].iter().any(|mark| note.contains(mark))
}

const ANSWER_MARK: &str = "Claude finished the request you handed it.";
const EARLIER_ANSWER_MARK: &str = "a request handed on earlier in this call, before the phone was passed, is finished";
const TYPED_ANSWER_MARK: &str = "Claude answered what December typed into the chat.";

/// Whether Claude's answer ends by asking December something (a choice, a yes/no): December's next words
/// are the answer, and must go back to Claude.
pub(crate) fn asks_december(answer: &str) -> bool {
    let answer = answer.trim();
    let tail: String = answer.chars().rev().take(300).collect::<Vec<_>>().into_iter().rev().collect::<String>().to_lowercase();
    // 2026-11-12 the four-option answer ended "just say the word if you want me to build and PR it": no "?"
    const OFFERS: &[&str] = &["say the word", "want me to", "should i ", "shall i ", "let me know if", "which one", "do you want"];
    // the question ends the answer: a "?" further up is quoted text (2026-11-16: a LinkedIn draft read out
    // ended its own post with a question, and "okay, read that to me" was nudged as an answer not sent on)
    let end: String = tail.chars().rev().take(120).collect();
    end.contains('?') || OFFERS.iter().any(|offer| tail.contains(offer))
}

/// The most chats from earlier in the same call (before the phone was passed) a session also listens to.
pub(crate) const MAX_EARLIER_THREADS: usize = 8;

/// Chats used earlier in this call: the `earlier_threads` the phone app sends in the start frame when it
/// passes the phone (2026-11-10: Nadia's answer finished after the phone went back to Mochi, and the new
/// session, on Mochi's chat, dropped it). Read straight from the frame so the start request stays as it was.
/// December's "read long answers in full" choice from the app, in the start frame (read straight from it, like
/// `earlier_threads`).
pub(crate) fn wants_long_answers(start_frame: &str) -> bool {
    serde_json::from_str::<serde_json::Value>(start_frame)
        .ok()
        .and_then(|value| value.get("long_answers").and_then(serde_json::Value::as_bool))
        .unwrap_or(false)
}

pub(crate) fn earlier_threads(start_frame: &str) -> Vec<String> {
    let Ok(value) = serde_json::from_str::<serde_json::Value>(start_frame) else {
        return Vec::new();
    };
    value
        .get("earlier_threads")
        .and_then(|v| v.as_array())
        .map(|ids| {
            ids.iter()
                .filter_map(|id| id.as_str())
                .filter(|id| !id.is_empty() && id.len() <= 120 && id.chars().all(|c| c.is_ascii_alphanumeric() || "-_.~".contains(c)))
                .take(MAX_EARLIER_THREADS)
                .map(str::to_string)
                .collect()
        })
        .unwrap_or_default()
}

/// Claude's answer to a `mochi-ask` request made earlier in this call, in another speaker's chat: passed on by
/// whoever has the phone now. Only answers (never another chat's typed turns).
pub(crate) fn earlier_reply_note(event: &WebChannelEvent, earlier: &[String]) -> Option<String> {
    if event.client_id != ASK_CLIENT || !earlier.iter().any(|t| *t == event.thread_id) {
        return None;
    }
    match event.event.as_str() {
        // short, in December's language now: 2026-11-12 Samir's whole analysis was read out in Nepali while
        // December, speaking English, was asking about something else
        "chat_done" => {
            let answer = event.full_response.as_deref().unwrap_or_default().trim();
            if answer.is_empty() {
                return None;
            }
            let answer: String = without_labels(answer).chars().take(MAX_ANSWER_CHARS).collect();
            Some(format!(
                "(Server note, not December speaking: {EARLIER_ANSWER_MARK} (it was asked in another speaker's \
                 chat). When December isn't in the middle of something with you, tell them in one or two short \
                 sentences, in the language December is speaking to you now: whose it was (e.g. \"Samir's \
                 analysis is ready\") and its main point. The full answer stays in that chat; say more only if \
                 December asks.)\n\n{answer}"
            ))
        }
        "chat_error" => Some(
            "(Server note, not December speaking: a request handed on earlier in this call, before the phone was \
             passed, couldn't be finished. Tell December briefly.)"
                .to_string(),
        ),
        _ => None,
    }
}

/// A turn December typed into this call's chat (any client but `mochi-ask`). The gist is told in the answer's own
/// language: 2026-12-04 16:38 December typed in English, said nothing aloud, and both answers were read out in Nepali.
fn typed_turn_note(event: &WebChannelEvent) -> Option<String> {
    match event.event.as_str() {
        "inference_start" => Some(TYPED_NOTE.to_string()),
        "chat_done" => {
            let answer = event.full_response.as_deref().unwrap_or_default().trim();
            if answer.is_empty() {
                return None;
            }
            let answer: String = without_labels(answer).chars().take(MAX_ANSWER_CHARS).collect();
            Some(format!(
                "(Server note, not December speaking: Claude answered what December typed into the chat. \
                 Tell December the gist now, briefly, in spoken style and as yourself (never name Claude), in the \
                 same language as this answer. The full answer is in the chat.)\n\n{answer}"
            ))
        }
        "chat_error" => Some(
            "(Server note, not December speaking: Claude couldn't finish what December typed into the chat. \
             Tell December briefly.)"
                .to_string(),
        ),
        _ => None,
    }
}

/// How long after December's last heard words a note still waits: a note sent while December is mid-sentence
/// is answered instead of December (2026-11-08: Claude's answer arrived while December was asking the next
/// question, and the reply mixed the two).
pub(crate) const QUIET_AFTER_USER: Duration = Duration::from_millis(1500);

/// Holds server notes (Claude's answers) while the model is speaking or December is talking: a note sent
/// mid-sentence is taken as new input, so the model cuts itself off or talks over December. Notes go out when
/// the model's turn is over and December is quiet ([`Self::turn_over`], else [`Self::tick`]).
#[derive(Debug, Default)]
pub(crate) struct NoteGate {
    speaking: bool,
    heard_at: Option<Instant>,
    waiting: Vec<String>,
}

impl NoteGate {
    /// The model's audio is playing.
    pub(crate) fn agent_audio(&mut self) {
        self.speaking = true;
    }

    /// December's words were heard (any transcript, partial or final).
    pub(crate) fn heard(&mut self, now: Instant) {
        self.heard_at = Some(now);
    }

    fn user_quiet(&self, now: Instant) -> bool {
        self.heard_at.is_none_or(|at| now.duration_since(at) >= QUIET_AFTER_USER)
    }

    fn release(&mut self, now: Instant) -> Option<String> {
        (!self.speaking && self.user_quiet(now) && !self.waiting.is_empty())
            .then(|| std::mem::take(&mut self.waiting).join("\n\n"))
    }

    /// A note to pass to the model: now, or `None` while it waits.
    pub(crate) fn offer(&mut self, note: String, now: Instant) -> Option<String> {
        self.waiting.push(note);
        self.release(now)
    }

    /// The model finished or was interrupted: the notes that waited, as one, unless December is talking.
    pub(crate) fn turn_over(&mut self, now: Instant) -> Option<String> {
        self.speaking = false;
        self.release(now)
    }

    /// December cut the model off: it stopped, and December is talking now.
    pub(crate) fn interrupted(&mut self, now: Instant) {
        self.speaking = false;
        self.heard_at = Some(now);
    }

    /// Nothing waiting, the model silent and December quiet: a line of its own may go now.
    pub(crate) fn idle(&self, now: Instant) -> bool {
        !self.speaking && self.user_quiet(now) && self.waiting.is_empty()
    }

    /// December asks for something new while answers wait: those become one short line, never read out over it
    /// (2026-12-16: old answers came back in place of the new one). Returns how many.
    pub(crate) fn new_request(&mut self) -> usize {
        let mut older = 0;
        for note in self.waiting.iter_mut().filter(|n| is_answer_note(n)) {
            *note = older_answer_note(note);
            older += 1;
        }
        older
    }

    /// December approved: answers still waiting to ask for it are dropped.
    pub(crate) fn approved(&mut self) {
        self.waiting.retain(|note| !super::truth::asks_approval(note));
    }

    /// Called about once a second: notes that waited for December to finish.
    pub(crate) fn tick(&mut self, now: Instant) -> Option<String> {
        self.release(now)
    }
}

/// An answer December moved on from: named in a line, its text only for when they ask.
pub(crate) fn older_answer_note(note: &str) -> String {
    let answer = note.split_once("\n\n").map_or("", |(_, answer)| answer);
    format!(
        "(Server note, not December speaking: an OLDER request of December's is finished, and they have asked for \
         something new since. The new request comes first. Then say in one short line only that the older one is ready \
         and what it was about; don't read it out. If it needs their decision or it failed, say that in the line. \
         Its answer, only if they ask:)\n\n{answer}"
    )
}

/// Whether December's words so far ask for something new (not how the running work is going).
pub(crate) fn asks_new(text: &str) -> bool {
    let text = text.to_lowercase();
    !asks_status(&text)
        && ["search", "find", "check", "open", "look up", "look for", "tell me about", "show me", "can you", "could you", "what is", "what's"]
            .iter()
            .any(|w| text.contains(w))
}

/// Keeps the model's spoken retelling of Claude's answer out of the chat: the answer is saved there already, so
/// the chat showed every answer twice (2026-11-12). Late final transcripts of the same turn are skipped too.
#[derive(Debug, Default)]
pub(crate) struct Retelling {
    pending: bool,
    active: bool,
    ended: bool,
}

impl Retelling {
    /// A note went to the model.
    pub(crate) fn note_sent(&mut self, note: &str) {
        if is_answer_note(note) {
            self.pending = true;
        }
    }

    /// The model's audio is playing.
    pub(crate) fn agent_spoke(&mut self) {
        if self.pending {
            self.pending = false;
            self.active = true;
            self.ended = false;
        } else if self.ended {
            self.active = false;
            self.ended = false;
        }
    }

    /// December's words were finalised: what the model says next answers them.
    pub(crate) fn user_spoke(&mut self) {
        *self = Self::default();
    }

    /// The model's turn ended.
    pub(crate) fn turn_over(&mut self) {
        self.ended = true;
    }

    /// Whether the model's final transcript now is a retelling (not saved).
    pub(crate) fn skips_agent_line(&self) -> bool {
        self.active
    }
}

/// What the handoff and lookup checks need to know about a session event.
#[derive(Clone, Copy)]
pub(crate) enum HandoffEvent<'a> {
    /// A final transcript of (part of) the user's speech: a new turn starts.
    UserSaid(&'a str),
    /// A final transcript of the model's speech.
    AgentSaid(&'a str),
    ToolStarted(&'a str),
    TurnComplete,
}

/// Words of a status update about work handed off earlier ("Claude is still working on it", "I'll update you
/// the moment Claude finishes"): not a new handoff.
/// "is ready", not "ready": "I'll get that ready for you" is a promise, not a status (2026-11-12: it slipped
/// through, nothing was handed on, and December found out 20 minutes later).
const STATUS_UPDATE: &[&str] = &[
    "still", "keeping an eye", "update you", "let you know", "finish", "is done", "is ready", "'s ready", "are ready",
];

/// How the model, speaking as itself, says it took a request on ("I'm on it", "looking into it", "I'll get
/// that ready").
const SELF_HANDOFF: &[&str] = &[
    "i'm on it", "i am on it", "on it.", "looking into it", "look into it", "get back to you", "i'll find out",
    "i'll get that", "i'll get it", "i'll get started", "i'll go with", "i'll start", "i'll fix", "i'll make that",
    "i'll handle", "i'll take care", "i'll set that up", "i'll set it up", "getting that ready", "i'll kick",
    "हेर्नेछु", "खोज्नेछु", "गर्नेछु", "छान्नेछु", "लगाउनेछु",   // 2026-12-30 09:59: "अनुसन्धान गर्नेछु", and nothing was started
    "हेर्छु", "पत्ता लगाउँछु", "गरिदिन्छु", "मिलाइदिन्छु", "सुरु गर्छु",
    // passing it to someone on the team (2026-11-18: "I'm passing your request to Iris", nothing was sent)
    "passing your request", "passing it to", "passing this to", "passing that to", "passing it on",
    "passed your request", "passed it to", "passed it on", "i've asked", "i have asked", "i've sent",
    "i have sent", "i've handed", "handing it to", "handing this to", "handing that to", "sending it to",
    "sent it to", "i've told", "i'll ask",
    // the replay of 2026-12-15 (tiny.108): "I'm sending your request to open TMS ... to the team", "I'm handing off
    // your request to search ...", and the 23:09 call's "let me check the details and find out": nothing handed on
    "sending your request", "send your request", "sending that request", "send that request", "sending that over",
    "send that over", "handing off", "handing it off", "handing your request", "handing that on", "handing it on",
    "and find out", "let me find out", "let me send",
    // having someone do it (2026-12-08: "I'm having the visual designer work on that map", 30 s before any request)
    "i'm having the", "i am having the", "i'm having our", "i've got the", "i have got the", "is working on that", "is working on it",
    "is working on the", "are working on that", "are working on it", "will work on",
];

/// Whether the model's words claim the work was taken on ("Claude is on it", "I'm on it, I'll get back to you").
/// A question ("Shall I look into it?") is not a claim, and neither is a status update.
pub(crate) fn claims_handoff(text: &str) -> bool {
    let text = text.trim().to_lowercase().replace('\u{2019}', "'");
    if text.ends_with('?') || STATUS_UPDATE.iter().any(|w| text.contains(w)) {
        return false;
    }
    if !(text.contains("claude") || text.contains("क्लाउड")) {
        return SELF_HANDOFF.iter().any(|marker| text.contains(marker));
    }
    const MARKERS: &[&str] = &[
        "on it", "will ", "'ll ", "is checking", "is looking", "is handling", "is working",
        "asked", "handed", "passed", "sent", "get back", "let me ask",
    ];
    MARKERS.iter().any(|marker| text.contains(marker))
}

/// Per-session handoff state.
#[derive(Debug, Default)]
pub(crate) struct HandoffCheck {
    claimed: bool,
    /// When a handoff tool last started. Claims soon after it are about that handoff. Kept across the user's
    /// next words on purpose: Gemini often finalises the transcript of what December said only after it has
    /// already started the tool, so "December spoke" can arrive after the handoff it led to.
    last_handoff: Option<Instant>,
    /// Already nudged since December last spoke: the model's answer to a nudge must not draw another one.
    nudged: bool,
    /// The shell call about to start only reads (`cat` of a brief, the date): not a hand-on. 2026-12-14 23:09:
    /// the voice read the brief, then said "let me look into it" three times; the read counted as the hand-on for
    /// 90 s, so no nudge, and nothing was ever handed on.
    next_only_reads: bool,
}

/// Whether a shell command only reads (a brief, a file, the date) and so hands nothing on.
pub(crate) fn shell_only_reads(command: &str) -> bool {
    let program = command.split_whitespace().next().unwrap_or_default();
    matches!(program.rsplit('/').next().unwrap_or(program), "cat" | "date" | "mochi-date")
}

/// Whether a shell command is `mochi-ask` handing a request on (not the `--result` / `--` status reads).
pub(crate) fn is_ask_command(command: &str) -> bool {
    let command = command.trim();
    command.starts_with("mochi-ask") && !command.starts_with("mochi-ask --")
}

/// How long after a handoff the model may talk about it without a new one.
const HANDOFF_COVERS: Duration = Duration::from_secs(90);

impl HandoffCheck {
    /// Returns [`NUDGE`] when a turn ends with a claimed but missing handoff.
    pub(crate) fn on_event(&mut self, event: HandoffEvent<'_>, now: Instant) -> Option<&'static str> {
        match event {
            HandoffEvent::UserSaid(_) => {
                self.claimed = false;
                self.nudged = false;
            }
            HandoffEvent::AgentSaid(text) => self.claimed |= claims_handoff(text),
            HandoffEvent::ToolStarted(name) => {
                if HANDOFF_TOOLS.contains(&name) && !std::mem::take(&mut self.next_only_reads) {
                    self.last_handoff = Some(now);
                }
            }
            HandoffEvent::TurnComplete => {
                let covered = self.last_handoff.is_some_and(|at| now.duration_since(at) < HANDOFF_COVERS);
                let nudge = self.claimed && !covered && !self.nudged;
                self.claimed = false;
                if nudge {
                    self.nudged = true;
                    return Some(NUDGE);
                }
            }
        }
        None
    }
}

/// Sent to the live model when it answered a question about something current without looking it up.
pub(crate) const LOOKUP_NUDGE: &str = "(Server check, not December speaking: December asked about something \
current, or you said you were checking, but you answered without searching. Your own knowledge is about a year \
old, so that answer may be out of date. Search now with your web search tool and give December the up-to-date \
answer briefly. If the search fails or this needs deeper research, hand it to Claude with mochi-ask instead.)";

/// Sent to the live model when December asked how Claude's work is going and it answered without checking.
pub(crate) const STATUS_NUDGE: &str = "(Server check, not December speaking: December asked how Claude's work \
is going and you answered without checking. Run mochi-ask --result now and say what it shows in one short \
sentence, like \"Still checking the repos\" or \"Done, pull request 13 is up\". Send nothing new.)";

/// Sent to the live model when December asked about something from before and it answered without memory.
pub(crate) const MEMORY_NUDGE: &str = "(Server check, not December speaking: December asked about something from \
before (their plans, an earlier talk, something they told you) and you answered without searching memory. If \
your answer came from the memory notes you were given at the start of this call, say nothing. Otherwise search \
memory now with memory_search and answer only from what it shows; if it has nothing, say you don't have that \
saved. Never guess.)";

/// How December asks about something only memory knows (their own plans, earlier talks).
const RECALL_ASKED: &[&str] = &[
    "do you remember", "remember when", "did i tell you", "did i say", "what did i", "what did we",
    "when did i", "where did i", "what was my", "my plan", "my schedule", "what do i have", "when is my",
    "any reminder", "reminders", "my reminder", "any plans", "plans for", "do i have", "anything planned", "my meeting",
    "मैले भनेको", "सम्झ",
];
/// ...unless December is asking to set something, not asking what's there ("remind me at 5").
const SETTING_WORDS: &[&str] = &["remind me", "set a", "add a", "create a", "make a", "schedule a"];

/// Words in December's request that only a fresh lookup can answer.
const FRESH_WORDS: &[&str] = &[
    "news", "headline", "latest", "price", "score", "weather", "nepse", "share market", "stock market",
    "check if", "verify", "is it true", "is that true", "are you sure", "genuine",
    "current", "right now", "research", "look up", "look it up", "search for", "find out",
    "समाचार", "न्युज", "खबर", "ताजा", "मौसम", "सेयर",
    // travel: distances, routes, buses and tickets change and the model's guess sounds sure (2026-11-12)
    // ("bus" alone, or "the bus", would match "the business")
    "how far", "distance", "route", "a bus ", "the bus ", "by bus", "bus to", "buses", "bus park", "ticket",
    "दूरी", "टाढा", "टिकट", "गाडी",
];
/// How December asks whether Claude is still working or done.
const STATUS_ASKED: &[&str] = &[
    "is claude", "claude is", "has claude", "if claude", "claude still", "claude done", "claude finished",
    "claude doing", "claude's doing", "क्लाउडले", "are you done", "is it done", "any update",
    "how's it going", "how is it going", "is it ready", "सकियो",
    // 2026-11-12: "tell me what is happening" and "काम भयो त कि बाँकी छ?" were answered from memory, wrongly
    "what is happening", "what's happening", "what's going on", "what is going on", "what are you doing",
    "was it done", "is that done", "is the edit done", "status", "progress",
    // 2026-12-16 23:51: "so, what are you searching for?" got "I'm waiting for your approval", long after the tap
    "what are you searching", "what are you checking", "what are you looking", "what are you working",
    "are you still working", "are you still searching", "are you still checking", "did you check that",
    "भयो कि", "भयो त", "बाँकी छ", "के हुँदै", "कहाँ पुग्यो",
    // 2026-12-30 09:58: "did you hand over the work to Hermes?" and "what did you tell it to make?" were answered with made-up words
    "did you hand", "have you handed", "did you pass", "have you passed", "what did you tell", "did you tell hermes", "did you ask hermes",
    "did you start", "have you started", "did you find any", "have you found",
];
/// ...unless December asks about something already said ("yesterday's news from our last chat").
const PAST_WORDS: &[&str] = &["yesterday", "previous", "earlier", "last time", "हिजो", "अघिल्लो", "पहिले"];
/// How the model announces a lookup it then has to make.
const LOOKUP_SAID: &[&str] = &[
    "checking", "let me check", "searching", "looking it up", "let me look", "हेर्दै", "खोज्दै",
    // a finished check it may not have made: answered only if a tool really ran this turn
    "my research", "research shows", "i checked", "i've checked", "i have checked", "i looked", "i've looked",
    "i searched", "i've searched", "according to my search",
    // Nepali (2026-11-21 12:41: "मैले फेरि वेब सर्च गरेर हेरेँ" with no search behind it)
    "सर्च गरेर", "सर्च गरें", "सर्च गरेँ", "खोजेर हेरें", "खोजेर हेरेँ",
];
/// How the model says it looked in memory (a memory search must back it, not some other tool).
const MEMORY_SAID: &[&str] = &["checked the memory", "checked your memory", "checked memory", "memory confirms",
    "in your memory", "in my memory", "memory shows"];
/// Whether December's words ask for something current.
pub(crate) fn asks_fresh(text: &str) -> bool {
    // "हालखबर" is "how are you", not news (2026-11-25: "आज के छ त हालखबर?" got a lookup nudge)
    let text = text.to_lowercase().replace("हालखबर", "").replace("हाल खबर", "");
    FRESH_WORDS.iter().any(|w| text.contains(w)) && !PAST_WORDS.iter().any(|w| text.contains(w)) && is_request(&text)
}

/// How a request starts ("check the weather", "is the market open").
const REQUEST_STARTS: &[&str] = &[
    "what", "what's", "whats", "when", "where", "who", "why", "how", "which", "is", "are", "was", "were", "do",
    "does", "did", "can", "could", "will", "would", "should", "any", "also", "and", "please", "now", "then", "mochi",
    "check", "tell", "find", "search", "look", "show", "give", "get", "verify", "research", "read",
];
const REQUEST_WORDS: &[&str] = &["can you", "could you", "tell me", "check ", "find out", "look up", "look it up", "search for", "research"];

/// Whether December's words (lowercased) ask for something, rather than remark on it: a question, a short
/// phrase ("Nepal news today"), a request, or Nepali (no word list for it). 2026-11-16: "It's not just about the
/// share market or anything, I don't want random guesses" drew a search nudge, and the apology was said twice.
fn is_request(text: &str) -> bool {
    let words: Vec<&str> = text.split_whitespace().collect();
    text.contains('?')
        || !text.is_ascii()
        || words.len() <= 6
        || words.first().is_some_and(|w| REQUEST_STARTS.contains(&w.trim_matches(|c: char| !c.is_alphanumeric() && c != '\'')))
        || REQUEST_WORDS.iter().any(|w| text.contains(w))
}

/// Whether December asks how Claude's work is going ("Is Claude still editing?").
pub(crate) fn asks_status(text: &str) -> bool {
    let text = text.to_lowercase().replace('\u{2019}', "'");
    STATUS_ASKED.iter().any(|w| text.contains(w))
}

/// Whether December asks about something from before that memory holds.
pub(crate) fn asks_recall(text: &str) -> bool {
    let text = text.to_lowercase().replace('\u{2019}', "'");
    RECALL_ASKED.iter().any(|w| text.contains(w)) && !SETTING_WORDS.iter().any(|w| text.contains(w))
}

/// Whether the model's words say it looked in memory.
pub(crate) fn claims_memory(text: &str) -> bool {
    let text = text.to_lowercase();
    MEMORY_SAID.iter().any(|w| text.contains(w))
}

/// Whether the model's words say it is looking something up.
pub(crate) fn announces_lookup(text: &str) -> bool {
    let text = text.to_lowercase();
    LOOKUP_SAID.iter().any(|w| text.contains(w))
}

/// A tool started this soon before December's words were finalised was for them (Gemini often finalises the
/// transcript only after it has started the tool).
const LOOKUP_GRACE: Duration = Duration::from_secs(15);

/// Per-session state: catches turns that needed a tool call and made none.
#[derive(Debug, Default)]
pub(crate) struct LookupCheck {
    /// The nudge this turn needs if it ends without a tool call (the most serious reason wins).
    needed: Option<&'static str>,
    /// December is speaking (the next final transcripts belong to the same request).
    user_turn: bool,
    asked_at: Option<Instant>,
    last_tool: Option<Instant>,
    /// When a memory tool last ran: only that answers a question about December's own plans.
    last_memory: Option<Instant>,
    /// Already nudged since December last spoke.
    nudged: bool,
}

impl LookupCheck {
    fn need(&mut self, nudge: &'static str) {
        let rank = |n: &str| [STATUS_NUDGE, LOOKUP_NUDGE, MEMORY_NUDGE].iter().position(|x| *x == n);
        if self.needed.is_none_or(|current| rank(nudge) < rank(current)) {
            self.needed = Some(nudge);
        }
    }

    /// Returns the nudge when a turn that needed a tool call ends without any.
    pub(crate) fn on_event(&mut self, event: HandoffEvent<'_>, now: Instant) -> Option<&'static str> {
        match event {
            HandoffEvent::UserSaid(text) => {
                if !self.user_turn {
                    self.user_turn = true;
                    self.needed = None;
                    self.nudged = false;
                    self.asked_at = Some(now);
                }
                if asks_status(text) {
                    // checked with mochi-ask --result, not a web search
                    self.need(STATUS_NUDGE);
                } else if asks_fresh(text) {
                    self.need(LOOKUP_NUDGE);
                } else if asks_recall(text) {
                    self.need(MEMORY_NUDGE);
                }
            }
            HandoffEvent::AgentSaid(text) => {
                self.user_turn = false;
                if claims_memory(text) {
                    self.need(MEMORY_NUDGE);
                } else if announces_lookup(text) {
                    self.need(LOOKUP_NUDGE);
                }
            }
            HandoffEvent::ToolStarted(name) => {
                self.last_tool = Some(now);
                if name.contains("memory") {
                    self.last_memory = Some(now);
                }
            }
            HandoffEvent::TurnComplete => {
                self.user_turn = false;
                let needed = self.needed.take();
                // a question about December's plans needs a memory search (reminders alone don't answer it)
                let tool = if needed == Some(MEMORY_NUDGE) { self.last_memory } else { self.last_tool };
                let looked = match (tool, self.asked_at) {
                    (Some(tool), Some(asked)) => tool + LOOKUP_GRACE >= asked,
                    (tool, None) => tool.is_some(),
                    (None, _) => false,
                };
                if !looked && !self.nudged {
                    if let Some(nudge) = needed {
                        self.nudged = true;
                        return Some(nudge);
                    }
                }
            }
        }
        None
    }
}

/// How long after a `mochi-ask` a stopped Claude turn counts as stopped by it (mochi-ask stops the earlier request
/// before it sends a correction: a second or two).
pub(crate) const CORRECTION_STOP: Duration = Duration::from_secs(20);

/// Both checks for one call, with at most one nudge between them until December speaks again: each nudge
/// draws an answer, so a second one (from the other check) made the model answer the same question three times.
#[derive(Debug, Default)]
pub(crate) struct CallChecks {
    handoff: HandoffCheck,
    lookup: LookupCheck,
    nudged: bool,
    /// Claude is working on a request in this call's chat right now.
    brain_busy: bool,
    /// Claude's last answer asked December something; December hasn't spoken since.
    claude_asked: bool,
    /// December spoke after Claude asked: this turn must hand the answer on.
    answer_due: bool,
    said_not_started: bool,
    said_cancelled: bool,
    /// When the model said it's checking, in this turn.
    checking_at: Option<Instant>,
    /// When December's words that started this turn were heard.
    asked_at: Option<Instant>,
    last_tool: Option<Instant>,
    last_shell: Option<Instant>,
    /// When a command that cancels, stops or takes back something last ran.
    cancel_ran: Option<Instant>,
    /// This turn the voice said it does or did something for December.
    promised: bool,
    /// December named a book in their library this turn (2026-11-15: "the summary of Kafka" was answered from the
    /// voice model's memory in one sentence).
    book_asked: bool,
    /// A call with one of Mochi's agents (the voice is only its mouth: the agent's knowledge, notes and tools are
    /// in its own chat).
    agent_call: bool,
    /// December asked the agent for work this turn.
    work_asked: bool,
    /// A shell command ran in this turn. Kept until the turn ends, not reset when December's words arrive:
    /// Gemini often sends the transcript of what December said after the command it led to (2026-11-18: two
    /// "agent work" nudges right after mochi-ask, and Samir said "I am looking into this" over his own answer).
    turn_shell: bool,
    /// The voice said it can't do something, this turn.
    cant_said: bool,
    /// December asked for something done in Mochi's browser, this turn.
    browser_asked: bool,
    /// The tool about to start can't do that (a search, a file read); whether one that can ran this turn.
    next_wrong_for_browser: bool,
    turn_browser_tool: bool,
    /// The voice said its own search found nothing (or offered to hand it on), this turn.
    not_found_said: bool,
    /// The voice said it's watching or learning this turn, and whether it ran mochi-phone learn.
    learn_said: bool,
    learn_asked: bool,
    turn_learned: bool,
    /// The turn is the voice passing on Claude's answer (whose "I can't" is Claude's verdict, not a refusal).
    reading_answer: bool,
    /// When Claude's last answer reached this call (a follow-up on it is answered from it).
    answered_at: Option<Instant>,
    /// December named one of their own projects this turn.
    project_asked: bool,
    /// December's project names, as they say them ("nepal hazard explorer", "jigubites").
    projects: Vec<String>,
    /// The voice gave an answer or a verdict while the one it handed on was still being worked on.
    early_verdict: bool,
    /// December said "no, not that" while the request handed on was being worked on.
    correction: bool,
    /// The tool about to start is a status check (`mochi-ask --result`, `--read`, `--cancel`): not a handoff
    /// (2026-11-21: "I've asked Claude to send the link" passed the handoff check because `mochi-ask --result` had
    /// run 15 s before; nothing was sent).
    status_tool: bool,
    /// When each request still waiting for its answer was handed on, oldest first.
    handed_at: std::collections::VecDeque<Instant>,
    /// When December asked for all of something ("the full news", "read it").
    full_asks: Vec<Instant>,
    /// December chose long answers in the app: every answer is read whole.
    long_answers: bool,
    /// The voice said the work is done while it was only handed on.
    done_claim: bool,
    /// December asked for all of it this turn; what the voice said this turn, in characters; whether it handed on.
    full_asked_turn: bool,
    plan_asked_turn: bool,
    /// December told how something of their day went; whether the calendar was changed (or it was handed on) this turn. The words
    /// can come after the command they led to, so both are looked at when the turn ends.
    day_told: bool,
    /// December said how something is to be done from now on; whether a command kept it.
    keep_asked: bool,
    kept: bool,
    day_changed: bool,
    turn_said_chars: usize,
    turn_handed: bool,
    /// When the voice last handed a request on (`mochi-ask "<request>"`): a correction sent then stops the one
    /// before it, and that stop isn't news for December.
    asked_at_tool: Option<Instant>,
}

/// Sent when the voice says the work is done while it was only handed on (2026-11-21: "I've updated the LinkedIn
/// strategy" and "I've sent the brief to the room", each said seconds after handing it on).
pub(crate) const DONE_NUDGE: &str = "(Server check, not December speaking: you told December it's done, but you \
only handed it on: it's still being worked on and nothing is done yet. Correct that in one short sentence, like \
\"Sorry, I've passed it on; it isn't done yet, I'll tell you when it is.\")";

/// Sent when December asked for all of it and the voice gave a short version (2026-11-21: "Can you tell the full
/// news?" got two sentences).
pub(crate) const FULL_NUDGE: &str = "(Server check, not December speaking: December asked for all of it, and you \
gave a short version. Give the whole thing now: everything you have on it (what your tool returned, or the full \
answer), at an even pace, nothing left out. For an answer that came from the chat, run mochi-ask --read --start and \
read it part by part. If you have nothing more, say so in one sentence.)";

/// Sent when December asked for a plan and the voice made up a line of its own (24 Dec 2026 18:26: "Maybe make a plan for me"
/// got "a 10 PM bedtime and a 6 AM wake-up").
pub(crate) const PLAN_NUDGE: &str = "(Server check, not December speaking: December asked for a plan, and a line from you isn't \
one. Hand it on now: mochi-ask \"<the plan they want, with everything they told you about it on this call>\", and say only that \
you're working it out properly. The whole plan comes into this call by itself, step by step.)";

/// How the voice says the work is finished (lowercased, straight apostrophes).
const DONE_SAID: &[&str] = &[
    "i've updated", "i have updated", "is updated", "is now updated", "has been updated", "sent it to the room",
    "to the team in the room", "i've sent the", "has been sent", "i've shared", "is done", "it's done", "all done",
    "i've fixed", "is fixed", "i've posted", "is posted", "i've created", "i've changed", "i've made the change",
    "i've added", "i've saved", "is saved", "अपडेट गरें", "पठाइसकें", "सकियो",
];
/// ...unless the line is about the handoff itself or the future ("I've sent it to Claude", "it'll be done soon").
const DONE_NOT: &[&str] =
    &["claude", "passed", "passing", "handed", "asked", "will ", "'ll ", "once ", "when it", "still", "?"];

/// How the voice says it already reached other people (the Room, a team), which a hand-off never does by itself
/// (2026-12-05 16:00: "I've passed that over to the team to get their thoughts", while only a draft existed and
/// the Room needed December's yes; "passed" let it through DONE_NOT).
const REACHED_SAID: &[&str] = &[
    "to the team", "over to the team", "with the team", "the team is", "to the room",
    "the room is", "in the room now", "टिमलाई", "रुममा",
];
/// ...unless it's about later or a draft ("I'll put it in the room once you say yes", "drafting it for the room").
const REACHED_NOT: &[&str] =
    &["will ", "'ll ", "once ", "when it", "after you", "your yes", "draft", "preparing", "?"];

/// Whether the voice's line (lowercased) says the work is finished, or already with other people.
pub(crate) fn claims_done(text: &str) -> bool {
    (DONE_SAID.iter().any(|w| text.contains(w)) && !DONE_NOT.iter().any(|w| text.contains(w)))
        || (REACHED_SAID.iter().any(|w| text.contains(w)) && !REACHED_NOT.iter().any(|w| text.contains(w)))
}

/// How far back December's "all of it" still counts for a request handed on.
const FULL_ASK_BEFORE: Duration = Duration::from_secs(30);

/// Sent when the voice answers before the answer it handed on is back (2026-11-19: "my view is to hold" MNBBL, said
/// a minute before Samir's answer came in, and Samir's answer was "sell, not hold").
pub(crate) const VERDICT_NUDGE: &str = "(Server check, not December speaking: you just gave December an answer or \
a verdict, but the request you handed on hasn't come back yet, so you don't know the answer. Tell December in one \
short sentence to ignore what you just said: the real answer is still coming, and you'll say it when it arrives. \
Never guess an answer while one is on its way.)";

/// How a line gives an answer or a verdict (lowercased, straight apostrophes).
const VERDICT_SAID: &[&str] = &[
    "my view is", "my view:", "my advice", "i'd say", "i would say", "i recommend", "i'd recommend", "i suggest",
    "you should", "is to hold", "is to sell", "is to buy", "better to hold", "better to sell", "better to buy",
    "good to sell", "good to buy", "good time to", "bearish", "bullish", "the trend is", "trend is down",
    "trend is up", "the answer is", "it turns out", "looks fine", "everything is fine", "होल्ड गर्नु", "बेच्नु",
    "किन्नु",
];

/// ...unless the line only names what is being checked ("Looking up whether it's good to sell MNBBL").
const VERDICT_NOT: &[&str] = &[
    "checking", "check ", "looking", "asking", "finding out", "whether", "let me", "हेर्दै", "बुझ्दै", "सोध्दै",
];

/// Whether the voice's line (lowercased) gives an answer or a verdict.
pub(crate) fn gives_verdict(text: &str) -> bool {
    VERDICT_SAID.iter().any(|w| text.contains(w)) && !VERDICT_NOT.iter().any(|w| text.contains(w))
}

/// Sent when December says "no, not that" while the request handed on is being worked on (2026-11-19: a misheard
/// "budget" went to Claude; "No, it's not that" stopped nothing, and the answer about map fees came a minute later).
pub(crate) const CORRECTION_NUDGE: &str = "(Server check, not December speaking: December said that's not what they \
meant, and the request you handed on is still being worked on, so it may be the wrong request. If they said it's not \
what they meant, run mochi-ask --cancel now, then hand on what they do want (ask in a few words if it isn't clear). \
If they only told you where things stand (\"you're already logged in\", \"it's fine\"), don't cancel anything: hand \
their words on with mochi-ask so the work carries on from there. Cancel only for stop, cancel, never mind or a wrong \
request. If their words were about something else, ignore this note.)";

/// How December says the request was misheard (lowercased).
const CORRECTION_SAID: &[&str] = &[
    "not that", "not this", "that's not what", "not what i", "didn't mean", "did not mean", "don't mean",
    "misheard", "wrong one", "wrong thing", "त्यो होइन", "यो होइन", "होइन होइन", "त्यो हैन", "यो हैन",
];

/// Whether December's words say the request was the wrong one ("No, it's not that.").
pub(crate) fn corrects(text: &str) -> bool {
    let text = text.trim().to_lowercase().replace('\u{2019}', "'");
    // "No, it's not that" / "No, the other one" are short; a long sentence after "no" says where things stand ("No, you are
    // already inside the TMS login": 2026-12-18 it stopped the running job)
    let short = text.split_whitespace().count() <= 5;
    text == "no" || ((text.starts_with("no,") || text.starts_with("no.")) && short)
        || CORRECTION_SAID.iter().any(|w| text.contains(w))
}

/// Whether a session ended because the call was hung up (not dropped by the provider or the network, which
/// reconnect).
pub(crate) fn hung_up(reason: &str) -> bool {
    reason.starts_with("December hung up") || reason.contains("hang up")
}

/// Sent on a call with an agent when December asked for work and the voice did it from its own head (2026-11-17:
/// Nadia's voice made up topics and a "draft" for eight minutes, said she can't post, and handed on nothing).
pub(crate) const WORK_NUDGE: &str = "(Server check, not December speaking: December asked you for work (ideas, a \
list, a draft, a plan, a check, posting) and you answered from your own head. On a call you are only the voice: \
what you know, your notes and your tools are in your own chat. Hand December's request to it now with mochi-ask, \
in their words with what they said they want, and say only \"On it.\", never who does it. When the answer \
comes, say that one; what you said from your own head doesn't count.)";

/// Words of a request for work, in a call with an agent.
const WORK_WORDS: &[&str] = &[
    "draft", "write", "rewrite", "post", "publish", "idea", "topic", "list", "plan", "strategy", "schedule",
    "generate", "create", "make ", "prepare", "suggest", "recommend", "review", "analy", "research", "find ",
    "check ", "give me", "send ", "fix ", "build", "design", "should i", "should we", "can you", "could you",
];

/// Whether December asks an agent for work ("give me some topics", "make one draft", "can you post it").
pub(crate) fn asks_work(text: &str) -> bool {
    let text = text.to_lowercase();
    WORK_WORDS.iter().any(|w| text.contains(w))
}

/// Sent when December asked for Mochi's browser and the turn handed nothing on (2026-12-12: "search it in my laptop's
/// browser" got two web searches, "I can't directly search your laptop's browser", and a minute and a half lost).
pub(crate) const BROWSER_NUDGE: &str = "(Server check, not December speaking: December asked for Mochi's browser (their laptop or the browser) and you handed nothing on. You can't browse on a call; your own chat can, on their laptop when they say laptop. Hand it on now with mochi-ask, in December's words with what they want found, and say only \"On it.\". Never say it can't be done.)";

/// Whether December asks for something done in a browser ("search it in my laptop's browser", "open Daraz on my
/// laptop").
pub(crate) fn asks_browser(text: &str) -> bool {
    if crate::voice::phrases::command_for(text).is_some() {
        return false; // "open the browser link on my phone": a phone command, nothing to hand on
    }
    let text = text.to_lowercase();
    (text.contains("laptop") || text.contains("browser"))
        && ["open", "search", "go to", "look", "show", "check", "find", "log in", "login", "visit"]
            .iter()
            .any(|w| text.contains(w))
}

/// Sent when the voice said it can't do something without trying (2026-11-18: "I can't generate images", then "so
/// I can't ask a visual designer", with Iris on the team; 2026-11-17: Nadia's voice said she can't post; 2026-11-16:
/// "I don't have the ability to clear the inbox", where opening the Inbox screen was the helpful answer).
pub(crate) const CANT_NUDGE: &str = "(Server check, not December speaking: you told December you can't do that, \
without trying. Mochi's team does much more than you can on a call: drawings and designs (Iris), writing (Mark), \
LinkedIn (Nadia), shares (Samir), code, research, the server. Hand the request on with mochi-ask now, in December's \
words, and say only \"On it.\". Only the answer that comes back can say it can't be done. If it is \
something December does by touch in the app (deleting a book, clearing the inbox, locking), open that screen for them \
with mochi-phone screen and say what to tap.)";

/// Sent when the voice said it's watching or learning December's tap but didn't start it (2026-11-22 23:00: "I am
/// learning", "I have learned the action", three times, and mochi-phone learn never ran).
pub(crate) const LEARN_NUDGE: &str = "(Server check, not December speaking: you said you're watching or learning, \
but nothing is watching: only mochi-phone learn makes the phone remember December's next tap. Run it now with what \
December is about to show, in a few words (mochi-phone learn \"close the mini player\"), and say \"Go ahead\". \
Never say you learned something unless mochi-phone learn ran.)";

/// How the voice says it's watching or learning (lowercased).
pub(crate) fn says_learning(text: &str) -> bool {
    ["learning", "learned", "learnt", "i'm watching", "i am watching", "ready to learn", "watching you", "show me how"]
        .iter()
        .any(|w| text.contains(w))
}

/// December asking Mochi to learn a tap ("watch how I close this", "learn from this", "I'll teach you").
pub(crate) fn asks_learn(text: &str) -> bool {
    let text = text.to_lowercase().replace('\u{2019}', "'");
    ["watch how", "watch me", "learn how", "learn from", "learn this", "learn that", "teach you", "i'll show you",
        "i will show you", "सिक"]
        .iter()
        .any(|w| text.contains(w))
}

/// How the voice says it can't (lowercased, straight apostrophes).
const CANT_SAID: &[&str] = &[
    "i can't", "i cannot", "i can not", "i'm not able", "i am not able", "i'm unable", "i am unable",
    "i don't have the ability", "i do not have the ability", "i don't have access", "i have no way",
    "not able to do", "सक्दिन", "सक्दैन", "सकिनँ", "सकिन ",
    // handing the job back to December is a refusal too (2026-11-16/17: "you will need to post it manually")
    "need to do it manually", "need to post it manually", "need to do manually", "you will need to do",
    "you'll need to do", "do it yourself", "you'll have to do it", "you will have to do it",
];

/// How the voice says its own quick search found nothing, or offers to hand it on instead of doing it (2026-12-01:
/// "I'm not seeing a project called Less Chat. Want me to hand this over?" three times; the name was findable).
const NOT_FOUND_SAID: &[&str] = &[
    "couldn't find", "could not find", "can't find", "cannot find", "didn't find", "did not find", "not seeing",
    "i don't see", "no luck", "nothing came up", "not finding", "want me to hand", "should i hand", "shall i hand",
    "hand this over", "hand it over", "deeper search", "deeper check", "भेटिन", "फेला परेन", "फेला पार्न सकिन",
];

/// Sent when the voice's own search came up empty and it stopped or asked, instead of handing the request on.
pub(crate) const NOT_FOUND_NUDGE: &str = "(Server check, not December speaking: your quick search found nothing and \
you stopped or asked. Don't ask: hand it to Claude now with mochi-ask, in December's words (Claude searches far \
deeper: other spellings, sound-alike names, lists of such things), and say only \"On it.\".)";

pub(crate) fn says_not_found(text: &str) -> bool {
    let text = text.to_lowercase().replace('\u{2019}', "'");
    NOT_FOUND_SAID.iter().any(|w| text.contains(w))
}

/// ...unless it's about hearing or certainty ("I can't hear you", "I can't say for sure"), not a refusal.
const CANT_NOT_REFUSAL: &[&str] = &[
    "hear", "understand", "catch", "make out", "wait", "guarantee", "promise", "be sure", "for sure", "सुनि",
    // taking back an offer isn't a refusal to hand on (2026-11-22: "I apologize for suggesting something I can't
    // actually do" drew the nudge, and Mark apologised a second time). Not "sorry" itself: most refusals start with
    // it (2026-12-12: "I'm sorry, I can't directly control your laptop's browser" passed, nothing was handed on).
    "suggesting", "suggested", "offering", "offered", "my mistake", "shouldn't have", "should have", "overreach",
];

/// Whether the voice's line says it can't do something.
pub(crate) fn says_cant(text: &str) -> bool {
    let text = text.to_lowercase().replace('\u{2019}', "'");
    CANT_SAID.iter().any(|w| text.contains(w)) && !CANT_NOT_REFUSAL.iter().any(|w| text.contains(w))
}

/// Sent when December asked about one of their own projects and the turn handed nothing on (2026-11-18: "any update
/// in Nepal Hazard project?" was web-searched and answered with someone else's project).
pub(crate) const PROJECT_NUDGE: &str = "(Server check, not December speaking: December asked about one of their \
own projects, and you answered without handing it on. A web search can't see their repos or their work, and what \
you remember may be old. Hand it to Claude now with mochi-ask, in December's words, and say only \"On it.\"; \
what you said before doesn't count.)";

/// How long after Claude's answer reached the call a question about the same project is a follow-up on it.
const FOLLOW_UP: Duration = Duration::from_secs(180);

/// Words that are too common to stand for a project on their own ("portfolio" is also the shares portfolio).
const PROJECT_TOO_COMMON: &[&str] = &[
    "portfolio", "agent", "auto", "mochi", "design", "site", "app", "backend", "nepal", "acharya",
];

/// How December says each project folder's name: "nepal-hazard-explorer" -> "nepal hazard explorer" and
/// "nepal hazard"; "jigubites_app" -> "jigubites app" and "jigubites"; "portfolio-site" stays "portfolio site".
pub(crate) fn project_names(folders: &[String]) -> Vec<String> {
    let mut names = Vec::new();
    for folder in folders {
        let spoken = folder.to_lowercase().replace(['-', '_'], " ");
        let words: Vec<&str> = spoken.split_whitespace().collect();
        if words.is_empty() {
            continue;
        }
        let mut add = |name: String| {
            if !PROJECT_TOO_COMMON.contains(&name.as_str()) && !names.contains(&name) {
                names.push(name);
            }
        };
        add(words.join(" "));
        if words.len() >= 2 && ["site", "app", "backend", "api", "web"].contains(&words[words.len() - 1]) {
            add(words[..words.len() - 1].join(" "));
        }
        if words.len() >= 3 {
            add(words[..2].join(" "));
        }
    }
    names
}

/// December's project folders (`projects/github`), as spoken names.
pub(crate) fn own_projects() -> Vec<String> {
    project_names(&crate::agent::tinyagents::middleware::project_folders())
}

/// Whether December's words name one of their projects (whole words).
pub(crate) fn names_project(text: &str, projects: &[String]) -> bool {
    let spoken = format!(" {} ", text.to_lowercase().replace(['-', '_'], " ")
        .chars().map(|c| if c.is_alphanumeric() { c } else { ' ' }).collect::<String>()
        .split_whitespace().collect::<Vec<_>>().join(" "));
    projects.iter().any(|name| spoken.contains(&format!(" {name} ")))
}

/// Sent when December named a book in their library and the turn answered without opening it.
pub(crate) const BOOK_NUDGE: &str = "(Server check, not December speaking: December asked about a book in their own \
library and you answered without opening it. Answer from the library now: the summary with mochi-books read \"<book>\" \
--summary, a review with --report, reading with mochi-books read \"<book>\", a question with mochi-books search. Never \
from your own memory of the book.)";

/// December told how something of their day really went: the calendar has to follow. 28 Dec 2026 08:56: "I completed my EOD, went to
/// bed at 2, woke up at 7:30" was only chatted about, and December had to ask for the calendar three times.
pub(crate) fn tells_day(text: &str) -> bool {
    let text = text.to_lowercase().replace('\u{2019}', "'");
    let has = |list: &[&str]| list.iter().any(|w| text.contains(w));
    if text.contains('?') || has(&["did i ", "when i ", "if i ", "if the ", "remember when", "last year", "last month", "last week"]) {
        return false;
    }
    // they asked for a note themselves: the note is all they want
    if has(&[" note", "note "]) && !text.contains("calendar") {
        return false;
    }
    let meal = has(&["breakfast", "lunch", "dinner"])
        && has(&["i had ", "i ate ", "i've had ", "i didn't have ", "i did not have ", "i haven't had ", "i skipped "]);
    let off = has(&["meeting", "appointment", "lunch", "dinner"])
        && has(&["got cancelled", "got canceled", "was cancelled", "was canceled", "is cancelled", "is canceled", "been cancelled", "been canceled"]);
    // finished something of theirs: the shift (EOD is their late one), a workout, a class
    let finished = has(&["i completed ", "i've completed ", "i finished ", "i've finished ", "i did my ", "i'm done with ", "i am done with "])
        && has(&[" eod", " shift", " office", " duty", " workout", " gym", " run", " yoga", " exercise", " meeting", " class", " reading"]);
    // where they were and when: only with a time or a day in it
    let timed = text.chars().any(|c| c.is_ascii_digit())
        || has(&["yesterday", "today", "this morning", "last night", "this afternoon", "this evening", "o'clock"]);
    let was = has(&["i went to bed", "i slept at", "i slept from", "i slept around", "i woke up", "i got home", "i got back home", "i came home", "i arrived home",
        "i arrived back home", "i reached home", "i rode back home", "i rode home", "i was with ", "i met ", "i was at the office", "my office was", "my shift was",
        "my eod was", "my meeting was", "i went to the gym", "i went for a "]);
    // the day's usual things and how they went (28 Dec 2026 19:43: "I did the shower, breakfast and got ready today, and leave for
    // office was after 11:00 and I'm still at office": nothing ran)
    let usual = has(&["shower", "breakfast", "lunch", "dinner", "office", "shift", " eod", " gym", "workout", " nap", "ride home", "meeting"])
        && has(&["i did ", "i got ready", "i left ", "i've left ", "i reached ", "i started ", "i'm still at", "i am still at", " was after ",
            " was at ", " was around ", " was before ", " was from "]);
    meal || off || finished || timed && (was || usual)
}

/// December says how something is to be done from now on. 30 Dec 2026: "next time remember that..." and "just give me the button when I
/// ask" got "I'll make sure to record that", and nothing was kept.
pub(crate) fn asks_to_keep(text: &str) -> bool {
    let text = text.to_lowercase().replace('\u{2019}', "'");
    let has = |list: &[&str]| list.iter().any(|w| text.contains(w));
    !has(&["do you remember", "did you remember", "you remember when", "remember when", "can't remember", "don't remember", "i remember"])
        && has(&["next time remember", "remember that next time", "remember this for", "remember for next time", "remember it for next time", "from now on",
            "keep that in mind", "keep this in mind", "keep in mind", "whenever i ask", "when i ask you to", "every time i ask", "remember that i ",
            "always remember", "please remember", "remember this", "remember that if", "अर्को पटक", "अबदेखि", "याद राख"])
}

/// Does this command keep something, or hand it on?
fn keeps(command: &str) -> bool {
    changes_day(command) || ["mochi-notes", "mochi-remind"].iter().any(|c| command.trim_start().starts_with(c))
}

/// What goes to Mochi with December's words when the voice kept nothing.
const KEEP_ASK: &str = " (December said on the call how they want something done from now on, and nothing was kept yet. Save it now as one short \
rule in your memory, in their words and with today's date; if a rule about the same thing is there, change that one. What they mean by \"that\" is in this \
chat, just before. Change nothing else. If it isn't a wish for later, save nothing. Say in one short sentence what you saved, or that there was nothing to save.)";

/// Sent when December asked for something to be remembered and nothing was.
pub(crate) const KEEP_NUDGE: &str = "(Server check, not December speaking: December told you how to do something from now on, and nothing was kept: you forget it when this \
call ends. Hand it on now with mochi-ask \"Remember this for December: <what they want, whole>\", then say in a few words that it's being kept. If it wasn't a wish for \
later, say nothing.)";

/// Does this command change the calendar, or hand it on? A look at the day isn't it, and neither is a note or a mark: those are only
/// December's own record (28 Dec 2026: "I had it at 6:30" became a note, and the calendar kept eight o'clock).
pub(crate) fn changes_day(command: &str) -> bool {
    let mut words = command.split_whitespace();
    is_ask_command(command)
        || words.next() == Some("mochi-life")
            && !words.next().is_none_or(|w| matches!(w, "day" | "today" | "tomorrow" | "week" | "free" | "find" | "missed" | "highlights" | "note" | "mark" | "unmark"))
}

/// What goes to Mochi with December's own words about their day, when the voice changed nothing.
const DAY_ASK: &str = " (December told this about their own day on the call, and nothing was changed yet. Put it in their calendar with \
mochi-life: look at that day first, tick what was planned and done with its real times, add what wasn't planned, keep the rest. \
EOD is their late office shift. Without am or pm take the half of the day that fits the rest of what they said. After midnight \
still belongs to the evening before when they talk about going to bed. Ask only what you can't work out. If there is nothing in it for the calendar, change \
nothing. A note about it may be there already: don't write another. Say what changed in one or two short sentences.)";

/// Sent when December told that and no command ran (28 Dec 2026: "I didn't have dinner at 8, I had it at 6:30" got "Got it, thanks
/// for letting me know", and the calendar kept eight o'clock).
pub(crate) const DAY_NUDGE: &str = "(Server check, not December speaking: December told you how something of their day went, and \
nothing in their calendar changed (a note doesn't change it), so it still has it wrong. Change it now: mochi-life done \"<what>\" --on <day> [--at <when> --to <end>] for something they had or did, \
mochi-life cancel \"<what>\" --why \"<reason>\" for something that is off. Then say what changed in a few words. If it isn't about \
their own day, say nothing.)";

/// A short name for a nudge, for the log (which check fired is what decides whether it earns its place).
pub(crate) fn nudge_kind(nudge: &str) -> &'static str {
    [
        (NUDGE, "handoff claimed"), (LOOKUP_NUDGE, "lookup"), (STATUS_NUDGE, "status"), (MEMORY_NUDGE, "memory"),
        (ANSWER_NUDGE, "answer not sent on"), (BUSY_NUDGE, "busy"), (CANCEL_NUDGE, "cancel"), (HANGING_NUDGE, "hanging"),
        (BOOK_NUDGE, "library book"), (WORK_NUDGE, "agent work"), (CANT_NUDGE, "said it can't"), (BROWSER_NUDGE, "browser asked, not handed on"), (NOT_FOUND_NUDGE, "found nothing, didn't hand on"), (LEARN_NUDGE, "said it's learning"),
        (PROJECT_NUDGE, "own project"), (VERDICT_NUDGE, "answered before the answer"),
        (PROMISE_NUDGE, "promised, nothing ran"), (CORRECTION_NUDGE, "wrong request"), (DONE_NUDGE, "said done while handed on"),
        (FULL_NUDGE, "short when all was asked"), (PLAN_NUDGE, "plan asked, not handed on"),
        (DAY_NUDGE, "calendar not changed"), (KEEP_NUDGE, "asked to remember, nothing kept"),
    ]
    .iter()
    .find(|(text, _)| *text == nudge)
    .map_or("other", |(_, kind)| *kind)
}

/// Sent when December answered a question Claude asked and the turn handed nothing on.
pub(crate) const ANSWER_NUDGE: &str = "(Server check, not December speaking: Claude's last answer asked December \
to decide or confirm something, and December has answered, but you didn't send it on, so nobody is acting on it. If \
December's words answer Claude's question, run mochi-ask now with their answer and what it's about (e.g. \"December \
picked option 1 for the portfolio brush fix: do it\"), then confirm in a few words. If December was talking about \
something else, ignore this note.)";

/// Sent when the model says the work hasn't started while Claude is working on it.
pub(crate) const BUSY_NUDGE: &str = "(Server check, not December speaking: you said the work hasn't started or is \
waiting, but Claude IS working on a request in this chat right now. Correct that in one short sentence. If December \
asks how far it is, run mochi-ask --result.)";

/// Sent when the model says it cancelled something without running anything.
pub(crate) const CANCEL_NUDGE: &str = "(Server check, not December speaking: you said you cancelled or stopped \
something, but you ran no command, so nothing was cancelled. If December wants Claude's work stopped, run mochi-ask \
--cancel now and say what it shows. If the work had already finished, tell December that instead.)";

/// Sent when the model said it does or did something and no command ran (25 Dec 2026 13:57: "I will make that switch", and
/// nothing was switched). When it still runs nothing, the server hands December's words to Mochi.
pub(crate) const PROMISE_NUDGE: &str = "(Server check, not December speaking: you said you are doing or have done something, but no \
command ran, so nothing happened. If December asked for it or corrected something (a name, a time), do it now with the command that does it, or hand it on with mochi-ask, \
then say it in a few words. If it can't be done, say so. If it was only talk, or it was really done earlier in this call, say nothing.)";

/// Whether the line (lowercased) says the model changes something for December now, or has: "I'll switch it", "I've added that".
/// An offer or a condition ("I'll move it if you like", "shall I…?") isn't one.
pub(crate) fn promises(text: &str) -> bool {
    const NOW: &[&str] = &["switch", "make that switch", "make the switch", "make that change", "make the change", "change", "add", "move", "cancel", "turn", "set",
        "update", "remove", "delete", "mark", "save", "schedule", "remind", "write that down", "note that down", "note it down"];
    const DID: &[&str] = &["switched", "changed", "added", "moved", "turned", "set", "updated", "removed", "deleted", "marked", "saved", "scheduled", "noted", "written",
        "corrected", "renamed", "made a note", "made note", "made the change", "made that change"];
    const TALK: &[&str] = &[" if ", " unless ", " when ", " once ", " whenever ", " already ", " earlier ", " yesterday ", " update you", " remind you that ", " set the scene",
        " change the subject", " move on ", " add that ", " would ", " should ", " could ", " never ", " set aside ",
        " i said ", " i told you "];
    text.split_inclusive(['.', '!', '?', '\u{2026}', '\n']).any(|sentence| {
        let s = format!(" {} ", sentence.split(|c: char| !(c.is_alphanumeric() || c == '\'')).filter(|w| !w.is_empty()).collect::<Vec<_>>().join(" "));
        if sentence.trim_end().ends_with('?') || TALK.iter().any(|w| s.contains(w)) {
            return false;
        }
        let after = |starts: &[&str], verbs: &[&str]| starts.iter().any(|start| {
            s.split(start).skip(1).any(|rest| {
                let rest = rest.trim_start_matches("just ").trim_start_matches("go ahead and ").trim_start_matches("now ");
                verbs.iter().any(|v| rest.starts_with(&format!("{v} ")))
            })
        });
        after(&[" i'll ", " i will "], NOW) || after(&[" i've ", " i have "], DID)
    })
}

/// Sent when the model searched, then said it's still checking and stopped without an answer.
pub(crate) const HANGING_NUDGE: &str = "(Server check, not December speaking: you searched, then said you're \
checking and stopped without an answer. If what you found answers it, tell December now. If it doesn't, hand it on \
with mochi-ask and say only \"On it.\".)";

/// How the model says the work hasn't begun (2026-11-12: said twice while Claude was building the fix).
const NOT_STARTED_SAID: &[&str] = &[
    "haven't started", "have not started", "hasn't started", "not started", "nothing has been",
    "waiting for your approval", "सुरु भएको छैन", "सुरु गरेको छैन", "स्वीकृति कुर",
];
/// How the model says it cancelled something itself (2026-11-12: "मैले त्यसलाई क्यान्सिल गरिदिएँ", nothing ran).
const CANCEL_SAID: &[&str] = &[
    "i cancelled", "i've cancelled", "i have cancelled", "i canceled", "i've canceled", "cancelled it",
    "canceled it", "cancelled that", "i stopped it", "i've stopped it", "क्यान्सिल गरिदिएँ", "क्यान्सिल गरें",
    "रद्द गरें", "रद्द गरिदिएँ",
];
/// How the model says it is checking right now (not "I checked").
const CHECKING_NOW: &[&str] =
    &["checking", "let me check", "searching", "looking it up", "let me look", "हेर्दै", "खोज्दै"];

/// Whether the line (lowercased) says it's checking and stops there. "Checking… The share market is open today."
/// went on to answer in the same line (2026-11-16: it was nudged as hanging and the answer came twice).
pub(crate) fn only_announces(text: &str) -> bool {
    let sentences: Vec<&str> = text.split(['.', '!', '?', '\u{2026}', '\u{0964}']).collect();
    let Some(last) = sentences.iter().rposition(|s| CHECKING_NOW.iter().any(|w| s.contains(w))) else {
        return false;
    };
    !sentences[last + 1..].iter().any(|s| s.split_whitespace().count() >= 3)
}

/// A nudge that asks for a hand-on gets December's words of this turn with it. 2026-11-30: "Open jigubites.com in
/// browser" drew the own-project nudge ("hand it on, in December's words"), and the voice handed on the turn before
/// ("what should we focus on today?"): Claude answered the wrong request.
pub(crate) fn with_turn_words(nudge: &str, heard: &str) -> String {
    let heard = heard.split_whitespace().collect::<Vec<_>>().join(" ");
    if heard.is_empty() || !nudge.contains("mochi-ask") {
        return nudge.to_string();
    }
    let heard: String = heard.chars().take(600).collect();
    format!("{nudge} December's words this turn: \"{heard}\"; hand on THESE, not an earlier request.")
}

/// How long a nudge waits before it's sent. Gemini often ends the spoken turn and starts the tool a second or
/// two later, so a check made the moment the turn ends sees "no tool" for a turn that is about to run one
/// (2026-11-15/16: three of eight nudges were followed by the tool within 2 s; each drew a repeated sentence).
pub(crate) const NUDGE_WAIT: Duration = Duration::from_millis(2500);

/// Mochi asked December for something in the browser (`mochi-browse ask`: a login, a captcha, a choice): the call
/// says it too (2026-12-13: the TMS login question went only to a phone notification while December was on the
/// call, and Mochi, waiting for them, had nothing to tell the voice). From the ring's /browse/status: a new ask
/// (its time differs from the one already told) gives the note; the time is kept so it's said once.
pub(crate) fn browser_ask_note(status: &serde_json::Value, told_at: f64) -> Option<(String, f64)> {
    if status.get("turn").and_then(|v| v.as_str()) != Some("mochi-asked") {
        return None;
    }
    let at = status.get("turn_at").and_then(|v| v.as_f64()).unwrap_or(0.0);
    if at == 0.0 || at == told_at {
        return None;
    }
    let what: String = status.get("ask").and_then(|v| v.as_str()).unwrap_or("").chars().take(240).collect();
    let place = if status.get("where").and_then(|v| v.as_str()) == Some("laptop") { "on the laptop" } else { "in the browser on their phone" };
    Some((format!("(Server, not December speaking: Mochi needs December {place} now and is waiting for them: \"{what}\". \
                   Tell December that in a sentence. When they say they've done it, or ask for something else, Mochi \
                   carries on by itself.)"), at))
}

/// The voice was nudged to hand a request on and still ran nothing: after this long the engine hands it on itself
/// (2026-12-13: "open TMS on my laptop and log in" got "I'm handling that request" twice, a nudge in between, and
/// nothing ever reached Mochi. December: "not rules: a hard mechanism").
pub(crate) const FORCE_AFTER: Duration = Duration::from_secs(8);

/// The nudges that ask for a hand-on (mochi-ask): the ones the engine follows through on itself.
fn asks_hand_on(nudge: &str) -> bool {
    [NUDGE, BROWSER_NUDGE, WORK_NUDGE, PROJECT_NUDGE, NOT_FOUND_NUDGE, PLAN_NUDGE, PROMISE_NUDGE, DAY_NUDGE, KEEP_NUDGE].contains(&nudge)
}

/// December's words after the nudge that drop the request ("never mind", "stop"): nothing is handed on then.
fn drops_it(words: &str) -> bool {
    let w = words.to_lowercase();
    ["never mind", "nevermind", "forget it", "leave it", "cancel", "stop", "don't do", "no need", "not needed"]
        .iter()
        .any(|p| w.contains(p))
}

/// A hand-on nudge waiting to be followed: December's words, handed to Mochi by the engine if the voice doesn't.
#[derive(Default)]
pub(crate) struct ForcedHandOn {
    due: Option<(Instant, String)>,
    /// Any command the voice runs itself settles it, not only a hand-on.
    any_command: bool,
    /// It is about December's day: only a command that changes the calendar settles it.
    day: bool,
}

impl ForcedHandOn {
    /// A browser request: handed on now, with no nudge first. The voice can't browse, so a nudge only drew another
    /// reply (2026-12-17: three replies for one request). False when there are no words to hand on.
    pub(crate) fn now(&mut self, nudge: &str, heard: &str, now: Instant) -> bool {
        let heard = heard.trim();
        let browser = nudge == BROWSER_NUDGE && !heard.is_empty();
        if browser {
            self.due = Some((now, heard.to_string()));
            self.any_command = false;
            self.day = false;
        }
        browser
    }

    /// A nudge went to the voice with December's words of this turn.
    pub(crate) fn nudged(&mut self, nudge: &str, heard: &str, now: Instant) {
        let heard = heard.trim();
        if asks_hand_on(nudge) && !heard.is_empty() {
            self.day = nudge == DAY_NUDGE;
            let words = if self.day { format!("{heard}{DAY_ASK}") } else if nudge == KEEP_NUDGE { format!("{heard}{KEEP_ASK}") } else { heard.to_string() };
            self.due = Some((now + FORCE_AFTER, words));
            self.any_command = nudge == PROMISE_NUDGE;
        }
    }

    /// The voice handed something on (mochi-ask): nothing for the engine to do.
    pub(crate) fn handed(&mut self) {
        self.due = None;
    }

    /// The voice ran a command of its own: what it promised is being done.
    pub(crate) fn ran(&mut self, command: &str) {
        if self.any_command || self.day && changes_day(command) {
            self.due = None;
        }
    }

    /// December spoke again: "never mind" drops it; anything else leaves it waiting.
    pub(crate) fn december_said(&mut self, words: &str) {
        if drops_it(words) {
            self.due = None;
        }
    }

    /// December's words to hand on now, once the voice has had its time.
    pub(crate) fn due(&mut self, now: Instant) -> Option<String> {
        let (at, _) = self.due.as_ref()?;
        (now >= *at).then(|| self.due.take().map(|(_, words)| words)).flatten()
    }
}

/// What the voice is told after the engine handed the request on itself.
pub(crate) fn forced_note(words: &str) -> String {
    let gist: String = words.chars().take(120).collect();
    format!("(Server, not December speaking: no command ran, so the server handed December's request to Mochi itself: \
             \"{gist}\". Say only \"On it.\" (if you just said it can't be done, that was wrong). Don't send it again; the answer comes into \
             this call by itself.)")
}

/// A nudge held back for [`NUDGE_WAIT`]: dropped when a tool starts or December speaks meanwhile.
#[derive(Debug, Default)]
pub(crate) struct NudgeDelay {
    waiting: Option<(&'static str, Instant)>,
}

impl NudgeDelay {
    pub(crate) fn hold(&mut self, nudge: &'static str, now: Instant) {
        self.waiting = Some((nudge, now + NUDGE_WAIT));
    }

    /// Whether the plan December asked for, or the day they told, is still open after `command`: a look at the calendar isn't it.
    pub(crate) fn plan_waits_through(&self, command: &str) -> bool {
        self.waiting.is_some_and(|(nudge, _)| nudge == PLAN_NUDGE && !is_ask_command(command) || nudge == DAY_NUDGE && !changes_day(command))
    }

    /// A tool started or December spoke: the turn wasn't over, or a new one began. Returns what was dropped.
    pub(crate) fn drop_waiting(&mut self) -> Option<&'static str> {
        self.waiting.take().map(|(nudge, _)| nudge)
    }

    /// A tool started. A web search isn't a hand-on (2026-12-16 23:44: "handing this over" ran only a search, which
    /// dropped the reminder, and nothing was handed on for five minutes): those reminders stay.
    pub(crate) fn tool_started(&mut self, name: &str) -> Option<&'static str> {
        let kept = self.waiting.is_some_and(|(nudge, _)| [BROWSER_NUDGE, WORK_NUDGE, PROJECT_NUDGE, PLAN_NUDGE, DAY_NUDGE].contains(&nudge));
        if kept && !HANDOFF_TOOLS.contains(&name) {
            return None;
        }
        self.drop_waiting()
    }

    /// The nudge to send now, once its wait is over. Not while December is `speaking`: their words then drop it (24 Dec 2026
    /// 18:08: it went out in the second and a half before the words came, and both were answered). A noisy room holds it 8 seconds.
    pub(crate) fn due(&mut self, now: Instant, speaking: bool) -> Option<&'static str> {
        let (_, at) = self.waiting?;
        (now >= at && (!speaking || now >= at + Duration::from_secs(8))).then(|| self.waiting.take().map(|(nudge, _)| nudge)).flatten()
    }
}

/// Claude's answers passed into a call that the voice hasn't finished saying, by chat: when the call drops in
/// between, the next session on that chat says it (2026-11-16: Gemini closed the session a second after the
/// answer arrived; the reconnected call never told December).
static UNSPOKEN: std::sync::Mutex<Vec<(String, String, Instant)>> = std::sync::Mutex::new(Vec::new());
/// An answer older than this isn't brought up again by itself (it's in the chat).
const UNSPOKEN_KEEPS: Duration = Duration::from_secs(600);

/// An answer note went (or is waiting to go) to the voice in this chat.
pub(crate) fn unspoken_set(thread_id: &str, note: &str, now: Instant) {
    if !is_answer_note(note) {
        return;
    }
    let mut held = UNSPOKEN.lock().unwrap_or_else(|e| e.into_inner());
    held.retain(|(thread, _, at)| thread != thread_id && now.duration_since(*at) < UNSPOKEN_KEEPS);
    held.push((thread_id.to_string(), note.to_string(), now));
}

/// The voice said it (or December cut it off, having heard enough).
pub(crate) fn unspoken_clear(thread_id: &str) {
    UNSPOKEN.lock().unwrap_or_else(|e| e.into_inner()).retain(|(thread, _, _)| thread != thread_id);
}

/// A new session on this chat: the answer the last one never said, if it's recent.
pub(crate) fn unspoken_take(thread_id: &str, now: Instant) -> Option<String> {
    let mut held = UNSPOKEN.lock().unwrap_or_else(|e| e.into_inner());
    let at = held.iter().position(|(thread, _, _)| thread == thread_id)?;
    let (_, note, since) = held.remove(at);
    (now.duration_since(since) < UNSPOKEN_KEEPS).then_some(note)
}

/// Call chats with a session open now (one entry per session). An answer that arrives while none is open lands
/// in the gap between a dropped session and its reconnect: no session hears the event (2026-12-05 16:00: the
/// phone dropped at 16:00:51, the Room draft's answer came at 16:00:57, two reconnects never said it).
static LIVE: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());

/// Marks a call chat as having a session open, until dropped.
pub(crate) struct LiveSession(String);

impl LiveSession {
    pub(crate) fn open(thread_id: &str) -> Self {
        LIVE.lock().unwrap_or_else(|e| e.into_inner()).push(thread_id.to_string());
        Self(thread_id.to_string())
    }
}

impl Drop for LiveSession {
    fn drop(&mut self) {
        let mut live = LIVE.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(at) = live.iter().position(|thread| *thread == self.0) {
            live.remove(at);
        }
    }
}

/// An answer to a call's request that arrived with no session open on its chat: kept for the next one.
/// Returns whether it was kept.
pub(crate) fn keep_if_between_sessions(event: &WebChannelEvent, now: Instant) -> bool {
    if event.client_id != ASK_CLIENT || event.event != "chat_done" {
        return false;
    }
    if LIVE.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|thread| *thread == event.thread_id) {
        return false; // the open session passes it on itself
    }
    match claude_reply_note(event, &event.thread_id) {
        Some(_) if crate::web_chat::tasks::whole(&event.request_id) => {
            let text = whole_answer(event.full_response.as_deref().unwrap_or_default());
            crate::voice::reader::ask(&event.thread_id, crate::voice::reader::Text { text, exact: false, next: None, from_start: true }, now);
            true
        }
        Some(note) if is_answer_note(&note) => {
            unspoken_set(&event.thread_id, &note, now);
            true
        }
        _ => false,
    }
}

/// Whether an answer kept for this chat is still waiting for a session to say it.
pub(crate) fn unspoken_pending(thread_id: &str) -> bool {
    crate::voice::reader::pending(thread_id) || UNSPOKEN.lock().unwrap_or_else(|e| e.into_inner()).iter().any(|(thread, _, _)| thread == thread_id)
}

/// Answers already passed to the voice, per chat: a second copy of the same answer is dropped. 2026-12-18: the same answer
/// reached the voice twice (live, then again from the kept store after a reconnect, or a re-asked question answered
/// the same) and December heard it twice.
static GIVEN: std::sync::Mutex<Vec<(String, std::collections::HashSet<String>, Instant)>> = std::sync::Mutex::new(Vec::new());
const GIVEN_WINDOW: Duration = Duration::from_secs(90);

/// Whether an answer note almost the same as one already passed to this chat in the last 90 seconds; if not, it is
/// recorded as passed.
pub(crate) fn answer_given_before(thread_id: &str, note: &str, now: Instant) -> bool {
    if !is_answer_note(note) {
        return false;
    }
    let words: std::collections::HashSet<String> =
        note.to_lowercase().split(|c: char| !c.is_alphanumeric()).filter(|w| !w.is_empty()).map(str::to_string).collect();
    let mut given = GIVEN.lock().unwrap_or_else(|e| e.into_inner());
    given.retain(|(_, _, at)| now.saturating_duration_since(*at) < GIVEN_WINDOW);
    let same = given.iter().any(|(thread, before, _)| {
        thread == thread_id && before.intersection(&words).count() as f64 >= 0.85 * before.len().max(words.len()) as f64
    });
    if !same {
        given.push((thread_id.to_string(), words, now));
    }
    same
}

/// How long a kept answer waits for the call to come back before the phone is told instead: a reconnect takes a
/// few seconds, December redialling longer.
pub(crate) const MISSED_NOTIFY_AFTER: Duration = Duration::from_secs(45);

/// The phone notification for an answer whose call had ended: its "In short" line, or its start.
/// 2026-12-08 09:59: December hung up a minute into a 3.5-minute request and only heard the answer because they
/// happened to call back at 10:03.
pub(crate) fn missed_answer_notice(full_response: &str) -> Option<(String, String)> {
    let answer = without_labels(from_in_short(full_response.trim()));
    let answer = answer.trim();
    if answer.is_empty() {
        return None;
    }
    let first = answer.split("\n\n(more, only if asked)").next().unwrap_or(answer).trim();
    let mut body: String = first.chars().take(200).collect();
    if body.chars().count() < first.chars().count() {
        body.push('…');
    }
    Some(("Mochi has your answer".to_string(), format!("{body} Call Mochi to hear it, or open the chat.")))
}

/// Listens for answers that arrive between sessions, once per process (started by the first call).
pub(crate) fn watch_between_sessions() {
    static STARTED: std::sync::Once = std::sync::Once::new();
    STARTED.call_once(|| {
        let mut events = crate::web_chat::subscribe_web_channel_events();
        tokio::spawn(async move {
            loop {
                match events.recv().await {
                    Ok(event) => {
                        if keep_if_between_sessions(&event, Instant::now()) {
                            tracing::info!(
                                "[voice-live] Claude's answer arrived while the call was reconnecting: kept for the next session"
                            );
                            let notice = missed_answer_notice(event.full_response.as_deref().unwrap_or_default());
                            let thread = event.thread_id.clone();
                            tokio::spawn(async move {
                                tokio::time::sleep(MISSED_NOTIFY_AFTER).await;
                                let Some((title, body)) = notice.filter(|_| unspoken_pending(&thread)) else { return };
                                let sent = tokio::process::Command::new("/usr/local/bin/mochi-notify")
                                    .arg(&title)
                                    .arg(&body)
                                    .status()
                                    .await;
                                match sent {
                                    Ok(status) if status.success() => tracing::info!(
                                        "[voice-live] no call came back for the answer: the phone was notified"),
                                    other => tracing::warn!(?other, "[voice-live] notifying the phone of a missed answer failed"),
                                }
                            });
                        }
                    }
                    Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => {}
                    Err(_) => break,
                }
            }
        });
    });
}

/// The voice each chat's call started with. The voice setting is read when a session starts, so a call that
/// reconnected after the setting changed (or after Gemini dropped it) came back as someone else (2026-11-16).
static CALL_VOICE: std::sync::Mutex<Vec<(String, Option<String>)>> = std::sync::Mutex::new(Vec::new());
/// Chats whose call voice is remembered (the newest ones).
const CALL_VOICES_KEPT: usize = 16;

/// The voice for a session on this chat: on a reconnect the one the call started with, else `wanted` (which a
/// new call starts with, and its reconnects keep).
/// Gemini's resumption handles, newest per call chat (2026-11-20). A Gemini Live connection lasts about ten
/// minutes, and a muted call was closed by Google about every eight; the app reconnects at once, but each new
/// session started cold, with only the last two messages. Resuming with the handle keeps the whole conversation.
static RESUME_HANDLES: std::sync::Mutex<Vec<(String, String, Instant)>> = std::sync::Mutex::new(Vec::new());
/// Google keeps a handle valid for two hours; a little less, to be safe.
const RESUME_LASTS: Duration = Duration::from_secs(110 * 60);

/// When each call's session last started fresh, not resumed. Google ends a conversation after about an hour however often it
/// is resumed: the handle still opens, and the line dies two minutes later (24 and 25 Dec 2026, every long call: 58 minutes,
/// 2 more, then a cold start). Past [`RESUME_UNTIL`] a dropped call starts fresh at once, with what was said so far.
static FRESH_AT: std::sync::Mutex<Vec<(String, Instant)>> = std::sync::Mutex::new(Vec::new());
const RESUME_UNTIL: Duration = Duration::from_secs(50 * 60);

pub(crate) fn started_fresh(thread_id: &str, now: Instant) {
    let mut held = FRESH_AT.lock().unwrap_or_else(|e| e.into_inner());
    held.retain(|(thread, at)| thread != thread_id && now.saturating_duration_since(*at) < RESUME_LASTS);
    held.push((thread_id.to_string(), now));
}

/// Whether this call's conversation is near Google's limit: resuming it would only last minutes.
pub(crate) fn worn_out(thread_id: &str, now: Instant) -> bool {
    FRESH_AT.lock().unwrap_or_else(|e| e.into_inner()).iter()
        .any(|(thread, at)| thread == thread_id && now.saturating_duration_since(*at) > RESUME_UNTIL)
}

/// A new handle for this call's chat (from a `sessionResumptionUpdate`).
pub(crate) fn resume_handle_set(thread_id: &str, handle: &str) {
    let mut held = RESUME_HANDLES.lock().unwrap_or_else(|e| e.into_inner());
    held.retain(|(thread, _, at)| thread != thread_id && at.elapsed() < RESUME_LASTS);
    held.push((thread_id.to_string(), handle.to_string(), Instant::now()));
}

/// The handle to resume with, for a reconnect only, used once: if resuming fails, the app's next try starts fresh.
pub(crate) fn resume_handle_take(thread_id: &str, reconnect: bool) -> Option<String> {
    let mut held = RESUME_HANDLES.lock().unwrap_or_else(|e| e.into_inner());
    let at = held.iter().position(|(thread, _, _)| thread == thread_id)?;
    let (_, handle, when) = held.remove(at);
    (reconnect && when.elapsed() < RESUME_LASTS && !worn_out(thread_id, Instant::now())).then_some(handle)
}

/// The call is over (December hung up): nothing to resume.
pub(crate) fn resume_handle_clear(thread_id: &str) {
    RESUME_HANDLES.lock().unwrap_or_else(|e| e.into_inner()).retain(|(thread, _, _)| thread != thread_id);
}

pub(crate) fn call_voice(thread_id: &str, reconnect: bool, wanted: Option<String>) -> Option<String> {
    let mut held = CALL_VOICE.lock().unwrap_or_else(|e| e.into_inner());
    if reconnect {
        if let Some((_, voice)) = held.iter().find(|(thread, _)| thread == thread_id) {
            return voice.clone();
        }
    }
    held.retain(|(thread, _)| thread != thread_id);
    held.push((thread_id.to_string(), wanted.clone()));
    let extra = held.len().saturating_sub(CALL_VOICES_KEPT);
    held.drain(..extra);
    wanted
}

/// A tool started this soon before "checking" was said is the check it announced.
const CHECK_GRACE: Duration = Duration::from_secs(3);
/// A command that stops or takes something back this recently is the cancel the model talks about. Any command counted until
/// 25 Dec 2026 20:12: "I've cancelled the planning request" passed because of a look at the calendar, and the plan came.
const CANCEL_LASTS: Duration = Duration::from_secs(120);
/// A shell command this recent can be what the model says it did.
const CANCEL_COVERS: Duration = Duration::from_secs(30);

impl CallChecks {
    /// The checks for a call with one of Mochi's agents: work December asks for has to reach the agent's chat.
    pub(crate) fn for_agent() -> Self {
        Self { agent_call: true, ..Self::default() }
    }

    /// The checks for a call: with an agent or with Mochi, knowing December's own projects.
    pub(crate) fn for_call(agent_call: bool) -> Self {
        Self { agent_call, projects: own_projects(), ..Self::default() }
    }

    /// The same checks, with these project names (tests).
    #[cfg(test)]
    pub(crate) fn with_projects(mut self, projects: Vec<String>) -> Self {
        self.projects = projects;
        self
    }

    /// December chose long answers in the app.
    pub(crate) fn set_long_answers(&mut self, on: bool) {
        self.long_answers = on;
    }

    /// The model called a tool (before it starts): what kind of shell command it is.
    pub(crate) fn tool_call(&mut self, name: &str, command: &str, now: Instant) {
        let command = command.trim();
        // only `mochi-ask` (not its `--result` status read) is a hand-on: any other shell command, a refused
        // `mochi-browse start --show` included, must not cover a claim of "handed to Claude" (2026-12-18: it did, so no
        // nudge came and nothing was sent)
        self.handoff.next_only_reads = name == "shell" && (shell_only_reads(command) || !is_ask_command(command));
        self.next_wrong_for_browser = crate::agent::tinyagents::middleware::wrong_for_browser(name, command);
        if name == "shell" && ["cancel", "stop", "undo", "remove", "drop", "delete", "close", "off"].iter().any(|w| command.split(|c: char| !c.is_alphanumeric()).any(|x| x == *w)) {
            self.cancel_ran = Some(now);
        }
        if name == "shell" && command.starts_with("mochi-phone learn") {
            self.turn_learned = true;
        }
        self.status_tool = name == "shell" && command.starts_with("mochi-ask --");
        self.day_changed |= name == "shell" && changes_day(command);
        self.kept |= name == "shell" && keeps(command);
        let handed = name == "spawn_async_subagent" || (name == "shell" && command.starts_with("mochi-ask") && !self.status_tool);
        if handed {
            self.handed_at.push_back(now);
            self.turn_handed = true;
            if name == "shell" {
                self.asked_at_tool = Some(now);
            }
        }
    }

    /// Claude's turn was stopped: was it mochi-ask stopping the earlier request for December's correction (sent in
    /// the last [`CORRECTION_STOP`])? Then nothing is said about it (2026-11-29: "bring the pop-up" was corrected
    /// three seconds later, and both answers were read out; a "stopped, run it again?" line would be a third).
    pub(crate) fn stopped_for_correction(&mut self, now: Instant) -> bool {
        let fresh = self.asked_at_tool.is_some_and(|at| now.duration_since(at) < CORRECTION_STOP);
        if fresh {
            self.asked_at_tool = None;
        }
        fresh
    }

    /// Whether the answer that just arrived should be read whole: December asked for all of it around the time
    /// it was handed on (or since), or chose long answers.
    pub(crate) fn wants_full_answer(&mut self, now: Instant) -> bool {
        self.handed_at.retain(|at| now.duration_since(*at) < Duration::from_secs(1800));
        let handed = self.handed_at.pop_front().unwrap_or_else(|| now.checked_sub(Duration::from_secs(180)).unwrap_or(now));
        let from = handed.checked_sub(FULL_ASK_BEFORE).unwrap_or(handed);
        self.full_asks.retain(|at| now.duration_since(*at) < Duration::from_secs(1800));
        self.long_answers || self.full_asks.iter().any(|at| *at >= from)
    }

    /// An answer from another speaker's chat is being passed to the call.
    pub(crate) fn answer_passed(&mut self) {
        self.reading_answer = true;
        self.answered_at = Some(Instant::now());
    }

    /// Claude is working on something this call handed on.
    pub(crate) fn brain_busy(&self) -> bool {
        self.brain_busy
    }

    /// Claude started a turn in this call's chat.
    pub(crate) fn brain_started(&mut self) {
        self.brain_busy = true;
    }

    /// Claude's turn in this call's chat ended; `asked` when its answer asks December something.
    pub(crate) fn brain_finished(&mut self, asked: bool) {
        self.brain_busy = false;
        self.claude_asked = asked;
        self.reading_answer = true;
        self.answered_at = Some(Instant::now());
    }

    /// The one nudge this event calls for, if any.
    pub(crate) fn on_event(&mut self, event: HandoffEvent<'_>, now: Instant) -> Option<&'static str> {
        if matches!(event, HandoffEvent::UserSaid(_)) {
            self.nudged = false;
        }
        // all always see the event, so their state stays right even when only one may speak
        let wrong = self.call_facts(event, now);
        let status_check = matches!(event, HandoffEvent::ToolStarted(_)) && std::mem::take(&mut self.status_tool);
        let claimed = if status_check { None } else { self.handoff.on_event(event, now) };
        let unchecked = self.lookup.on_event(event, now);
        let nudge = wrong.or(claimed).or(unchecked)?;
        if self.nudged {
            return None;
        }
        self.nudged = true;
        Some(nudge)
    }

    /// What the model said against what is really going on in this call.
    fn call_facts(&mut self, event: HandoffEvent<'_>, now: Instant) -> Option<&'static str> {
        match event {
            HandoffEvent::UserSaid(text) => {
                self.book_asked = crate::agent::tinyagents::middleware::library_book(
                    text, &crate::agent::tinyagents::middleware::library_catalogue()).is_some();
                if self.agent_call && asks_work(text) {
                    self.work_asked = true;
                }
                if names_project(text, &self.projects) {
                    self.project_asked = true;
                }
                if asks_browser(text) {
                    self.browser_asked = true;
                }
                if self.claude_asked {
                    self.claude_asked = false;
                    self.answer_due = true;
                }
                if self.brain_busy && corrects(text) {
                    self.correction = true;
                }
                if asks_told(text) {
                    self.full_asks.push(now);
                }
                self.full_asked_turn |= asks_full(text);
                self.plan_asked_turn |= asks_plan(text);
                self.day_told |= !self.agent_call && tells_day(text) && crate::agent::tinyagents::middleware::guest_on().is_none();
                self.keep_asked |= asks_to_keep(text) && crate::agent::tinyagents::middleware::guest_on().is_none();
                if asks_learn(text) {
                    self.learn_asked = true;
                }
                self.said_not_started = false;
                self.said_cancelled = false;
                self.promised = false;
                self.checking_at = None;
                self.asked_at = Some(now);
            }
            HandoffEvent::AgentSaid(text) => {
                let text = text.to_lowercase().replace('\u{2019}', "'");
                if says_cant(&text) {
                    self.cant_said = true;
                }
                if says_not_found(&text) {
                    self.not_found_said = true;
                }
                if says_learning(&text) {
                    self.learn_said = true;
                }
                self.turn_said_chars += text.chars().count();
                let waiting = self.handed_at.back().is_some_and(|at| now.duration_since(*at) < Duration::from_secs(600));
                if (self.brain_busy || waiting) && !self.reading_answer && claims_done(&text) {
                    self.done_claim = true;
                }
                if self.brain_busy && NOT_STARTED_SAID.iter().any(|w| text.contains(w)) {
                    self.said_not_started = true;
                }
                if self.brain_busy && !self.reading_answer && gives_verdict(&text) {
                    self.early_verdict = true;
                }
                if CANCEL_SAID.iter().any(|w| text.contains(w)) {
                    self.said_cancelled = true;
                }
                self.promised |= promises(&text);
                if only_announces(&text) {
                    self.checking_at.get_or_insert(now);
                } else if text.chars().count() > 40 {
                    self.checking_at = None; // it went on to answer
                }
            }
            HandoffEvent::ToolStarted(name) => {
                self.last_tool = Some(now);
                let wrong = std::mem::take(&mut self.next_wrong_for_browser);
                if name == "shell" {
                    self.turn_browser_tool |= !wrong;
                    self.last_shell = Some(now);
                    self.answer_due = false;
                    self.book_asked = false;
                    self.work_asked = false;
                    self.turn_shell = true;
                }
                self.checking_at = None;
            }
            HandoffEvent::TurnComplete => {
                let cancelled = self.cancel_ran.is_some_and(|at| now.duration_since(at) < CANCEL_LASTS);
                let shelled = self.last_shell.is_some_and(|at| now.duration_since(at) < CANCEL_COVERS);
                // searched before saying "checking", nothing after it: the answer never came. Not after a helper
                // (shell): "I'm on it, checking…" is the right line once mochi-ask has the request, and "Checking
                // the status file shows…" is an answer (2026-11-13: both were nudged, one into a failed command).
                // The search has to be this request's: one for the question before isn't "searched, then stopped"
                // (2026-11-16: "Confirm it with Samir" -> "Checking with Samir", said twice).
                let hanging = self.last_shell != self.last_tool
                    && self.checking_at.is_some_and(|said| {
                        self.last_tool.is_some_and(|tool| {
                            tool + CHECK_GRACE < said
                                && said.duration_since(tool) < HANDOFF_COVERS
                                && self.asked_at.is_none_or(|asked| tool + LOOKUP_GRACE >= asked)
                        })
                    });
                let ran = std::mem::take(&mut self.turn_shell);
                let answering = std::mem::take(&mut self.reading_answer);
                let book = std::mem::take(&mut self.book_asked) && !ran;
                let work = std::mem::take(&mut self.work_asked) && !ran;
                // a follow-up on Claude's answer, just given in this call, is answered from it (2026-12-20 14:25: "Is it
                // in the JiguBites backend?" was answered right, then nudged to Claude, and December heard it twice)
                // Not when it searched instead (a web search can't see their repos: that is what the check is for).
                let searched = self.last_tool.zip(self.asked_at).is_some_and(|(tool, asked)| tool >= asked);
                let follow_up = !searched && self.answered_at.is_some_and(|at| now.saturating_duration_since(at) < FOLLOW_UP);
                let project = std::mem::take(&mut self.project_asked) && !ran && !answering && !follow_up;
                let cant = std::mem::take(&mut self.cant_said) && !ran && !answering;
                let browser = std::mem::take(&mut self.browser_asked)
                    && !std::mem::take(&mut self.turn_browser_tool) && !answering;
                let not_found = std::mem::take(&mut self.not_found_said) && !ran && !answering;
                let learn = (std::mem::take(&mut self.learn_said) | std::mem::take(&mut self.learn_asked))
                    && !std::mem::take(&mut self.turn_learned);
                self.turn_learned = false;
                let verdict = std::mem::take(&mut self.early_verdict);
                let corrected = std::mem::take(&mut self.correction) && !ran;
                let done = std::mem::take(&mut self.done_claim);
                let said = std::mem::take(&mut self.turn_said_chars);
                let promised = std::mem::take(&mut self.promised) && !ran && !shelled && !answering && !self.turn_handed;
                let handed = std::mem::take(&mut self.turn_handed);
                let short_for_full = self.full_asked_turn && !handed && !answering && said > 0 && said < 300;
                // a look at the calendar first (`ran`) isn't the plan: only handing it on is (24 Dec 2026, practice on tiny.128)
                let plan = self.plan_asked_turn && !handed && !answering && said > 0;
                let day = self.day_told && !self.day_changed && !answering && said > 0;
                let keep = self.keep_asked && !self.kept && !answering && said > 0;
                if said > 0 {
                    self.keep_asked = false;
                    self.kept = false;
                    self.day_told = false;
                    self.day_changed = false;
                    self.full_asked_turn = false;
                    self.plan_asked_turn = false;
                }
                let nudge = if learn {
                    Some(LEARN_NUDGE)
                } else if verdict {
                    Some(VERDICT_NUDGE)
                } else if done {
                    Some(DONE_NUDGE)
                } else if self.said_not_started {
                    Some(BUSY_NUDGE)
                } else if day {
                    // before "cancel", which is about Claude's work, not a meeting
                    Some(DAY_NUDGE)
                } else if keep {
                    Some(KEEP_NUDGE)
                } else if self.said_cancelled && !cancelled {
                    Some(CANCEL_NUDGE)
                } else if corrected {
                    Some(CORRECTION_NUDGE)
                } else if plan {
                    // before the general ones: "let me check. What kind of plan?" got the lookup reminder, which plans nothing
                    Some(PLAN_NUDGE)
                } else if promised {
                    Some(PROMISE_NUDGE)
                } else if self.answer_due && !ran {
                    Some(ANSWER_NUDGE)
                } else if hanging {
                    Some(HANGING_NUDGE)
                } else if book {
                    Some(BOOK_NUDGE)
                } else if browser {
                    Some(BROWSER_NUDGE)
                } else if project {
                    Some(PROJECT_NUDGE)
                } else if work {
                    Some(WORK_NUDGE)
                } else if cant {
                    Some(CANT_NUDGE)
                } else if not_found {
                    Some(NOT_FOUND_NUDGE)
                } else if short_for_full {
                    Some(FULL_NUDGE)
                } else {
                    None
                };
                self.said_not_started = false;
                self.said_cancelled = false;
                self.answer_due = false;
                self.checking_at = None;
                return nudge;
            }
        }
        None
    }
}

#[cfg(test)]
#[path = "handoff_tests.rs"]
mod tests;
