use super::*;

#[test]
fn whole_sentences_mean_their_command() {
    for (said, command) in [
        ("Go to the home screen.", "mochi-phone home"),
        ("Mochi, lock the browser on my laptop, please.", "mochi-phone lock-browser"),
        ("Can you lock the browser?", "mochi-phone lock-browser"),
        ("Open the browser link on my phone.", "mochi-phone show-browser"),
        ("Close the browser app on my phone.", "mochi-phone home"),
        ("Show me the book while you read.", "mochi-phone book show"),
        ("Okay Mochi, read a little slower", "mochi-phone speed 0.9"),
        ("Read slower.", "mochi-phone speed 0.85"),
    ] {
        assert_eq!(command_for(said).as_deref(), Some(command), "{said}");
    }
}

#[test]
fn anything_longer_or_else_is_left_alone() {
    for said in [
        "", "please", "Mochi", "Lock the browser and then open Daraz", "Don't lock the browser", "Go to the home screen of JiguBites",
        "Show me the book Kafka wrote first", "Open the browser", "Open the browser and find me a heater", "Did you lock the browser?",
        "Why do you read slower now that it's night", "Close the browser",
    ] {
        assert_eq!(command_for(said), None, "{said}");
    }
}

#[test]
fn runs_once_even_when_the_final_words_come_late() {
    let (call, t) = ("phrases-once", Instant::now());
    heard(call, "Lock the", t);
    assert_eq!(waiting(call), None);
    heard(call, "Lock the browser", t);
    assert_eq!(waiting(call).as_deref(), Some("mochi-phone lock-browser"));
    assert_eq!(just_ran(call, t), None);
    assert_eq!(take(call, t).as_deref(), Some("mochi-phone lock-browser"));
    heard(call, "Lock the browser.", t + Duration::from_secs(1));
    assert_eq!(waiting(call), None, "the late final words are the same request");
    assert_eq!(take(call, t + Duration::from_secs(2)), None, "only once");
    assert_eq!(just_ran(call, t + Duration::from_secs(2)).as_deref(), Some("mochi-phone lock-browser"));
    assert_eq!(just_ran(call, t + Duration::from_secs(20)), None);
    heard(call, "Lock the browser", t + Duration::from_secs(60));
    assert_eq!(waiting(call).as_deref(), Some("mochi-phone lock-browser"), "asked again later is a new request");
    clear(call);
    assert_eq!(take(call, t), None);
}

#[test]
fn a_sentence_that_goes_on_takes_it_back() {
    let (call, t) = ("phrases-more", Instant::now());
    heard(call, "Lock the browser", t);
    heard(call, "Lock the browser and buy ten shares", t);
    assert_eq!(waiting(call), None);
    assert_eq!(take(call, t), None);
    heard(call, "Read slower", t);
    assert_eq!(waiting("phrases-other"), None, "another call hears nothing of it");
    clear(call);
}

fn learned() {
    let home = std::env::temp_dir().join(format!("phrases-names-{}", std::process::id()));
    let agents = home.join("workspace/voice-agents");
    std::fs::create_dir_all(&agents).unwrap();
    std::fs::create_dir_all(home.join("projects/companies/jigubites")).unwrap();
    std::fs::write(agents.join("samir.md"), "display: Samir\n\nYou are Samir.").unwrap();
    std::fs::write(agents.join("linkedin.md"), "display: Nadia\n\nYou are Nadia.").unwrap();
    learn(&home.join("workspace"));
}

#[test]
fn questions_go_to_what_the_server_knows() {
    learned();
    for (said, command) in [
        ("Does anything need my decision?", "mochi-now decisions"),
        ("Do I have any decisions to make?", "mochi-now decisions"),
        ("Hey Mochi, do I have any decisions to make right now?", "mochi-now decisions"),
        ("What do I need to approve?", "mochi-now decisions"),
        ("What's waiting for me?", "mochi-now decisions"),
        ("Any decisions for me?", "mochi-now decisions"),
        ("Is there anything important?", "mochi-now attention"),
        ("Show me around.", "mochi-now tour"),
        ("Is there anything I need to know?", "mochi-now attention"),
        ("So, what is this decision about?", "mochi-now why"),
        ("What changed today?", "mochi-now tour"),
        ("Put me back where I was.", "mochi-now back"),
        ("Bring the UI back", "mochi-now back"),
        ("What is Samir doing?", "mochi-now about samir"),
        ("What's Sameer doing right now?", "mochi-now about samir"),
        ("What is Nadia working on today?", "mochi-now about linkedin"),
        ("Is Hermes finished?", "mochi-now about hermes"),
        ("Has Hermes finished the clothing store website?", "mochi-now about hermes"),
        ("What is Hermes doing right now?", "mochi-now about hermes"),
        ("How far is Hermes?", "mochi-now about hermes"),
        ("How are my shares doing?", "mochi-now about shares"),
        ("Is there anything I need to know about my shares today?", "mochi-now about shares"),
        ("JiguBites status", "mochi-now about jigubites"),
        ("I'll check JiguBites site and tell me the log. Are there any recent log?", "mochi-now about jigubites"),
        ("Is there any recent error on the JiguBites site?", "mochi-now about jigubites"),
        ("So what ideas does Samir have for MNBBL?", "mochi-now about samir"),
        ("Open Samir's latest idea for MNVBL.", "mochi-now about samir"),
        ("What is gigabytes status?", "mochi-now about jigubites"),
        ("What's the status of Jigu Bites?", "mochi-now about jigubites"),
        ("How is the server?", "mochi-now server"),
    ] {
        assert_eq!(command_for(said).as_deref(), Some(command), "{said}");
    }
}

