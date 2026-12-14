//! The turn-side hooks: pre-turn, post-turn and compaction.
//!
//! The agent loop calls these; each is bounded, logs instead of failing, and
//! returns nothing the turn depends on. See `crates/openhuman-core/src/agent/
//! session_host/runtime_session.rs` (pre-turn), `memory::bus` (post-turn,
//! through `ConversationTurnCommitted`) and `agent/tinyagents/
//! memory_summarizer.rs` (compaction).
//!
//! Turn indices follow the committed transcript: the user message of the
//! turn that follows `n` committed turns is `2n`, its reply `2n + 1`. They
//! are stable across retries and restarts, which is what lets TinyMemory
//! recognise a retried turn as a duplicate.

use std::time::Duration;

use chrono::{DateTime, Utc};
use serde::Serialize;
use tinymemory_api::{ToolCallRef, Turn};
use tinymemory_tools::{Compaction, ContextPack, PostTurn, PreTurn, SessionStart};

use crate::config::Config;
use crate::memory::engine;
use crate::memory::error::MemoryError;
use crate::memory::scope::ResolvedIdentity;

use super::{agent_memory_on, jobs, log_only};

/// Opening tag of an injected pack.
pub const OPEN_TAG: &str = "<memory-context>";
/// Closing tag of an injected pack.
pub const CLOSE_TAG: &str = "</memory-context>";

/// Longest tool result line appended to a logged reply, in characters.
const MAX_TOOL_LINE_CHARS: usize = 240;

/// The user message's index for a turn that follows `committed_turns`.
#[must_use]
pub fn user_turn_index(committed_turns: usize) -> u32 {
    u32::try_from(committed_turns.saturating_mul(2)).unwrap_or(u32::MAX - 1)
}

/// The context a turn is given: one rendered pack and what it cites.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct TurnPack {
    /// The block, rendered by TinyMemory; never empty.
    pub markdown: String,
    /// Its estimated tokens.
    pub tokens: usize,
    /// The ids of every item it cites, in order.
    pub refs: Vec<String>,
    /// The engine that answered.
    pub engine: String,
    /// The cited items, for the chat's memory chips.
    #[serde(skip)]
    pub citations: Vec<crate::memory::types::TurnCitation>,
    /// Set when nothing was recalled because the engine refused the whole
    /// account (a `MemoryError` code such as `INSUFFICIENT_CREDITS`): the
    /// block is then a notice saying so, not recalled memory.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub refusal: Option<&'static str>,
}

impl TurnPack {
    fn from_packs(packs: impl IntoIterator<Item = ContextPack>) -> Option<Self> {
        let mut pack: Option<Self> = None;
        for next in packs.into_iter().filter(|pack| !pack.is_empty()) {
            let cited: Vec<crate::memory::types::TurnCitation> = next
                .sections
                .iter()
                .flat_map(|section| section.hits.iter())
                .filter(|hit| next.refs.contains(&hit.id))
                .map(crate::memory::types::TurnCitation::from)
                .collect();
            let refs = next.refs.iter().map(ToString::to_string);
            match &mut pack {
                Some(pack) => {
                    pack.markdown.push_str("\n\n");
                    pack.markdown.push_str(&next.markdown);
                    pack.tokens += next.tokens;
                    for id in refs {
                        if !pack.refs.contains(&id) {
                            pack.refs.push(id);
                        }
                    }
                    for citation in cited {
                        if !pack.citations.iter().any(|known| known.id == citation.id) {
                            pack.citations.push(citation);
                        }
                    }
                }
                None => {
                    pack = Some(Self {
                        markdown: next.markdown,
                        tokens: next.tokens,
                        refs: refs.collect(),
                        engine: next.engine,
                        citations: cited,
                        refusal: None,
                    });
                }
            }
        }
        pack
    }

