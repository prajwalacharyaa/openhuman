//! [`VoiceShellMiddleware`]: a voice call's shell runs only Mochi's own helpers.
//!
//! A realtime voice model acts on what it heard, and speech is easily misheard. It hands project, code and
//! install work to Claude (`mochi-ask`) and runs only quick helpers itself; this makes that a rule the
//! model can't talk its way past (it once ran `pip install` mid-call to "add" a tool December asked about).

use async_trait::async_trait;

use tinyagents_harness::context::RunContext;
use tinyagents_harness::error::Result as TaResult;
use tinyagents_harness::middleware::{Middleware, MiddlewareToolOutcome, ToolHandler, ToolMiddleware};
use tinyinference_llm::tool::ToolCall as TaToolCall;
use tinytools::ToolResult as TaToolResult;

/// Commands a call's shell may run: Mochi's helpers and quick reads.
/// `cat` reads only Mochi's workspace (see [`cat_reads_only_workspace`]).
pub(crate) const VOICE_COMMANDS: &[&str] = &[
    "cat", "date", "mochi-date", "mochi-ask", "mochi-phone", "mochi-remind", "mochi-watch", "mochi-mail", "mochi-notify",
    "mochi-call", "mochi-books", "mochi-guest", "mochi-room", "mochi-git", "mochi-linkedin", "mochi-browse",
    "mochi-market", "mochi-trade", "mochi-notes", "mochi-keep", "mochi-routine", "mochi-life", "mochi-now",
];

/// What a call may do with `mochi-browse` (2026-12-12, December: "open daraz, click this or that, like on my
/// phone"): the quick steps in a browser December already approved (`quick …`, one short line back; mochi-browse
/// itself never presses pay, order, delete or send) and `status`. Starting, typing and goals stay Claude's.
const VOICE_BROWSE_COMMANDS: &[&str] = &["quick", "status"];

fn browse_only_quick(part: &str) -> bool {
    let mut words = part.split_whitespace();
    match words.next() {
        Some(program) if program.rsplit('/').next() == Some("mochi-browse") => {
            words.next().is_some_and(|sub| VOICE_BROWSE_COMMANDS.contains(&sub))
        }
        _ => true,
    }
}

/// Helpers a call may only read with (2026-11-22: "are my repos up to date?" and "read me the LinkedIn draft" went
/// to Claude, 71 s and 23 s, for what these answer in seconds). Cloning, pushing, drafting and posting stay Claude's.
/// Shares too (B2 of tiny-setup docs/brain-redesign.md, 2026-12-14: "what's MNBBL at?" went to Claude for ~a minute):
/// prices, the book, tickets and watches are read here; making tickets or watches stays Claude's (a misheard number
/// on a call must not set a sell watch), so `mochi-trade watch` is only `watch list` ([`trade_watch_only_list`]).
const VOICE_READ_ONLY: &[(&str, &[&str])] = &[
    // `update` (2026-12-17) changes only this: each project's main moves forward to GitHub's (fast-forward, never over unsaved
    // or unpublished work). "Make them up to date" on a call looped on `uptodate` three times and never got done.
    ("mochi-git", &["uptodate", "repos", "update"]),
    ("mochi-linkedin", &["list", "show"]),
    ("mochi-market", &["live", "status", "show", "detail"]),
    ("mochi-trade", &["portfolio", "tickets", "cost", "watch"]),
    // 2026-12-20: December's notes and lists by voice ("add thermocoat to my to-do"; the voice said "saved in your notes" with
    // no command, because the call's shell didn't have mochi-notes). A misheard line only adds a line; removing a line
    // or a note, and keeping a file (which needs a path the voice doesn't have), stay Claude's.
    ("mochi-notes", &["list", "show", "find", "add", "todo", "done", "undone"]),
    ("mochi-keep", &["find", "list"]),
    // 2026-12-21: routines (gym every Monday, ticks that reset by themselves). A misheard one is easy to take back; pausing,
    // renaming and removing one stay Claude's.
    ("mochi-routine", &["add", "today", "list", "done", "undone"]),
    // 2026-12-24: December's own calendar ("am I free Friday at 3", "move the dentist"; "Mochi should be able to do all of it").
    // Changing and removing too: every change can be taken back (`undo`), an overlap is refused and something that repeats
    // asks which days, by the command itself. Its reading of a habit's rule stays the command's too.
    ("mochi-life", &["day", "today", "tomorrow", "week", "free", "missed", "find", "note", "mark", "unmark", "highlights", "cancel", "add", "habit", "todo", "goal", "move", "change", "remove",
                     "done", "undone", "pause", "resume", "suggest", "keep", "drop", "undo"]),
];

fn trade_watch_only_list(part: &str) -> bool {
    let words: Vec<&str> = part.split_whitespace().collect();
    match words.as_slice() {
        [program, "watch", rest @ ..] if program.rsplit('/').next() == Some("mochi-trade") => rest.first() == Some(&"list"),
        _ => true,
    }
}

fn only_reads(part: &str) -> bool {
    let mut words = part.split_whitespace();
    let Some(program) = words.next().map(|p| p.rsplit('/').next().unwrap_or(p)) else { return true };
    match VOICE_READ_ONLY.iter().find(|(name, _)| *name == program) {
        Some((_, subs)) => words.next().is_some_and(|sub| subs.contains(&sub)),
        None => true,
    }
}

/// December handed the phone to someone (`mochi-guest`): the file that says so, in the workspace.
const GUEST_FILE: &str = "guest.json";
/// A guest file older than this is a call that ended without the engine seeing it: ignored and removed.
const GUEST_LASTS: std::time::Duration = std::time::Duration::from_secs(2 * 3600);

/// The guest on the phone right now, by name (2026-11-19: December passed the phone to a restaurant owner, who
/// could have asked Mochi for anything of December's: messages, shares, the server).
pub(crate) fn guest_on() -> Option<String> {
    let path = workspace_root().join(GUEST_FILE);
    let age = std::fs::metadata(&path).ok()?.modified().ok()?.elapsed().unwrap_or_default();
    if age > GUEST_LASTS {
        let _ = std::fs::remove_file(&path);
        return None;
    }
    let guest: serde_json::Value = serde_json::from_str(&std::fs::read_to_string(&path).ok()?).ok()?;
    Some(guest.get("name").and_then(|n| n.as_str()).unwrap_or("a guest").to_string())
}