#[test]
fn other_questions_stay_with_the_voice() {
    learned();
    for said in [
        "What decisions did Samir make?", "Approve it", "I approve", "Yes, approve the decision", "Should I approve the pull request?",
        "What is Bitcoin doing?", "Ask Samir what NABIL is at", "What is he doing?", "Tell Samir to look at MNBBL", "How is the weather?",
        "Next", "Later", "Why?", "How many gigabytes are free?", "Bring me back a coffee", "Restart the server",
        "Any decisions and what is the weather", "What is JiguBites doing to fix the login page?",
        "Open JiguBites and log into JiguBites in the browser.", "Check that you can log in on JiguBites",
    ] {
        assert_eq!(command_for(said), None, "{said}");
    }
}

#[test]
fn next_later_and_why_work_only_after_a_decision_was_read() {
    let (call, t) = ("phrases-walk", Instant::now());
    heard(call, "Next", t);
    assert_eq!(waiting(call), None);
    heard(call, "Do I have any decisions to make?", t);
    assert_eq!(take(call, t).as_deref(), Some("mochi-now decisions"));
    for (n, (said, command)) in [("Why?", "mochi-now why"), ("Next one.", "mochi-now next"), ("Not now", "mochi-now later")].into_iter().enumerate() {
        let at = t + Duration::from_secs(20 * (n as u64 + 1));
        heard(call, said, at);
        assert_eq!(take(call, at).as_deref(), Some(command), "{said}");
    }
    heard(call, "Next week I am away", t + Duration::from_secs(70));
    assert_eq!(waiting(call), None);
    heard(call, "Next", t + Duration::from_secs(500));
    assert_eq!(waiting(call), None, "long after it, next means something else");
    ran(call, "mochi-now decisions", t + Duration::from_secs(600));
    heard("phrases-walk-2", "Next", t + Duration::from_secs(601));
    assert_eq!(waiting("phrases-walk-2"), None, "another call has its own");
    clear(call);
    heard(call, "Next", t + Duration::from_secs(602));
    assert_eq!(waiting(call), None);
}

#[test]
fn an_answer_is_said_and_a_command_is_only_done() {
    assert!(note("mochi-now decisions", Ok("one thing waits: MNBBL")).contains("one thing waits: MNBBL"));
    assert!(note("mochi-phone home", Ok("")).contains("Say only \"Done.\""));
    assert!(note("mochi-now tour", Err("no answer")).contains("didn't work: no answer"));
}

#[test]
fn a_long_answer_is_not_asked_for_twice() {
    let (call, t) = ("phrases-late-final", Instant::now());
    heard(call, "Show me around", t);
    assert_eq!(take(call, t).as_deref(), Some("mochi-now tour"));
    heard_final(call, "Show me around.", t + Duration::from_secs(60));
    assert_eq!(waiting(call), None, "the final words come after the tour was told");
    heard(call, "Show me around", t + Duration::from_secs(90));
    assert_eq!(waiting(call).as_deref(), Some("mochi-now tour"), "asked again is a new request");
    clear(call);
    heard_final(call, "Lock the browser", t);
    assert!(waiting(call).is_some(), "only final words came: they count");
    clear(call);
}

