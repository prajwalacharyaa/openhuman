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
