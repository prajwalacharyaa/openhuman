//! One record per task, kept by plain code (2026-12-16: the voice said "waiting for your approval" and "opening it now"
//! about work long past both, because nobody held the truth). Every request a call or a helper hands to Claude gets one
//! entry: queued, working, waiting for December, done, failed, stopped or interrupted by a restart. The states come
//! from where they happen: [`accepted`] when the engine takes a message, [`saw`] from every chat event. Readers
//! (`mochi-ask --status`, the control page) read `logs/tasks.json`; nothing here asks a model anything.

use std::hash::{Hash, Hasher};
use std::sync::Mutex;

use serde::{Deserialize, Serialize};

use super::WebChannelEvent;

const KEEP: usize = 80;
/// A yes this long after the answer still belongs to that task (an approval waits 12 hours).
const YES_WITHIN_MS: u64 = 12 * 3600 * 1000;
const RESULT_CHARS: usize = 400;
const TITLE_CHARS: usize = 160;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum State {
    Queued,
    Working,
    /// Claude's answer asks December for an approval or a choice.
    WaitingForDecember,
    Done,
    Failed,
    Stopped,
    /// The engine restarted under it.
    Interrupted,
}

impl State {
    fn open(self) -> bool {
        matches!(self, Self::Queued | Self::Working | Self::WaitingForDecember)
    }
}

/// How the engine took a message.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Taken {
    Queued,
    Started,
    Parallel,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub(crate) struct Task {
    /// The engine's request id now; it changes when a queued message starts and after an approval.
    pub(crate) request_id: String,
    pub(crate) thread_id: String,
    pub(crate) client_id: String,
    pub(crate) title: String,
    pub(crate) state: State,
    pub(crate) parallel: bool,
    /// Unix milliseconds.
    pub(crate) created_at: u64,
    pub(crate) updated_at: u64,
    #[serde(default)]
    pub(crate) result: String,
    #[serde(default)]
    key: u64,
    /// December asked one of the agents ([`agent_in`]): its name and how it is called.
    #[serde(default)]
    agent: Option<(String, String)>,
    /// The answer is told whole on the call ([`TOLD_WHOLE`]).
    #[serde(default)]
    whole: bool,
}

#[derive(Debug, Default, Serialize, Deserialize)]
pub(crate) struct Board {
    tasks: Vec<Task>,
}

fn key_of(message: &str) -> u64 {
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    message.trim().hash(&mut hasher);
    hasher.finish()
}

/// In `mochi-ask`'s brief for a plan, an explanation or "tell me everything".
const TOLD_WHOLE: &str = "December wants all of it, told properly";

/// The agent a call's request is for: `mochi-ask` starts it with "(To the agent sy, SY.) ". Only at the very start.
pub(crate) fn agent_in(message: &str) -> Option<(String, String)> {
    let (name, shown) = message.trim_start().strip_prefix("(To the agent ")?.split_once(".) ")?.0.split_once(", ")?;
    let plain = |s: &str| !s.is_empty() && s.len() <= 40 && s.chars().all(|c| c.is_alphanumeric() || matches!(c, '-' | '_' | ' '));
    (plain(name) && !name.contains(' ') && plain(shown)).then(|| (name.to_string(), shown.to_string()))
}

/// December's own words: the notes for Claude in front ("(Asked on a voice call; …)") are left out.
pub(crate) fn title_of(message: &str) -> String {
    let mut rest = message.trim();
    while rest.starts_with('(') {
        let mut depth = 0usize;
        let Some(end) = rest.char_indices().find_map(|(i, c)| {
            match c {
                '(' => depth += 1,
                ')' => depth = depth.saturating_sub(1),
                _ => {}
            }
            (c == ')' && depth == 0).then_some(i + 1)
        }) else {
            break;
        };
        if rest[end..].trim().is_empty() {
            break;
        }
        rest = rest[end..].trim_start();
    }
    rest.split_whitespace().collect::<Vec<_>>().join(" ").chars().take(TITLE_CHARS).collect()
}

