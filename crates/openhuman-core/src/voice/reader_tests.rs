use super::*;

const PLAN: &str = "Here is your whole day, from waking up to going to bed.\n\nUp at 6. Drink a glass of water and open the curtains, so your body notices it is morning. \
On Sunday, Monday, Wednesday and Thursday do your home workout for forty minutes. On Tuesday and Friday go for an easy run of 20 to 30 minutes, walking whenever you need to. \
Shower and eat breakfast with eggs, because you train and need the protein.\n\nLeave at 8:10 for the office, which gives you five spare minutes on a slow traffic day. \
You work from nine to five, so stand up and stretch every hour.\n\nHome around six. Take an hour to eat a snack and rest before anything else. From 7 to 8:30 is JiguBites, with one clear task each night. \
Dinner is from 8:30 to 9 with dal, vegetables and rice. Read from 9 to 9:30, continuing chapter four of Man's Search for Meaning. Put the phone in another room, wind down slowly and be in bed by ten.";

fn part_of(note: &str) -> String {
    note.split_once("\n\n").unwrap().1.to_string()
}

#[test]
fn all_of_it_is_told_part_by_part() {
    let t = Instant::now();
    let mut r = Reader::new(PLAN, None, t).unwrap();
    let mut told = String::new();
    let mut n = 0;
    while let Some(note) = r.due(t, true) {
        let part = part_of(&note);
        assert!(words(&part) <= 170, "{}", words(&part));
        assert_eq!(r.due(t, true), None, "one part at a time");
        r.mochi(&part, true);
        told += &format!(" {part}");
        r.turn_over(true, t);
        n += 1;
    }
    assert!(r.done() && n >= 2, "{n}");
    assert_eq!(told.split_whitespace().collect::<Vec<_>>(), PLAN.split_whitespace().collect::<Vec<_>>());
}

#[test]
fn a_shortened_part_is_completed() {
    // 24 Dec 2026 18:34:21: the whole plan became one sentence and "there's more on the workout"
    let t = Instant::now();
    let mut r = Reader::new(PLAN, None, t).unwrap();
    let first = r.due(t, true).unwrap();
    r.mochi("Your daily plan starts with morning exercise or a run, and ends with some reading before bed.", true);
    r.turn_over(true, t);
    let again = r.due(t, true).unwrap();
    assert!(again.contains("left the lines below out") && part_of(&again).contains("glass of water"), "{again}");
    r.mochi("Anyway, that's it.", true);
    r.turn_over(true, t);
    let next = part_of(&r.due(t, true).unwrap());
    assert!(!next.contains("glass of water") && !part_of(&first).contains(&next), "asked once more, then on: {next}");
}

#[test]
fn a_cough_or_an_okay_doesnt_end_it() {
    let t = Instant::now();
    for words in ["", "Okay.", "Mm, yes", "go on"] {
        let mut r = Reader::new(PLAN, None, t).unwrap();
        r.due(t, true).unwrap();
        r.mochi("Here is your whole day, from waking up to going to bed. Up at 6. Drink a glass of water and open the curtains", false);
        if !words.is_empty() {
            r.december(words, true, t);
        }
        r.turn_over(false, t);
        assert_eq!(r.due(t + Duration::from_secs(1), true), None);
        assert_eq!(r.due(t + Duration::from_secs(3), false), None, "not while someone speaks");
        let on = part_of(&r.due(t + Duration::from_secs(3), true).unwrap());
        assert!(on.starts_with("Drink a glass of water"), "{words:?}: from the sentence it was in: {on}");
    }
}

