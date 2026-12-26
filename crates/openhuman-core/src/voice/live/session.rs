//! Starting a live voice session for a chat thread.
//!
//! The orchestrator's session host supplies the tool surface (the same tools,
//! visibility and policy a typed turn on that agent gets); the live tool
//! harness runs every call through approvals and policy; `tinyagents-live`
//! connects the provider and executes the calls. Tool calls run inside a
//! `voice` external-channel origin and an approval chat context for the
//! thread, so approval prompts reach the user's open conversation.
//!
//! The prompt gives the voice what a typed turn gets: the workspace persona
//! and role files, the same date stamp in the user's zone, and a memory pack
//! recalled when the session starts. The speaking
//! guidance comes from the workspace's `VOICE.md` when it has one (then
//! `ROLE.md`, the typed agent's job description, is left out), else the
//! built-in `prompt.md`.

use std::path::Path;
use std::sync::Arc;

use tinyagents_harness::context::RunConfig;
use tinyagents_live::tinyliveagents::LiveConfig;
use tinyagents_live::{LiveAgent, LiveAgentOptions, LiveAgentSession, TaskScope};

use super::error::LiveVoiceError;
use super::providers;
use crate::agent::prompts::{current_datetime_line, inject_workspace_file};
use crate::agent::session_host::OpenHumanSessionHost;
use crate::agent::tinyagents::host::OpenHumanRunContext;
use crate::agent::tinyagents::live_harness::{assemble_live_tool_harness, LIVE_MAX_TOOL_CALLS};
use crate::agent::turn_origin::{with_origin, AgentTurnOrigin};
use crate::config::schema::voice_live::is_live_provider;
use crate::config::Config;
use crate::security::approval::{ApprovalChatContext, APPROVAL_CHAT_CONTEXT};
use crate::threads::store::{ConversationMessage, CreateConversationThread};

/// The agent a live session borrows its tools from.
pub(crate) const LIVE_AGENT_ID: &str = "orchestrator";
/// How many recent thread messages are summarised into the prompt.
pub(crate) const CONTEXT_MESSAGES: usize = 6;
/// Characters kept per message in that summary.
pub(crate) const CONTEXT_CHARS: usize = 600;
/// The latest messages are kept nearly whole, so "summarize that" right after
/// a long typed answer (a news roundup) sees all of it.
pub(crate) const LATEST_MESSAGES: usize = 2;
/// Characters kept per message among the [`LATEST_MESSAGES`].
pub(crate) const LATEST_CONTEXT_CHARS: usize = 4000;

/// Other chats from the last [`OTHER_WINDOW_HOURS`] carried into a call, so
/// "what did Claude find about X earlier?" works across conversations without
/// a memory search. Read from the thread store: no model call.
pub(crate) const OTHER_THREADS: usize = 3;
/// Messages kept from each of those chats (the latest ones).
pub(crate) const OTHER_THREAD_MESSAGES: usize = 4;
/// Characters kept per message from those chats.
pub(crate) const OTHER_CHARS: usize = 300;
const OTHER_WINDOW_HOURS: i64 = 48;

/// A call that lost its line and can't be resumed goes on from what was said: this many messages before the latest ones, each cut.
const CARRY_MESSAGES: usize = 30;
const CARRY_CHARS: usize = 260;
/// Only what was said this recently belongs to the call that dropped.
const CARRY_HOURS: i64 = 3;

/// The call so far, for a session that takes over a dropped one: the messages before those `prompt_for` already shows.
pub(crate) fn call_so_far(recent: &[ConversationMessage], now: chrono::DateTime<chrono::Utc>) -> String {
    let shown: Vec<_> = recent.iter().filter(|m| !m.content.trim().is_empty()).collect();
    let end = shown.len().saturating_sub(CONTEXT_MESSAGES);
    let lines: Vec<String> = shown[end.saturating_sub(CARRY_MESSAGES)..end].iter()
        .filter(|m| chrono::DateTime::parse_from_rfc3339(&m.created_at)
            .map_or(true, |at| now.signed_duration_since(at.with_timezone(&chrono::Utc)).num_hours() < CARRY_HOURS))
        .map(|m| {
            let who = if m.sender == "user" { "User" } else { "You" };
            let text: String = m.content.split_whitespace().collect::<Vec<_>>().join(" ").chars().take(CARRY_CHARS).collect();
            format!("{who}: {text}")
        })
        .collect();
    let mut out = String::from("This call is already going on: the line dropped for a moment and is back. Don't greet, don't start over and don't mention it; go on where you were.");
    if !lines.is_empty() {
        out.push_str(" Earlier in this call, shortened (oldest first):\n");
        out.push_str(&lines.join("\n"));
    }
    out
}