impl Board {
    /// The engine took a message for Claude.
    pub(crate) fn accepted(&mut self, request_id: &str, client_id: &str, thread_id: &str, message: &str, taken: Taken, now: u64) {
        let state = if taken == Taken::Queued { State::Queued } else { State::Working };
        let key = key_of(message);
        let reply = ["(December allowed", "(December denied"].iter().any(|lead| message.trim_start().starts_with(lead));
        // the queued message starts; or December's yes/no goes to the task that waits for it; or a request lost in a
        // restart is sent again
        let last = |fits: &dyn Fn(&Task) -> bool| self.tasks.iter().rposition(|t| t.thread_id == thread_id && fits(t));
        let known = if reply {
            last(&|t| t.state == State::WaitingForDecember).or_else(|| last(&|t| t.state.open()))
                // the answer said "an approval is waiting" without its link, so it counted as done, and the work after
                // the yes was on no list (2026-12-23 20:51, the heaters): the newest task of this chat goes on
                .or_else(|| last(&|t| t.state == State::Done && now.saturating_sub(t.updated_at) < YES_WITHIN_MS)
                    .filter(|_| message.trim_start().starts_with("(December allowed")))
        } else {
            last(&|t| t.key == key && matches!(t.state, State::Queued | State::Interrupted))
        };
        if let Some(at) = known {
            let task = &mut self.tasks[at];
            // a yes that waits behind the running turn: that turn's end must still find its task
            if !(reply && taken == Taken::Queued) {
                task.request_id = request_id.to_string();
                task.state = state;
                task.result.clear();
            }
            task.updated_at = now;
            return;
        }
        if reply {
            return; // its task is long gone: nothing to follow
        }
        self.tasks.push(Task {
            request_id: request_id.into(),
            thread_id: thread_id.into(),
            client_id: client_id.into(),
            title: title_of(message),
            state,
            parallel: taken == Taken::Parallel,
            created_at: now,
            updated_at: now,
            result: String::new(),
            key,
            agent: agent_in(message),
            whole: message.contains(TOLD_WHOLE),
        });
        // the oldest finished ones go; an open task is never forgotten
        while self.tasks.len() > KEEP {
            let Some(old) = self.tasks.iter().position(|t| !t.state.open()) else { break };
            self.tasks.remove(old);
        }
    }

    /// A chat event. Returns whether a record changed.
    pub(crate) fn saw(&mut self, event: &WebChannelEvent, now: u64) -> bool {
        let Some(task) = self.tasks.iter_mut().rev().find(|t| t.request_id == event.request_id && t.state.open()) else {
            return false;
        };
        let state = match event.event.as_str() {
            "inference_start" => State::Working,
            "chat_done" => {
                let answer = event.full_response.as_deref().unwrap_or_default();
                task.result = answer.trim().chars().take(RESULT_CHARS).collect();
                if answer.contains("/approve/") {
                    State::WaitingForDecember
                } else if answer.trim().is_empty() {
                    State::Failed // "done" needs a result behind it
                } else {
                    State::Done
                }
            }
            "chat_error" => {
                task.result = event.message.as_deref().unwrap_or_default().chars().take(RESULT_CHARS).collect();
                if event.error_type.as_deref() == Some("cancelled") { State::Stopped } else { State::Failed }
            }
            "chat_cancelled" => State::Stopped,
            _ => return false,
        };
        let changed = task.state != state || event.event != "inference_start";
        task.state = state;
        task.updated_at = now;
        changed
    }

    /// After a restart nothing runs any more; a wait for December stays (their yes starts it again).
    fn restarted(&mut self) {
        for task in self.tasks.iter_mut().filter(|t| matches!(t.state, State::Queued | State::Working)) {
            task.state = State::Interrupted;
        }
    }

    /// The task a request belongs to.
    pub(crate) fn title(&self, request_id: &str) -> Option<&str> {
        self.tasks.iter().rev().find(|t| t.request_id == request_id).map(|t| t.title.as_str())
    }

