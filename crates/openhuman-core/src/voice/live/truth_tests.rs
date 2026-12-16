use super::*;

const ALLOWED: &str = "(December allowed the browser task, from phone: Open ShareSansar. Do it now.)";
const ASKED: &str = "In short: I've asked for your approval. https://x:8449/approve/394ae4";

#[test]
fn an_approval_during_the_turn_makes_its_ask_stale() {
    let (t, now) = ("truth-a", Instant::now());
    message_seen("mochi-ask", t, ALLOWED, true, now);
    assert!(take_approval(t), "the call hears at once");
    assert!(!take_approval(t), "once");
    assert!(stale_ask(t, ASKED), "written before the tap");
    message_seen("mochi-ask", t, ALLOWED, false, now); // its own turn starts
    assert!(!take_approval(t), "not told twice");
    assert!(!stale_ask(t, ASKED), "a new approval asked for later is real");
}

#[test]
fn a_real_answer_and_a_first_ask_are_never_dropped() {
    let (t, now) = ("truth-b", Instant::now());
    assert!(!stale_ask(t, ASKED), "nothing approved");
    message_seen("mochi-ask", t, ALLOWED, true, now);
    assert!(!stale_ask(t, "In short: NABIL led today."), "not a request for approval");
    message_seen("mochi-ask", "truth-c", "Search ShareSansar", true, now);
    assert!(!take_approval("truth-c"));
    message_seen("mochi-ask", "truth-d", ALLOWED, false, now);
    assert!(take_approval("truth-d"));
    assert!(!stale_ask("truth-d", ASKED), "no turn was running when it came");
}

#[test]
fn the_guess_is_held_until_the_true_status_is_sent() {
    let now = Instant::now();
    let mut hold = StatusHold::default();
    assert!(!hold.start(true, false, now), "nothing running: nothing to check");
    assert!(hold.start(true, true, now));
    assert!(!hold.start(true, true, now), "once a turn");
    assert!(hold.on());
    assert!(hold.checked(now));
    assert!(hold.on(), "the guess is still coming");
    hold.turn_over(false);
    assert!(!hold.on(), "the next words are the true ones");
    assert!(hold.covers(now));
    hold.turn_over(true);
    assert!(hold.start(true, true, now), "a new question is checked again");
}

#[test]
fn a_short_guess_a_slow_check_and_the_voices_own_check() {
    let now = Instant::now();
    let mut hold = StatusHold::default();
    hold.start(true, true, now);
    hold.turn_over(true);
    assert!(hold.on(), "the guess ended before the check was back");
    assert!(hold.checked(now));
    assert!(!hold.on(), "the note's answer is heard");

    let mut hold = StatusHold::default();
    hold.start(true, true, now);
    hold.tick(now + HOLD_MAX);
    assert!(!hold.on(), "never silent for good");
    assert!(!hold.checked(now + HOLD_MAX), "too late");

    let mut hold = StatusHold::default();
    hold.start(true, true, now);
    hold.voice_checks();
    assert!(!hold.on() && !hold.checked(now), "one answer, not two");
}

#[test]
fn an_answer_among_several_names_its_task_and_stays_an_answer() {
    let note = which_task("(Server note: Claude finished the request you handed it.)\n\nNABIL led.", "top shares", 1);
    assert!(note.contains("top shares") && note.contains("1 more still running"));
    assert!(super::super::handoff::is_answer_note(&note));
    assert_eq!(note.split_once("\n\n").unwrap().1, "NABIL led.");
}
