//! `GET /ws/live-voice`: one live voice session per WebSocket.
//!
//! The client opens with a `start` frame ([`ClientFrame::Start`]), then streams
//! microphone PCM16 as binary frames and may send `text`, `interrupt` and
//! `stop`. The core answers with [`ServerFrame`] JSON events and the agent's
//! speech as binary PCM16 at the `ready` frame's `output_sample_rate`. Final
//! transcripts are saved to the session's thread as they arrive.
//!
//! Logs carry the session id, provider and event kinds — never audio or
//! transcript text.

use std::sync::Arc;
use std::time::Duration;

use axum::extract::ws::{Message, WebSocket};
use bytes::Bytes;
use futures::{SinkExt, StreamExt};
use tinyagents_live::tinyliveagents::{ClientCommand, CloseReason, LiveEvent};
use tinyagents_live::LiveAgentEvent;

use super::error::LiveVoiceError;
use super::handoff::{
    asks_december, claude_reply_note, earlier_reply_note, earlier_threads, hung_up,
    is_answer_note, resume_handle_clear, typed_text_note, wants_long_answers, ASK_CLIENT, TYPED_NOTE,
    resume_handle_set, CallChecks, ForcedHandOn, HandoffEvent, NoteGate, NudgeDelay, Retelling, NUDGE, nudge_kind,
    unspoken_clear, forced_note, browser_ask_note,
    unspoken_set, unspoken_take, in_steps, is_noise, is_stage_direction, BACK_NOTE, FULL_NUDGE, STEPS_NOTE,
};
use super::persist::{reads_phone, TranscriptPersister};
use super::timing::{self, TimingEvent, VoiceTiming};
use super::session::{self, LiveStartRequest};
use super::types::{ClientFrame, ServerFrame, TranscriptRole};
use crate::config::Config;

const LOG_PREFIX: &str = "[voice-live]";
/// How long a client may take to send its `start` frame.
pub(crate) const START_TIMEOUT: Duration = Duration::from_secs(15);

/// What one session event turns into on the socket.
#[derive(Debug, Clone, PartialEq)]
pub(crate) enum Outbound {
    Json(ServerFrame),
    Audio(Bytes),
    Persist(TranscriptRole, String),
}

/// Translates one session event. `session_id` and `thread_id` fill the
/// `ready` frame.
pub(crate) fn map_event(
    event: LiveAgentEvent,
    session_id: &str,
    provider: &str,
    thread_id: &str,
) -> Vec<Outbound> {
    match event {
        LiveAgentEvent::ToolStarted { call_id, name } => {
            vec![Outbound::Json(ServerFrame::ToolStarted { call_id, name })]
        }
        LiveAgentEvent::ToolFinished {
            call_id,
            name,
            is_error,
            cancelled,
            ..
        } => vec![Outbound::Json(ServerFrame::ToolFinished {
            call_id,
            name,
            ok: !is_error,
            cancelled,
        })],
        LiveAgentEvent::Live(event) => match event {
            LiveEvent::Ready(info) => vec![Outbound::Json(ServerFrame::Ready {
                session_id: Some(info.session_id.unwrap_or_else(|| session_id.to_string())),
                provider: provider.to_string(),
                output_sample_rate: info.output_format.sample_rate,
                thread_id: Some(thread_id.to_string()),
            })],
            LiveEvent::Audio(pcm) => vec![Outbound::Audio(pcm)],
            LiveEvent::InputTranscript { text, is_final } => {
                transcript(TranscriptRole::User, text, is_final)
            }
            LiveEvent::OutputTranscript { text, is_final } => {
                transcript(TranscriptRole::Agent, text, is_final)
            }
            LiveEvent::Interrupted => vec![Outbound::Json(ServerFrame::Interrupted)],
            LiveEvent::TurnComplete { .. } => vec![Outbound::Json(ServerFrame::TurnComplete)],
            LiveEvent::Error { error, fatal } => {
                let error = LiveVoiceError::from(error);
                vec![Outbound::Json(ServerFrame::Error {
                    code: error.code.to_string(),
                    message: error.message,
                    fatal,
                })]
            }
            LiveEvent::Closed(reason) => {
                let mut out = Vec::new();
                let reason = match reason {
                    CloseReason::Client => "client".to_string(),
                    CloseReason::Remote { code, reason } => match code {
                        Some(code) => format!("remote ({code}) {reason}").trim().to_string(),
                        None => "remote".to_string(),
                    },
                    CloseReason::Error(error) => {
                        let error = LiveVoiceError::from(error);
                        out.push(Outbound::Json(ServerFrame::Error {
                            code: error.code.to_string(),
                            message: error.message,
                            fatal: true,
                        }));
                        "error".to_string()
                    }
                    _ => "closed".to_string(),
                };
                out.push(Outbound::Json(ServerFrame::Closed { reason }));
                out
            }
            // Tool calls are reported through ToolStarted/ToolFinished; the
            // rest has no client-visible meaning.
            _ => Vec::new(),
        },
    }
}

fn transcript(role: TranscriptRole, text: String, is_final: bool) -> Vec<Outbound> {
    let mut out = vec![Outbound::Json(ServerFrame::Transcript {
        role,
        text: text.clone(),
        is_final,
    })];
    if is_final {
        out.push(Outbound::Persist(role, text));
    }
    out
}

fn json_message(frame: &ServerFrame) -> Message {
    Message::Text(serde_json::to_string(frame).unwrap_or_default().into())
}

fn error_frame(error: &LiveVoiceError) -> ServerFrame {
    ServerFrame::Error {
        code: error.code.to_string(),
        message: error.message.clone(),
        fatal: true,
    }
}

/// Waits for and parses the `start` frame.
pub(crate) fn parse_start(message: &Message) -> Result<LiveStartRequest, LiveVoiceError> {
    let Message::Text(text) = message else {
        return Err(LiveVoiceError::invalid(
            "the first frame must be a start frame",
        ));
    };
    match serde_json::from_str::<ClientFrame>(text) {
        Ok(ClientFrame::Start {
            provider,
            thread_id,
            client_id,
            input_sample_rate,
            agent,
            dry_run,
            reconnect,
            long_answers: _,
        }) => Ok(LiveStartRequest {
            provider,
            thread_id,
            client_id,
            input_sample_rate,
            agent,
            dry_run,
            reconnect,
        }),
        Ok(_) => Err(LiveVoiceError::invalid(
            "the first frame must be a start frame",
        )),
        Err(error) => Err(LiveVoiceError::invalid(format!("bad start frame: {error}"))),
    }
}