#[test]
fn this_is_what_december_points_at() {
    let (call, t) = ("phrases-point", Instant::now());
    heard(call, "What does this error mean?", t);
    assert_eq!(waiting(call), None, "nothing is pointed at");
    point(call, true, t);
    for (n, said) in ["What is this?", "Okay, what does that error mean?", "Why is it so high?", "Can you explain this?", "What's this about?",
        "So what is this log that was here?", "So what is this error mean? What does this?"].into_iter().enumerate() {
        let at = t + Duration::from_secs(10 * (n as u64 + 1));
        heard(call, said, at);
        assert_eq!(take(call, at).as_deref(), Some("mochi-now this"), "{said}");
    }
    let at = t + Duration::from_secs(100);
    for said in ["What is that song you told me about?", "This is nice", "Do this for me", "What time is it?", "That's what I said"] {
        heard(call, said, at);
        assert_eq!(waiting(call), None, "{said}");
    }
    heard(call, "What is Samir doing", at);
    assert_ne!(waiting(call).as_deref(), Some("mochi-now this"));
    point(call, false, at);
    heard(call, "What is this?", at);
    assert_eq!(waiting(call), None, "the mouse left it");
    clear(call);
}

#[test]
fn cant_you_see_this_is_the_same_question() {
    // 24 Dec 2026 18:13:34: "can't you see this error?" was answered with "I can't see your screen"
    let (call, t) = ("phrases-see", Instant::now());
    heard(call, "Can't you see this error?", t);
    assert_eq!(waiting(call), None, "nothing is pointed at");
    point(call, true, t);
    for (n, said) in ["Can't you see this error?", "Can you see this?", "Do you see that?", "Can you read this for me?", "What is this error about?",
        "Can't you see the error?"].into_iter().enumerate() {
        let at = t + Duration::from_secs(10 * (n as u64 + 1));
        heard(call, said, at);
        assert_eq!(take(call, at).as_deref(), Some(THIS), "{said}");
    }
    for said in ["See you tomorrow", "Can we see this movie tonight?", "Did you see my message to Samir?", "Can you see if Samir is done?"] {
        heard(call, said, t + Duration::from_secs(100));
        assert_ne!(waiting(call).as_deref(), Some(THIS), "{said}");
    }
    clear(call);
}

#[test]
fn a_log_or_an_idea_that_needs_thinking_goes_to_claude() {
    for said in ["Fix the errors on JiguBites", "Tell me when there is an error on JiguBites", "Why is there an error on JiguBites?", "Ask Samir for a new idea", "I have an idea for Samir"] {
        assert_eq!(command_for(said), None, "{said}");
    }
}

#[test]
fn a_lookup_quicker_than_the_transcript_is_not_run_again() {
    // 24 Dec 2026 13:54: the voice ran it before December's words came, then the server ran it too
    let (call, t) = ("phrases-quick", Instant::now());
    ran(call, "mochi-now decisions", t);
    heard(call, "Okay, do I have any decisions to make?", t + Duration::from_millis(300));
    assert_eq!(waiting(call), None);
    heard_final(call, "Okay, do I have any decisions to make?", t + Duration::from_secs(12));
    assert_eq!(waiting(call), None, "the final words come after the answer");
    heard(call, "Do I have any decisions to make?", t + Duration::from_secs(40));
    assert_eq!(waiting(call).as_deref(), Some("mochi-now decisions"), "asked again is a new request");
    clear(call);
    let later = t + Duration::from_secs(300);
    ran(call, "mochi-now decisions", t);
    ran(call, "mochi-now decisions", later);
    heard(call, "Do I have any decisions to make?", later + Duration::from_secs(1));
    assert_eq!(waiting(call), None, "asked again minutes later: once too");
    clear(call);
    heard(call, "What is waiting", t);
    ran(call, "mochi-now server", t);
    assert_eq!(waiting(call).as_deref(), Some("mochi-now decisions"), "another lookup doesn't answer it");
    clear(call);
    ran(call, "mochi-now about samir", t);
    assert_eq!(just_ran(call, t), None, "two lookups in one breath are both run");
    clear(call);
    heard(call, "What is waiting", t);
    take(call, t);
    assert!(just_ran(call, t).is_some(), "a sentence the server knows still gets one lookup only");
    clear(call);
}

const FOUND: &str = "In short: two things wait for your decision. The first: New job for Mochi: Daily server health check. Others: Samir has 2 ideas \
for MNBBL: sell 133 if it goes above 344.0; sell 333 if it goes below 310. Detail: Mochi would look at the server every morning.";

#[test]
fn an_answer_already_said_is_not_said_again() {
    for said in [
        "You have two decisions waiting for you today: whether I should start daily server health checks, and Samir's new ideas for MNBBL. Everything else is running smoothly.",
        "Two decisions wait: the daily server health check, and Samir's ideas for MNBBL. Nothing else is urgent.",
        "The first decision is about whether I should run daily server health checks, and the second is regarding Samir's ideas for your MNBBL shares.",
        "You've got two decisions waiting. First is whether I should do daily server health checks, and the other is Samir's ideas for your MNBBL shares.",
    ] {
        assert!(already_said(FOUND, said), "{said}");
    }
    assert!(already_said("Nothing waits for your decision.", "Nothing is waiting for your decision."));
}

