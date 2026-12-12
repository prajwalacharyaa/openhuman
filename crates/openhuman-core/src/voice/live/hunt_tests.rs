use super::*;

#[allow(non_snake_case)]
fn MS(ms: u64) -> Option<Duration> {
    Some(Duration::from_millis(ms))
}

#[test]
fn word_hunts_as_mochi_words_heard_them_2026_12_12() {
    for words in [
        "u i want a search on de raz for the um what's it called",
        "what do you call it",
        "can you find me that thing what's the word",
        "ite for photos what was it call",
        "u what is that called again",
        "i don't know what it's called",
        "i want to buy the ah what do you call it",
        "what are they call it",
    ] {
        assert!(is_hunt(words), "{words}");
    }
}

#[test]
fn ordinary_talk_is_no_hunt() {
    for words in [
        "ust thinking we could go to poke hora next wee",
        "t's the weather in capmandu to day",
        "what are they call it the night bus", // the word came: they carried on
        "call me what you like",
        "what's it called on daraz the heater",
        "",
    ] {
        assert!(!is_hunt(words), "{words}");
    }
}

#[test]
fn guesses_once_inside_the_pause() {
    let mut hunt = Hunt::default();
    hunt.words("i want the um what's it called".into());
    assert!(!hunt.check(None), "Mochi talking or too little said");
    assert!(!hunt.check(MS(100)), "a gap inside words");
    assert!(hunt.check(MS(350)));
    assert!(!hunt.check(MS(500)), "this hunt already got its guess");
    assert!(!hunt.check(MS(950)));
    hunt.words("that keeps you warm what do you call it".into());
    assert!(!hunt.check(MS(950)), "too late: Gemini's own end of turn answers");
    assert!(hunt.check(MS(400)), "a new hunt gets its own guess");
}