/// Runs one live voice WebSocket to completion.
pub async fn handle_live_voice_ws(socket: WebSocket, config: Arc<Config>) {
    let session_id = uuid::Uuid::new_v4().to_string();
    let (mut sink, mut stream) = socket.split();

    let first = match tokio::time::timeout(START_TIMEOUT, stream.next()).await {
        Ok(Some(Ok(message))) => message,
        _ => {
            tracing::debug!(session_id, "{LOG_PREFIX} no start frame; closing");
            let _ = sink.close().await;
            return;
        }
    };
    let earlier = match &first {
        Message::Text(text) => earlier_threads(text),
        _ => Vec::new(),
    };
    let long_answers = matches!(&first, Message::Text(text) if wants_long_answers(text));
    let request = match parse_start(&first) {
        Ok(request) => request,
        Err(error) => {
            let _ = sink.send(json_message(&error_frame(&error))).await;
            let _ = sink.close().await;
            return;
        }
    };

    let dry_run = request.dry_run;
    let input_rate = request.input_sample_rate;
    let agent = request.agent.as_deref().and_then(|name| session::agent_voice(&config.workspace_dir, name));
    let agent_call = agent.is_some();
    let started = match session::start(config.clone(), request, &session_id).await {
        Ok(started) => started,
        Err(error) => {
            tracing::warn!(
                session_id,
                code = error.code,
                "{LOG_PREFIX} session failed to start"
            );
            let _ = sink.send(json_message(&error_frame(&error))).await;
            let _ = sink
                .send(json_message(&ServerFrame::Closed {
                    reason: "error".into(),
                }))
                .await;
            let _ = sink.close().await;
            return;
        }
    };
    let session::StartedLiveSession {
        mut session,
        provider,
        thread_id,
        opens,
    } = started;
    tracing::info!(session_id, provider = %provider, "{LOG_PREFIX} session started");
    let sender = session.sender();
    let mut persister = TranscriptPersister::new(
        config.workspace_dir.clone(),
        thread_id.clone(),
        session_id.clone(),
        provider.clone(),
    );
    // a test call's sentences are not December's: they stay out of memory, and the night digest leaves its lines
    // out of the day's possible mistakes by this line (2026-12-02: a replay's redirects were weighed as mistakes)
    if dry_run {
        tracing::info!(session_id, "{LOG_PREFIX} a test call: tools are named, never run");
    }
    if !dry_run {
        persister = match agent {
            Some(agent) => persister.for_agent(agent.name, agent.display),
            None => persister.with_memory_log(config.clone()),
        };
    }
    let timing_on = timing::enabled_from(std::env::var(timing::TIMING_ENV).ok().as_deref());
    let mut timing = VoiceTiming::default();
    timing.set_rate(input_rate);
    let mut checks = CallChecks::for_call(agent_call);
    checks.set_long_answers(long_answers);
    // the last sound from the phone or laptop: Gemini closes a session that hears nothing ("client inactivity",
    // 2026-11-21 on the desktop app while December waited for an answer), so silence is sent in its place
    let mut last_client_audio = std::time::Instant::now();
    let mut last_keepalive = std::time::Instant::now();
    // the memory embedder unloads after 10 idle minutes (it holds ~390 MB of the 2 GB server) and takes ~3 s to load:
    // asked for at the start of a call and every few minutes during it, so a hand-off's memory recall isn't cold
    // (2026-11-22: the first hand-off of a call waited 7 s for memory, 3.2 s of it loading the embedder)
    let mut embedder_warmed: Option<std::time::Instant> = None;
    // stranger mode at a table: replies to talk that isn't for Mochi are held back (table.rs)
    let mut table = super::table::Table::default();
    // a phone step that worked needs no words (quiet.rs): its reply is held back
    let mut quiet = super::quiet::Quiet::default();
    // the voice's own "<no speech>{pause}" is neither heard nor shown (mute.rs)
    let mut mute = super::mute::Mute::default();
    let mut handing: std::collections::HashSet<String> = std::collections::HashSet::new();
    let mut notes = NoteGate::default();
    let mut status_hold = super::truth::StatusHold::default();
    let (update_tx, mut update_rx) = tokio::sync::mpsc::channel::<(String, u64)>(2);
    // a quiet moment: one thing of December's day to ask about (day.rs; what and whether is mochi-ring's)
    let mut day = super::day::DayCheck::new(std::time::Instant::now());
    let (day_tx, mut day_rx) = tokio::sync::mpsc::channel::<String>(2);
    let (status_tx, mut status_rx) = tokio::sync::mpsc::channel::<Option<String>>(2);
    let mut retell = Retelling::default();
    let mut nudges = NudgeDelay::default();
    // a hand-on nudge the voice ignored: the engine hands December's words to Mochi itself (2026-12-13)
    let mut forced = ForcedHandOn::default();
    // a phone sentence the voice did nothing with: the engine runs its command itself (voice/phrases.rs)
    let mut phrase_due: Option<std::time::Instant> = None;
    let mut said = crate::voice::phrases::Said::default();
    // the note, and what was found when the voice had already said something about it
    let (phrase_tx, mut phrase_rx) = tokio::sync::mpsc::channel::<(String, Option<String>)>(2);
    // what December points at: the voice is told once that they point, and a question about it is looked up before the voice
    // can guess ("I can't see your screen", 24 Dec 2026 18:13)
    let (mut pointing, mut point_told, mut voice_on) = (false, false, false);
    // Mochi's browser questions to December, said on the call (2026-12-13): the ring's status, every 3 seconds
    let (ask_tx, mut ask_rx) = tokio::sync::mpsc::channel::<serde_json::Value>(4);
    let _ask_poll = (!dry_run).then(|| tokio::spawn(async move {
        let token = std::env::var(crate::security::pairing::CORE_TOKEN_ENV_VAR).unwrap_or_default();
        let client = reqwest::Client::new();
        let mut every = tokio::time::interval(Duration::from_secs(3));
        loop {
            every.tick().await;
            if ask_tx.is_closed() {
                break;
            }
            let got = client.get("http://127.0.0.1:3160/browse/status").bearer_auth(&token)
                .timeout(Duration::from_secs(3)).send().await;
            if let Ok(reply) = got {
                if let Ok(status) = reply.json::<serde_json::Value>().await {
                    if ask_tx.send(status).await.is_err() {
                        break;
                    }
                }
            }
        }
    }));
    let mut ask_told = 0.0_f64;
    // something matters now and December is silent: Mochi speaks first (voice/phrases.rs OPEN_NOTE)
    let began = std::time::Instant::now();
    let mut opens_at = opens.then(|| began + Duration::from_millis(2500));
    // this chat has a session open until the function returns; answers that arrive while it has none are kept
    let _live = (!dry_run).then(|| {
        super::handoff::watch_between_sessions();
        super::handoff::LiveSession::open(&thread_id)
    });
    // an answer the last session on this chat never got to say (the call dropped in between, or it arrived
    // while the call was reconnecting)
    if !dry_run {
        if let Some(note) = unspoken_take(&thread_id, std::time::Instant::now())
            .filter(|note| !super::handoff::answer_given_before(&thread_id, note, std::time::Instant::now()))
        {
            tracing::info!(session_id, "{LOG_PREFIX} an answer the dropped call never said: passing it to this one");
            unspoken_set(&thread_id, &note, std::time::Instant::now());
            if let Some(now) = notes.offer(note, std::time::Instant::now()) {
                retell.note_sent(&now);
                let _ = sender.send_text(now).await;
            }
        }
    }
    // a long answer or a book being told, part by part, to its end (voice/reader.rs)
    let mut reader: Option<crate::voice::reader::Reader> = None;
    let (more_tx, mut more_rx) = tokio::sync::mpsc::channel::<Result<crate::voice::reader::Text, String>>(2);
    // Claude may already be working in this chat (the call was redialled or the phone passed back mid-task):
    // 2026-11-12 the new session said "I haven't started" while the fix was being built.
    if crate::web_chat::channel_web_queue_status(&thread_id)
        .await
        .is_ok_and(|status| status.value.get("active").and_then(|v| v.as_bool()) == Some(true))
    {
        checks.brain_started();
    }
    // Lets out notes that waited for December to finish talking when no model turn ends to carry them.
    let mut note_tick = tokio::time::interval(Duration::from_secs(1));
    note_tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    // Claude's answers to `mochi-ask` requests arrive as web-chat events.
    let mut chat_events = crate::web_chat::subscribe_web_channel_events();

    // why the call ended, for the log (calls that "just ended" are diagnosed from this)
    let mut ended_because = String::from("unknown");
    let mut camera_seen = false; // the first camera frame of the call is logged (call-review), the rest are not
    // how many pictures came and how big (sizes only, never the pictures): a black or blank camera sends tiny JPEGs
    // (2026-12-20 14:27: "having trouble seeing your camera" after the first frame, and nothing showed why)
    let (mut camera_frames, mut camera_min, mut camera_max) = (0u32, usize::MAX, 0usize);
    let mut camera_last: Option<std::time::Instant> = None;
    // the phone's line: pinged over this connection and timed, so a slow or lossy path shows in the log
    let mut line = super::link::Line::default();
    let mut last_ping = std::time::Instant::now();
    // December's words in the current turn (for a nudge that asks for a hand-on: handoff::with_turn_words)
    let (mut heard, mut heard_ended) = (String::new(), false);
    // who the call screen shows as having the phone
    let mut guest_shown: Option<String> = None;
    // project searches the voice gate hands to Claude itself: their start counts as a hand-on (handoff checks)
    let mut handed_searches: std::collections::HashSet<String> = std::collections::HashSet::new();
    // file reads: a shell command, but no hand-on
    let mut reads: std::collections::HashSet<String> = std::collections::HashSet::new();
    // the wait while Claude works: a short line at 15 s and at 40 s (waiting.rs)
    let mut waiting = super::waiting::Waiting::default();
    // has December finished talking: Smart Turn's verdict ends the turn sooner than Gemini's timer (turn.rs)
    let turn_url = super::turn::url().filter(|_| {
        matches!(provider.as_str(), crate::config::schema::voice_live::LIVE_PROVIDER_GEMINI
            | crate::config::schema::voice_live::LIVE_PROVIDER_GEMINI_HOSTED)
    });
    let mut turn = super::turn::Turn::new(input_rate);
    let turn_client = reqwest::Client::new();
    let (turn_tx, mut turn_rx) = tokio::sync::mpsc::channel::<(u64, Result<f32, String>, Duration)>(8);
    // "mm-hmm" while December talks (nod.rs): Smart Turn says they paused mid-thought, the phone plays a sound
    let nod_url = super::nod::url().filter(|_| {
        matches!(provider.as_str(), crate::config::schema::voice_live::LIVE_PROVIDER_GEMINI
            | crate::config::schema::voice_live::LIVE_PROVIDER_GEMINI_HOSTED)
    });
    let mut nod = super::nod::Nod::new(input_rate);
    let (nod_tx, mut nod_rx) = tokio::sync::mpsc::channel::<(u64, Result<f32, String>)>(4);
    // a word hunt ("the, um, what's it called?"): mochi-words' live words end the turn for Mochi's guess (hunt.rs)
    let mut hunt = super::hunt::Hunt::default();
    let (words_tx, mut words_rx) = tokio::sync::mpsc::channel::<String>(16);
    let mut words_audio = None;
    if let Some(addr) = super::hunt::addr().filter(|_| {
        matches!(provider.as_str(), crate::config::schema::voice_live::LIVE_PROVIDER_GEMINI
            | crate::config::schema::voice_live::LIVE_PROVIDER_GEMINI_HOSTED)
    }) {
        match super::hunt::listen(&addr, input_rate, words_tx).await {
            Ok(audio) => words_audio = Some(audio),
            Err(error) => tracing::warn!(session_id, %error, "{LOG_PREFIX} live words unavailable: no word-hunt guesses this call"),
        }
    }
    loop {
        tokio::select! {
            incoming = stream.next() => {
                let message = match incoming {
                    None | Some(Err(_)) | Some(Ok(Message::Close(_))) => {
                        ended_because = match &incoming {
                            None => "the phone's connection closed".to_string(),
                            Some(Err(error)) => format!("the phone's connection failed: {error}"),
                            Some(Ok(Message::Close(frame))) => format!(
                                "the phone closed it ({})",
                                frame.as_ref().map_or("no reason".to_string(), |f| format!("{} {}", f.code, &*f.reason))
                            ),
                            _ => "the phone".to_string(),
                        };
                        let _ = sender.close().await;
                        break;
                    }
                    Some(Ok(message)) => message,
                };
                let result = match message {
                    Message::Binary(pcm) => {
                        last_client_audio = std::time::Instant::now();
                        if timing_on {
                            timing.on_client_audio(&pcm, std::time::Instant::now());
                        }
                        if let Some(audio) = &words_audio {
                            let _ = audio.try_send(pcm.to_vec());
                        }
                        if nod_url.is_some() || words_audio.is_some() {
                            let now = std::time::Instant::now();
                            if let (Some(url), Some((id, pcm))) = (&nod_url, nod.audio(&pcm, now)) {
                                let (tx, client, url) = (nod_tx.clone(), turn_client.clone(), url.clone());
                                tokio::spawn(async move {
                                    let _ = tx.send((id, super::turn::ask(&client, &url, input_rate, pcm).await)).await;
                                });
                            }
                            if hunt.check(nod.pause(super::hunt::TALKED, now)) {
                                tracing::info!(session_id, "{LOG_PREFIX} word hunt: December paused hunting a word, Mochi guesses now");
                                nod.hush(now);
                                let _ = sender.send(ClientCommand::ActivityEnd).await;
                            }
                        }
                        if let Some(url) = &turn_url {
                            match turn.audio(&pcm, std::time::Instant::now()) {
                                Some(super::turn::Action::Ask { id, pcm }) => {
                                    let (tx, client, url) = (turn_tx.clone(), turn_client.clone(), url.clone());
                                    tokio::spawn(async move {
                                        let started = std::time::Instant::now();
                                        let p = super::turn::ask(&client, &url, input_rate, pcm).await;
                                        let _ = tx.send((id, p, started.elapsed())).await;
                                    });
                                }
                                Some(super::turn::Action::End(why)) => {
                                    tracing::info!(session_id, ?why, "{LOG_PREFIX} turn: December finished, answering now");
                                    let _ = sender.send(ClientCommand::ActivityEnd).await;
                                }
                                None => {}
                            }
                        }
                        sender.send_audio(pcm).await
                    }
                    Message::Text(text) => match serde_json::from_str::<ClientFrame>(&text) {
                        // the app's own direction to the voice: no words of December's, so no check looks at it
                        Ok(ClientFrame::Text { text }) if is_stage_direction(&text) => {
                            opens_at = None;
                            persister.save(TranscriptRole::User, &text).await;
                            sender.send_text(text).await
                        }
                        Ok(ClientFrame::GuestOver) => {
                            if crate::agent::tinyagents::middleware::guest_on().is_some() {
                                tracing::info!(session_id, "{LOG_PREFIX} December's fingerprint: the guest's turn is over");
                                crate::agent::tinyagents::middleware::guest_end();
                                reader = None;
                                let _ = nudges.drop_waiting();
                                sender.send_text(BACK_NOTE).await
                            } else {
                                Ok(())
                            }
                        }
                        Ok(ClientFrame::Text { text }) => {
                            opens_at = None;
                            persister.save(TranscriptRole::User, &text).await;
                            if crate::agent::tinyagents::middleware::guest_on().is_none() {
                                crate::voice::phrases::heard(&thread_id, &text, std::time::Instant::now());
                            }
                            // typed words count like spoken ones: the checks saw only speech, so "plan my day" typed into a call (and
                            // every practice call, which types) had no reminder behind it (25 Dec 2026)
                            if std::mem::take(&mut heard_ended) {
                                heard.clear();
                                crate::voice::spoke::new_words(&thread_id);
                            }
                            heard.push(' ');
                            heard.push_str(&text);
                            forced.december_said(&text);
                            crate::voice::spoke::work_asked(&thread_id, &heard, super::handoff::asks_browser(&heard), super::handoff::asks_plan(&heard));
                            let _ = nudges.drop_waiting();
                            let now = std::time::Instant::now();
                            if let Some(nudge) = checks.on_event(HandoffEvent::UserSaid(&text), now) {
                                nudges.hold(nudge, now);
                            }
                            sender.send_text(text).await
                        }
                        Ok(ClientFrame::Interrupt) => sender.interrupt().await,
                        Ok(ClientFrame::Point { on }) => {
                            crate::voice::phrases::point(&thread_id, on, std::time::Instant::now());
                            pointing = on;
                            Ok(())
                        }
                        Ok(ClientFrame::Table { on }) => {
                            if on != table.on {
                                tracing::info!(session_id, on, "{LOG_PREFIX} stranger mode: other voices nearby {}",
                                    if on { "(Mochi answers only what's for it)" } else { "gone (back to normal)" });
                            }
                            table.set(on);
                            Ok(())
                        }
                        Ok(ClientFrame::Stop) => {
                            ended_because = "December hung up (stop frame)".to_string();
                            let _ = sender.close().await;
                            Ok(())
                        }
                        Ok(ClientFrame::Video { mime, data }) => match super::types::camera_frame(&mime, &data) {
                            Some((mime, bytes)) => {
                                camera_frames += 1;
                                camera_min = camera_min.min(bytes.len());
                                camera_max = camera_max.max(bytes.len());
                                camera_last = Some(std::time::Instant::now());
                                if !camera_seen {
                                    camera_seen = true;
                                    tracing::info!(session_id, "{LOG_PREFIX} camera: December is showing Mochi the camera");
                                }
                                sender.send_image(mime, bytes).await
                            }
                            None => Ok(()),
                        },
                        Ok(ClientFrame::Start { .. }) | Err(_) => {
                            tracing::debug!(session_id, "{LOG_PREFIX} ignoring unexpected client frame");
                            Ok(())
                        }
                    },
                    Message::Pong(_) => {
                        if let Some(slow) = line.pong(std::time::Instant::now()) {
                            tracing::warn!(session_id, "{LOG_PREFIX} {slow}");
                        }
                        Ok(())
                    }
                    _ => Ok(()),
                };
                if result.is_err() {
                    tracing::debug!(session_id, "{LOG_PREFIX} provider session already closed");
                }
            }
            Some(words) = words_rx.recv() => {
                hunt.words(words);
                let now = std::time::Instant::now();
                if hunt.check(nod.pause(super::hunt::TALKED, now)) {
                    tracing::info!(session_id, "{LOG_PREFIX} word hunt: December paused hunting a word, Mochi guesses now");
                    nod.hush(now);
                    let _ = sender.send(ClientCommand::ActivityEnd).await;
                }
            }
            Some((id, p)) = nod_rx.recv() => {
                if let Err(error) = &p {
                    tracing::debug!(session_id, %error, "{LOG_PREFIX} listening-sound check failed: no sound");
                }
                if !hunt.hunting() && nod.verdict(id, p.ok(), std::time::Instant::now()) {
                    tracing::info!(session_id, "{LOG_PREFIX} listening sound: December paused mid-thought");
                    let _ = sink.send(json_message(&ServerFrame::Backchannel)).await;
                }
            }
            Some((id, p, took)) = turn_rx.recv() => {
                match &p {
                    Ok(p) => tracing::info!(session_id, p, took_ms = took.as_millis() as u64, nepali = turn.is_nepali(),
                        "{LOG_PREFIX} turn check: {}", if turn.is_nepali() {
                            "a Nepali turn: the old timing ends it (the verdict is only logged)"
                        } else if *p >= super::turn::SURE { "finished" } else if *p >= super::turn::FINISHED {
                            "probably finished: the old second of quiet ends it"
                        } else { "not finished: waiting for more" }),
                    Err(error) => tracing::warn!(session_id, %error, "{LOG_PREFIX} turn check failed: the old timing ends this turn"),
                }
                if let Some(super::turn::Action::End(why)) = turn.verdict(id, p.ok(), std::time::Instant::now()) {
                    tracing::info!(session_id, ?why, "{LOG_PREFIX} turn: December finished, answering now");
                    let _ = sender.send(ClientCommand::ActivityEnd).await;
                }
            }
            chat = chat_events.recv() => {
                match chat {
                    Ok(chat) => {
                        // "approve it here", written before December tapped Allow: the work has gone on since
                        let stale_ask = chat.thread_id == thread_id && chat.client_id == ASK_CLIENT && chat.event == "chat_done"
                            && super::truth::stale_ask(&thread_id, chat.full_response.as_deref().unwrap_or_default());
                        if stale_ask {
                            tracing::info!(session_id, "{LOG_PREFIX} an ask for approval December already gave: not said");
                        }
                        if chat.thread_id == thread_id && chat.client_id == ASK_CLIENT {
                            match chat.event.as_str() {
                                "inference_start" => waiting.handed(std::time::Instant::now()),
                                "text_delta" => waiting.claude_text(chat.delta.as_deref().unwrap_or_default()),
                                // another task still runs: the wait goes on
                                "chat_done" | "chat_error" if crate::web_chat::tasks::running(&thread_id) == 0 => waiting.answered(),
                                _ => {}
                            }
                        }
                        if chat.thread_id == thread_id {
                            match chat.event.as_str() {
                                "inference_start" => checks.brain_started(),
                                "chat_done" => checks.brain_finished(!stale_ask && asks_december(
                                    chat.full_response.as_deref().unwrap_or_default(),
                                )),
                                "chat_error" => checks.brain_finished(false),
                                _ => {}
                            }
                            // one of several ended: Claude is still at work in this chat
                            if matches!(chat.event.as_str(), "chat_done" | "chat_error") && crate::web_chat::tasks::running(&thread_id) > 0 {
                                checks.brain_started();
                            }
                        }
                        let mut note = if stale_ask { None } else { claude_reply_note(&chat, &thread_id) };
                        // more than one task runs: the voice is told which one this is
                        let still = crate::web_chat::tasks::running(&thread_id);
                        if still > 0 && matches!(chat.event.as_str(), "chat_done" | "chat_error") {
                            if let Some(title) = crate::web_chat::tasks::title(&chat.request_id) {
                                note = note.map(|n| super::truth::which_task(&n, &title, still));
                            }
                        }
                        if chat.thread_id == thread_id && chat.client_id == ASK_CLIENT && chat.event == "chat_error"
                            && chat.error_type.as_deref() == Some("cancelled")
                            && checks.stopped_for_correction(std::time::Instant::now())
                        {
                            note = None;
                            tracing::info!(session_id, "{LOG_PREFIX} the request December corrected was stopped: nothing said about it");
                        }
                        let mut whole = false;
                        if chat.thread_id == thread_id && chat.client_id == ASK_CLIENT
                            && matches!(chat.event.as_str(), "chat_done" | "chat_error")
                        {
                            let full = checks.wants_full_answer(std::time::Instant::now()) || crate::web_chat::tasks::whole(&chat.request_id);
                            whole = full && chat.event == "chat_done" && note.as_deref().is_some_and(is_answer_note);
                        }
                        if chat.thread_id == thread_id && matches!(chat.event.as_str(), "chat_done" | "chat_error")
                            && chat.error_type.as_deref() != Some("cancelled")
                        {
                            if let Some((_, who)) = crate::web_chat::tasks::agent(&chat.request_id) {
                                note = note.map(|n| super::truth::from_agent(&n, &who, chat.event == "chat_error"));
                            }
                        }
                        // what December typed goes to the voice too, so it can talk about it
                        if note.as_deref() == Some(TYPED_NOTE) {
                            let typed = crate::threads::store::blocking::get_messages(config.workspace_dir.clone(), thread_id.clone())
                                .await
                                .ok()
                                .and_then(|messages| {
                                    messages.into_iter().rev().find(|m| m.sender == "user" && !m.content.trim().is_empty())
                                })
                                .map(|m| m.content);
                            if let Some(typed) = typed {
                                note = Some(typed_text_note(&typed));
                            }
                        }
                        let note = note.or_else(|| {
                            let note = earlier_reply_note(&chat, &earlier);
                            if note.is_some() {
                                checks.answer_passed();
                                tracing::info!(session_id, "{LOG_PREFIX} an answer from earlier in this call arrived (another speaker's chat)");
                            }
                            note
                        });
                        let note = note.filter(|note| {
                            let twice = super::handoff::answer_given_before(&thread_id, note, std::time::Instant::now());
                            if twice {
                                tracing::info!(session_id, "{LOG_PREFIX} the same answer was just passed to the call: not said twice");
                            }
                            !twice
                        });
                        let answer = chat.full_response.as_deref().unwrap_or_default();
                        let guest = crate::agent::tinyagents::middleware::guest_on().is_some();
                        let mine = chat.thread_id == thread_id && chat.client_id == ASK_CLIENT && chat.event == "chat_done"
                            && note.as_deref().is_some_and(is_answer_note);
                        let agents = mine && !whole && (agent_call || crate::web_chat::tasks::agent(&chat.request_id).is_some());
                        let first = if agents {
                            let who = crate::web_chat::tasks::agent(&chat.request_id).map(|(_, who)| who);
                            crate::voice::reader::Reader::first_part(&super::handoff::without_labels(super::handoff::from_in_short(answer.trim())), who, std::time::Instant::now())
                        } else {
                            None
                        };
                        if mine && guest && in_steps(answer) {
                            tracing::info!(session_id, "{LOG_PREFIX} the guest's how-to is ready: one step at a time");
                            let _ = sender.send_text(STEPS_NOTE).await;
                        } else if first.is_some() {
                            reader = first;
                            tracing::info!(session_id, "{LOG_PREFIX} an agent's answer: the server has its first part told as it is");
                        } else if whole && note.is_some() {
                            let now = std::time::Instant::now();
                            let who = crate::web_chat::tasks::agent(&chat.request_id).map(|(_, who)| who);
                            reader = crate::voice::reader::Reader::new(&super::handoff::whole_answer(chat.full_response.as_deref().unwrap_or_default()), who, now);
                            tracing::info!(session_id, "{LOG_PREFIX} December wants all of it: the server tells the answer part by part");
                        } else if let Some(note) = note {
                            tracing::info!(session_id, "{LOG_PREFIX} Claude's answer arrived: passing it to the call");
                            unspoken_set(&thread_id, &note, std::time::Instant::now());
                            if let Some(now) = notes.offer(note, std::time::Instant::now()) {
                                retell.note_sent(&now);
                                let _ = sender.send_text(now).await;
                            }
                        }
                    }
                    // Lagged: a burst of other chats' events went past. The bus is a
                    // process-wide static, so it never closes.
                    Err(_) => {}
                }
            }
            Some(more) = more_rx.recv() => {
                match (more, reader.as_mut()) {
                    (Ok(more), Some(reader)) => reader.follow(more, std::time::Instant::now()),
                    (Err(_), _) => tracing::warn!(session_id, "{LOG_PREFIX} the next part of the book didn't come"),
                    _ => {}
                }
            }
            Some((found, secs)) = update_rx.recv() => {
                let now = std::time::Instant::now();
                if waiting.is_waiting() && notes.idle(now) {
                    tracing::info!(session_id, secs, "{LOG_PREFIX} a long job: the call hears what it is doing");
                    let note = super::waiting::long_job_note(&super::handoff::strip_phone_numbers(&found), secs);
                    let _ = sender.send_text(note).await;
                }
            }
            Some(question) = day_rx.recv() => {
                // somebody spoke while it was looked up: it isn't asked, and stays for the next quiet moment
                if day.quiet(std::time::Instant::now()) && !voice_on {
                    tracing::info!(session_id, "{LOG_PREFIX} a quiet moment: the voice may ask about December's day");
                    day.busy();
                    let _ = sender.send_text(super::handoff::strip_phone_numbers(&question)).await;
                    tokio::spawn(crate::voice::phrases::run("mochi-now asked"));
                }
            }
            Some((note, found)) = phrase_rx.recv() => {
                if status_hold.on() {
                    let _ = status_hold.checked(std::time::Instant::now());   // the guess was held back: this is the one answer
                    let _ = sender.send_text(note).await;
                } else if found.is_some_and(|found| crate::voice::phrases::already_said(&found, &said.words())) {
                    tracing::info!(session_id, "{LOG_PREFIX} looked up, and the voice had said it already: not said twice");
                } else {
                    let _ = sender.send_text(note).await;
                }
            }
            Some(result) = status_rx.recv() => {
                let now = std::time::Instant::now();
                match result {
                    Some(result) => if status_hold.checked(now) {
                        tracing::info!(session_id, "{LOG_PREFIX} December asked how it's going: answered from a check, the guess was held back");
                        let _ = sender.send_text(super::truth::status_note(&super::handoff::strip_phone_numbers(&result))).await;
                    },
                    None => status_hold.failed(),
                }
            }
            Some(status) = ask_rx.recv() => {
                if let Some((note, at)) = browser_ask_note(&status, ask_told) {
                    ask_told = at;
                    tracing::info!(session_id, "{LOG_PREFIX} Mochi asked December in the browser: the call is told");
                    let _ = sender.send_text(note).await;
                }
            }
            _ = note_tick.tick() => {
                let now = std::time::Instant::now();
                if now.duration_since(last_ping) >= super::link::EVERY {
                    last_ping = now;
                    if let Some(missed) = line.ping(now) {
                        tracing::warn!(session_id, "{LOG_PREFIX} {missed}");
                    }
                    let _ = sink.send(Message::Ping(Default::default())).await;
                }
                if !dry_run && embedder_warmed.map_or(true, |at| now.duration_since(at) > super::embedder::WARM_EVERY) {
                    embedder_warmed = Some(now);
                    tokio::spawn(super::embedder::warm());
                }
                if now.duration_since(last_client_audio) > Duration::from_secs(15)
                    && now.duration_since(last_keepalive) > Duration::from_secs(10)
                {
                    if last_keepalive <= last_client_audio {
                        tracing::info!(session_id, "{LOG_PREFIX} no sound from the phone or laptop for 15 s: sending silence so the line stays open");
                    }
                    last_keepalive = now;
                    let silence = vec![0u8; (input_rate as usize / 10) * 2]; // 100 ms of PCM16 mono
                    let _ = sender.send_audio(silence).await;
                }
                status_hold.tick(now);
                let guest_now = crate::agent::tinyagents::middleware::guest_on();
                if guest_now != guest_shown {
                    let _ = sink.send(json_message(&ServerFrame::Guest { name: guest_now.clone() })).await;
                    guest_shown = guest_now;
                }
                // the task list knows what runs, whether or not a "started" event came
                if !dry_run {
                    if !checks.brain_busy() && crate::web_chat::tasks::running(&thread_id) > 0 {
                        checks.brain_started();
                    }
                    waiting.work_runs(crate::web_chat::tasks::running_for(&thread_id, ASK_CLIENT) > 0, now);
                }
                if !dry_run && super::truth::take_approval(&thread_id) {
                    tracing::info!(session_id, "{LOG_PREFIX} December approved on the phone: the call is told");
                    notes.approved();
                    if let Some(now) = notes.offer(super::handoff::APPROVED_NOTE.to_string(), now) {
                        mute.expect_silence(std::time::Instant::now());
                        let _ = sender.send_text(now).await;
                    }
                }
                if opens_at.is_some_and(|at| now >= at) {
                    opens_at = None;
                    tracing::info!(session_id, "{LOG_PREFIX} December is silent and something matters: Mochi speaks first");
                    let _ = sender.send_text(crate::voice::phrases::OPEN_NOTE.to_string()).await;
                }
                if pointing && !point_told && !voice_on && notes.idle(now) && !timing.words_coming(now)
                    && !table.on && crate::agent::tinyagents::middleware::guest_on().is_none()
                {
                    point_told = true;
                    tracing::info!(session_id, "{LOG_PREFIX} December points at something on the page: the voice knows that they do");
                    let _ = sender.send(ClientCommand::Context(crate::voice::phrases::POINT_NOTE.to_string())).await;
                }
                if phrase_due.is_some() && said.speaking()
                    && crate::voice::phrases::waiting(&thread_id).is_some_and(|c| crate::voice::phrases::answers(&c))
                {
                    phrase_due = None; // it is answering: looked at when the turn is over
                }
                if phrase_due.is_some_and(|at| std::time::Instant::now() >= at) && !timing.words_coming(std::time::Instant::now()) {
                    phrase_due = None;
                    if let Some(command) = crate::voice::phrases::take(&thread_id, std::time::Instant::now()) {
                        let _ = nudges.drop_waiting();
                        tracing::info!(session_id, "{LOG_PREFIX} the voice ran nothing for a sentence that is a command: the server runs it");
                        crate::voice::phrases::ran(&thread_id, &command, std::time::Instant::now());
                        checks.tool_call("shell", &command, std::time::Instant::now());
                        if dry_run {
                            tracing::info!(session_id, "{LOG_PREFIX} test call, not run: shell {}", serde_json::json!({ "command": command }));
                            let _ = sender.send_text(crate::voice::phrases::note(&command, Ok("(a test call: not looked up)"))).await;
                        } else {
                            crate::voice::words_log::write(&format!("[voice-live] tool shell: {command} (run by the server)"));
                            let tx = phrase_tx.clone();
                            tokio::spawn(async move {
                                let ran = crate::voice::phrases::run(&command).await;
                                let note = crate::voice::phrases::note(&command, ran.as_deref().map_err(String::as_str));
                                let found = ran.ok().filter(|_| crate::voice::phrases::answers(&command));
                                let _ = tx.send((note, found)).await;
                            });
                        }
                    }
                }
                if let Some(nudge) = nudges.due(std::time::Instant::now(), timing.words_coming(std::time::Instant::now()))
                    // a guest's steps come one at a time: "all of it" isn't wanted in one go
                    .filter(|nudge| *nudge != FULL_NUDGE || crate::agent::tinyagents::middleware::guest_on().is_none())
                    .filter(|nudge| !forced.now(nudge, &heard, std::time::Instant::now()))
                {
                    if nudge == NUDGE {
                        tracing::info!(session_id, "{LOG_PREFIX} said it's on it without a handoff call: nudging");
                    } else {
                        tracing::info!(session_id, kind = nudge_kind(nudge), "{LOG_PREFIX} a turn that needed a check or command ran none: nudging");
                    }
                    let _ = sender.send_text(super::handoff::with_turn_words(nudge, &heard)).await;
                    forced.nudged(nudge, &heard, std::time::Instant::now());
                }
                if let Some(words) = forced.due(std::time::Instant::now()) {
                    tracing::info!(session_id, "{LOG_PREFIX} the voice handed nothing on: the server handed the request to Mochi itself");
                    crate::voice::words_log::write(&format!("[voice-live] tool shell: mochi-ask \"{}\" (handed on by the server)",
                        words.chars().take(300).collect::<String>()));
                    checks.tool_call("shell", "mochi-ask", std::time::Instant::now());
                    let safe = !thread_id.is_empty() && thread_id.chars().all(|c| c.is_ascii_alphanumeric() || c == '-');
                    if dry_run || !safe {
                        tracing::info!(session_id, "{LOG_PREFIX} test call, not run: shell mochi-ask (handed on by the server)");
                    } else {
                        let (thread, words) = (thread_id.clone(), words.clone());
                        tokio::spawn(async move {
                            let ran = tokio::time::timeout(Duration::from_secs(60), tokio::process::Command::new("mochi-ask")
                                .arg("--thread").arg(&thread).arg(&words).kill_on_drop(true).output()).await;
                            if !matches!(ran, Ok(Ok(ref out)) if out.status.success()) {
                                tracing::warn!("{LOG_PREFIX} the server's own hand-on failed");
                            }
                        });
                    }
                    let _ = sender.send_text(forced_note(&words)).await;
                }
                if let Some(waited) = notes.tick(std::time::Instant::now()) {
                    if let Some(reader) = reader.as_mut() { reader.aside(); }
                    retell.note_sent(&waited);
                    let _ = sender.send_text(waited).await;
                }
                if let Some(asked) = crate::voice::reader::asked(&thread_id, now) {
                    match reader.as_mut().filter(|r| !asked.from_start && !r.done()) {
                        Some(reader) => reader.go_on(now),
                        None => reader = crate::voice::reader::Reader::of(asked, now),
                    }
                }
                if let Some(command) = reader.as_mut().and_then(|r| r.take_next()) {
                    let tx = more_tx.clone();
                    tokio::spawn(async move {
                        let more = crate::voice::phrases::run(&command).await
                            .and_then(|out| crate::voice::reader::from_result(&command, &out).ok_or(out));
                        let _ = tx.send(more).await;
                    });
                }
                let quiet_now = !voice_on && notes.idle(now) && !timing.words_coming(now) && !status_hold.on() && !table.hush
                    && crate::agent::tinyagents::middleware::guest_on().is_none();
                let nothing_on = quiet_now && !agent_call && !dry_run && opens_at.is_none() && phrase_due.is_none() && !waiting.is_waiting()
                    && !checks.brain_busy() && !reader.as_ref().is_some_and(|r| r.telling());
                if day.due(now, nothing_on) {
                    let tx = day_tx.clone();
                    tokio::spawn(async move {
                        if let Some(question) = crate::voice::phrases::run("mochi-now check").await.ok().filter(|q| !q.is_empty()) {
                            let _ = tx.send(question).await;
                        }
                    });
                }
                if let Some(part) = reader.as_mut().and_then(|r| r.due(now, quiet_now)) {
                    tracing::info!(session_id, chars = part.len(), "{LOG_PREFIX} telling it: the next part");
                    checks.answer_passed();
                    retell.note_sent(&part);
                    let _ = sender.send_text(part).await;
                } else if notes.idle(now) && !reader.as_ref().is_some_and(|r| r.telling()) {
                    if let Some(line) = waiting.due(now) {
                        tracing::info!(session_id, "{LOG_PREFIX} Claude is still working: a line to fill the wait");
                        let _ = sender.send_text(line).await;
                    } else if let Some(secs) = waiting.update_due(now).filter(|_| !dry_run) {
                        // a long job: what it is really doing, looked up, not guessed
                        let (thread, tx) = (thread_id.clone(), update_tx.clone());
                        tokio::spawn(async move {
                            if let Some(found) = look_up_status(&thread).await {
                                let _ = tx.send((found, secs)).await;
                            }
                        });
                    }
                }
            }
            event = session.recv() => {
                let Some(event) = event else {
                    if ended_because == "unknown" {
                        ended_because = "the voice provider's session stream ended".to_string();
                    }
                    break;
                };
                let closing = matches!(event, LiveAgentEvent::Live(LiveEvent::Closed(_)));
                if let LiveAgentEvent::Live(LiveEvent::Closed(why)) = &event {
                    if ended_because == "unknown" {
                        ended_because = format!("the voice provider closed it: {why:?}");
                    }
                }
                if timing_on {
                    let step = match &event {
                        LiveAgentEvent::ToolStarted { call_id, .. } => {
                            Some(TimingEvent::ToolStarted { call_id: call_id.as_str() })
                        }
                        LiveAgentEvent::ToolFinished { call_id, name, .. } => Some(
                            TimingEvent::ToolFinished { call_id: call_id.as_str(), name: name.as_str() },
                        ),
                        LiveAgentEvent::Live(LiveEvent::InputTranscript { .. }) => {
                            Some(TimingEvent::UserTranscript)
                        }
                        LiveAgentEvent::Live(LiveEvent::Audio(_)) => Some(TimingEvent::AgentAudio),
                        LiveAgentEvent::Live(LiveEvent::Interrupted) => Some(TimingEvent::Interrupted),
                        _ => None,
                    };
                    if let Some(record) = step.and_then(|s| timing.on_event(s, std::time::Instant::now())) {
                        tracing::info!(session_id, ?record, "{LOG_PREFIX} timing");
                    }
                    let done = match &event {
                        LiveAgentEvent::Live(LiveEvent::TurnComplete { .. }) => Some(false),
                        LiveAgentEvent::Live(LiveEvent::Interrupted) => Some(true),
                        _ => None,
                    };
                    if let Some(record) = done.and_then(|i| timing.reply_done(i, std::time::Instant::now())) {
                        tracing::info!(session_id, ?record, "{LOG_PREFIX} timing");
                    }
                }
                match &event {
                    LiveAgentEvent::Live(LiveEvent::Audio(_)) => voice_on = true,
                    LiveAgentEvent::Live(LiveEvent::TurnComplete { .. } | LiveEvent::Interrupted) => voice_on = false,
                    _ => {}
                }
                match &event {
                    LiveAgentEvent::Live(LiveEvent::Audio(_) | LiveEvent::ToolCall(_)) => {
                        turn.agent_audio();
                        nod.agent_audio();
                    }
                    LiveAgentEvent::Live(LiveEvent::InputTranscript { text, .. }) => turn.heard(text),
                    LiveAgentEvent::Live(LiveEvent::TurnComplete { .. } | LiveEvent::Interrupted) => {
                        turn.agent_done();
                        nod.agent_done();
                    }
                    _ => {}
                }
                let mut told_next = false;
                if let Some(reader) = reader.as_mut() {
                    let now = std::time::Instant::now();
                    match &event {
                        LiveAgentEvent::Live(LiveEvent::OutputTranscript { text, is_final }) if super::persist::is_speech(text) => reader.mochi(text, *is_final),
                        LiveAgentEvent::Live(LiveEvent::InputTranscript { text, is_final }) if !table.hush => reader.december(text, *is_final, now),
                        LiveAgentEvent::Live(LiveEvent::TurnComplete { .. }) => reader.turn_over(true, now),
                        LiveAgentEvent::Live(LiveEvent::Interrupted) => reader.turn_over(false, now),
                        _ => {}
                    }
                }
                match &event {
                    LiveAgentEvent::Live(LiveEvent::Audio(_)) => {
                        notes.agent_audio();
                        retell.agent_spoke();
                        waiting.sound(std::time::Instant::now());
                    }
                    LiveAgentEvent::Live(LiveEvent::InputTranscript { is_final, .. }) => {
                        notes.heard(std::time::Instant::now());
                        day.heard(std::time::Instant::now());
                        waiting.sound(std::time::Instant::now());
                        if *is_final {
                            retell.user_spoke();
                        }
                    }
                    LiveAgentEvent::Live(LiveEvent::Interrupted) => {
                        if retell.skips_agent_line() {
                            unspoken_clear(&thread_id); // December cut the answer off: heard enough
                        }
                        notes.interrupted(std::time::Instant::now())
                    }
                    // after the model's turn; while December is still talking the notes keep waiting
                    LiveAgentEvent::Live(LiveEvent::TurnComplete { .. }) => {
                        if retell.skips_agent_line() {
                            unspoken_clear(&thread_id); // the answer was said
                        }
                        retell.turn_over();
                        if let Some(waited) = notes.turn_over(std::time::Instant::now()) {
                            if let Some(reader) = reader.as_mut() { reader.aside(); }
                            retell.note_sent(&waited);
                            let _ = sender.send_text(waited).await;
                        } else if let Some(part) = reader.as_mut().and_then(|r| r.due(std::time::Instant::now(),
                            !status_hold.on() && !table.hush && crate::agent::tinyagents::middleware::guest_on().is_none()
                                && notes.idle(std::time::Instant::now()) && !timing.words_coming(std::time::Instant::now())))
                        {
                            tracing::info!(session_id, chars = part.len(), "{LOG_PREFIX} telling it: the next part");
                            told_next = true;
                            retell.note_sent(&part);
                            let _ = sender.send_text(part).await;
                        }
                    }
                    _ => {}
                }
                // the newest handle to resume this call with if the connection drops (Gemini's ~10-minute cap)
                if let LiveAgentEvent::Live(LiveEvent::ResumptionHandle { handle, .. }) = &event {
                    if !dry_run {
                        resume_handle_set(&thread_id, handle);
                    }
                }
                if let LiveAgentEvent::Live(LiveEvent::GoAway { time_left_ms, .. }) = &event {
                    tracing::info!(session_id, ?time_left_ms, "{LOG_PREFIX} the provider will close this connection soon");
                }
                if let LiveAgentEvent::Live(LiveEvent::ToolCall(call)) = &event {
                    // a helper called as a tool of its own runs in the shell: the checks count it as that
                    let meant = crate::voice::phrases::waiting(&thread_id)
                        .or_else(|| crate::agent::tinyagents::middleware::meant_command(&call.name, &call.args));
                    let args = meant.as_ref().map_or_else(|| call.args.clone(), |c| serde_json::json!({ "command": c }));
                    let name = if meant.is_some() { "shell" } else { call.name.as_str() };
                    let command = args.get("command").and_then(serde_json::Value::as_str).unwrap_or_default();
                    let query = call.args.get("query").and_then(serde_json::Value::as_str).unwrap_or_default();
                    // a project search: the voice gate hands it to Claude itself (voice_shell), so it is a hand-on
                    if command.trim_start().starts_with("mochi-books read") {
                        handing.insert(call.call_id.clone()); // the server reads it: the voice has nothing to say now
                    }
                    if command.trim_start().starts_with("mochi-ask") {
                        handing.insert(call.call_id.clone());
                        forced.handed();
                        status_hold.voice_checks();
                        if !command.trim_start().starts_with("mochi-ask --") {
                            let _ = crate::voice::spoke::browser_take(&thread_id); // handed on by the voice: the gate won't again
                            let _ = crate::voice::spoke::agent_take(&thread_id);
                        }
                    }
                    let wrong = crate::agent::tinyagents::middleware::wrong_for_browser(name, command);
                    if name == "shell" && !wrong {
                        forced.ran(command);
                    }
                    if name == "shell" && (wrong || nudges.plan_waits_through(command)) {
                        reads.insert(call.call_id.clone());
                    }
                    // the gate hands these on itself (voice_shell)
                    if (crate::voice::spoke::agent_open(&thread_id) && crate::agent::tinyagents::middleware::wrong_for_agent(name, command))
                        || (wrong && crate::voice::spoke::browser_open(&thread_id))
                        || (crate::voice::spoke::plan_open(&thread_id) && crate::agent::tinyagents::middleware::wrong_for_plan(name, command))
                        || (name.contains("web_search") && crate::agent::tinyagents::middleware::finds_a_project(query))
                    {
                        forced.handed();
                        handed_searches.insert(call.call_id.clone());
                        checks.tool_call("shell", "mochi-ask", std::time::Instant::now());
                    } else {
                        checks.tool_call(name, command, std::time::Instant::now());
                    }
                    quiet.tool_call(&call.call_id, name, command);
                    if reads_phone(name, &args) {
                        persister.mark_private(); // December's phone data stays out of memory
                    }
                }
                match &event {
                    LiveAgentEvent::ToolFinished { call_id, is_error, .. } => {
                        // handed on: often told to say nothing now, so what it sounds waits for its words
                        if handing.remove(call_id) && !*is_error {
                            mute.expect_silence(std::time::Instant::now());
                        }
                        if quiet.tool_finished(call_id, *is_error) {
                            tracing::info!(session_id, "{LOG_PREFIX} a phone step worked: its spoken reply is held back");
                        }
                    }
                    LiveAgentEvent::Live(LiveEvent::InputTranscript { .. } | LiveEvent::TurnComplete { .. }) => quiet.end(),
                    _ => {}
                }
                match &event {
                    LiveAgentEvent::Live(LiveEvent::InputTranscript { text, is_final: false }) if !text.trim().is_empty() => said.december(),
                    LiveAgentEvent::Live(LiveEvent::OutputTranscript { text, is_final }) if super::persist::is_speech(text) => said.mochi(text, *is_final),
                    LiveAgentEvent::Live(LiveEvent::TurnComplete { .. } | LiveEvent::Interrupted) => said.turn_over(),
                    _ => {}
                }
                // a sentence that is a phone command: not with a guest on the phone, nor from the others at a table
                if let LiveAgentEvent::Live(LiveEvent::InputTranscript { text, is_final: false }) = &event {
                    if !table.on && crate::agent::tinyagents::middleware::guest_on().is_none() {
                        crate::voice::phrases::heard(&thread_id, text, std::time::Instant::now());
                        phrase_due = None; // still speaking
                    }
                }
                // a question about what they point at, and the voice speaks without having looked: its guess is held back and the
                // server looks now, not after it has said it can't see
                if voice_on && matches!(&event, LiveAgentEvent::Live(LiveEvent::Audio(_) | LiveEvent::InputTranscript { .. }))
                    && crate::voice::phrases::waiting(&thread_id).as_deref() == Some(crate::voice::phrases::THIS)
                    && crate::voice::phrases::take(&thread_id, std::time::Instant::now()).is_some()
                {
                    let now = std::time::Instant::now();
                    phrase_due = None;
                    let _ = nudges.drop_waiting();
                    let _ = status_hold.start(true, true, now);
                    let _ = sink.send(json_message(&ServerFrame::Interrupted)).await;
                    tracing::info!(session_id, "{LOG_PREFIX} December asks about what they point at: looked up now, the guess is held back");
                    crate::voice::phrases::ran(&thread_id, crate::voice::phrases::THIS, now);
                    checks.tool_call("shell", crate::voice::phrases::THIS, now);
                    if dry_run {
                        tracing::info!(session_id, "{LOG_PREFIX} test call, not run: shell {}", serde_json::json!({ "command": crate::voice::phrases::THIS }));
                    } else {
                        crate::voice::words_log::write(&format!("[voice-live] tool shell: {} (run by the server)", crate::voice::phrases::THIS));
                    }
                    let tx = phrase_tx.clone();
                    tokio::spawn(async move {
                        let command = crate::voice::phrases::THIS;
                        let ran = if dry_run { Ok("(a test call: not looked up)".to_string()) } else { crate::voice::phrases::run(command).await };
                        let _ = tx.send((crate::voice::phrases::note(command, ran.as_deref().map_err(String::as_str)), None)).await;
                    });
                }
                if matches!(&event, LiveAgentEvent::Live(LiveEvent::InputTranscript { text, .. } | LiveEvent::OutputTranscript { text, .. }) if !text.trim().is_empty()) {
                    opens_at = None;
                }
                // what the voice said since December's last words: a hand-on then doesn't ask for a second line
                match &event {
                    LiveAgentEvent::Live(LiveEvent::InputTranscript { text, .. }) if !text.trim().is_empty() => {
                        crate::voice::spoke::reset(&thread_id)
                    }
                    LiveAgentEvent::Live(LiveEvent::OutputTranscript { text, .. }) if super::persist::is_speech(text) => {
                        crate::voice::spoke::mark(&thread_id)
                    }
                    _ => {}
                }
                // each transcript holds all of the turn's words so far; the final one comes after the voice has answered
                if let LiveAgentEvent::Live(LiveEvent::InputTranscript { text, is_final: false }) = &event {
                    if !dry_run && crate::voice::phrases::waiting(&thread_id).is_none() && status_hold.start(super::handoff::asks_status(text), checks.brain_busy(), std::time::Instant::now()) {
                        let (thread, tx) = (thread_id.clone(), status_tx.clone());
                        tokio::spawn(async move {
                            let _ = tx.send(look_up_status(&thread).await).await;
                        });
                    }
                    if super::handoff::asks_new(text) {
                        let older = notes.new_request();
                        if older > 0 {
                            tracing::info!(session_id, older, "{LOG_PREFIX} December asked for something new: waiting answers become one line");
                        }
                    }
                }
                if let LiveAgentEvent::Live(LiveEvent::OutputTranscript { text, .. }) = &event {
                    // most of it was said: a reconnect doesn't say it again
                    if retell.skips_agent_line() && text.chars().count() >= 80 {
                        unspoken_clear(&thread_id);
                    }
                }
                if let LiveAgentEvent::Live(LiveEvent::InputTranscript { text, is_final }) = &event {
                    if let Some(hush) = table.user_said(text, *is_final, std::time::Instant::now()) {
                        tracing::info!(session_id, hush, "{LOG_PREFIX} {}", if hush {
                            "table talk, not for Mochi: its reply is held back"
                        } else {
                            "December is talking to Mochi again"
                        });
                    }
                }
                let read = matches!(&event, LiveAgentEvent::ToolStarted { call_id, .. }
                    if reads.remove(call_id.as_str()) && !handed_searches.contains(call_id.as_str()));
                let handoff_step = match &event {
                    LiveAgentEvent::ToolStarted { call_id, .. } if handed_searches.remove(call_id.as_str()) => {
                        Some(HandoffEvent::ToolStarted("shell"))
                    }
                    LiveAgentEvent::ToolStarted { name, .. } => Some(HandoffEvent::ToolStarted(name.as_str())),
                    // a noise written down as Japanese isn't December: it reaches no check and no request
                    LiveAgentEvent::Live(LiveEvent::InputTranscript { text, is_final: true }) if is_noise(text) => {
                        tracing::info!(session_id, "{LOG_PREFIX} a noise, not speech: left out");
                        None
                    }
                    LiveAgentEvent::Live(LiveEvent::InputTranscript { text, is_final: true }) => {
                        Some(HandoffEvent::UserSaid(text.as_str()))
                    }
                    LiveAgentEvent::Live(LiveEvent::OutputTranscript { text, is_final: true }) => {
                        Some(HandoffEvent::AgentSaid(text.as_str()))
                    }
                    LiveAgentEvent::Live(LiveEvent::TurnComplete { .. }) => Some(HandoffEvent::TurnComplete),
                    _ => None,
                };
                match &handoff_step {
                    Some(HandoffEvent::UserSaid(text)) => {
                        if std::mem::take(&mut heard_ended) {
                            heard.clear();
                            crate::voice::spoke::new_words(&thread_id);
                        }
                        heard.push(' ');
                        heard.push_str(text);
                        forced.december_said(text);
                        crate::voice::spoke::work_asked(&thread_id, &heard, super::handoff::asks_browser(&heard), super::handoff::asks_plan(&heard));
                        if !table.on && crate::agent::tinyagents::middleware::guest_on().is_none() {
                            let now = std::time::Instant::now();
                            crate::voice::phrases::heard_final(&thread_id, &heard, now);
                            phrase_due = crate::voice::phrases::waiting(&thread_id).map(|_| now + Duration::from_millis(1500));
                        }
                    }
                    Some(HandoffEvent::TurnComplete) => {
                        heard_ended = true;
                        crate::voice::spoke::turn_over(&thread_id);
                        if crate::voice::phrases::waiting(&thread_id).is_some() {
                            phrase_due = Some(std::time::Instant::now() + Duration::from_millis(1500));
                        }
                    }
                    _ => {}
                }
                if let Some(step) = handoff_step {
                    // a tool started or December spoke: the nudge that waited was for a turn that wasn't over
                    let dropped = match step {
                        HandoffEvent::ToolStarted(name) => nudges.tool_started(if read { "read" } else { name }),
                        HandoffEvent::UserSaid(_) => nudges.drop_waiting(),
                        _ => None,
                    };
                    {
                        if let Some(dropped) = dropped {
                            tracing::info!(session_id, kind = nudge_kind(dropped), "{LOG_PREFIX} a nudge was not needed (a tool started or December spoke): dropped");
                        }
                    }
                    if let Some(nudge) = checks.on_event(step, std::time::Instant::now()) {
                        let now = std::time::Instant::now();
                        if status_hold.on() || (nudge == super::handoff::STATUS_NUDGE && status_hold.covers(now)) {
                            tracing::info!(session_id, kind = nudge_kind(nudge), "{LOG_PREFIX} no nudge: the server checked the status itself");
                        } else {
                            nudges.hold(nudge, now);
                        }
                    }
                }
                if told_next {
                    checks.answer_passed();
                }
                let turn_end = match &event {
                    LiveAgentEvent::Live(LiveEvent::TurnComplete { .. }) => Some(true),
                    LiveAgentEvent::Live(LiveEvent::Interrupted) => Some(false),
                    _ => None,
                };
                if let LiveAgentEvent::Live(LiveEvent::OutputTranscript { text, .. }) = &event {
                    let verdict = mute.transcript(text);
                    if verdict.clear {
                        tracing::info!(session_id, "{LOG_PREFIX} the voice's silence marker: its sound is cut");
                        let _ = sink.send(json_message(&ServerFrame::Interrupted)).await;
                    }
                    if !(table.hush || quiet.on || status_hold.on()) {
                        for pcm in verdict.release {
                            let _ = sink.send(Message::Binary(pcm)).await;
                        }
                    }
                }
                for outbound in map_event(event, &session_id, &provider, &thread_id) {
                    if mute.dropping() && matches!(&outbound, Outbound::Json(ServerFrame::Transcript { role: TranscriptRole::Agent, .. })
                        | Outbound::Persist(TranscriptRole::Agent, _))
                    {
                        continue;
                    }
                    // a reply to table talk: neither heard on the phone nor kept in the chat
                    if (table.hush || quiet.on || status_hold.on()) && matches!(&outbound, Outbound::Audio(_)
                        | Outbound::Json(ServerFrame::Transcript { role: TranscriptRole::Agent, .. })
                        | Outbound::Persist(TranscriptRole::Agent, _))
                    {
                        continue;
                    }
                    if matches!(&outbound, Outbound::Audio(_)) {
                        table.mochi_spoke(std::time::Instant::now());
                    }
                    let sent = match outbound {
                        Outbound::Json(frame) => sink.send(json_message(&frame)).await,
                        Outbound::Audio(pcm) => {
                            let mut sent = Ok(());
                            for pcm in mute.audio(pcm, std::time::Instant::now()) {
                                sent = sink.send(Message::Binary(pcm)).await;
                            }
                            sent
                        }
                        // a retelling of Claude's answer: the answer itself is in the chat already
                        // logged (its words in the vault's call-words.log), so "I got two replies" can be checked later
                        Outbound::Persist(TranscriptRole::Agent, text) if retell.skips_agent_line() => {
                            let said: String = text.chars().take(160).collect();
                            tracing::info!(session_id, chars = text.chars().count(), "{LOG_PREFIX} said, retelling an answer {}",
                                crate::voice::words_log::IN_THE_VAULT);
                            crate::voice::words_log::write(&format!(
                                "{LOG_PREFIX} said, retelling an answer session_id=\"{session_id}\" chars={} said={said:?}",
                                text.chars().count()));
                            Ok(())
                        }
                        Outbound::Persist(TranscriptRole::User, text) if is_noise(&text) => Ok(()),
                        Outbound::Persist(role, text) => {
                            persister.save(role, &text).await;
                            Ok(())
                        }
                    };
                    if sent.is_err() {
                        tracing::debug!(session_id, "{LOG_PREFIX} client went away");
                        if ended_because == "unknown" {
                            ended_because = "sending to the phone failed (it went away)".to_string();
                        }
                        let _ = sender.close().await;
                    }
                }
                if let Some(complete) = turn_end {
                    mute.end();
                    status_hold.turn_over(complete);
                }
                if closing {
                    break;
                }
            }
        }
    }
    tracing::info!(session_id, provider = %provider, reason = %ended_because, "{LOG_PREFIX} session ended");
    crate::voice::spoke::reset(&thread_id);
    crate::voice::spoke::new_words(&thread_id);
    crate::voice::phrases::clear(&thread_id);
    // the connection dropped in the middle of a long answer: the next session goes on with the rest
    if let Some(rest) = reader.and_then(|r| r.rest()).filter(|_| !dry_run && !hung_up(&ended_because)) {
        crate::voice::reader::ask(&thread_id, rest, std::time::Instant::now());
    }
    // a call long enough to have said it: the next one doesn't open with the same
    if opens && !dry_run && began.elapsed() >= Duration::from_secs(20) {
        let _ = tokio::time::timeout(Duration::from_secs(5), crate::voice::phrases::run("mochi-now told")).await;
    }
    if let Some(summary) = line.summary() {
        tracing::info!(session_id, "{LOG_PREFIX} {summary}");
    }
    if let Some(last) = camera_last {
        tracing::info!(session_id, "{LOG_PREFIX} camera: {camera_frames} pictures (smallest {} KB, largest {} KB), the last {} s before the end",
            camera_min / 1024, camera_max / 1024, last.elapsed().as_secs());
    }
    // a guest had the phone only for this call; a dropped session reconnects, so only hanging up ends it
    if !dry_run && hung_up(&ended_because) {
        crate::agent::tinyagents::middleware::guest_end();
        resume_handle_clear(&thread_id);   // the call is over: the next one starts fresh
    }
    let _ = sink.close().await;
    persister.finish().await;
}

/// What Mochi is doing in this chat right now (`mochi-ask --status`: plain code, no model).
async fn look_up_status(thread_id: &str) -> Option<String> {
    if thread_id.is_empty() || !thread_id.chars().all(|c| c.is_ascii_alphanumeric() || c == '-') {
        return None;
    }
    let ran = tokio::time::timeout(Duration::from_secs(4), tokio::process::Command::new("mochi-ask")
        .arg("--thread").arg(thread_id).arg("--status").kill_on_drop(true).output()).await;
    match ran {
        Ok(Ok(out)) if out.status.success() => {
            Some(String::from_utf8_lossy(&out.stdout).trim().to_string()).filter(|found| !found.is_empty())
        }
        _ => None,
    }
}

#[cfg(test)]
#[path = "ws_tests.rs"]
mod tests;
