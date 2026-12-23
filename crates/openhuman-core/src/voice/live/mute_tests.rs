use super::*;

fn pcm(n: u8) -> Bytes {
    Bytes::from(vec![n])
}

#[test]
fn a_marker_is_told_from_words() {
    for marker in ["<no speech>{pause}", "<no speech>", "<no speech detected>", "<!-- silence -->", "<no spe", "{pause}", "<no speech>{pau"] {
        assert_eq!(words(marker), Words::Marker, "{marker}");
    }
    for said in ["On it.", "2 < 3", "ठिक छ", "<no speech>{pause} The server is fine.", "Opened <b>it</b>"] {
        assert_eq!(words(said), Words::Speech, "{said}");
    }
    assert_eq!(words(" … "), Words::None);
}

#[test]
fn told_to_say_nothing_its_marker_is_never_heard() {
    // 2026-12-23 20:49:53: "Also, can you tell me the server status?" was asked over 1.5 s of this
    let (mut m, now) = (Mute::default(), Instant::now());
    m.expect_silence(now);
    assert!(m.audio(pcm(1), now + Duration::from_secs(9)).is_empty(), "the wait starts at the first sound, not at the note");
    assert_eq!(m.transcript("<no speech>{pause}"), Verdict::default());
    assert!(m.audio(pcm(2), now + Duration::from_secs(12)).is_empty());
    assert!(m.dropping());
    m.end();
    assert_eq!(m.audio(pcm(3), now), vec![pcm(3)], "the next turn is heard");
}

#[test]
fn real_words_are_heard_whole_and_soon() {
    let (mut m, now) = (Mute::default(), Instant::now());
    m.expect_silence(now);
    m.audio(pcm(1), now);
    m.audio(pcm(2), now);
    assert_eq!(m.transcript("On").release, vec![pcm(1), pcm(2)]);
    assert_eq!(m.audio(pcm(3), now), vec![pcm(3)]);
    // no transcript comes: the sound isn't kept for ever
    m.end();
    m.expect_silence(now);
    m.audio(pcm(1), now);
    assert_eq!(m.audio(pcm(2), now + HOLD), vec![pcm(1), pcm(2)]);
}

#[test]
fn an_unexpected_marker_clears_the_speaker_once() {
    let (mut m, now) = (Mute::default(), Instant::now());
    assert_eq!(m.audio(pcm(1), now), vec![pcm(1)], "no delay on a normal answer");
    assert!(m.transcript("<no speech>").clear);
    assert!(!m.transcript("<no speech>{pause}").clear);
    assert!(m.audio(pcm(2), now).is_empty());
    m.transcript("<no speech>{pause} Your server is fine.");
    assert_eq!(m.audio(pcm(3), now), vec![pcm(3)], "words after it are heard");
}