const BASE_PROMPT: &str = include_str!("prompt.md");
/// Workspace file that replaces [`BASE_PROMPT`] when present and not blank.
pub(crate) const VOICE_PROMPT_FILE: &str = "VOICE.md";
/// Workspace files a typed orchestrator turn carries, in the same order.
pub(crate) const PERSONA_FILES: [&str; 3] = ["SOUL.md", "IDENTITY.md", "ROLE.md"];
/// With a workspace `VOICE.md`, the voice carries only who it is: `ROLE.md` is the typed agent's job
/// description (projects, browser, research habits), and in a call it read as things the voice itself could
/// do, so it claimed work it couldn't do (2026-11-08). `VOICE.md` says what the voice does.
pub(crate) const VOICE_PERSONA_FILES: [&str; 2] = ["SOUL.md", "IDENTITY.md"];
/// Workspace folder with each agent's spoken persona (`voice-agents/<name>.md`): optional `display:` and `voice:`
/// header lines, a blank line, then who the agent is on a call. A call with an agent uses it instead of Mochi's
/// persona files, and its Gemini voice; the speaking guidance (`VOICE.md`, its call rules) stays.
pub(crate) const AGENT_VOICE_DIR: &str = "voice-agents";

/// One agent's spoken persona and voice.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct AgentVoice {
    pub(crate) name: String,
    pub(crate) display: String,
    pub(crate) voice: Option<String>,
    pub(crate) body: String,
}

/// The agent's spoken persona, when `name` is a plain agent name with a file.
pub(crate) fn agent_voice(workspace_dir: &Path, name: &str) -> Option<AgentVoice> {
    let plain = !name.is_empty()
        && name.len() <= 40
        && name.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-' || c == '_');
    if !plain {
        return None;
    }
    let text = std::fs::read_to_string(workspace_dir.join(AGENT_VOICE_DIR).join(format!("{name}.md"))).ok()?;
    let (mut display, mut voice) = (None, None);
    let mut lines = text.lines().peekable();
    while let Some(line) = lines.peek() {
        if let Some(v) = line.strip_prefix("display:") {
            display = Some(v.trim().to_string());
        } else if let Some(v) = line.strip_prefix("voice:") {
            voice = Some(v.trim().to_string()).filter(|v| !v.is_empty());
        } else {
            break;
        }
        lines.next();
    }
    let body = lines.collect::<Vec<_>>().join("\n").trim().to_string();
    if body.is_empty() {
        return None;
    }
    let display = display.filter(|d| !d.is_empty()).unwrap_or_else(|| {
        if name.len() <= 2 { name.to_uppercase() } else { name[..1].to_uppercase() + &name[1..] }
    });
    Some(AgentVoice { name: name.to_string(), display, voice, body })
}
/// What the opening memory recall is ranked around when the thread has no
/// user message yet.
const DEFAULT_RECALL_FOCUS: &str =
    "who the user is, their preferences, routines, schedule and ongoing plans";

/// A test call with this client id hears the opening too (a test call never does otherwise: it would talk over the test's words).
const TEST_OPENING: &str = "voice-test-opening";

/// What the client asked for.
#[derive(Debug, Clone)]
pub(crate) struct LiveStartRequest {
    pub(crate) provider: Option<String>,
    pub(crate) thread_id: Option<String>,
    pub(crate) client_id: Option<String>,
    pub(crate) input_sample_rate: u32,
    /// A call with one of Mochi's agents ([`AgentVoice`]).
    pub(crate) agent: Option<String>,
    /// A test call: tools are checked by the voice gate, never run.
    pub(crate) dry_run: bool,
    /// The same call coming back after a dropped connection.
    pub(crate) reconnect: bool,
}

