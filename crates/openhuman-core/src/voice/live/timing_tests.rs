use std::time::{Duration, Instant};

use super::*;

fn pcm(level: i16, samples: usize) -> Vec<u8> {
    (0..samples).flat_map(|_| level.to_le_bytes()).collect()
}

#[test]
fn rms_and_env_switch() {
    assert_eq!(pcm16_rms(&[]), 0.0);
    assert!((pcm16_rms(&pcm(1000, 160)) - 1000.0).abs() < 0.01);
    assert!(enabled_from(Some("1")) && enabled_from(Some(" true ")));
    assert!(!enabled_from(None) && !enabled_from(Some("0")) && !enabled_from(Some("")));
}

#[test]
fn measures_a_turn_with_a_tool_and_a_barge_in() {
    let t0 = Instant::now();
    let at = |ms: u64| t0 + Duration::from_millis(ms);
    let mut timing = VoiceTiming::default();

    timing.on_client_audio(&pcm(3000, 1600), at(0));
    timing.on_client_audio(&pcm(3000, 1600), at(1000)); // last loud frame
    timing.on_client_audio(&pcm(10, 1600), at(1100)); // silence doesn't move it
    assert_eq!(
        timing.on_event(TimingEvent::UserTranscript, at(1900)),
        Some(TimingRecord::Heard { heard_ms: 900 })
    );
    assert_eq!(timing.on_event(TimingEvent::UserTranscript, at(1950)), None, "once per turn");
    assert_eq!(timing.on_event(TimingEvent::ToolStarted { call_id: "c1" }, at(2000)), None);
    assert_eq!(
        timing.on_event(TimingEvent::ToolFinished { call_id: "c1", name: "web_search_tool" }, at(4000)),
        Some(TimingRecord::Tool { name: "web_search_tool".into(), tool_ms: 2000 })
    );
    assert_eq!(
        timing.on_event(TimingEvent::AgentAudio, at(4500)),
        Some(TimingRecord::Reply { reply_ms: 3500 })
    );
    assert_eq!(timing.on_event(TimingEvent::AgentAudio, at(4600)), None, "first chunk only");

    timing.on_client_audio(&pcm(3000, 1600), at(6000)); // talking over the reply
    assert_eq!(
        timing.on_event(TimingEvent::Interrupted, at(6150)),
        Some(TimingRecord::BargeIn { barge_in_ms: 150 })
    );
}

#[test]
fn unknown_tool_and_silent_session_record_nothing() {
    let now = Instant::now();
    let mut timing = VoiceTiming::default();
    assert_eq!(timing.on_event(TimingEvent::UserTranscript, now), None);
    assert_eq!(timing.on_event(TimingEvent::ToolFinished { call_id: "x", name: "t" }, now), None);
    assert_eq!(timing.on_event(TimingEvent::Interrupted, now), None);
}

#[test]
fn talk_over_measures_the_mic_during_a_reply() {
    let t0 = Instant::now();
    let at = |ms: u64| t0 + Duration::from_millis(ms);
    let mut timing = VoiceTiming::default();
    timing.set_rate(16000);
    assert_eq!(timing.reply_done(false, at(0)), None, "no reply yet");

    timing.on_client_audio(&pcm(4000, 320), at(0)); // December's own level, Mochi quiet
    timing.on_event(TimingEvent::AgentAudio, at(100));
    timing.on_client_audio(&pcm(50, 320), at(200)); // quiet room: 20 ms
    timing.on_client_audio(&pcm(300, 320), at(220)); // soft: echo-cancelled voice
    timing.on_client_audio(&pcm(800, 320), at(240)); // speech level
    assert_eq!(
        timing.reply_done(true, at(1100)),
        Some(TimingRecord::TalkOver {
            mochi_ms: 1000,
            mic_ms: 60,
            loud_ms: 20,
            soft_ms: 20,
            mic_peak: 800,
            normal_peak: 4000,
            interrupted: true,
        })
    );
    assert_eq!(timing.reply_done(false, at(1200)), None, "once per reply");
}

/// After a reply that ends normally, the user's next ordinary sentence is not talk-over, and a later barge-in is
/// timed from its own start (2026-12-14: it was timed from that earlier sentence).
#[test]
fn a_finished_reply_ends_talk_over() {
    let t0 = Instant::now();
    let at = |ms: u64| t0 + Duration::from_millis(ms);
    let mut timing = VoiceTiming::default();
    timing.on_client_audio(&pcm(3000, 1600), at(0));
    timing.on_event(TimingEvent::AgentAudio, at(1000));
    timing.reply_done(false, at(3000)); // the reply ended normally
    timing.on_client_audio(&pcm(3000, 1600), at(5000)); // December's next sentence, no reply playing
    timing.on_event(TimingEvent::AgentAudio, at(8000)); // the next reply
    timing.on_client_audio(&pcm(3000, 1600), at(9000)); // talking over it
    assert_eq!(
        timing.on_event(TimingEvent::Interrupted, at(9200)),
        Some(TimingRecord::BargeIn { barge_in_ms: 200 })
    );
}

#[test]
fn words_are_coming_from_the_loud_sound_to_the_transcript() {
    let (mut t, t0) = (VoiceTiming::default(), Instant::now());
    let loud = pcm(8_000, 1_600);
    assert!(!t.words_coming(t0));
    t.on_client_audio(&loud, t0);
    assert!(t.words_coming(t0 + Duration::from_millis(1_500)));
    assert!(!t.words_coming(t0 + Duration::from_secs(3)), "only a noise");
    t.on_event(TimingEvent::UserTranscript, t0 + Duration::from_millis(1_600));
    assert!(!t.words_coming(t0 + Duration::from_millis(1_700)), "they are here");
}
