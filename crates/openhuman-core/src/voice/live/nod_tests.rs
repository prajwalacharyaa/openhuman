use std::time::{Duration, Instant};

use super::*;

/// `ms` of audio at `level` (16 kHz), fed in 100 ms chunks from `from`; the last ask, if any.
fn feed(nod: &mut Nod, t0: Instant, from: u64, ms: u64, level: i16) -> Option<(u64, Vec<u8>)> {
    let chunk: Vec<u8> = (0..1600).flat_map(|_| level.to_le_bytes()).collect();
    let mut asked = None;
    for i in 0..ms / 100 {
        if let Some(a) = nod.audio(&chunk, t0 + Duration::from_millis(from + i * 100 + 100)) {
            asked = Some(a);
        }
    }
    asked
}

#[test]
fn a_pause_mid_thought_after_talking_a_while_gets_one_sound() {
    let t0 = Instant::now();
    let mut nod = Nod::new(16000);
    feed(&mut nod, t0, 0, 1000, 10); // the room
    assert!(feed(&mut nod, t0, 1000, 3000, 3000).is_none(), "talking: no ask");
    let (id, pcm) = feed(&mut nod, t0, 4000, 400, 10).expect("a pause after 3 s of talking is checked");
    assert!(!pcm.is_empty());
    assert!(nod.verdict(id, Some(0.1), t0 + Duration::from_millis(4500)), "surely unfinished: a sound");
    assert!(!nod.verdict(id, Some(0.1), t0 + Duration::from_millis(4550)), "once");

    // more talking and another pause within the gap: no sound
    feed(&mut nod, t0, 4600, 2000, 3000);
    if let Some((id, _)) = feed(&mut nod, t0, 6600, 400, 10) {
        assert!(!nod.verdict(id, Some(0.1), t0 + Duration::from_millis(7000)));
    }
}

#[test]
fn no_sound_when_finished_short_late_or_mochi_talks() {
    let t0 = Instant::now();
    let mut nod = Nod::new(16000);
    feed(&mut nod, t0, 0, 1000, 10);
    assert!(feed(&mut nod, t0, 1000, 1500, 3000).is_none());
    assert!(feed(&mut nod, t0, 2500, 500, 10).is_none(), "1.5 s of talking is too short");

    feed(&mut nod, t0, 3000, 2000, 3000);
    let (id, _) = feed(&mut nod, t0, 5000, 400, 10).expect("checked");
    assert!(!nod.verdict(id, Some(0.9), t0 + Duration::from_millis(5450)), "finished: Gemini answers, no sound");

    feed(&mut nod, t0, 5500, 500, 3000);
    let (id, _) = feed(&mut nod, t0, 6000, 400, 10).expect("checked");
    assert!(!nod.verdict(id, Some(0.1), t0 + Duration::from_millis(7000)), "a late answer: too close to Gemini's");
    assert!(!nod.verdict(id, None, t0 + Duration::from_millis(6450)), "no answer: nothing");

    feed(&mut nod, t0, 7000, 500, 3000);
    let (id, _) = feed(&mut nod, t0, 7500, 400, 10).expect("checked");
    nod.agent_audio();
    assert!(!nod.verdict(id, Some(0.1), t0 + Duration::from_millis(7950)), "Mochi started talking");
    nod.agent_done();
    assert!(feed(&mut nod, t0, 8000, 400, 10).is_none(), "talking counts again from zero after Mochi spoke");
}
