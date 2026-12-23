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
        assert_eq!(command_for(said), Some(command), "{said}");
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
    assert_eq!(waiting(call), Some("mochi-phone lock-browser"));
    assert_eq!(just_ran(call, t), None);
    assert_eq!(take(call, t), Some("mochi-phone lock-browser"));
    heard(call, "Lock the browser.", t + Duration::from_secs(1));
    assert_eq!(waiting(call), None, "the late final words are the same request");
    assert_eq!(take(call, t + Duration::from_secs(2)), None, "only once");
    assert_eq!(just_ran(call, t + Duration::from_secs(2)), Some("mochi-phone lock-browser"));
    assert_eq!(just_ran(call, t + Duration::from_secs(20)), None);
    heard(call, "Lock the browser", t + Duration::from_secs(60));
    assert_eq!(waiting(call), Some("mochi-phone lock-browser"), "asked again later is a new request");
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