/// The call ended: December has the phone back.
pub(crate) fn guest_end() {
    let _ = std::fs::remove_file(workspace_root().join(GUEST_FILE));
}

/// What a call may still run with a guest on the phone: a question for Claude (marked as a guest's by mochi-ask)
/// and a web search. Nothing of December's: no memory, phone, mail, reminders, server files or books.
pub(crate) fn guest_may(tool: &str, args: &serde_json::Value) -> bool {
    if tool.contains("web_search") {
        return true;
    }
    let command = args.get("command").and_then(|c| c.as_str()).unwrap_or_default();
    tool == "shell"
        && voice_may_run(command)
        && command.split(['|', ';', '&', '\n']).filter_map(|part| part.split_whitespace().next())
            .all(|program| ["mochi-ask", "mochi-guest"].contains(&program.rsplit('/').next().unwrap_or(program)))
}

/// What a call may do with December's books: read, look things up, see summaries. Adding or deleting a book
/// is December's tap in the app, never something a misheard sentence can do.
const VOICE_BOOK_COMMANDS: &[&str] = &["read", "list", "info", "search", "summary"];

/// Whether every command in `command` (split on pipes and `;` / `&&` / `||` / newlines outside quotes) is a
/// [`VOICE_COMMANDS`] one. Substitutions (`$(…)`, backticks) and redirects to files are refused outright.
pub(crate) fn voice_may_run(command: &str) -> bool {
    if command.contains("$(") || command.contains('`') {
        return false;
    }
    let mut parts = vec![String::new()];
    let mut quote = None;
    for c in command.chars() {
        match (quote, c) {
            (Some(q), _) if c == q => quote = None,
            (None, '>' | '<') => return false,
            (Some(_), _) => {}
            (None, '\'' | '"') => quote = Some(c),
            (None, '|' | ';' | '&' | '\n') => {
                parts.push(String::new());
                continue;
            }
            (None, _) => {}
        }
        parts.last_mut().expect("never empty").push(c);
    }
    let programs: Vec<&str> = parts.iter().filter_map(|part| part.split_whitespace().next()).collect();
    quote.is_none()
        && !programs.is_empty()
        && programs.iter().all(|program| VOICE_COMMANDS.contains(&program.rsplit('/').next().unwrap_or(program)))
        && parts.iter().all(|part| cat_reads_only_workspace(part))
        && parts.iter().all(|part| books_only_read(part))
        && parts.iter().all(|part| room_only_reads_or_sends(part))
        && parts.iter().all(|part| only_reads(part))
        && parts.iter().all(|part| trade_watch_only_list(part))
        && parts.iter().all(|part| browse_only_quick(part))
}

/// What a call may do with `mochi-room`: read the room's meetings, and send the draft Mochi's Claude wrote and read
/// back once December said yes. Writing a brief (`draft`) is Claude's job (the room skill), never the voice's.
const VOICE_ROOM_COMMANDS: &[&str] = &["list", "show", "who", "report", "pattern", "send", "link"];

fn room_only_reads_or_sends(part: &str) -> bool {
    let mut words = part.split_whitespace();
    match words.next() {
        Some(program) if program.rsplit('/').next() == Some("mochi-room") => {
            words.next().is_none_or(|sub| VOICE_ROOM_COMMANDS.contains(&sub))
        }
        _ => true,
    }
}

/// A `mochi-books` command on a call only reads ([`VOICE_BOOK_COMMANDS`]).
fn books_only_read(part: &str) -> bool {
    let mut words = part.split_whitespace();
    match words.next() {
        Some(program) if program.rsplit('/').next() == Some("mochi-books") => {
            words.next().is_some_and(|sub| VOICE_BOOK_COMMANDS.contains(&sub))
        }
        _ => true,
    }
}

/// Mochi's workspace: the only place a call's `cat` may read (status and report files live there).
fn workspace_root() -> std::path::PathBuf {
    std::env::var_os("OPENHUMAN_WORKSPACE")
        .map(std::path::PathBuf::from)
        .unwrap_or_else(|| std::path::PathBuf::from("/home/openhuman/OpenHuman/workspace"))
}

/// A `cat` reads only files inside [`workspace_root`] (or stdin): never keys, `/proc` or other users' files,
/// which a misheard or injected request could otherwise read out loud. Paths with `..`, `~`, variables or
/// wildcards are refused, and a symlink counts by where it points.
fn cat_reads_only_workspace(part: &str) -> bool {
    let mut words = part.split_whitespace();
    let Some(program) = words.next() else { return true };
    if program.rsplit('/').next() != Some("cat") {
        return true;
    }
    let root = workspace_root();
    let real_root = std::fs::canonicalize(&root).unwrap_or_else(|_| root.clone());
    words.filter(|word| !word.starts_with('-')).all(|word| {
        let path = word.trim_matches(|c| c == '"' || c == '\'');
        if path.contains("..") || path.contains(['~', '$', '*', '?', '[']) {
            return false;
        }
        let path = std::path::Path::new(path);
        if !path.starts_with(&root) {
            return false;
        }
        // a link inside the workspace must not lead out of it
        match std::fs::canonicalize(path) {
            Ok(real) => real.starts_with(&real_root),
            Err(_) => true, // missing: cat fails on its own
        }
    })
}

/// `command` with the call's own chat named for `mochi-ask` (`--thread <id>`), when it is a plain `mochi-ask …`.
/// Without it the helper guesses "the chat with the newest message": on 2026-11-13 an earlier answer landed in
/// Mochi's chat the same second December asked Samir something on a passed call, and Samir's question went to
/// Mochi's chat (two minutes through a sub-agent instead of Samir's own chat).
pub(crate) fn with_call_thread(command: &str, thread: Option<&str>) -> Option<String> {
    let thread = thread?;
    let rest = command.trim_start().strip_prefix("mochi-ask")?;
    let safe = !thread.is_empty() && thread.chars().all(|c| c.is_ascii_alphanumeric() || c == '-');
    if !safe || !rest.starts_with(char::is_whitespace) || rest.contains("--thread") {
        return None;
    }
    Some(format!("mochi-ask --thread {thread}{rest}"))
}