    /// The notice a turn is given when its recall was refused outright, so
    /// the model does not read an empty pack as "nothing is stored" and tell
    /// the user so (#6718). `None` for a failure that is not account-wide.
    fn refused(error: &MemoryError, engine: String) -> Option<Self> {
        let why = match error {
            MemoryError::InsufficientCredits(_) => {
                "the account is out of credits; topping up restores it"
            }
            MemoryError::Unauthorized(_) => "the memory engine rejected the sign-in or API key",
            MemoryError::Unavailable(_) => "the memory engine could not be reached",
            _ => return None,
        };
        let markdown = format!(
            "# Memory\n\nMemory could not be read for this turn: {why}. Nothing was \
             recalled, which does not mean nothing is stored. If the user refers to \
             something they told you before, say that memory is unavailable right now \
             and why, instead of saying you do not know it."
        );
        Some(Self {
            tokens: tinymemory_tools::recall::estimate_tokens(&markdown),
            markdown,
            refs: Vec::new(),
            engine,
            citations: Vec::new(),
            refusal: Some(error.code()),
        })
    }

    /// The block as the model sees it.
    #[must_use]
    pub fn injection(&self) -> String {
        format!("{OPEN_TAG}\n{}\n{CLOSE_TAG}", self.markdown.trim())
    }
}

/// One turn's memory, carried on its run context: what the compaction hook
/// needs to recall for this thread under this identity, and the pack the
/// turn was given.
#[derive(Debug, Clone)]
pub struct MemoryTurn {
    /// The config the session runs under.
    pub config: std::sync::Arc<Config>,
    /// Who the turn runs as.
    pub identity: ResolvedIdentity,
    /// The conversation thread.
    pub thread_id: String,
    /// The pack the turn was given, if any.
    pub pack: Option<TurnPack>,
}

/// What the agent loop knows before the model runs.
#[derive(Debug, Clone)]
pub struct PreTurnInput {
    /// The conversation thread.
    pub thread_id: String,
    /// The user message's index ([`user_turn_index`]).
    pub turn_index: u32,
    /// What the user said (without host-added context blocks).
    pub user_text: String,
    /// The first turn index still verbatim in the prompt; the pack leaves
    /// the thread from there on out.
    pub in_prompt_from: u32,
    /// When the user sent it.
    pub at: DateTime<Utc>,
    /// The session resumes a thread whose earlier turns were compacted out
    /// of the prompt: the pack opens with what the thread holds.
    pub resumed_after_compaction: bool,
    /// Who sent the message, when it is someone other than the memory's
    /// owner: a channel's sender ([`super::sender::channel_actor`]). Logged
    /// as the turn's observed actor, which the engine sends only with
    /// `[memory] observed_actor` on.
    pub observed_actor: Option<tinymemory_api::ObservedActor>,
}