#[test]
fn a_question_is_answered_and_then_it_goes_on() {
    let t = Instant::now();
    let mut r = Reader::new(PLAN, None, t).unwrap();
    r.due(t, true).unwrap();
    r.mochi("Here is your whole day, from waking up to going to bed.", false);
    r.december("Is it cold at six?", true, t);
    r.turn_over(false, t);
    r.mochi("Yes, about four degrees.", true);
    let t = t + Duration::from_secs(4);
    r.turn_over(true, t);
    assert_eq!(r.due(t + Duration::from_secs(3), true), None, "time for a follow-up");
    assert!(r.due(t + Duration::from_secs(5), true).unwrap().contains("back to it"));
}

#[test]
fn stop_stops_until_they_want_the_rest() {
    let t = Instant::now();
    let mut r = Reader::new(PLAN, None, t).unwrap();
    r.due(t, true).unwrap();
    r.mochi("Here is your whole day, from waking up to going to bed.", false);
    r.december("Wait, stop.", true, t);
    r.turn_over(false, t);
    assert_eq!(r.due(t + Duration::from_secs(600), true), None);
    r.december("Okay, continue", true, t);
    assert!(r.due(t + Duration::from_secs(3), true).is_some());
    // "wait" was only the start of a question
    let mut r = Reader::new(PLAN, None, t).unwrap();
    r.due(t, true).unwrap();
    r.mochi("Here is your whole day", false);
    r.december("Wait", false, t);
    r.turn_over(false, t);
    r.december("Wait, what time do I leave for the office?", true, t);
    assert!(r.due(t + Duration::from_secs(9), true).is_some());
}

#[test]
fn another_subject_holds_it_until_asked() {
    let t = Instant::now();
    let mut r = Reader::new(PLAN, None, t).unwrap();
    r.december("And my office closes at five in the evening", true, t);
    r.december("So I am home at six usually", true, t);
    r.due(t, true).expect("said before it began: not about it");
    r.mochi("Here is your whole day", false);
    r.december("What did Samir buy this morning?", true, t);
    r.turn_over(false, t);
    r.december("And how much did that cost us?", true, t);
    r.turn_over(true, t);
    assert_eq!(r.due(t + Duration::from_secs(60), true), None);
    r.go_on(t);
    assert!(r.due(t, true).is_some());
}

#[test]
fn a_part_never_spoken_is_sent_again() {
    let t = Instant::now();
    let mut r = Reader::new(PLAN, Some("SY".into()), t).unwrap();
    let first = r.due(t, true).unwrap();
    assert!(first.contains("\"SY says\""));
    r.turn_over(true, t);
    assert_eq!(r.due(t + Duration::from_secs(5), true), None);
    assert_eq!(part_of(&r.due(t + Duration::from_secs(13), true).unwrap()), part_of(&first));
    assert!(r.due(t + Duration::from_secs(26), true).is_some());
    assert_eq!(r.due(t + Duration::from_secs(39), true), None, "not for ever");
}

#[test]
fn sentences_keep_numbers_and_times_whole() {
    let got: Vec<String> = sentences("1. Get up at 6.30 a.m. every day. Then run!\nहिँड्नुहोस्। अनि खानुहोस्।").into_iter().map(|s| s.text).collect();
    assert_eq!(got, ["1. Get up at 6.30 a.m. every day.", "Then run!", "हिँड्नुहोस्।", "अनि खानुहोस्।"]);
    assert!(Reader::new("  \n", None, Instant::now()).is_none());
}

#[test]
fn what_december_means_while_it_is_told() {
    for w in ["okay", "Yeah, go on.", "Hmm", "ठिक छ", ""] { assert_eq!(meant(w), Words::GoOn, "{w}"); }
    for w in ["Stop.", "Okay wait", "that's enough", "hold on"] { assert_eq!(meant(w), Words::Stop, "{w}"); }
    for w in ["Go to JiguBites", "What time was that again?", "I don't want to stop at the office on the way home"] { assert_eq!(meant(w), Words::Other, "{w}"); }
}