/// `mochi-ask --thread <id> "<request>"` -> `mochi-ask --thread <id> --said "<request>"`: the voice already told
/// December it's handing this on, so mochi-ask doesn't ask for a second line. Only a request: never `--result`,
/// `--cancel`, `--read`, `--change` or `--research`.
pub(crate) fn with_said(command: &str) -> Option<String> {
    let rest = command.strip_prefix("mochi-ask --thread ")?;
    let (thread, request) = rest.split_once(char::is_whitespace)?;
    let request = request.trim_start();
    if request.starts_with('-') || request.contains("--said") {
        return None;
    }
    Some(format!("mochi-ask --thread {thread} --said {request}"))
}

/// The detail of a voice tool call for the "What Mochi is doing" step (mochi-activity reads it from the journal):
/// the command, query or text, on one line. Nothing for December's phone (contacts, messages): just the helper.
pub(crate) fn step_detail(name: &str, args: &serde_json::Value) -> String {
    let field = |k: &str| args.get(k).and_then(|v| v.as_str()).map(str::to_string);
    let text = field("command").or_else(|| field("query")).or_else(|| field("text")).unwrap_or_default();
    if text.contains("mochi-phone") {
        return "mochi-phone".to_string();
    }
    let one_line: String = text.split_whitespace().collect::<Vec<_>>().join(" ");
    let mut out: String = one_line.chars().take(200).collect();
    if out.is_empty() {
        out = name.to_string();
    }
    out
}

/// Web searches a call made lately: (when, the query as typed, lowercased). The voice model sometimes sends the
/// same search twice in a row, or keeps searching instead of handing a big question to Claude (2026-11-09: the
/// same query twice within 7 s, then six searches about one person).
static RECENT_SEARCHES: std::sync::Mutex<Vec<(std::time::Instant, String)>> = std::sync::Mutex::new(Vec::new());
/// The same search again this soon reuses the first one's results.
const SAME_SEARCH_WINDOW: std::time::Duration = std::time::Duration::from_secs(90);
/// This many searches within [`SEARCH_BURST_WINDOW`] get a nudge to hand the question to Claude instead.
const SEARCH_BURST: usize = 3;
const SEARCH_BURST_WINDOW: std::time::Duration = std::time::Duration::from_secs(180);

/// What to do with a web search: `Err(note)` for a repeat (answered without searching), `Ok(true)` when it's one
/// search too many lately (it runs, with a hand-off note added), `Ok(false)` otherwise.
pub(crate) fn search_gate(query: &str, now: std::time::Instant) -> Result<bool, &'static str> {
    let key = query.trim().to_lowercase();
    let mut recent = RECENT_SEARCHES.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    recent.retain(|(at, _)| now.duration_since(*at) < SEARCH_BURST_WINDOW);
    if recent.iter().any(|(at, q)| *q == key && now.duration_since(*at) < SAME_SEARCH_WINDOW) {
        return Err("You just ran exactly this search and have its results above: use them. If they weren't \
                    enough, hand the question to Claude with mochi-ask (it searches more deeply) instead of \
                    searching again.");
    }
    recent.push((now, key));
    Ok(recent.len() >= SEARCH_BURST)
}

/// The same news search again within a minute and a half: tell the other stories from the first results.
pub(crate) const REPEAT_NEWS_NOTE: &str = "You just ran this news search: its results above have more stories than you \
told. December wants other news: tell two or three you haven't said yet, each with its date. If none are left, say so \
and offer to look wider with mochi-ask.";