/// A running session plus what the transport needs to know about it.
pub(crate) struct StartedLiveSession {
    pub(crate) session: LiveAgentSession,
    pub(crate) provider: String,
    pub(crate) thread_id: String,
    /// The prompt has something that matters now (`mochi-now start`): said first when December says nothing.
    pub(crate) opens: bool,
}

/// The provider a request resolves to.
pub(crate) fn resolve_provider(
    config: &Config,
    requested: Option<&str>,
) -> Result<String, LiveVoiceError> {
    let provider = requested
        .filter(|p| !p.trim().is_empty())
        .unwrap_or(config.voice_live.default_provider.as_str())
        .to_string();
    if is_live_provider(&provider) {
        Ok(provider)
    } else {
        Err(LiveVoiceError::invalid(format!(
            "unknown live provider `{provider}`"
        )))
    }
}

/// The system prompt: the speaking guidance, the persona files, the date
/// stamp, the opening memory pack and the thread's recent messages, so a
/// spoken turn knows what a typed one would and what was just typed.
pub(crate) fn system_prompt(
    workspace_dir: &Path,
    zone: Option<&str>,
    recent: &[ConversationMessage],
    memory: Option<&str>,
    others: Option<&str>,
) -> String {
    prompt_for(workspace_dir, None, zone, recent, memory, others)
}

/// [`system_prompt`], for a call with one of Mochi's agents when `agent` is given: the same speaking guidance and
/// context, with the agent's spoken persona in place of Mochi's persona files.
pub(crate) fn prompt_for(
    workspace_dir: &Path,
    agent: Option<&AgentVoice>,
    zone: Option<&str>,
    recent: &[ConversationMessage],
    memory: Option<&str>,
    others: Option<&str>,
) -> String {
    let custom = std::fs::read_to_string(workspace_dir.join(VOICE_PROMPT_FILE)).ok();
    let guidance = custom
        .as_deref()
        .map(str::trim)
        .filter(|text| !text.is_empty())
        .unwrap_or(BASE_PROMPT.trim());
    let mut prompt = guidance.to_string();

    let mut persona = String::new();
    let files: &[&str] = if custom.as_deref().is_some_and(|text| !text.trim().is_empty()) {
        &VOICE_PERSONA_FILES
    } else {
        &PERSONA_FILES
    };
    if let Some(agent) = agent {
        prompt.push_str(&format!(
            "\n\nIn this call you are {name}, one of Mochi's agents, not Mochi: introduce yourself as {name} and \
             speak as {name}. Everything above about speaking and the call rules applies to you; where it names \
             Mochi, it means you, and its commands work the same for you. Handing work to Claude reaches your own \
             chat, where Claude works as {name}. On a call you are only {name}'s voice: what {name} knows, their \
             notes and their tools are in that chat. Any work December asks for (ideas, a list, a draft, a plan, a \
             check, whether something can be done) goes there with mochi-ask at once, in December's words; never \
             do it or answer it from your own head. Talk is yours.\n\nWho you are:\n\n{body}",
            name = agent.display,
            body = agent.body
        ));
        if let Some(notes) = crate::agent::agent_notes::call_block(workspace_dir, &agent.name) {
            prompt.push_str("\n\n");
            prompt.push_str(&notes);
        }
    } else {
        for file in files.iter().copied() {
            inject_workspace_file(&mut persona, workspace_dir, file);
        }
    }
    if !persona.trim().is_empty() {
        prompt.push_str(
            "\n\nWho you are and how you work (the same as in typed chats; when speaking, \
             the speaking guidance above decides the format):\n\n",
        );
        prompt.push_str(persona.trim_end());
    }

    prompt.push_str("\n\n");
    prompt.push_str(&current_datetime_line(zone));

    if let Some(memory) = memory.map(str::trim).filter(|text| !text.is_empty()) {
        prompt.push_str("\n\n");
        prompt.push_str(memory);
    }

    if let Some(others) = others {
        prompt.push_str("\n\n");
        prompt.push_str(others);
    }

    let shown: Vec<_> = recent.iter().filter(|m| !m.content.trim().is_empty()).collect();
    let start = shown.len().saturating_sub(CONTEXT_MESSAGES);
    let latest_from = shown.len().saturating_sub(LATEST_MESSAGES);
    let lines: Vec<String> = shown[start..]
        .iter()
        .enumerate()
        .map(|(i, m)| {
            let who = if m.sender == "user" { "User" } else { "You" };
            let cap = if start + i >= latest_from { LATEST_CONTEXT_CHARS } else { CONTEXT_CHARS };
            let text: String = m.content.trim().chars().take(cap).collect();
            format!("{who}: {text}")
        })
        .collect();
    if !lines.is_empty() {
        prompt.push_str("\n\nThe conversation so far (most recent last):\n");
        prompt.push_str(&lines.join("\n"));
    }
    prompt
}

