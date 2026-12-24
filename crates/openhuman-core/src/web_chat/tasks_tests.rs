use super::*;

const ASKED: &str = "(Asked on a voice call; your answer is read out (short).) Open ShareSansar and find today's top shares";
const ALLOWED: &str = "(December allowed the browser task, from phone: Open ShareSansar. Do it now.)";

fn event(kind: &str, request: &str, answer: &str) -> WebChannelEvent {
    WebChannelEvent { event: kind.into(), request_id: request.into(), full_response: Some(answer.into()), ..Default::default() }
}

fn state(board: &Board) -> State {
    board.tasks.last().unwrap().state
}

#[test]
fn the_title_is_decembers_words() {
    assert_eq!(title_of(ASKED), "Open ShareSansar and find today's top shares");
    assert_eq!(title_of("(a) (b) do it"), "do it");
    assert_eq!(title_of("(only a note)"), "(only a note)");
    assert_eq!(title_of("(never closed do it"), "(never closed do it");
}

#[test]
fn one_record_from_the_request_through_the_approval_to_the_answer() {
    let mut board = Board::default();
    board.accepted("r1", "mochi-ask", "t", ASKED, Taken::Started, 1);
    assert_eq!(state(&board), State::Working);
    assert!(board.saw(&event("chat_done", "r1", "Approve it: https://x/approve/1"), 2));
    assert_eq!(state(&board), State::WaitingForDecember);
    board.accepted("r2", "mochi-ask", "t", ALLOWED, Taken::Started, 3);
    assert_eq!(state(&board), State::Working, "the yes goes on with the same task");
    assert!(board.saw(&event("chat_done", "r2", "NABIL led."), 4));
    assert_eq!(state(&board), State::Done);
    assert_eq!(board.tasks.len(), 1);
    assert_eq!(board.title("r2"), Some("Open ShareSansar and find today's top shares"));
}

#[test]
fn a_yes_goes_on_with_its_task_when_the_answer_had_no_link() {
    let mut board = Board::default();
    board.accepted("r1", "mochi-ask", "t", "Find the best heater", Taken::Started, 1);
    board.saw(&event("chat_done", "r1", "I need your okay: it waits on your phone's Approvals screen."), 2);
    board.accepted("r2", "mochi-ask", "t", ALLOWED, Taken::Started, 3);
    assert_eq!((state(&board), board.tasks.len()), (State::Working, 1));
    assert_eq!(board.title("r2"), Some("Find the best heater"));
    board.accepted("r3", "mochi-ask", "other", ALLOWED, Taken::Started, 4);
    assert_eq!(board.tasks.len(), 1, "never another chat's task");
}

#[test]
fn a_yes_during_the_asking_turn_ends_as_working() {
    let mut board = Board::default();
    board.accepted("r1", "mochi-ask", "t", ASKED, Taken::Started, 1);
    board.accepted("q", "mochi-ask", "t", ALLOWED, Taken::Queued, 2);
    board.saw(&event("chat_done", "r1", "Approve it: https://x/approve/1"), 3);
    board.accepted("r2", "mochi-ask", "t", ALLOWED, Taken::Started, 4);
    assert_eq!(state(&board), State::Working);
    board.saw(&event("chat_done", "r2", "NABIL led."), 5);
    assert_eq!(state(&board), State::Done);
}

#[test]
fn a_queued_request_keeps_its_record_when_it_starts() {
    let mut board = Board::default();
    board.accepted("q", "mochi-ask", "t", "two", Taken::Queued, 1);
    assert_eq!((state(&board), board.running("t")), (State::Queued, 0));
    board.accepted("r", "mochi-ask", "t", "two", Taken::Started, 2);
    assert_eq!((state(&board), board.tasks.len(), board.running("t")), (State::Working, 1, 1));
}

