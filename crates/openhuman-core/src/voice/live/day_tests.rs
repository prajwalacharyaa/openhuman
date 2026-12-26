use super::*;

fn at(start: Instant, secs: u64) -> Instant {
    start + Duration::from_secs(secs)
}

#[test]
fn asks_only_after_a_real_pause() {
    let start = Instant::now();
    let mut day = DayCheck::new(start);
    day.heard(at(start, 50));
    assert!(!day.due(at(start, 52), true), "just stopped talking");
    assert!(!day.due(at(start, 58), true));
    assert!(day.due(at(start, 62), true), "ten quiet seconds");
    assert!(!day.due(at(start, 63), true), "looked a moment ago");
    assert!(day.due(at(start, 108), true), "looks again later");
}

#[test]
fn never_early_over_talk_or_to_an_empty_room() {
    let start = Instant::now();
    let mut day = DayCheck::new(start);
    assert!(!day.due(at(start, 1), true));
    assert!(!day.due(at(start, 60), true), "December hasn't said a word");
    day.heard(at(start, 5));
    assert!(!day.due(at(start, 6), true));
    assert!(!day.due(at(start, 30), true), "the call has just begun");
    assert!(!day.due(at(start, 45), false), "Mochi is talking or working");
    assert!(!day.due(at(start, 46), true), "the pause starts over");
    assert!(day.due(at(start, 56), true));
    assert!(!day.due(at(start, 190), true), "nobody has spoken for three minutes");
}

#[test]
fn a_question_that_comes_back_late_waits_for_quiet() {
    let start = Instant::now();
    let mut day = DayCheck::new(start);
    day.heard(at(start, 41));
    assert!(!day.due(at(start, 43), true));
    assert!(day.due(at(start, 53), true));
    day.heard(at(start, 54));
    assert!(!day.quiet(at(start, 55)), "December spoke while it was looked up");
}