/// Logs the user turn and recalls the pack it is given, within
/// `[memory.recall] pre_turn_timeout_ms`. `None` when memory is off, the
/// identity has neither logging nor recall, nothing relevant is stored, or
/// the engine is slow or failing — the turn runs either way. When nothing was
/// recalled because the engine refused the account (no credits, a rejected
/// credential, unreachable), the pack is a short notice saying so instead
/// ([`TurnPack::refusal`]).
///
/// The work is spawned, so a timed-out log still completes in the
/// background; only its pack is dropped.
pub async fn pre_turn(
    config: &Config,
    identity: &ResolvedIdentity,
    input: PreTurnInput,
) -> Option<TurnPack> {
    let logging = config.memory.conversations.enabled;
    if !logging && !identity.recall {
        return None;
    }
    if system_chat(&input.thread_id, Some(&input.user_text)) {
        tracing::debug!(thread_id = %input.thread_id, "[memory:hooks] pre_turn skipped: one of the server's own chats");
        return None;
    }
    let mut input = input;
    input.user_text = without_briefs(&input.user_text).to_string();
    let bound = match engine::resolve(config).engine() {
        Ok(bound) => bound,
        Err(error) => {
            tracing::debug!(%error, "[memory:hooks] pre_turn skipped: memory off");
            return None;
        }
    };
    let engine_id = bound.engine.descriptor().id.to_string();
    let memory = match agent_memory_on(bound.engine, config, identity) {
        Ok(memory) => memory,
        Err(error) => {
            tracing::warn!(%error, "[memory:hooks] pre_turn skipped: no agent memory");
            return None;
        }
    };
    let memory = if identity.recall {
        memory
    } else {
        let quiet = log_only(memory.policy().clone());
        memory.with_policy(quiet)
    };
    let recall = identity.recall;
    let thread_id = input.thread_id.clone();
    let agent_id = identity.agent_id.clone();
    let started = std::time::Instant::now();
    let timeout = Duration::from_millis(config.memory.recall.pre_turn_timeout_ms.max(1));
    // Runs beside the turn log and the reads (tinymemory joins all three) and
    // answers by the turn's own deadline less a margin, counted from now, so
    // the pack is still ranked and returned before the turn stops waiting.
    let date_hint = (recall && logging && config.memory.recall.date_hint).then(|| {
        let config = config.clone();
        let text = input.user_text.clone();
        let deadline =
            tokio::time::Instant::now() + timeout.saturating_sub(Duration::from_millis(100));
        async move {
            let zone = config.time_zone();
            tokio::time::timeout_at(deadline, super::date_hint::extract(&config, &text, &zone))
                .await
                .ok()
                .flatten()
        }
    });
    let task = tokio::spawn(async move {
        // The first turn after a compaction gets one pack that leads with the
        // thread's earlier turns, under the turn's own budget and dedupe.
        let resumed = recall && input.resumed_after_compaction;
        let turn = async {
            if logging {
                let mut pre = PreTurn::new(&input.thread_id, input.turn_index, &input.user_text);
                pre.in_prompt_from = input.in_prompt_from;
                pre.at = Some(input.at);
                pre.observed_actor = input.observed_actor.clone();
                let context = match date_hint {
                    Some(hint) => memory.pre_turn_dated(pre, resumed, hint).await,
                    None if resumed => memory.pre_turn_resumed(pre).await,
                    None => memory.pre_turn(pre).await,
                };
                match context {
                    Ok(context) => {
                        if let Some(error) = &context.log_error {
                            tracing::warn!(
                                thread_id = %input.thread_id,
                                error = %error,
                                "[memory:hooks] user turn not logged"
                            );
                        }
                        Ok(context.pack)
                    }
                    Err(error) => {
                        tracing::warn!(%error, "[memory:hooks] pre_turn refused");
                        Err(MemoryError::from(error))
                    }
                }
            } else if resumed {
                memory
                    .start_session(SessionStart {
                        thread_id: Some(input.thread_id.clone()),
                        focus: Some(input.user_text.clone()),
                    })
                    .await
                    .map_err(|error| {
                        tracing::warn!(%error, "[memory:hooks] recall failed");
                        MemoryError::from(error)
                    })
            } else {
                memory.recall(&input.user_text).await.map_err(|error| {
                    tracing::warn!(%error, "[memory:hooks] recall failed");
                    MemoryError::from(error)
                })
            }
        }
        .await;
        if !recall {
            return None;
        }
        let outcomes = [turn];
        let refusal = refusal_of(&outcomes);
        TurnPack::from_packs(outcomes.into_iter().filter_map(Result::ok)).or_else(|| {
            let error = refusal?;
            tracing::warn!(
                code = error.code(),
                %error,
                "[memory:hooks] recall refused; the turn is told memory is unavailable"
            );
            TurnPack::refused(&error, engine_id)
        })
    });
    let pack = match tokio::time::timeout(timeout, task).await {
        Ok(Ok(pack)) => pack,
        Ok(Err(error)) => {
            tracing::warn!(%error, "[memory:hooks] pre_turn task failed");
            None
        }
        Err(_) => {
            tracing::warn!(
                thread_id = %thread_id,
                timeout_ms = timeout.as_millis() as u64,
                "[memory:hooks] pre_turn timed out; the turn runs without a pack"
            );
            None
        }
    };
    if let Some(pack) = &pack {
        crate::memory::tools::record_pack_citations(&thread_id, pack.citations.clone());
    }
    tracing::debug!(
        thread_id = %thread_id,
        agent_id = %agent_id,
        injected = pack.is_some(),
        tokens = pack.as_ref().map_or(0, |pack| pack.tokens),
        refs = pack.as_ref().map_or(0, |pack| pack.refs.len()),
        elapsed_ms = started.elapsed().as_millis() as u64,
        "[memory:hooks] pre_turn"
    );
    pack
}

/// The account-wide refusal behind a recall that came back empty, if any:
/// the first refusing error, else the first refusing skipped section.
fn refusal_of(outcomes: &[Result<ContextPack, MemoryError>]) -> Option<MemoryError> {
    let failed = outcomes.iter().find_map(|outcome| {
        outcome
            .as_ref()
            .err()
            .filter(|error| error.is_account_wide())
            .cloned()
    });
    failed.or_else(|| {
        outcomes
            .iter()
            .filter_map(|outcome| outcome.as_ref().ok())
            .flat_map(|pack| pack.skipped.iter())
            .find_map(|skipped| MemoryError::refusal_from_skip_reason(&skipped.reason))
    })
}