#[test]
fn done_needs_a_result_and_a_stop_is_not_a_failure() {
    let mut board = Board::default();
    board.accepted("a", "mochi-ask", "t", "one", Taken::Started, 1);
    board.saw(&event("chat_done", "a", "  "), 2);
    assert_eq!(state(&board), State::Failed);
    board.accepted("b", "mochi-ask", "t", "two", Taken::Parallel, 3);
    let mut stopped = event("chat_error", "b", "");
    stopped.error_type = Some("cancelled".into());
    board.saw(&stopped, 4);
    assert_eq!(state(&board), State::Stopped);
    assert!(!board.saw(&event("chat_done", "b", "late"), 5), "a finished task doesn't change");
    assert!(!board.saw(&event("chat_done", "someone-else", "x"), 6));
}

#[test]
fn two_at_once_are_told_apart_and_a_restart_is_noticed() {
    let mut board = Board::default();
    board.accepted("a", "mochi-ask", "t", "one", Taken::Started, 1);
    board.accepted("b", "mochi-ask", "t", "two", Taken::Parallel, 2);
    assert_eq!(board.running("t"), 2);
    board.saw(&event("chat_done", "b", "second"), 3);
    assert_eq!(board.running("t"), 1);
    board.restarted();
    assert_eq!(board.tasks[0].state, State::Interrupted);
    assert_eq!(board.tasks[1].state, State::Done);
    board.accepted("c", "mochi-ask", "t", "one", Taken::Started, 4);
    assert_eq!(board.tasks.len(), 2, "sent again after the restart: the same task");
    for i in 0..200 {
        let id = format!("x{i}");
        board.accepted(&id, "mochi-ask", "t", &id, Taken::Started, 5);
        board.saw(&event("chat_done", &id, "ok"), 6);
    }
    assert!(board.tasks.len() <= KEEP && board.title("c").is_some(), "the open one stays");
}

#[test]
fn a_yes_goes_to_the_task_that_waits_for_it() {
    let mut board = Board::default();
    board.accepted("a", "mochi-ask", "t", "one", Taken::Started, 1);
    board.saw(&event("chat_done", "a", "https://x/approve/1"), 2);
    board.accepted("b", "mochi-ask", "t", "two", Taken::Parallel, 3);
    board.accepted("a2", "mochi-ask", "t", ALLOWED, Taken::Started, 4);
    assert_eq!(board.title("a2"), Some("one"));
    assert_eq!(board.title("b"), Some("two"));
}

#[test]
fn a_side_task_stopped_without_an_error_event_is_stopped() {
    let mut board = Board::default();
    board.accepted("b", "mochi-ask", "t", "two", Taken::Parallel, 1);
    assert!(board.saw(&event("chat_cancelled", "b", ""), 2));
    assert_eq!((state(&board), board.running("t")), (State::Stopped, 0));
}

#[test]
fn a_request_for_an_agent_is_marked() {
    let ask = "(To the agent sy, SY.) (Asked on a voice call.) Did you do any research?";
    assert_eq!(agent_in(ask), Some(("sy".into(), "SY".into())));
    for no in ["Say (To the agent sy, SY.) now", "(To the agent ../x, X.) hi", "(To the agent sy) hi", "hello"] {
        assert_eq!(agent_in(no), None, "{no}");
    }
    let mut board = Board::default();
    board.accepted("a", "mochi-ask", "t", ask, Taken::Queued, 1);
    board.accepted("a2", "mochi-ask", "t", ask, Taken::Started, 2);
    assert_eq!(board.agent("a2").map(|(name, _)| name).as_deref(), Some("sy"));
    assert_eq!(board.title("a2"), Some("Did you do any research?"));
}

#[test]
fn a_plan_is_marked_to_be_told_whole() {
    let mut board = Board::default();
    board.accepted("a", "mochi-ask", "t", "(Asked on a voice call; December wants all of it, told properly: x) Plan my day", Taken::Started, 1);
    board.accepted("b", "mochi-ask", "t", ASKED, Taken::Parallel, 2);
    assert_eq!(board.tasks.iter().map(|t| t.whole).collect::<Vec<_>>(), [true, false]);
}