#[test]
fn a_wrong_or_empty_answer_is_put_right() {
    for said in ["", "Let me check.", "I don't have a tool for that.", "You have three pull requests open on GitHub, and the login page needs a review.",
        "Nothing is waiting for your decision.", "There are no decisions to make."] {
        assert!(!already_said(FOUND, said), "{said}");
    }
    assert!(!already_said("Nothing waits for your decision.", "Two decisions are waiting for you."));
}

#[test]
fn what_was_said_belongs_to_the_last_question() {
    let mut said = Said::default();
    said.december();
    assert!(!said.speaking());
    said.mochi("You have two", false);
    said.mochi("You have two decisions", false);
    assert!(said.speaking());
    said.december(); // the turn's final words, after the answer began
    said.mochi("You have two decisions waiting.", true);
    said.turn_over();
    assert!(!said.speaking());
    assert_eq!(said.words(), "You have two decisions waiting.");
    said.december();
    assert_eq!(said.words(), "");
}

#[test]
fn a_question_about_the_screen_after_other_words() {
    let (call, t) = ("phrases-screen", Instant::now());
    point(call, true, t);
    heard(call, "So here in the screen I am seeing what is this error about?", t);
    assert_eq!(waiting(call).as_deref(), Some("mochi-now this"));
    clear(call);
}

#[test]
fn where_am_i_asks_the_phone_and_is_answered() {
    for said in ["Where am I right now?", "Where am I?", "Mochi, can you tell me where I am?", "What's my location?"] {
        assert_eq!(command_for(said).as_deref(), Some("mochi-phone location --place"), "{said}");
    }
    assert!(answers("mochi-phone location --place"), "the place is said, not \"Done.\"");
    for said in ["Where am I supposed to be at three?", "Where am I going tomorrow?", "Where am I in the book?"] {
        assert_eq!(command_for(said), None, "{said}");
    }
}

#[test]
fn the_same_lookup_twice_in_a_breath_runs_once() {
    // 24 Dec 2026 18:08:40: a reminder and "what are those things?" each ran it, and each was answered in full
    let (call, t) = ("phrases-twice", Instant::now());
    assert!(!ran(call, "mochi-now decisions", t));
    assert!(ran(call, "mochi-now decisions", t + Duration::from_millis(500)));
    assert!(!ran(call, "mochi-now decisions", t + Duration::from_secs(60)), "a minute later it is a new question");
    assert!(!ran("phrases-twice-2", "mochi-now decisions", t), "another call has its own");
    clear("phrases-twice-2");
    clear(call);
    // the sentence chooses the command (`take`), then the gate starts it: that is one run, and nothing else runs beside it
    heard(call, "Do I have any decisions to make?", t);
    assert!(take(call, t).is_some());
    assert!(!ran(call, "mochi-now decisions", t + Duration::from_millis(5)));
    assert!(just_ran(call, t + Duration::from_secs(1)).is_some());
    assert!(ran(call, "mochi-now decisions", t + Duration::from_secs(1)));
    clear(call);
    assert!(!ran(call, "mochi-now next", t));
    assert!(!ran(call, "mochi-now next", t + Duration::from_secs(2)), "next, next");
    clear(call);
}

#[test]
fn an_agent_is_asked_not_put_on_the_line() {
    learned();
    for said in ["Can you ask Samir if they did any research before proposing it?", "Ask Nadia why.", "Hey Mochi, please ask Samir what NABIL is at"] {
        assert!(asks_agent(said), "{said}");
    }
    for said in ["Pass the phone to Samir", "Ask Samir to talk to me", "Let me talk to Nadia", "What is Samir doing?", "Don't ask Samir", "Ask me tomorrow"] {
        assert!(!asks_agent(said), "{said}");
    }
}

#[test]
fn show_your_work_opens_the_page() {
    for said in ["Show me what you are working on.", "Mochi, show me what you\u{2019}re working on right now", "Can you show me what you're doing?"] {
        assert_eq!(command_for(said).as_deref(), Some("mochi-phone screen doing"), "{said}");
    }
    for said in ["What are you working on?", "Show me what you are working on for JiguBites"] {
        assert_ne!(command_for(said).as_deref(), Some("mochi-phone screen doing"), "{said}");
    }
}