    /// The agent it was asked of.
    pub(crate) fn agent(&self, request_id: &str) -> Option<(String, String)> {
        self.tasks.iter().rev().find(|t| t.request_id == request_id)?.agent.clone()
    }

    /// Tasks running right now in a chat.
    pub(crate) fn running(&self, thread_id: &str) -> usize {
        self.tasks.iter().filter(|t| t.thread_id == thread_id && t.state == State::Working).count()
    }
}

static BOARD: Mutex<Option<Board>> = Mutex::new(None);

fn path() -> std::path::PathBuf {
    let workspace = std::env::var_os("OPENHUMAN_WORKSPACE")
        .map(std::path::PathBuf::from)
        .unwrap_or_else(|| std::path::PathBuf::from("/home/openhuman/OpenHuman/workspace"));
    workspace.parent().unwrap_or(&workspace).join("logs/tasks.json")
}

fn load() -> Board {
    if cfg!(test) {
        return Board::default();
    }
    let mut board: Board = std::fs::read(path()).ok().and_then(|raw| serde_json::from_slice(&raw).ok()).unwrap_or_default();
    board.restarted();
    board
}

/// Whole file or none of it: a reader never sees half a list.
fn save(board: &Board) {
    if cfg!(test) {
        return;
    }
    let path = path();
    let part = path.with_extension("json.part");
    let wrote = serde_json::to_vec(board).map_err(std::io::Error::other).and_then(|raw| {
        use std::io::Write;
        let mut options = std::fs::OpenOptions::new();
        options.create(true).write(true).truncate(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        options.open(&part)?.write_all(&raw)?;
        std::fs::rename(&part, &path)
    });
    if let Err(error) = wrote {
        tracing::warn!("[tasks] the task list couldn't be written: {error}");
    }
}

fn with<R>(f: impl FnOnce(&mut Board) -> R) -> R {
    let mut board = BOARD.lock().unwrap_or_else(|e| e.into_inner());
    f(board.get_or_insert_with(load))
}

fn now() -> u64 {
    crate::web_chat::progress_bridge::unix_epoch_ms()
}

pub(crate) fn accepted(request_id: &str, client_id: &str, thread_id: &str, message: &str, taken: Taken) {
    with(|board| {
        board.accepted(request_id, client_id, thread_id, message, taken, now());
        save(board);
    });
}

pub(crate) fn saw(event: &WebChannelEvent) {
    // most events are streamed words: only these change a task
    if !matches!(event.event.as_str(), "inference_start" | "chat_done" | "chat_error" | "chat_cancelled") {
        return;
    }
    with(|board| {
        if board.saw(event, now()) {
            save(board);
        }
    });
}

/// What the request was, in December's words.
pub(crate) fn title(request_id: &str) -> Option<String> {
    with(|board| board.title(request_id).map(str::to_string))
}

/// The agent a request was asked of: (name, how it is called).
pub(crate) fn agent(request_id: &str) -> Option<(String, String)> {
    with(|board| board.agent(request_id))
}

/// December wants the whole answer, not its first part.
pub(crate) fn whole(request_id: &str) -> bool {
    with(|board| board.tasks.iter().rev().find(|t| t.request_id == request_id).is_some_and(|t| t.whole))
}

/// Runs beside the chat's main turn: it needs a Claude session of its own.
pub(crate) fn is_parallel(request_id: &str) -> bool {
    with(|board| board.tasks.iter().any(|t| t.parallel && t.request_id == request_id))
}

pub(crate) fn running(thread_id: &str) -> usize {
    with(|board| board.running(thread_id))
}

/// Tasks a call handed on (`client`) running right now in its chat.
pub(crate) fn running_for(thread_id: &str, client: &str) -> usize {
    with(|board| board.tasks.iter().filter(|t| t.thread_id == thread_id && t.client_id == client && t.state == State::Working).count())
}

#[cfg(test)]
#[path = "tasks_tests.rs"]
mod tests;