/// Shortest wait for [`session_start`]: a live session can afford a little
/// longer than a typed turn's pre-turn budget before the user starts talking.
const SESSION_START_MIN_TIMEOUT: Duration = Duration::from_secs(3);

/// `mochi-phone` (the server command that reads December's phone through the
/// Mochi app) touches this workspace file each time it's used. Replies written
/// within [`PHONE_READ_WINDOW`] of it may carry contacts, calls or messages,
/// so they stay out of memory (December's privacy rule). The typed brain runs
/// that command inside its own CLI, out of sight of the turn's tool list, so a
/// marker file is the only signal there is.
pub(crate) const PHONE_READ_MARKER: &str = ".phone-read";
const PHONE_READ_WINDOW: Duration = Duration::from_secs(600);

/// Whether December's phone was read recently (see [`PHONE_READ_MARKER`]).
pub(crate) fn phone_read_recently(workspace_dir: &std::path::Path) -> bool {
    std::fs::metadata(workspace_dir.join(PHONE_READ_MARKER))
        .and_then(|meta| meta.modified())
        .ok()
        .and_then(|at| at.elapsed().ok())
        .is_some_and(|age| age < PHONE_READ_WINDOW)
}

/// The pack a session that has no user turn yet opens with (a live voice
/// session): what memory holds for `thread_id`, ranked around `focus`.
/// Nothing is logged. `None` when memory or recall is off, nothing relevant
/// is stored, or the engine doesn't answer within the pre-turn budget
/// (at least [`SESSION_START_MIN_TIMEOUT`]); the session starts either way.
pub async fn session_start(
    config: &Config,
    identity: &ResolvedIdentity,
    thread_id: &str,
    focus: Option<String>,
) -> Option<TurnPack> {
    if !identity.recall {
        return None;
    }
    let bound = match engine::resolve(config).engine() {
        Ok(bound) => bound,
        Err(error) => {
            tracing::debug!(%error, "[memory:hooks] session_start skipped: memory off");
            return None;
        }
    };
    let memory = match agent_memory_on(bound.engine, config, identity) {
        Ok(memory) => memory,
        Err(error) => {
            tracing::warn!(%error, "[memory:hooks] session_start skipped: no agent memory");
            return None;
        }
    };
    let timeout = Duration::from_millis(config.memory.recall.pre_turn_timeout_ms.max(1))
        .max(SESSION_START_MIN_TIMEOUT);
    let started = std::time::Instant::now();
    let session = SessionStart {
        thread_id: Some(thread_id.to_string()),
        focus,
    };
    let task = tokio::spawn(async move { memory.start_session(session).await });
    let pack = match tokio::time::timeout(timeout, task).await {
        Ok(Ok(Ok(pack))) => TurnPack::from_packs([pack]),
        Ok(Ok(Err(error))) => {
            tracing::warn!(%error, "[memory:hooks] session_start recall failed");
            None
        }
        Ok(Err(error)) => {
            tracing::warn!(%error, "[memory:hooks] session_start task failed");
            None
        }
        Err(_) => {
            tracing::warn!(
                thread_id,
                timeout_ms = timeout.as_millis() as u64,
                "[memory:hooks] session_start timed out; the session starts without a pack"
            );
            None
        }
    };
    tracing::debug!(
        thread_id,
        agent_id = %identity.agent_id,
        injected = pack.is_some(),
        tokens = pack.as_ref().map_or(0, |pack| pack.tokens),
        elapsed_ms = started.elapsed().as_millis() as u64,
        "[memory:hooks] session_start"
    );
    pack
}

/// A tool call the reply made, with a one-line result.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ToolCallSummary {
    /// The tool's name.
    pub name: String,
    /// The call id.
    pub id: Option<String>,
    /// The start of its result, if it produced one.
    pub result: Option<String>,
}

/// What the agent loop knows once a turn is committed.
#[derive(Debug, Clone)]
pub struct PostTurnInput {
    /// The conversation thread.
    pub thread_id: String,
    /// The reply's index: the user message's plus one.
    pub turn_index: u32,
    /// The final reply.
    pub assistant_text: String,
    /// Every tool call the turn made.
    pub tool_calls: Vec<ToolCallSummary>,
    /// When the reply was finished.
    pub at: DateTime<Utc>,
}