#[test]
fn a_text_waits_for_its_call() {
    let now = Instant::now();
    let text = |t: &str| Text { text: t.into(), exact: true, next: None, from_start: true };
    ask("reader-a", text("one"), now);
    ask("reader-a", text("two"), now);
    assert!(pending("reader-a"));
    assert_eq!(asked("reader-b", now), None);
    assert_eq!(asked("reader-a", now), Some(text("two")));
    assert_eq!(asked("reader-a", now), None);
    ask("reader-a", text("old"), now);
    assert_eq!(asked("reader-a", now + KEEPS), None);
}

#[test]
fn a_book_goes_on_part_after_part() {
    let part = "Animal Farm: Chapter I, continuing, page 4.\n\nRead this part aloud, word for word, then run mochi-books read \"20261114-c0e9a4\" for the next \
                part, unless December stops you.\n\nMr. Jones locked the hen-houses for the night.";
    let got = from_result("mochi-books read \"Animal Farm\"", part).unwrap();
    assert_eq!(got.next.as_deref(), Some("mochi-books read 20261114-c0e9a4 --next"));
    assert_eq!(got.text.trim(), "Mr. Jones locked the hen-houses for the night.");
    let end = from_result("mochi-books read x", &format!("{part}\n\n(End of the book.)")).unwrap();
    assert_eq!(end.next, None);
    assert_eq!(from_result("mochi-books list", "Animal Farm"), None);
    assert_eq!(from_result("mochi-books read x", "Animal Farm isn't summarized yet."), None);
    assert_eq!(from_result("mochi-ask --read --start", "There's nothing to read out in this chat."), None);
    assert!(from_result("mochi-ask --thread t-1 --read --start", "READ ALOUD:\nA draft.").unwrap().from_start);

    let t = Instant::now();
    let mut r = Reader::of(got.clone(), t).unwrap();
    assert_eq!(r.due(t, true), None, "the command's own turn ends first");
    let t = t + Duration::from_secs(2);
    let note = r.due(t, true).unwrap();
    assert!(note.contains("word for word") && note.contains("the next part comes by itself"));
    assert_eq!(r.take_next(), None);
    r.mochi("Mr. Jones locked the hen-houses for the night.", true);
    r.turn_over(true, t);
    assert_eq!(r.take_next().as_deref(), Some("mochi-books read 20261114-c0e9a4 --next"));
    assert_eq!(r.take_next(), None, "once");
    r.follow(end, t);
    assert!(r.due(t, true).unwrap().contains("This is the end of it"));
}

#[test]
fn a_dropped_call_goes_on_with_the_rest() {
    let t = Instant::now();
    let mut r = Reader::new("## Your day\n\n- **Up** at six.\n- Then `run`.", None, t).unwrap();
    assert_eq!(r.rest().unwrap().text, "Your day\nUp at six.\nThen run.\n");
    r.due(t, true).unwrap();
    r.mochi("Your day", false);
    r.december("stop", true, t);
    assert_eq!(r.rest(), None);
}

#[test]
fn an_agents_first_part_is_told_as_it_is_and_the_rest_offered() {
    // 1 Jan 2027: "I can't advise" came out as "you can't sell", and the dividend's risk was left out
    let t = Instant::now();
    let answer = "I can't advise you to hold or sell. If you sell today you may lose the dividend.\n\n(more, only if asked) The dividend is about 7 rupees a share.";
    let mut r = Reader::first_part(answer, Some("Samir".into()), t).unwrap();
    let note = r.due(t, true).unwrap();
    assert!(note.contains("I can't advise you to hold or sell.") && note.contains("Samir says"), "{note}");
    assert!(note.contains("about 7 rupees") && note.contains("names what the rest below is about"), "{note}");
    r.mochi("You can't trade because of the rules.", true);
    r.turn_over(true, t);
    let again = r.due(t, true).expect("what was left out is told after all");
    assert!(again.contains("You left the lines below out") && again.contains("lose the dividend"), "{again}");
    assert!(Reader::first_part("Only one line.", None, t).is_none());
}