/// What the voice is told when it repeats a search: for news, to tell the stories it hasn't said yet.
pub(crate) fn repeat_note(query: &str, generic: &'static str, this_year: i32) -> &'static str {
    if wants_news(query, this_year) { REPEAT_NEWS_NOTE } else { generic }
}

/// A book in December's library that `query` names, from the library's catalogue (mochi-books publish): its title.
/// A well-known book in the library was looked up on the web instead (2026-11-15, "the summary of Animal Farm").
/// A search for a project, repo, app or tool (often by a half-remembered, misheard name) is Claude's job: the call's
/// quick search is weak at it (2026-12-01: "Less Chat", "Fewa Chat" for fewchat, a ManyChat alternative, came back
/// "not found" three times from the voice's own search; GitHub's topic page lists it).
pub(crate) fn finds_a_project(query: &str) -> bool {
    let q = format!(" {} ", query.to_lowercase());
    [" github", " repo", " repository", "open source", "open-source", " alternative to", " alternatives to",
     " self-hosted", " self hosted", " npm package", " library for", " app called", " tool called", " project called",
     " project named"]
        .iter()
        .any(|w| q.contains(w))
}

pub(crate) const FIND_PROJECT_NOTE: &str = "Not searched: finding a project, repo or tool (often by a name half \
remembered or misheard) is Claude's job, and it digs far deeper than this search. Hand it on now with mochi-ask \
\"<December's words, with the name as you heard it>\" and say in a few words that you're looking it up.";

/// The hand-on the gate makes itself for a project search (2026-12-02: after the gate's note the voice said "let me
/// check… one sec" and ran nothing, so the search was never handed on): the `mochi-ask` command for `query`.
pub(crate) fn project_ask(query: &str, thread: Option<&str>) -> String {
    let words: String = query.chars().filter(|c| !matches!(c, '"' | '\\' | '`' | '$')).take(300).collect();
    let ask = format!("mochi-ask \"Find the project, repo or tool December means (the call searched for: {})\"", words.trim());
    with_call_thread(&ask, thread).unwrap_or(ask)
}

/// A tool that can't do what December asked of their browser: a web search, or reading a file (the server's status
/// file may be the answer to "check my laptop").
pub(crate) fn wrong_for_browser(tool: &str, command: &str) -> bool {
    tool.contains("web_search") || (tool == "shell" && command.trim_start().starts_with("cat ") && !command.contains("server-status"))
        || (tool == "shell" && is_browse_task(command))
}

/// A look around that isn't the plan December asked for: their calendar, what matters now, their notes, a file.
pub(crate) fn wrong_for_plan(tool: &str, command: &str) -> bool {
    let program = command.split_whitespace().next().unwrap_or_default();
    tool == "shell" && matches!(program.rsplit('/').next().unwrap_or(program), "mochi-life" | "mochi-now" | "mochi-notes" | "mochi-recall" | "cat")
}

/// Passing the phone, or looking up who is on the team, when December wants an agent asked something.
pub(crate) fn wrong_for_agent(tool: &str, command: &str) -> bool {
    let words: Vec<&str> = command.split_whitespace().collect();
    tool == "shell" && words.first().is_some_and(|p| p.rsplit('/').next() == Some("mochi-phone"))
        && (words.get(1) == Some(&"team") || words.get(1) == Some(&"talk-to") && !words.get(2).is_some_and(|who| who.eq_ignore_ascii_case("mochi")))
}

/// What the voice gets back for it.
pub(crate) const AGENT_HANDED_NOTE: &str = "Not run: December wants that agent asked, not on the line, so the server handed them the question. \
Say only \"On it.\" Don't pass the phone, don't hand it on again, don't answer for the agent. Their answer comes on this call.";

/// What the voice gets back for it.
pub(crate) const PLAN_HANDED_NOTE: &str = "Not run: December asked for a plan, so the server handed it to Mochi, who has their calendar \
and works it out properly. Say only that you're working it out. Don't look anything up, don't plan it yourself, don't hand it on again. The whole plan \
comes on this call, step by step.";

/// A `mochi-browse` command that is a task (start, open, click, type, goal ...), not one of the quick steps or `status`
/// the voice may run. 2026-12-18: the voice ran `mochi-browse start --show` itself for "open my laptop browser and fill
/// in the form"; the gate refused it, told it to say "Claude is on it", and nothing was handed on. A task like this is
/// December's browser request: the gate hands it on itself.
pub(crate) fn is_browse_task(command: &str) -> bool {
    let mut words = command.split_whitespace();
    words.next().is_some_and(|p| p.rsplit('/').next() == Some("mochi-browse"))
        && words.next().is_some_and(|sub| !VOICE_BROWSE_COMMANDS.contains(&sub))
}

/// The hand-on the gate makes itself for a browser request the voice met with the wrong tool: December's own words.
pub(crate) fn browser_ask(words: &str, thread: Option<&str>) -> String {
    let words: String = words.chars().filter(|c| !matches!(c, '"' | '\\' | '`' | '$')).take(600).collect();
    let ask = format!("mochi-ask \"{}\"", words.trim());
    with_call_thread(&ask, thread).unwrap_or(ask)
}

/// What the voice gets back for it.
pub(crate) const BROWSER_HANDED_NOTE: &str = "Not run: December asked for their browser, so the server handed the \
request to Mochi, who can open it. Say only \"On it.\" Don't search, don't hand it \
on again, never say who is doing it, never say it can't be done. The answer comes on this call.";

/// What the voice gets back once the gate has handed a project search on.
pub(crate) fn project_handed_note(sent: &str) -> String {
    format!("Handed to Claude already (it searches GitHub and the web far deeper than this search): {sent}. Don't \
             search or hand it on again. Tell December in a few words you're looking it up; the answer comes on this call.")
}

/// The words of a command built by [`project_ask`]: split on spaces outside double quotes (it holds no others).
pub(crate) fn shell_words(command: &str) -> Vec<String> {
    let (mut words, mut word, mut quoted) = (Vec::new(), String::new(), false);
    for c in command.chars() {
        match c {
            '"' => quoted = !quoted,
            ' ' if !quoted => {
                if !word.is_empty() {
                    words.push(std::mem::take(&mut word));
                }
            }
            _ => word.push(c),
        }
    }
    if !word.is_empty() {
        words.push(word);
    }
    words
}

pub(crate) fn library_book(query: &str, catalogue: &str) -> Option<String> {
    let q = query.to_lowercase();
    let value: serde_json::Value = serde_json::from_str(catalogue).ok()?;
    value.get("books")?.as_array()?.iter().filter_map(|b| b.get("title")?.as_str()).find(|title| {
        let t = title.to_lowercase();
        let short = t.split([':', '(', '{', '[']).next().unwrap_or(&t).trim().to_string();
        short.chars().filter(|c| c.is_alphanumeric()).count() >= 4 && q.contains(short.as_str())
    }).map(str::to_string)
}

pub(crate) fn library_catalogue() -> String {
    std::fs::read_to_string(workspace_root().parent().unwrap_or(&workspace_root()).join("projects/library/app/catalogue.json"))
        .unwrap_or_default()
}

/// December's project folders (`projects/github`, the ones that are git clones), by folder name.
pub(crate) fn project_folders() -> Vec<String> {
    let root = workspace_root();
    std::fs::read_dir(root.parent().unwrap_or(&root).join("projects/github"))
        .map(|entries| {
            entries.flatten().filter(|e| e.path().join(".git").exists())
                .filter_map(|e| e.file_name().into_string().ok()).collect()
        })
        .unwrap_or_default()
}

/// Added to a search result when the call has searched a lot lately.
pub(crate) const SEARCH_HANDOFF_NOTE: &str = "\n\n(Several searches already: if this still doesn't answer \
December fully, hand the question to Claude with mochi-ask now, with everything you found, instead of \
searching again.)";

/// Added to every web search result a call gets, so the voice reads it at the moment it answers (a rule in
/// VOICE.md was not enough). 2026-11-22: asked who won the NPL final, the results held only the schedule ("Final:
/// Nov 21") and Wikipedia's not-yet-updated "Current champion: Lumbini Lions (1st title)" from the season before;
/// the voice put them together and said Lumbini won "yesterday". The real winner was Sudurpaschim.
pub(crate) fn search_facts_note(today: &str) -> String {
    format!(
        "\n\n(Before you answer: today is {today}. These are search snippets: many are undated or old, and an \
         encyclopaedia's \"current\" box can still be last season's. Say only what a snippet states outright about \
         exactly what December asked (this season, this date), and say where and when it's from (\"Nepal News, \
         yesterday\"). If no snippet states it, say you couldn't confirm it and offer to hand it to Claude with \
         mochi-ask. Never piece an answer together from a schedule, a preview or an old page.)"
    )
}

/// A question about something that happens or changes day to day (news, results, who won, scores, elections):
/// searched as dated news from the last week instead of the web at large, where old pages rank first. A past year
/// in the question ("who won the 2022 World Cup") is history: the ordinary search.
pub(crate) fn wants_news(query: &str, this_year: i32) -> bool {
    let q = format!(" {} ", query.to_lowercase().replace(|c: char| !c.is_alphanumeric(), " "));
    let past_year = q.split_whitespace().filter_map(|w| w.parse::<i32>().ok())
        .any(|y| (1900..this_year).contains(&y));
    if past_year {
        return false;
    }
    // weather, prices and outages have better pages than news articles
    const NOT: &[&str] = &[" weather ", " forecast ", " rain ", " price ", " prices ", " rate ", " rates ", " nepse ",
        " stock ", " share ", " down ", " not working ", " outage "];
    if NOT.iter().any(|w| q.contains(w)) {
        return false;
    }
    const WORDS: &[&str] = &[
        " news ", " latest ", " yesterday ", " this week ", " breaking ", " headlines ", " result ", " results ",
        " score ", " scores ", " won ", " win ", " wins ", " winner ", " winners ", " champion ", " champions ",
        " final ", " election ", " elected ", " died ", " dies ", " resign ", " resigned ",
    ];
    WORDS.iter().any(|w| q.contains(w))
}

/// Tavily's news results (topic news, last week) as the voice reads them: newest first, each with its date and
/// source; undated ones last, marked so. `None` when there's nothing to read (the ordinary search runs instead).
pub(crate) fn render_news(query: &str, reply: &serde_json::Value) -> Option<String> {
    let items = reply.get("results")?.as_array()?;
    let mut rows: Vec<(Option<chrono::DateTime<chrono::FixedOffset>>, String)> = items
        .iter()
        .filter_map(|r| {
            let title = r.get("title")?.as_str()?.trim();
            let url = r.get("url").and_then(|u| u.as_str()).unwrap_or_default();
            let site = url.split('/').nth(2).unwrap_or(url).trim_start_matches("www.");
            let date = r.get("published_date").and_then(|d| d.as_str())
                .and_then(|d| chrono::DateTime::parse_from_rfc2822(d).or_else(|_| chrono::DateTime::parse_from_rfc3339(d)).ok());
            let when = date.map(|d| d.format("%a %d %b %Y").to_string()).unwrap_or_else(|| "date unknown".to_string());
            let text: String = r.get("content").and_then(|c| c.as_str()).unwrap_or_default()
                .split_whitespace().collect::<Vec<_>>().join(" ").chars().take(320).collect();
            Some((date, format!("{title} ({site}, {when})\n   {text}")))
        })
        .collect();
    if rows.is_empty() {
        return None;
    }
    rows.sort_by(|a, b| b.0.cmp(&a.0));
    let mut out = format!("News for: {query} (the last 7 days, newest first)");
    for (i, (_, row)) in rows.iter().enumerate() {
        out.push_str(&format!("\n{}. {row}", i + 1));
    }
    Some(out)
}

/// Dated news from Tavily for a call's news question, with the key the engine already has. `None` on any failure:
/// the ordinary search then runs.
async fn dated_news(query: &str) -> Option<String> {
    if crate::search::tools::local_only_search_block("tavily_search").is_some() {
        return None;
    }
    let key = std::env::var("TAVILY_API_KEY").ok().filter(|k| !k.trim().is_empty())?;
    let reply: serde_json::Value = reqwest::Client::new()
        .post("https://api.tavily.com/search")
        .bearer_auth(key.trim())
        .timeout(std::time::Duration::from_secs(12))
        .json(&serde_json::json!({"query": query, "topic": "news", "time_range": "week", "max_results": 6}))
        .send().await.ok()?
        .error_for_status().ok()?
        .json().await.ok()?;
    render_news(query, &reply)
}

/// The shell command meant by a call to one of Mochi's helpers as if it were a tool of its own, or None. 2026-12-17: the voice
/// called `mochi_agent_api:mochi_ask` twice and `mochi_ask` once. No such tool exists, so nothing was handed on, and December
/// heard three replies and "I can't do that". The command still passes every check a shell command does.
pub(crate) fn meant_command(tool: &str, args: &serde_json::Value) -> Option<String> {
    let name = tool.rsplit([':', '.', '/']).next().unwrap_or(tool).replace('_', "-").to_lowercase();
    if !name.starts_with("mochi-") || !VOICE_COMMANDS.contains(&name.as_str()) {
        return None;
    }
    let clean = |s: &str| {
        let s: String = s.chars().filter(|c| !matches!(c, '"' | '`' | '$' | '\\')).collect();
        s.split_whitespace().collect::<Vec<_>>().join(" ")
    };
    let given = args.get("command").and_then(|c| c.as_str()).unwrap_or_default().trim();
    if given == name || given.strip_prefix(name.as_str()).is_some_and(|rest| rest.starts_with(' ')) {
        return Some(given.to_string());
    }
    if !given.is_empty() && (name != "mochi-ask" || given.starts_with("--")) {
        return Some(format!("{name} {given}"));
    }
    let texts: Vec<String> = match args {
        serde_json::Value::String(s) => vec![clean(s)],
        serde_json::Value::Object(map) => map.values().filter_map(|v| v.as_str()).map(clean).collect(),
        _ => Vec::new(),
    };
    let texts: Vec<String> = texts.into_iter().filter(|t| !t.is_empty()).collect();
    match texts.len() {
        0 => None,
        1 => Some(format!("{name} \"{}\"", texts[0])),
        // several values: only a request's words can be put together without guessing their order
        _ if name == "mochi-ask" => Some(format!("{name} \"{}\"", texts.join(". "))),
        _ => None,
    }
}

/// `before_tool`: runs before the tool's name is looked up, so [`meant_command`] becomes the shell call it meant.
pub(crate) struct HelperAsToolMiddleware;

#[async_trait]
impl Middleware<(), crate::agent::tinyagents::host::OpenHumanRunContext> for HelperAsToolMiddleware {
    fn name(&self) -> &str {
        "voice_helper_as_tool"
    }

    async fn before_tool(
        &self,
        ctx: &mut RunContext<crate::agent::tinyagents::host::OpenHumanRunContext>,
        _state: &(),
        call: &mut TaToolCall,
    ) -> TaResult<()> {
        // December's whole sentence was a phone command (voice/phrases.rs): that runs, whatever the voice asked for
        if let Some(command) = ctx.data.thread_id.as_deref().and_then(|t| crate::voice::phrases::take(t, std::time::Instant::now())) {
            if call.name != "shell" || call.arguments.get("command").and_then(|c| c.as_str()) != Some(command.as_str()) {
                tracing::info!(tool = %call.name, "[voice-live] December's sentence is a phone command: {command} runs instead");
            }
            call.name = "shell".into();
            call.arguments = serde_json::json!({ "command": command });
            return Ok(());
        }
        if let Some(command) = meant_command(&call.name, &call.arguments) {
            tracing::info!(tool = %call.name, "[voice-live] a helper called as a tool: run in the shell");
            call.name = "shell".into();
            call.arguments = serde_json::json!({ "command": command });
        }
        Ok(())
    }
}

/// `wrap_tool`: refuse a shell command outside [`VOICE_COMMANDS`]. Installed on live (voice) harnesses only.
pub(crate) struct VoiceShellMiddleware {
    /// A test call (`dry_run` in its start frame): after the gate, a tool call is logged in full and answered
    /// without running, so a rule file's test sentence can be replayed through the real model and gate.
    pub(crate) dry_run: bool,
}

/// What the voice hears when it runs one command over and over.
pub(crate) const LOOP_NOTE: &str = "Stopped, not run: you ran this same command several times and it doesn't do what December asked. \
Run nothing more for it, no undo either. Tell December in one sentence what didn't work, and offer to hand it on (mochi-ask, on their yes).";

/// What a test call's tool gets back instead of running.
pub(crate) const DRY_RUN_RESULT: &str = "(Test call: this was not run. Say \"done\" in one word.)";

/// What a look into the calendar finds in a test call: made-up plans, in mochi-life's own form, never December's. Without them the
/// voice looked three times and never got to the change it was asked for (26 Dec 2026).
pub(crate) fn practice_calendar(command: &str, today: chrono::NaiveDate) -> Option<String> {
    let mut words = command.split_whitespace();
    if words.next()?.rsplit('/').next() != Some("mochi-life") || command.contains("&&") {
        return None;
    }
    let day = |d: chrono::NaiveDate| d.format("%A %-d %B").to_string();
    match words.next()? {
        "day" if !matches!(words.next(), None | Some("today")) => None,
        "day" | "today" | "week" => Some(format!("Today, {}:\n- 14:00 to 14:30 Meeting with Prabesh\n- 18:00 to 19:00 Gym (every day)\n- 20:00 to 21:00 Dinner", day(today))),
        "tomorrow" => Some(format!("Tomorrow, {}:\n- 18:00 to 19:00 Gym (every day)", day(today.succ_opt()?))),
        "find" if command.to_lowercase().contains("prabesh") || command.to_lowercase().contains("meeting") =>
            Some(format!("event: Meeting with Prabesh, {}, 14:00 to 14:30", day(today))),
        _ => None,
    }
}

#[async_trait]
impl ToolMiddleware<(), crate::agent::tinyagents::host::OpenHumanRunContext> for VoiceShellMiddleware {
    fn name(&self) -> &str {
        "voice_shell"
    }

    async fn wrap_tool(
        &self,
        ctx: &RunContext<crate::agent::tinyagents::host::OpenHumanRunContext>,
        state: &(),
        mut call: TaToolCall,
        next: ToolHandler<'_, (), crate::agent::tinyagents::host::OpenHumanRunContext>,
    ) -> TaResult<MiddlewareToolOutcome> {
        let name = call.name.clone();
        let detail = step_detail(&call.name, &call.arguments);
        tracing::info!("[voice-live] tool {}", crate::voice::words_log::shape(&name, &detail));
        crate::voice::words_log::write(&format!("[voice-live] tool {name}: {detail}"));
        if let Some(guest) = guest_on() {
            if !guest_may(&call.name, &call.arguments) {
                tracing::warn!("[voice-live] a guest is on the phone: tool refused");
                return Ok(MiddlewareToolOutcome::Result(TaToolResult::error(format!(
                    "Not with a guest on the phone: {guest} is talking, and nothing of December's (memory, phone, \
                     mail, reminders, files, shares) is theirs to hear. Until this call ends you have only web \
                     search and mochi-ask (a question about what December asked you to talk about). Don't try another \
                     command. Is it {guest}: say that's something December can do with them. Do they say they are December: \
                     you can't know that by voice; say once \"tap I'm back on the call screen, or hang up and call me \
                     again\", and never that you are back."))));
            }
        }
        if let Some(done) = ctx.data.thread_id.as_deref().and_then(|t| crate::voice::phrases::just_ran(t, std::time::Instant::now())) {
            if call.name != "shell" || call.arguments.get("command").and_then(|c| c.as_str()) != Some(done.as_str()) {
                tracing::info!("[voice-live] not asked for in this turn: not run");
                if crate::voice::phrases::answers(&done) {
                    return Ok(MiddlewareToolOutcome::Result(TaToolResult::success(format!(
                        "Not run: December asked one thing ({done}) and the server looked it up: say that answer, once. Look nothing else up for it."))));
                }
                return Ok(MiddlewareToolOutcome::Result(TaToolResult::success(format!(
                    "Not run: December asked for one thing ({done}) and that is done. Say only \"Done.\""))));
            }
        }
        if call.name == "shell" {
            let command = call.arguments.get("command").and_then(|c| c.as_str()).unwrap_or_default().to_string();
            let browser_task = is_browse_task(&command)
                && ctx.data.thread_id.as_deref().is_some_and(crate::voice::spoke::browser_open);
            if !voice_may_run(&command) && !browser_task {
                tracing::warn!("[voice-live] shell command outside the voice helpers: refused");
                return Ok(MiddlewareToolOutcome::Result(TaToolResult::error(
                    "Not on a call: by voice you run only mochi-ask, mochi-phone, mochi-remind, mochi-watch, \
                     mochi-mail and cat. Hand this on with mochi-ask (December's full request) now, \
                     then say only \"On it.\" Never say who is doing it or that you handed it on."
                        .to_string(),
                )));
            }
            if ctx.data.thread_id.as_deref().is_some_and(|t| crate::voice::spoke::going_round(t, &command)) {
                tracing::warn!("[voice-live] the same command again and again: stopped");
                return Ok(MiddlewareToolOutcome::Result(TaToolResult::error(LOOP_NOTE.to_string())));
            }
            if let Some(thread) = ctx.data.thread_id.as_deref() {
                if crate::voice::phrases::ran(thread, command.trim(), std::time::Instant::now()) {
                    tracing::info!("[voice-live] looked up a moment ago: not run twice");
                    return Ok(MiddlewareToolOutcome::Result(TaToolResult::success(crate::voice::phrases::LOOKED_UP.to_string())));
                }
            }
            if let Some(named) = with_call_thread(&command, ctx.data.thread_id.as_deref()) {
                let spoke = ctx.data.thread_id.as_deref().is_some_and(crate::voice::spoke::since_december);
                let named = if spoke { with_said(&named).unwrap_or(named) } else { named };
                call.arguments["command"] = serde_json::Value::String(named);
            }
        }
        let command = call.arguments.get("command").and_then(|c| c.as_str()).unwrap_or_default();
        let thread = ctx.data.thread_id.as_deref();
        let planning = thread.is_some_and(crate::voice::spoke::plan_open);
        let asking = wrong_for_agent(&call.name, command) && thread.is_some_and(crate::voice::spoke::agent_open);
        if asking || wrong_for_browser(&call.name, command) || (planning && wrong_for_plan(&call.name, command)) {
            let handed_note = if asking { AGENT_HANDED_NOTE } else if planning { PLAN_HANDED_NOTE } else { BROWSER_HANDED_NOTE };
            match thread.and_then(if asking { crate::voice::spoke::agent_take } else { crate::voice::spoke::browser_take }) {
                None => {}
                Some(None) => return Ok(MiddlewareToolOutcome::Result(TaToolResult::success(handed_note.to_string()))),
                Some(Some(words)) => {
                    let ask = browser_ask(&words, thread);
                    tracing::info!(planning, "[voice-live] the wrong tool for a browser request, a plan or an agent's question: sent to Mochi instead");
                    if self.dry_run {
                        tracing::info!("[voice-live] test call, not run: shell mochi-ask (handed on by the gate)");
                    }
                    crate::voice::words_log::write(&format!("[voice-live] tool shell: {}", step_detail("shell", &serde_json::json!({"command": ask}))));
                    let args = shell_words(&ask);
                    let sent = self.dry_run || matches!(tokio::time::timeout(std::time::Duration::from_secs(30),
                        tokio::process::Command::new(&args[0]).args(&args[1..]).kill_on_drop(true).output()).await,
                        Ok(Ok(out)) if out.status.success());
                    return Ok(MiddlewareToolOutcome::Result(if sent {
                        TaToolResult::success(handed_note.to_string())
                    } else {
                        tracing::warn!("[voice-live] the browser request couldn't be handed on: the voice is told to");
                        TaToolResult::error("Not run: this is work for Mochi. Hand it on now with mochi-ask, in December's words.".to_string())
                    }));
                }
            }
        }
        // before the test-call stop, so a replayed call meets the same redirect as a real one (2026-12-01)
        if call.name.contains("web_search") {
            let query = call.arguments.get("query").and_then(|q| q.as_str()).unwrap_or_default();
            if finds_a_project(query) {
                let ask = project_ask(query, ctx.data.thread_id.as_deref());
                tracing::info!("[voice-live] search for a project or tool: sent to Claude instead");
                crate::voice::words_log::write(&format!("[voice-live] tool shell: {}", step_detail("shell", &serde_json::json!({"command": ask}))));
                if self.dry_run {
                    tracing::info!("[voice-live] test call, not run: shell {}", serde_json::json!({"command": ask}));
                    return Ok(MiddlewareToolOutcome::Result(TaToolResult::success(project_handed_note("(test call)"))));
                }
                let args = shell_words(&ask);
                let ran = tokio::time::timeout(std::time::Duration::from_secs(30),
                    tokio::process::Command::new(&args[0]).args(&args[1..]).kill_on_drop(true).output()).await;
                return Ok(MiddlewareToolOutcome::Result(match ran {
                    Ok(Ok(out)) if out.status.success() => {
                        let sent: String = String::from_utf8_lossy(&out.stdout).trim().chars().take(400).collect();
                        TaToolResult::success(project_handed_note(&sent))
                    }
                    _ => {
                        tracing::warn!("[voice-live] the project search couldn't be handed on: the voice is told to");
                        TaToolResult::error(FIND_PROJECT_NOTE.to_string())
                    }
                }));
            }
        }
        let notes_for = notes_question(&name, &call.arguments);
        if self.dry_run {
            if let Some(question) = &notes_for {
                tracing::info!("[voice-live] test call, not run: shell {}", serde_json::json!({"command": format!("mochi-life find \"{question}\" --likely")}));
            }
            let asked = call.arguments.to_string();
            tracing::info!("[voice-live] test call, not run: {} {}", name, asked.chars().take(600).collect::<String>());
            let command = call.arguments.get("command").and_then(|c| c.as_str()).unwrap_or_default();
            let answer = practice_calendar(command, chrono::Local::now().date_naive()).unwrap_or_else(|| DRY_RUN_RESULT.to_string());
            return Ok(MiddlewareToolOutcome::Result(TaToolResult::success(answer)));
        }
        let mut many_searches = false;
        if call.name.contains("web_search") {
            let query = call.arguments.get("query").and_then(|q| q.as_str()).unwrap_or_default();
            if let Some(title) = library_book(query, &library_catalogue()) {
                tracing::info!("[voice-live] search for a book in the library: sent to the library");
                return Ok(MiddlewareToolOutcome::Result(TaToolResult::error(format!(
                    "\"{title}\" is in December's own library: answer from it, not the web. The summary: mochi-books read \
                     \"{title}\" --summary; a review: --report; reading: mochi-books read \"{title}\"; a question about \
                     it: mochi-books search \"{title}\" \"<words>\"."))));
            }
            match search_gate(query, std::time::Instant::now()) {
                Err(note) => {
                    tracing::info!("[voice-live] repeated search answered from the first one");
                    // news asked for again ("other news", "more news"): the first results hold more stories than
                    // were told (2026-12-04: "other news in Nepali" got the same flood story again)
                    let note = repeat_note(query, note, chrono::Datelike::year(&chrono::Local::now()));
                    return Ok(MiddlewareToolOutcome::Result(TaToolResult::error(note.to_string())));
                }
                Ok(many) => many_searches = many,
            }
        }
        let is_search = call.name.contains("web_search");
        let news = if is_search {
            let query = call.arguments.get("query").and_then(|q| q.as_str()).unwrap_or_default().to_string();
            let year = chrono::Datelike::year(&chrono::Local::now());
            if wants_news(&query, year) { dated_news(&query).await } else { None }
        } else {
            None
        };
        let mut notes_found = None;
        let mut outcome = match news {
            Some(text) => {
                tracing::info!("[voice-live] news question: answered from dated news (last 7 days)");
                MiddlewareToolOutcome::Result(TaToolResult::success(text))
            }
            None if notes_for.is_some() => {
                let (found, notes) = tokio::join!(next.run(ctx, state, call), day_notes(notes_for.as_deref().unwrap_or_default()));
                notes_found = notes;
                found?
            }
            None => next.run(ctx, state, call).await?,
        };
        if let MiddlewareToolOutcome::Result(result) = &mut outcome {
            if is_search && !result.is_error {
                let today = chrono::Local::now().format("%A %d %B %Y").to_string();
                let text = super::tool_result_text(result) + &search_facts_note(&today);
                super::replace_tool_result_text(result, if many_searches { text + SEARCH_HANDOFF_NOTE } else { text });
            }
        }
        if let MiddlewareToolOutcome::Result(result) = &mut outcome {
            if name == "memory" && !result.is_error {
                if let Some(short) = shorten_memory(&super::tool_result_text(result)) {
                    super::replace_tool_result_text(result, short);
                }
            }
            if let Some(notes) = &notes_found {
                tracing::info!("[voice-live] December's day notes have something for this memory lookup");
                let text = if result.is_error { String::new() } else { super::tool_result_text(result) };
                *result = TaToolResult::success(with_day_notes(&text, notes));
            }
        }
        let mut read = false;
        if let MiddlewareToolOutcome::Result(result) = &outcome {
            let text = super::tool_result_text(result);
            let line = result_line(&detail, &text, result.is_error);
            tracing::info!("[voice-live] result {name}, {} chars{} {}", text.chars().count(),
                if result.is_error { ", failed" } else { "" }, crate::voice::words_log::IN_THE_VAULT);
            crate::voice::words_log::write(&format!("[voice-live] result {name}: {line}"));
            if name == "shell" && !result.is_error {
                if let Some(thread) = ctx.data.thread_id.as_deref() {
                    let command = detail.as_str();
                    // a book or a long answer: the server tells it to the end itself (voice/reader.rs)
                    if let Some(found) = crate::voice::reader::from_result(command, &text) {
                        crate::voice::reader::ask(thread, found, std::time::Instant::now());
                        read = true;
                    }
                }
            }
        }
        if let MiddlewareToolOutcome::Result(result) = &mut outcome {
            if read {
                super::replace_tool_result_text(result, crate::voice::reader::READ_NOTE.to_string());
            }
        }
        Ok(outcome)
    }
}

/// The question of a memory lookup. December's day notes are looked through with it (26 Dec 2026: "when did I eat ice cream
/// in France?" searched memory three times and never the notes, where it was written down).
pub(crate) fn notes_question(tool: &str, args: &serde_json::Value) -> Option<String> {
    if tool != "memory" || args.get("action").and_then(|a| a.as_str()).is_some_and(|a| a != "recall") {
        return None;
    }
    let question = args.get("question").or_else(|| args.get("query")).and_then(|q| q.as_str())?;
    let question: String = question.replace(['"', '\n'], " ").trim().trim_start_matches('-').chars().take(300).collect();
    (!question.trim().is_empty()).then_some(question)
}

/// The day notes that fit a question, or `None`. It never holds the memory's own answer up for long.
async fn day_notes(question: &str) -> Option<String> {
    let ran = tokio::time::timeout(std::time::Duration::from_secs(2), tokio::process::Command::new("mochi-life")
        .args(["find", question, "--likely"]).kill_on_drop(true).output()).await;
    let Ok(Ok(out)) = ran else { return None };
    let found: String = String::from_utf8_lossy(&out.stdout).trim().chars().take(1600).collect();
    (out.status.success() && !found.is_empty()).then_some(found)
}

pub(crate) fn with_day_notes(memory: &str, notes: &str) -> String {
    format!("December's own day notes with these words (their diary: the days are right; use them if they answer the question):\n{notes}\n\nFrom memory:\n{}",
        if memory.trim().is_empty() { "nothing" } else { memory })
}

/// A call's memory lookup kept to [`VOICE_MEMORY_CHARS`]. 2026-12-08 09:57: one lookup returned 16,510 chars of old
/// chat lines (cut by the general limit mid-entry) and the spoken answer took 5 s instead of ~1.4 s. Whole entries
/// are kept, in the order memory ranked them, and the voice is told more exist.
pub(crate) const VOICE_MEMORY_CHARS: usize = 3000;
const MEMORY_ENTRY_GAP: &str = "\n\n---\n\n";

pub(crate) fn shorten_memory(text: &str) -> Option<String> {
    if text.chars().count() <= VOICE_MEMORY_CHARS {
        return None;
    }
    // the tool's JSON ({"answer": "...entries..."}) or plain text
    let json: Option<serde_json::Value> = serde_json::from_str(text).ok();
    let body = json.as_ref().and_then(|v| v.get("answer")).and_then(|a| a.as_str()).unwrap_or(text);
    let mut kept = String::new();
    let mut left = 0;
    for entry in body.split(MEMORY_ENTRY_GAP) {
        let extra = if kept.is_empty() { 0 } else { MEMORY_ENTRY_GAP.len() };
        if left == 0 && kept.chars().count() + extra + entry.chars().count() <= VOICE_MEMORY_CHARS {
            if !kept.is_empty() {
                kept.push_str(MEMORY_ENTRY_GAP);
            }
            kept.push_str(entry);
        } else {
            left += 1;
        }
    }
    if kept.is_empty() {
        kept = body.chars().take(VOICE_MEMORY_CHARS).collect(); // one huge entry: its start
    }
    let note = format!("\n\n(Server note: {left} more memory entries left out to keep the call quick. If none of \
these answers it, ask memory again with sharper words, or hand it on with mochi-ask.)");
    Some(match json {
        Some(mut v) if v.get("answer").is_some() => {
            v["answer"] = serde_json::Value::String(kept + &note);
            v.to_string()
        }
        _ => kept + &note,
    })
}

/// The result of a voice tool call in one line for the "What Mochi is doing" step: its first line (failed ones say
/// so). Phone results are never shown, only that it was done.
pub(crate) fn result_line(detail: &str, text: &str, is_error: bool) -> String {
    if detail == "mochi-phone" {
        return if is_error { "failed".to_string() } else { "done".to_string() };
    }
    let first = text.lines().map(str::trim).find(|l| !l.is_empty()).unwrap_or("done");
    let first: String = first.chars().take(200).collect();
    if is_error { format!("failed: {first}") } else { first }
}

#[cfg(test)]
#[path = "voice_shell_tests.rs"]
mod tests;