/// One other recent conversation: its title, when it was last active, and
/// its messages.
pub(crate) struct OtherConversation {
    pub(crate) title: String,
    pub(crate) last_message_at: String,
    pub(crate) messages: Vec<ConversationMessage>,
}

/// The prompt block listing [`OtherConversation`]s, most recent first.
pub(crate) fn other_conversations_block(others: &[OtherConversation]) -> Option<String> {
    let parts: Vec<String> = others
        .iter()
        .filter_map(|other| {
            let shown: Vec<_> = other.messages.iter().filter(|m| !m.content.trim().is_empty()).collect();
            let lines: Vec<String> = shown[shown.len().saturating_sub(OTHER_THREAD_MESSAGES)..]
                .iter()
                .map(|m| {
                    let who = if m.sender == "user" { "User" } else { "You" };
                    let text: String = m.content.trim().chars().take(OTHER_CHARS).collect();
                    format!("{who}: {text}")
                })
                .collect();
            (!lines.is_empty()).then(|| {
                format!("- {} (last message {}):\n{}", other.title, other.last_message_at, lines.join("\n"))
            })
        })
        .collect();
    (!parts.is_empty()).then(|| {
        format!(
            "Your other recent conversations with the user (most recent first). Use them when the user \
             refers to something from before; search memory for anything older:\n{}",
            parts.join("\n")
        )
    })
}

/// The user's other chats active in the last [`OTHER_WINDOW_HOURS`], newest
/// first, without worker threads.
async fn other_conversations(config: &Config, thread_id: &str) -> Vec<OtherConversation> {
    let Ok(mut threads) = crate::threads::store::blocking::list_threads(config.workspace_dir.clone()).await
    else {
        return Vec::new();
    };
    let cutoff = chrono::Utc::now() - chrono::Duration::hours(OTHER_WINDOW_HOURS);
    threads.retain(|t| {
        t.id != thread_id
            && t.parent_thread_id.is_none()
            && chrono::DateTime::parse_from_rfc3339(&t.last_message_at)
                .is_ok_and(|at| at.with_timezone(&chrono::Utc) >= cutoff)
    });
    threads.sort_by(|a, b| b.last_message_at.cmp(&a.last_message_at));
    let mut others = Vec::new();
    for thread in threads.into_iter().take(OTHER_THREADS) {
        if let Ok(messages) =
            crate::threads::store::blocking::get_messages(config.workspace_dir.clone(), thread.id.clone()).await
        {
            others.push(OtherConversation {
                title: thread.title,
                last_message_at: thread.last_message_at,
                messages,
            });
        }
    }
    others
}

/// What the opening recall is ranked around: the thread's last user message,
/// else [`DEFAULT_RECALL_FOCUS`].
pub(crate) fn recall_focus(recent: &[ConversationMessage]) -> String {
    recent
        .iter()
        .rev()
        .find(|m| m.sender == "user" && !m.content.trim().is_empty())
        .map(|m| m.content.trim().chars().take(CONTEXT_CHARS).collect())
        .unwrap_or_else(|| DEFAULT_RECALL_FOCUS.to_string())
}