/// The reply as logged: its text, then one `tool → result` line per call,
/// so what a tool returned survives in memory even when the reply does not
/// repeat it.
#[must_use]
pub fn logged_reply(text: &str, calls: &[ToolCallSummary]) -> String {
    let lines: Vec<String> = calls
        .iter()
        .filter_map(|call| {
            let result = call
                .result
                .as_deref()?
                .split_whitespace()
                .collect::<Vec<_>>()
                .join(" ");
            (!result.is_empty()).then(|| {
                let result: String = result.chars().take(MAX_TOOL_LINE_CHARS).collect();
                format!("- {} → {result}", call.name)
            })
        })
        .collect();
    if lines.is_empty() {
        text.trim().to_string()
    } else {
        format!("{}\n\nTools:\n{}", text.trim(), lines.join("\n"))
    }
}

/// Words that carry nothing worth recalling ("Hello.", "Hello, December.", "I'm listening.", "Okay", "Mute"):
/// with fact extraction off (2026-11-10), recall searches the stored turns themselves, and these crowded the
/// useful ones out (2026-11-20: "What job does December do?" recalled "December." and "Hello, December.").
#[must_use]
pub fn small_talk(text: &str) -> bool {
    const SAYS_NOTHING: &[&str] = &[
        "hello", "hi", "hey", "okay", "ok", "yes", "no", "yeah", "thanks", "thank you", "bye", "goodbye", "mochi",
        "good morning", "good night", "i'm listening", "im listening", "i am listening", "hello december",
        "hi december", "hey december", "good morning december", "mute", "unmute", "stop", "wait", "go on",
        "hello mochi", "hi mochi", "hey mochi", "december", "sure", "alright", "all right", "got it",
    ];
    let words: String = text
        .to_lowercase()
        .replace('\u{2019}', "'")
        .chars()
        .map(|c| if c.is_alphanumeric() || c == '\'' || c.is_whitespace() { c } else { ' ' })
        .collect();
    let words = words.split_whitespace().collect::<Vec<_>>().join(" ");
    words.is_empty() || SAYS_NOTHING.contains(&words.as_str())
}

/// Chats the server starts for itself open with one of these: the night's memory digest, the re-check of a call's
/// misses, Samir's weekly review, the monthly clean-up, an admin's correction or decisions. None of their turns go into
/// memory as conversation (2026-12-01: they were stored like talks with December, so recall could bring back "Night
/// memory digest..." text). Mochi still uses its memory tools inside them. Upstream did the same per agent
/// definition (#8775 `omit_memory_log`); ours is per chat, since these run as the main agent.
const SYSTEM_OPENINGS: &[&str] = &[
    "(Night memory digest", "(Night re-check", "(Weekly trading review", "(Monthly memory clean-up",
    "(Memory correction from December's admin", "(December's key decisions",
];
static SYSTEM_CHATS: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());

/// Whether `thread_id` is one of the server's own chats: its first message (`user_text`) opened with a system line,
/// or an earlier turn of it did.
pub(crate) fn system_chat(thread_id: &str, user_text: Option<&str>) -> bool {
    let mut chats = SYSTEM_CHATS.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(text) = user_text {
        let head: String = text.chars().take(600).collect();
        if SYSTEM_OPENINGS.iter().any(|o| head.contains(o)) {
            if !chats.iter().any(|t| t == thread_id) {
                chats.push(thread_id.to_string());
                if chats.len() > 200 {
                    chats.remove(0);
                }
            }
            return true;
        }
    }
    chats.iter().any(|t| t == thread_id)
}

