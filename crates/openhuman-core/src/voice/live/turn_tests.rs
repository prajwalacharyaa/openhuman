use super::*;

const RATE: u32 = 16_000;

/// 100 ms of a steady level (PCM16 little-endian).
fn chunk(level: i16) -> Vec<u8> {
    (0..RATE / 10).flat_map(|i| (if i % 2 == 0 { level } else { -level }).to_le_bytes()).collect()
}

/// Feeds `n` chunks 100 ms apart from `at`; returns the actions and the time after.
fn feed(t: &mut Turn, level: i16, n: u32, at: Instant) -> (Vec<Action>, Instant) {
    let mut out = Vec::new();
    let mut now = at;
    for _ in 0..n {
        out.extend(t.audio(&chunk(level), now));
        now += Duration::from_millis(100);
    }
    (out, now)
}

fn ask_id(actions: &[Action]) -> u64 {
    match actions {
        [Action::Ask { id, pcm }] => {
            assert!(!pcm.is_empty());
            *id
        }
        other => panic!("expected one check, got {other:?}"),
    }
}

#[test]
fn a_finished_sentence_is_answered_at_once() {
    let mut t = Turn::new(RATE);
    let (_, now) = feed(&mut t, 20, 5, Instant::now()); // the room
    let (out, now) = feed(&mut t, 3000, 15, now); // December talks
    assert!(out.is_empty(), "no words transcribed yet: nothing to do");
    t.heard("What's the weather today?");
    let (out, now) = feed(&mut t, 20, 3, now);
    let id = ask_id(&out);
    assert_eq!(t.verdict(id, Some(0.93), now), Some(Action::End(Why::Finished { p: 0.93 })));
    let (out, _) = feed(&mut t, 20, 20, now);
    assert!(out.is_empty(), "the turn was ended once");
}

#[test]
fn an_unfinished_sentence_waits_for_more() {
    let mut t = Turn::new(RATE);
    let (_, now) = feed(&mut t, 20, 5, Instant::now());
    let (_, now) = feed(&mut t, 3000, 10, now);
    t.heard("Can you check my");
    let (out, now) = feed(&mut t, 20, 3, now);
    let id = ask_id(&out);
    assert_eq!(t.verdict(id, Some(0.04), now), None, "not finished: Gemini's longer timer or more words");
    let (out, now) = feed(&mut t, 20, 15, now);
    assert!(out.is_empty(), "no second check for the same pause, no end");
    // December goes on: the old verdict is dropped, the next pause gets its own check
    let (out, now) = feed(&mut t, 3000, 5, now);
    assert!(out.is_empty());
    assert_eq!(t.verdict(id, Some(0.99), now), None, "a late answer about the old pause is ignored");
    t.heard(" email");
    let (out, now) = feed(&mut t, 20, 3, now);
    let id2 = ask_id(&out);
    assert_ne!(id, id2);
    assert!(matches!(t.verdict(id2, Some(0.8), now), Some(Action::End(Why::Finished { .. }))));
}

#[test]
fn nepali_keeps_the_old_timing() {
    let mut t = Turn::new(RATE);
    let (_, now) = feed(&mut t, 20, 5, Instant::now());
    let (_, now) = feed(&mut t, 3000, 10, now);
    t.heard("मेरो इमेल");
    assert!(t.is_nepali());
    let (out, now) = feed(&mut t, 20, 3, now);
    let id = ask_id(&out); // asked only for the log
    assert_eq!(t.verdict(id, Some(0.95), now), None, "a Nepali turn isn't ended on the model's word");
    let (out, _) = feed(&mut t, 20, 8, now);
    assert_eq!(out, vec![Action::End(Why::Nepali)], "ended after the old second of quiet");
}

#[test]
fn a_failed_check_falls_back_to_the_old_timing() {
    let mut t = Turn::new(RATE);
    let (_, now) = feed(&mut t, 20, 5, Instant::now());
    let (_, now) = feed(&mut t, 3000, 10, now);
    t.heard("Open the news");
    let (out, now) = feed(&mut t, 20, 3, now);
    let id = ask_id(&out);
    assert_eq!(t.verdict(id, None, now), None, "too early for the old timing");
    let (out, _) = feed(&mut t, 20, 8, now);
    assert_eq!(out, vec![Action::End(Why::NoVerdict)]);
}

#[test]
fn while_mochi_talks_nothing_is_ended_here() {
    let mut t = Turn::new(RATE);
    let (_, now) = feed(&mut t, 20, 5, Instant::now());
    let (_, now) = feed(&mut t, 3000, 10, now);
    t.heard("Hello");
    t.agent_audio(); // Gemini answered on its own
    let (out, now) = feed(&mut t, 20, 20, now);
    assert!(out.is_empty(), "Mochi's turn: no checks");
    t.agent_done();
    let (out, _) = feed(&mut t, 20, 20, now);
    assert!(out.is_empty(), "a new turn with no words yet: nothing to end");
}

#[test]
fn a_quiet_line_with_hiss_is_not_speech() {
    let mut t = Turn::new(RATE);
    let (_, now) = feed(&mut t, 2, 5, Instant::now());
    t.heard("words from before");
    let (out, _) = feed(&mut t, 100, 10, now); // hiss: 50x the floor but under the minimum
    assert!(out.is_empty(), "never loud, so no pause to judge");
}

#[test]
fn the_check_carries_at_most_eight_seconds() {
    let mut t = Turn::new(RATE);
    let (_, now) = feed(&mut t, 3000, 100, Instant::now()); // 10 s of talk
    t.heard("a long story");
    let (out, _) = feed(&mut t, 20, 3, now);
    match &out[..] {
        [Action::Ask { pcm, .. }] => assert_eq!(pcm.len(), 8 * RATE as usize * 2),
        other => panic!("{other:?}"),
    }
}

#[test]
fn gemini_waits_longer_when_this_is_on() {
    let mut setup = serde_json::json!({"realtimeInputConfig":{"automaticActivityDetection":{
        "startOfSpeechSensitivity":"START_SENSITIVITY_LOW","silenceDurationMs":1000}}});
    lengthen_silence(&mut setup);
    let d = &setup["realtimeInputConfig"]["automaticActivityDetection"];
    assert_eq!(d["silenceDurationMs"], FALLBACK_SILENCE_MS);
    assert_eq!(d["startOfSpeechSensitivity"], "START_SENSITIVITY_LOW", "start detection untouched");
    let mut empty = serde_json::Value::Null;
    lengthen_silence(&mut empty);
    assert_eq!(empty["realtimeInputConfig"]["automaticActivityDetection"]["silenceDurationMs"], FALLBACK_SILENCE_MS);
}

#[test]
fn talking_again_after_an_ended_turn_starts_a_new_one() {
    let mut t = Turn::new(RATE);
    let (_, now) = feed(&mut t, 20, 5, Instant::now());
    let (_, now) = feed(&mut t, 3000, 10, now);
    t.heard("Hi");
    let (out, now) = feed(&mut t, 20, 3, now);
    assert!(t.verdict(ask_id(&out), Some(0.9), now).is_some());
    // no reply from Gemini; December speaks again
    let (_, now) = feed(&mut t, 3000, 5, now);
    let (out, now) = feed(&mut t, 20, 3, now);
    assert!(out.is_empty(), "no words of the new turn yet");
    t.heard("are you there");
    let (out, _) = feed(&mut t, 20, 1, now);
    ask_id(&out);
}