/// Makes sure the session's thread exists, creating a voice thread when the
/// client is not on one.
async fn ensure_thread(
    config: &Config,
    thread_id: Option<String>,
) -> Result<String, LiveVoiceError> {
    let id = thread_id
        .filter(|t| !t.trim().is_empty())
        .unwrap_or_else(|| format!("voice-{}", uuid::Uuid::new_v4()));
    crate::threads::store::blocking::ensure_thread(
        config.workspace_dir.clone(),
        CreateConversationThread {
            id: id.clone(),
            title: "Voice conversation".to_string(),
            created_at: chrono::Utc::now().to_rfc3339(),
            parent_thread_id: None,
            labels: None,
            personality_id: None,
            working_dir: None,
        },
    )
    .await
    .map_err(LiveVoiceError::internal)?;
    Ok(id)
}

/// Starts a live session.
pub(crate) async fn start(
    config: Arc<Config>,
    request: LiveStartRequest,
    session_id: &str,
) -> Result<StartedLiveSession, LiveVoiceError> {
    let provider = resolve_provider(&config, request.provider.as_deref())?;
    let thread_id = ensure_thread(&config, request.thread_id).await?;
    tracing::debug!(
        session_id,
        provider = %provider,
        thread_id = %thread_id,
        "[voice-live] starting session"
    );
    // what matters now, for Mochi's own calls (not an agent's, a guest's or a reconnected one); asked while the rest is
    // read, so the call starts no later
    crate::voice::phrases::learn(&config.workspace_dir);
    let tests_opening = request.client_id.as_deref() == Some(TEST_OPENING);
    let asks_matters = request.agent.is_none() && !request.reconnect && (!request.dry_run || tests_opening)
        && crate::agent::tinyagents::middleware::guest_on().is_none();
    let matters = tokio::spawn(async move {
        if !asks_matters {
            return String::new();
        }
        let command = if tests_opening { "mochi-now start peek" } else { "mochi-now start" };
        match tokio::time::timeout(std::time::Duration::from_secs(4), crate::voice::phrases::run(command)).await {
            Ok(Ok(found)) => found,
            _ => {
                tracing::warn!("[voice-live] what matters now: no answer, the call starts without it");
                String::new()
            }
        }
    });

    // the facts of this moment (the hour, how long December has been at it, what runs, what waits); not for a guest's ears
    let moment = tokio::spawn(async move {
        if crate::agent::tinyagents::middleware::guest_on().is_some() {
            return String::new();
        }
        tokio::time::timeout(std::time::Duration::from_secs(4), crate::voice::phrases::run("mochi-now moment")).await
            .ok().and_then(Result::ok).unwrap_or_default()
    });

    let mut host = OpenHumanSessionHost::from_config_for_agent(&config, LIVE_AGENT_ID)
        .map_err(|e| LiveVoiceError::internal(format!("agent build failed: {e}")))?;
    host.set_event_context(format!("voice_live_{session_id}"), "voice");
    host.set_thread_id(Some(&thread_id));
    let mut surface = host.live_tool_surface();
    surface.dry_run = request.dry_run;
    let harness = assemble_live_tool_harness(surface);

    let recent = crate::threads::store::blocking::get_messages(
        config.workspace_dir.clone(),
        thread_id.clone(),
    )
    .await
    .unwrap_or_else(|error| {
        tracing::warn!(
            session_id,
            "[voice-live] could not load thread context: {error}"
        );
        Vec::new()
    });
    let others = other_conversations(&config, &thread_id).await;
    // A new call has nothing of its own to rank the recall around: use what was
    // last asked in the most recent other chat instead of a generic focus.
    let focus_from = if recent.iter().any(|m| m.sender == "user") {
        recent.as_slice()
    } else {
        others.first().map_or(recent.as_slice(), |other| other.messages.as_slice())
    };
    // a call from a company's page (its chat is labelled) hears and keeps that company's memory only
    let who = crate::memory::scope::current()
        .unwrap_or_default()
        .for_company(crate::agent::companies::of_thread(&config.workspace_dir, &thread_id));
    let identity = who.resolve(&config);
    let pack = crate::memory::lifecycle::hooks::session_start(
        &config,
        &identity,
        &thread_id,
        Some(recall_focus(focus_from)),
    )
    .await;
    let zone = config.time_zone();
    // a call with one of Mochi's agents: its spoken persona and voice (an unknown name is Mochi's call)
    let agent = request.agent.as_deref().and_then(|name| agent_voice(&config.workspace_dir, name));
    if let Some(agent) = agent.as_ref() {
        tracing::info!(session_id, agent = %agent.name, "[voice-live] call with an agent");
    }
    let matters = matters.await.unwrap_or_default();
    let opens = !matters.is_empty();
    let mut prompt = prompt_for(
        &config.workspace_dir,
        agent.as_ref(),
        Some(zone.as_str()),
        &recent,
        pack.as_ref().map(|pack| pack.injection()).as_deref(),
        other_conversations_block(&others).as_deref(),
    );
    if opens {
        tracing::info!(session_id, lines = matters.lines().count(), "[voice-live] something matters now: the call opens with it");
        prompt.push_str("\n\n");
        prompt.push_str(&crate::voice::phrases::opening_block(&matters));
    }
    let moment = moment.await.unwrap_or_default();
    if !moment.is_empty() {
        prompt.push_str("\n\nRight now, as the call starts (the server's facts): ");
        prompt.push_str(&moment);
    }
    if request.reconnect && !request.dry_run {
        prompt.push_str("\n\n");
        prompt.push_str(&call_so_far(&recent, chrono::Utc::now()));
    }
    let mut live = providers::live_config(&config, &provider, &prompt, request.input_sample_rate);
    if let Some(voice) = agent.as_ref().and_then(|a| a.voice.clone()) {
        live.voice = Some(voice);
    }
    // one call, one voice: a reconnect keeps the voice the call started with
    // (a test call is no call of December's: it doesn't push a real call's voice out of the list)
    if !request.dry_run {
        live.voice = super::handoff::call_voice(&thread_id, request.reconnect, live.voice.take());
    }
    // Gemini: ask for resumption handles, and resume a dropped call with the newest one (the conversation goes on
    // instead of starting cold); a test call never resumes or keeps one
    let mut resumed = false;
    use crate::config::schema::voice_live::{LIVE_PROVIDER_GEMINI, LIVE_PROVIDER_GEMINI_HOSTED};
    if (provider == LIVE_PROVIDER_GEMINI || provider == LIVE_PROVIDER_GEMINI_HOSTED) && !request.dry_run {
        if let Some(handle) = super::handoff::resume_handle_take(&thread_id, request.reconnect) {
            live.provider_options["resumption_handle"] = serde_json::json!(handle);
            resumed = true;
        } else if let Some(setup) = live.provider_options.as_object_mut().map(|o| o.entry("setup").or_insert_with(|| serde_json::json!({}))) {
            if let Some(setup) = setup.as_object_mut() {
                setup.entry("sessionResumption").or_insert_with(|| serde_json::json!({}));
            }
        }
    }
    if !resumed && !request.dry_run {
        super::handoff::started_fresh(&thread_id, std::time::Instant::now());
    }
    tracing::info!(
        session_id,
        voice = live.voice.as_deref().unwrap_or("the provider's default"),
        model = live.model.as_deref().unwrap_or("the default"),
        reconnect = request.reconnect,
        resumed,
        "[voice-live] the voice of this session"
    );
    // Hosted Gemini fixes its tools when the ticket is minted, so they must be
    // in the configuration before `prepare`.
    live.tools = tinyagents_live::tool_declarations(&harness, false);
    tracing::debug!(
        session_id,
        direct = live.tools.len(),
        deferred = harness.tools().deferred_schemas().len(),
        tools = ?live.tools.iter().map(|t| t.name.as_str()).collect::<Vec<_>>(),
        "[voice-live] tools declared to the live model"
    );
    let prepared = providers::prepare(&config, &provider, live).await?;

    let origin = AgentTurnOrigin::ExternalChannel {
        sender_name: None,
        channel: "voice".to_string(),
        sender: None,
        reply_target: session_id.to_string(),
        message_id: format!("voice-live-{session_id}"),
        history_key: None,
    };
    // built again for the fresh try when resuming fails (a run context is used up by one start)
    let make_ctx = || {
        let mut context = OpenHumanRunContext::new();
        context.origin = Some(origin.clone());
        context.thread_id = Some(thread_id.clone());
        context.workspace = host.live_workspace_descriptor();
        let run_config = RunConfig::new(format!("voice-live-{session_id}"))
            .with_max_tool_calls(LIVE_MAX_TOOL_CALLS);
        context.into_tinyagents(run_config)
    };
    let ctx = make_ctx();

    let approval = ApprovalChatContext {
        thread_id: thread_id.clone(),
        client_id: request
            .client_id
            .unwrap_or_else(|| format!("voice-live-{session_id}")),
        request_id: None,
    };
    // The approval gate still reads the turn origin and chat context from
    // task-locals (an unlabelled call is treated as `Unknown` and denied), so
    // the tool worker — a spawned task — must be scoped explicitly. Baselined
    // in `agent-runtime-boundary-baseline.json` with the other entry points
    // until the gate reads the origin from the run context.
    let scope_origin = origin.clone(); // `origin` itself stays for the fresh try's run context
    let scope: TaskScope = Arc::new(move |task| {
        let origin = scope_origin.clone();
        let approval = approval.clone();
        Box::pin(with_origin(
            origin,
            APPROVAL_CHAT_CONTEXT.scope(approval, task),
        ))
    });
    let agent = LiveAgent::new(Arc::new(harness), Arc::new(())).with_task_scope(scope);
    let fresh = resumed.then(|| without_resume_handle(prepared.config.clone()));
    let again = resumed.then(|| prepared.config.clone());
    let session = match agent
        .start(prepared.provider.as_ref(), prepared.config, ctx, LiveAgentOptions::default())
        .await
    {
        Ok(session) => session,
        // Google refusing the handle (gone, or from a session it closed with "Requested entity was not found": 12
        // of 14 resumes 2026-11-20..22) cost the call a round trip to the phone and its reconnect pause, several
        // seconds of silence each time. Start fresh here at once instead; the call keeps its recent messages.
        Err(error) => match fresh {
            Some(fresh) => {
                // 2026-12-16: 5 of 6 resumes failed because Google still counted the broken connection as open. It lets
                // go of it shortly after: the same handle again then keeps the conversation.
                let mut kept = None;
                let mut why = error.to_string();
                for wait in RESUME_AGAIN {
                    let Some(config) = again.clone().filter(|_| still_connected(&why)) else { break };
                    tokio::time::sleep(wait).await;
                    match agent.start(prepared.provider.as_ref(), config, make_ctx(), LiveAgentOptions::default()).await {
                        Ok(session) => {
                            tracing::info!(session_id, "[voice-live] resumed on another try: the conversation goes on");
                            kept = Some(session);
                            break;
                        }
                        Err(error) => why = error.to_string(),
                    }
                }
                match kept {
                    Some(session) => session,
                    None => {
                        tracing::info!(session_id, error = %why, "[voice-live] resuming failed: starting fresh at once");
                        super::handoff::started_fresh(&thread_id, std::time::Instant::now());
                        agent
                            .start(prepared.provider.as_ref(), fresh, make_ctx(), LiveAgentOptions::default())
                            .await?
                    }
                }
            }
            None => return Err(error.into()),
        },
    };
    Ok(StartedLiveSession {
        session,
        provider,
        thread_id,
        opens,
    })
}

/// The waits before trying the same handle again: short enough not to feel like a dead line.
const RESUME_AGAIN: [std::time::Duration; 2] =
    [std::time::Duration::from_millis(800), std::time::Duration::from_millis(1500)];

/// Google's refusal because it still counts the dropped connection as open.
fn still_connected(error: &str) -> bool {
    error.to_lowercase().contains("already connected")
}

/// The same setup without the resumption handle, still asking Google for new handles.
fn without_resume_handle(mut live: LiveConfig) -> LiveConfig {
    if let Some(options) = live.provider_options.as_object_mut() {
        options.remove("resumption_handle");
        if let Some(setup) = options.entry("setup").or_insert_with(|| serde_json::json!({})).as_object_mut() {
            setup.entry("sessionResumption").or_insert_with(|| serde_json::json!({}));
        }
    }
    live
}

#[cfg(test)]
#[path = "session_tests.rs"]
mod tests;