/// December's words without the instruction blocks the server puts in front of them (tiny, 2026-12-14). A request
/// handed on from a call (`mochi-ask`) arrives as "(Asked on a voice call; ... ~800 chars) (Finding something ...)
/// <December's request>": memory searched with all of it, so the embedder read 4x the words and the matches
/// followed the boilerplate, and every such turn was logged with it. Leading bracketed blocks of 120+ characters
/// go; a short bracketed note of December's stays, and a message that is nothing but blocks is kept whole.
pub(crate) fn without_briefs(text: &str) -> &str {
    let mut rest = text.trim_start();
    while rest.starts_with('(') {
        let mut depth = 0usize;
        let mut end = None;
        for (i, c) in rest.char_indices() {
            match c {
                '(' => depth += 1,
                ')' => {
                    depth -= 1;
                    if depth == 0 {
                        end = Some(i + 1);
                        break;
                    }
                }
                _ => {}
            }
        }
        match end {
            Some(end) if end >= 120 && !rest[end..].trim().is_empty() => rest = rest[end..].trim_start(),
            _ => break,
        }
    }
    rest
}

/// Logs a committed reply and queues the belief builds TinyMemory hands
/// back. Logs instead of failing.
pub async fn post_turn(config: &Config, identity: &ResolvedIdentity, input: PostTurnInput) {
    if !config.memory.conversations.enabled {
        return;
    }
    if system_chat(&input.thread_id, None) {
        tracing::debug!(thread_id = %input.thread_id, "[memory:hooks] post_turn skipped: one of the server's own chats");
        return;
    }
    let text = logged_reply(&input.assistant_text, &input.tool_calls);
    if text.is_empty() || (input.tool_calls.is_empty() && small_talk(&input.assistant_text)) {
        return;
    }
    if phone_read_recently(&config.workspace_dir) {
        tracing::debug!(thread_id = %input.thread_id, "[memory:hooks] post_turn skipped: the phone was read just now");
        return;
    }
    let bound = match engine::resolve(config).engine() {
        Ok(bound) => bound,
        Err(_) => return,
    };
    let memory = match agent_memory_on(bound.engine, config, identity) {
        Ok(memory) => memory,
        Err(error) => {
            tracing::warn!(%error, "[memory:hooks] post_turn skipped");
            return;
        }
    };
    let mut post = PostTurn::new(&input.thread_id, input.turn_index, text);
    post.at = Some(input.at);
    post.tool_calls = input
        .tool_calls
        .iter()
        .map(|call| ToolCallRef {
            name: call.name.clone(),
            id: call.id.clone(),
        })
        .collect();
    let started = std::time::Instant::now();
    let posted = memory.post_turn(post).await;
    let elapsed_ms = started.elapsed().as_millis() as u64;
    match posted {
        Ok(report) => {
            tracing::debug!(
                thread_id = %input.thread_id,
                agent_id = %identity.agent_id,
                turn = input.turn_index,
                jobs = report.jobs.len(),
                elapsed_ms,
                "[memory:hooks] reply logged"
            );
            jobs::enqueue(config, identity.root(), report.jobs).await;
        }
        Err(error) => {
            tracing::warn!(
                thread_id = %input.thread_id,
                %error,
                elapsed_ms,
                "[memory:hooks] reply not logged"
            );
        }
    }
}

/// Recalls what the compacted `dropped` turns carried, within
/// `[memory.recall] compaction_timeout_ms`. `None` when memory is off or
/// recall is off for the identity, or nothing comes back in time.
pub async fn compaction(
    config: &Config,
    identity: &ResolvedIdentity,
    thread_id: &str,
    dropped: Vec<Turn>,
) -> Option<TurnPack> {
    if !identity.recall || dropped.is_empty() || thread_id.trim().is_empty() {
        return None;
    }
    let bound = engine::resolve(config).engine().ok()?;
    let memory = agent_memory_on(bound.engine, config, identity).ok()?;
    let count = dropped.len();
    let request = Compaction {
        thread_id: thread_id.to_string(),
        dropped,
        focus: None,
    };
    let timeout = Duration::from_millis(config.memory.recall.compaction_timeout_ms.max(1));
    let pack = match tokio::time::timeout(timeout, memory.recall_for_compaction(request)).await {
        Ok(Ok(pack)) => TurnPack::from_packs([pack]),
        Ok(Err(error)) => {
            tracing::warn!(%error, "[memory:hooks] compaction recall failed");
            None
        }
        Err(_) => {
            tracing::warn!(thread_id, "[memory:hooks] compaction recall timed out");
            None
        }
    };
    tracing::debug!(
        thread_id,
        dropped = count,
        recalled = pack.is_some(),
        "[memory:hooks] compaction"
    );
    pack
}

#[cfg(test)]
#[path = "hooks_tests.rs"]
mod tests;
