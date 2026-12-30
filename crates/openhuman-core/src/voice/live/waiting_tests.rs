use super::*;

fn at(start: Instant, secs: u64) -> Instant {
    start + Duration::from_secs(secs)
}

#[test]
fn two_lines_at_most_while_claude_works() {
    let start = Instant::now();
    let mut wait = Waiting::default();
    assert_eq!(wait.due(at(start, 20)), None, "nothing handed on");
    wait.handed(start);
    assert_eq!(wait.due(at(start, 10)), None, "too soon");
    let first = wait.due(at(start, 16)).expect("a line at 15 s");
    assert!(first.contains("still on it") && first.contains("16 s"));
    assert_eq!(wait.due(at(start, 30)), None, "the second waits for 40 s");
    assert!(wait.due(at(start, 41)).is_some());
    assert_eq!(wait.due(at(start, 120)), None, "never a third");
}

#[test]
fn never_over_talk_and_never_after_the_answer() {
    let start = Instant::now();
    let mut wait = Waiting::default();
    wait.handed(start);
    wait.sound(at(start, 14));
    assert_eq!(wait.due(at(start, 16)), None, "December spoke 2 s ago");
    assert!(wait.due(at(start, 18)).is_some());
    wait.handed(at(start, 100));
    wait.answered();
    assert_eq!(wait.due(at(start, 200)), None);
}

#[test]
fn says_the_step_claude_wrote() {
    let start = Instant::now();
    let mut wait = Waiting::default();
    wait.claude_text("Let me ignore this.");   // before a hand-on: not this request's
    wait.handed(start);
    for delta in ["Fewchat is not on npm", ". Let me check the Git", "Hub topic page for ManyChat.", "\nIt lists"] {
        wait.claude_text(delta);
    }
    let line = wait.due(at(start, 15)).unwrap();
    assert!(line.contains("\"Let me check the GitHub topic page for ManyChat\""), "{line}");
    assert!(wait.due(at(start, 40)).unwrap().contains("still on it"), "a step is said once");
}

#[test]
fn a_long_job_gets_a_looked_up_update_then_goes_quiet() {
    let t0 = Instant::now();
    let mut w = Waiting::default();
    assert_eq!(w.update_due(t0), None, "nothing handed on");
    w.handed(t0);
    assert_eq!(w.update_due(t0 + Duration::from_secs(60)), None);
    assert_eq!(w.update_due(t0 + Duration::from_secs(121)), Some(121));
    assert_eq!(w.update_due(t0 + Duration::from_secs(130)), None, "once");
    w.sound(t0 + Duration::from_secs(610));
    assert_eq!(w.update_due(t0 + Duration::from_secs(611)), None, "someone is talking");
    assert_eq!(w.update_due(t0 + Duration::from_secs(620)), Some(620));
    assert_eq!(w.update_due(t0 + Duration::from_secs(621)), None, "not two in a row");
    w.answered();
    assert!(!w.is_waiting());
    assert_eq!(w.update_due(t0 + Duration::from_secs(5000)), None);
    assert!(long_job_note("reading a page", 121).contains("2 minutes"));
}

/// 30 Dec 2026: a 26-minute job without one word. No "started" event comes: the task list alone has to start and end the wait.
#[test]
fn the_task_list_starts_and_ends_the_wait() {
    let t0 = Instant::now();
    let mut w = Waiting::default();
    w.work_runs(true, t0);
    w.work_runs(true, at(t0, 100)); // still the same wait
    assert_eq!(w.update_due(at(t0, 121)), Some(121));
    assert!(w.update_due(at(t0, 301)).is_some() && w.update_due(at(t0, 601)).is_some() && w.update_due(at(t0, 1201)).is_some());
    w.work_runs(false, at(t0, 1300));
    assert!(!w.is_waiting());
}
