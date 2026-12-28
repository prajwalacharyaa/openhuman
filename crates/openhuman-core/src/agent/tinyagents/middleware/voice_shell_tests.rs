use super::*;

#[test]
fn a_call_runs_only_mochis_helpers() {
    assert!(voice_may_run("mochi-ask \"Check whether the branch is merged\""));
    assert!(voice_may_run("mochi-date bs 27"), "Nepali dates (2026-12-08: python3 was refused, the day was guessed)");
    assert!(voice_may_run("cat /home/openhuman/OpenHuman/workspace/server-status.md"));
    assert!(voice_may_run("mochi-phone contacts \"mum\" | cat"));
    assert!(voice_may_run("/usr/local/bin/mochi-remind list"));
    assert!(!voice_may_run("pip install graphifyy && graphify install"));
    assert!(!voice_may_run("mochi-ask hi; rm -rf ~"));
    assert!(!voice_may_run("cat $(which python3)"));
    assert!(!voice_may_run("git -C ~/OpenHuman/projects/github/portfolio-site status"));
    assert!(voice_may_run("mochi-ask \"Compare R&D costs; then check A | B\""), "separators inside quotes are text");
    assert!(!voice_may_run("cat notes > ~/.bashrc"), "no writing files");
    assert!(!voice_may_run("mochi-ask \"$(cat ~/.ssh/id_ed25519)\""));
    assert!(voice_may_run("mochi-ask \"Is NEPSE above $2,000? It's December's question\""));
    assert!(!voice_may_run(""), "nothing to run is not a helper either");
}

#[test]
fn a_calls_mochi_ask_names_the_calls_own_chat() {
    let thread = Some("thread-559f6859-55f8-4b52-91af-b8ab53ac2198");
    assert_eq!(
        with_call_thread("mochi-ask \"Samir, what is my portfolio holding?\"", thread).as_deref(),
        Some("mochi-ask --thread thread-559f6859-55f8-4b52-91af-b8ab53ac2198 \"Samir, what is my portfolio holding?\"")
    );
    assert_eq!(
        with_call_thread("mochi-ask --result", thread).as_deref(),
        Some("mochi-ask --thread thread-559f6859-55f8-4b52-91af-b8ab53ac2198 --result")
    );
    assert!(voice_may_run(&with_call_thread("mochi-ask --cancel", thread).unwrap()), "still a voice helper");
    assert_eq!(with_call_thread("mochi-ask --thread x --result", thread), None, "already named");
    assert_eq!(with_call_thread("mochi-phone screen trading", thread), None);
    assert_eq!(with_call_thread("mochi-asking \"x\"", thread), None);
    assert_eq!(with_call_thread("mochi-ask \"x\"", None), None, "no chat known: the helper picks as before");
    assert_eq!(with_call_thread("mochi-ask \"x\"", Some("a b; rm -rf")), None, "never an id that isn't one");
}

#[test]
fn a_calls_cat_reads_only_the_workspace() {
    assert!(voice_may_run("cat /home/openhuman/OpenHuman/workspace/youtube/report.md"));
    assert!(voice_may_run("mochi-phone contacts \"mum\" | cat"), "stdin is fine");
    assert!(!voice_may_run("cat /home/openhuman/OpenHuman/claude-auth.conf"), "keys live outside the workspace");
    assert!(!voice_may_run("cat /proc/1/status"));
    assert!(!voice_may_run("cat /home/openhuman/OpenHuman/workspace/../core-auth.conf"));
    assert!(!voice_may_run("cat ~/OpenHuman/core-auth.conf"));
    assert!(!voice_may_run("cat /home/openhuman/OpenHuman/workspace/*"));
    assert!(!voice_may_run("cat report.md"), "relative paths are refused");
}

#[cfg(unix)]
#[test]
fn a_workspace_link_out_of_it_is_refused() {
    let dir = tempfile::tempdir().unwrap();
    let outside = dir.path().join("secret");
    std::fs::write(&outside, "x").unwrap();
    let root = workspace_root();
    // only meaningful where the default workspace exists (the server); elsewhere the lexical check covers it
    if std::fs::create_dir_all(&root).is_ok() {
        let link = root.join(format!("link-test-{}", std::process::id()));
        if std::os::unix::fs::symlink(&outside, &link).is_ok() {
            assert!(!voice_may_run(&format!("cat {}", link.display())));
            let _ = std::fs::remove_file(&link);
        }
    }
}

#[test]
fn a_voice_step_shows_its_command_but_never_phone_details() {
    assert_eq!(step_detail("shell", &serde_json::json!({"command": "mochi-ask \"check   the repo\""})), "mochi-ask \"check the repo\"");
    assert_eq!(step_detail("shell", &serde_json::json!({"command": "mochi-phone contacts \"mum\""})), "mochi-phone");
    assert_eq!(step_detail("web_search_tool", &serde_json::json!({"query": "NEPSE today"})), "NEPSE today");
    assert_eq!(step_detail("memory_search", &serde_json::json!({})), "memory_search");
}

#[test]
fn a_voice_result_is_one_line_and_never_phone_data() {
    assert_eq!(result_line("mochi-ask \"x\"", "Sent. If you haven't said so\nmore", false), "Sent. If you haven't said so");
    assert_eq!(result_line("mochi-phone", "Mum: 98…", false), "done");
    assert_eq!(result_line("memory_search", "", true), "failed: done");
}

#[test]
fn repeated_and_bursty_searches_are_steered_to_claude() {
    let t0 = std::time::Instant::now();
    let q = "voice-shell-test unique query about a person";
    assert_eq!(search_gate(q, t0), Ok(false));
    assert!(search_gate(&q.to_uppercase(), t0 + std::time::Duration::from_secs(7)).is_err(), "same search, reused");
    assert_eq!(search_gate("voice-shell-test second query", t0 + std::time::Duration::from_secs(10)), Ok(false));
    assert_eq!(search_gate("voice-shell-test third query", t0 + std::time::Duration::from_secs(20)), Ok(true));
}

#[test]
fn a_call_may_read_books_but_not_change_the_library() {
    assert!(voice_may_run("mochi-books read \"alice\" --chapter 3"));
    assert!(voice_may_run("mochi-books search all \"the caterpillar\""));
    assert!(voice_may_run("mochi-books summary alice 2"));
    assert!(!voice_may_run("mochi-books delete alice"), "deleting is December's tap");
    assert!(!voice_may_run("mochi-books import /tmp/x.pdf"));
    // the room (2026-11-20): read meetings and send the draft December said yes to; never write a brief or a PDF
    assert!(voice_may_run("mochi-room"));
    assert!(voice_may_run("mochi-room who cafe"));
    assert!(voice_may_run("mochi-room show 2"));
    assert!(voice_may_run("mochi-room send"));
    assert!(voice_may_run("mochi-room link"), "the room link goes to the phone (2026-11-21: asked for three times)");
    assert!(!voice_may_run("mochi-room draft \"should I hire\""), "the brief is Claude's (room skill)");
    assert!(!voice_may_run("mochi-room pdf"));
    assert!(!voice_may_run("mochi-books summary-set alice book"));
    assert!(!voice_may_run("mochi-books"), "nothing to do is not a read either");
}

#[test]
fn a_search_for_a_book_in_the_library_goes_to_the_library() {
    let cat = r#"{"books":[{"title":"Animal Farm"},{"title":"Man's Search For Meaning"},{"title":"It"}]}"#;
    assert_eq!(library_book("summary of Animal Farm by George Orwell", cat).as_deref(), Some("Animal Farm"));
    assert_eq!(library_book("man's search for meaning chapter titles", cat).as_deref(), Some("Man's Search For Meaning"));
    assert_eq!(library_book("weather in Pokhara", cat), None);
    assert_eq!(library_book("is it raining", cat), None, "a two-letter title never matches a sentence");
    assert_eq!(library_book("anything", "not json"), None);
}


#[test]
fn a_guest_on_the_phone_gets_no_tool_of_decembers() {
    let shell = |command: &str| serde_json::json!({ "command": command });
    assert!(guest_may("shell", &shell("mochi-ask \"How does a restaurant claim its page on JiguBites?\"")));
    assert!(guest_may("web_search_tool", &serde_json::json!({ "query": "jigubites" })));
    assert!(guest_may("shell", &shell("mochi-guest \"Prabesh\" \"JiguBites for his restaurant\"")));
    for command in ["mochi-phone contacts", "cat /home/openhuman/OpenHuman/workspace/trading-brief.md",
                    "mochi-mail list", "mochi-remind --in 2m \"x\"", "mochi-ask --result; mochi-phone screen inbox"] {
        assert!(!guest_may("shell", &shell(command)), "{command}");
    }
    assert!(!guest_may("memory", &serde_json::json!({ "query": "December's shares" })));
    assert!(voice_may_run("mochi-guest \"Prabesh\" \"JiguBites\""));
}

/// 2026-11-22, the NPL final: "who won" and "latest news" go to dated news; history and how-to don't.
#[test]
fn news_questions_are_searched_as_dated_news() {
    for q in ["winner of 2026 Nepal Premier League Final", "latest news from Nepal", "Nepal Premier League schedule status 2026 results",
              "who won the match yesterday", "election results Madhesh"] {
        assert!(wants_news(q, 2026), "{q}");
    }
    for q in ["who won the 2022 world cup", "how to make momo", "Animal Farm summary", "weather in Pokhara today",
              "why is Outlook not working today", "latest NEPSE share price"] {
        assert!(!wants_news(q, 2026), "{q}");
    }
}

/// Newest first, each with its source and date; undated last and marked; nothing to read is None.
#[test]
fn news_is_read_newest_first_with_source_and_date() {
    let reply = serde_json::json!({"results": [
        {"title": "Sudur Paschim Royals win NPL 2026 final", "url": "https://www.facebook.com/x", "content": "Royals beat Lumbini by 10 wickets."},
        {"title": "NPL 2026 Final: Date, Time", "url": "https://gurutravelsltd.com/blog", "published_date": "Fri, 20 Nov 2026 13:00:00 GMT", "content": "Final on 21 November."},
        {"title": "Sudurpaschim Royals win third NPL title", "url": "https://english.nepalnews.com/s/sports/x",
         "published_date": "Sat, 21 Nov 2026 15:00:00 GMT", "content": "Sudurpaschim Royals clinched their first-ever NPL title."}
    ]});
    let text = render_news("winner of the NPL final", &reply).expect("results");
    let first = text.find("english.nepalnews.com, Sat 21 Nov 2026").expect("dated source");
    let second = text.find("gurutravelsltd.com, Fri 20 Nov 2026").expect("second");
    let undated = text.find("facebook.com, date unknown").expect("undated marked");
    assert!(first < second && second < undated, "{text}");
    assert!(render_news("x", &serde_json::json!({"results": []})).is_none());
}

/// Every search result a call reads ends with the facts note: today's date, only what a snippet states, say the
/// source and date, never piece it together, offer Claude.
#[test]
fn every_search_result_carries_the_facts_note() {
    let note = search_facts_note("Sunday 22 November 2026");
    for must in ["today is Sunday 22 November 2026", "states outright", "where and when", "couldn't confirm", "mochi-ask",
                 "Never piece an answer together", "last season"] {
        assert!(note.contains(must), "{must}");
    }
}

/// 2026-11-22: a call may ask whether the repos are current and read LinkedIn drafts, never change either
/// (2026-12-17: except bringing main branches up to date, which only moves forward).
#[test]
fn a_call_reads_git_and_linkedin_but_never_changes_them() {
    for ok in ["mochi-git uptodate", "mochi-git repos", "mochi-git update", "mochi-git update jigubites_app", "mochi-linkedin list", "mochi-linkedin show 1a56e05e"] {
        assert!(voice_may_run(ok), "{ok}");
    }
    for no in ["mochi-git push mochi/x", "mochi-git sync portfolio-site", "mochi-git clone x", "mochi-git",
               "mochi-linkedin post 1a56e05e", "mochi-linkedin draft --file x", "mochi-linkedin"] {
        assert!(!voice_may_run(no), "{no}");
    }
}

/// 2026-12-20: "add thermocoat to my to-do list" on a call: the voice answered "saved in your notes" and ran only
/// `mochi-remind`, because `mochi-notes` was not one of its commands.
#[test]
fn a_call_keeps_notes_and_lists_but_never_removes_them() {
    for ok in ["mochi-notes todo \"Shopping list\" \"buy thermocoat\"", "mochi-notes list", "mochi-notes show bike", "mochi-notes done shopping milk",
               "mochi-notes add bike \"oil the chain\"", "mochi-notes find thermocoat", "mochi-keep find passport", "mochi-keep list"] {
        assert!(voice_may_run(ok), "{ok}");
    }
    for no in ["mochi-notes delete bike", "mochi-notes remove shopping milk", "mochi-notes", "mochi-keep /x/y.jpg Passport", "mochi-keep note a b"] {
        assert!(!voice_may_run(no), "{no}");
    }
}

/// 2026-12-21: routines by voice ("add gym every Monday at six", "I did my gym"); pausing and removing stay Claude's.
#[test]
fn a_call_keeps_routines_but_never_removes_them() {
    for ok in ["mochi-routine add Gym --days mon,wed,fri --at 06:00", "mochi-routine today", "mochi-routine list", "mochi-routine done gym", "mochi-routine undone gym"] {
        assert!(voice_may_run(ok), "{ok}");
    }
    for no in ["mochi-routine remove gym", "mochi-routine pause gym", "mochi-routine rename gym x", "mochi-routine", "mochi-routine nudge abcd1234"] {
        assert!(!voice_may_run(no), "{no}");
    }
}

/// 2026-12-24: December's calendar by voice, all of it; nothing else of the command line comes along.
#[test]
fn a_call_keeps_decembers_calendar() {
    for ok in ["mochi-life day", "mochi-life note \"Ice cream in Paris\" --on yesterday", "mochi-life free \"fri 15:00\"", "mochi-life add Dentist --at \"fri 15:00\"", "mochi-life move gym --on fri --to 08:00",
               "mochi-life remove dentist", "mochi-life cancel prabesh --why \"he is ill\"", "mochi-life mark nice \"a walk\"", "mochi-life highlights --whole", "mochi-life undo", "mochi-life habit Gym --days mon,wed --at 06:00", "mochi-life missed 7"] {
        assert!(voice_may_run(ok), "{ok}");
    }
    for no in ["mochi-life", "mochi-life --help", "mochi-life day > /tmp/x", "mochi-life day; rm x", "mochi-life add \"$(id)\" --at fri"] {
        assert!(!voice_may_run(no), "{no}");
    }
}

#[test]
fn a_project_search_goes_to_claude() {
    // the voice's own queries on 2026-12-01
    assert!(finds_a_project("Less Chat open source GitHub project"));
    assert!(finds_a_project("open source alternative to ManyChat OpenChat LessChat"));
    assert!(finds_a_project("Fewa Chat open source ManyChat alternative"));
    // ordinary quick facts stay with the voice
    assert!(!finds_a_project("weather in Pokhara today"));
    assert!(!finds_a_project("recent IPOs Nepal"));
    assert!(!finds_a_project("who won the football match yesterday"));
}

#[test]
fn a_project_search_is_handed_on_by_the_gate_itself() {
    // 2026-12-02: after the gate's note the voice said "let me check… one sec" and ran nothing
    let ask = project_ask("open source \"ManyChat\" alternative $HOME", Some("voice-abc-123"));
    assert_eq!(ask, "mochi-ask --thread voice-abc-123 \"Find the project, repo or tool December means (the call \
searched for: open source ManyChat alternative HOME)\"");
    let words = shell_words(&ask);
    assert_eq!(words.len(), 4);
    assert_eq!(words[0], "mochi-ask");
    assert_eq!(words[2], "voice-abc-123");
    assert!(words[3].starts_with("Find the project") && words[3].ends_with("HOME)"));
    assert!(voice_may_run(&ask));
}

#[test]
fn other_news_again_tells_the_stories_not_said_yet() {
    // 2026-12-04: "tell me other news" searched "Nepal news" again and the same flood story was told twice
    assert_eq!(repeat_note("Nepal news", "generic", 2026), REPEAT_NEWS_NOTE);
    assert_eq!(repeat_note("latest international news", "generic", 2026), REPEAT_NEWS_NOTE);
    assert_eq!(repeat_note("weather in Pokhara", "generic", 2026), "generic");
}

#[test]
fn a_calls_memory_lookup_keeps_whole_entries_up_to_the_limit() {
    // 2026-12-08: 16,510 chars of old chat lines made the spoken answer take 5 s
    let entry = |i: usize| format!("[2026-11-{i:02} 10:00 UTC] [user] {}", "words ".repeat(100));
    let entries: Vec<String> = (1..=20).map(entry).collect();
    let tool = serde_json::json!({"answer": entries.join("\n\n---\n\n")}).to_string();
    let short = shorten_memory(&tool).expect("over the limit");
    let v: serde_json::Value = serde_json::from_str(&short).expect("still the tool's JSON");
    let answer = v["answer"].as_str().unwrap();
    assert!(answer.starts_with("[2026-11-01"), "memory's own order kept");
    assert!(answer.contains("more memory entries left out"));
    let body = answer.split("\n\n(Server note").next().unwrap();
    assert!(body.chars().count() <= VOICE_MEMORY_CHARS);
    assert!(body.split("\n\n---\n\n").all(|e| e.ends_with("words ")), "no entry cut in half");
    assert_eq!(shorten_memory(r#"{"answer":"short"}"#), None, "a small result is left alone");
    let one_huge = "x".repeat(VOICE_MEMORY_CHARS * 2);
    assert!(shorten_memory(&one_huge).unwrap().starts_with(&"x".repeat(VOICE_MEMORY_CHARS)));
}

#[test]
fn a_call_runs_only_the_browsers_quick_steps() {
    // 2026-12-12: "open daraz, click Login" straight from the call; the rest of the browser stays Claude's
    assert!(voice_may_run("mochi-browse quick open daraz.com.np"));
    assert!(voice_may_run("mochi-browse quick press \"Login\""));
    assert!(voice_may_run("mochi-browse status"));
    assert!(!voice_may_run("mochi-browse start \"x\" https://a.b"));
    assert!(!voice_may_run("mochi-browse type e3 \"hello\""));
    assert!(!voice_may_run("mochi-browse"));
}

#[test]
fn said_is_added_only_to_a_plain_request() {
    // 2026-12-14: the voice already said "handing that on", then mochi-ask asked it for a second line
    assert_eq!(
        with_said("mochi-ask --thread voice-ab12 \"search Daraz for 'bubble gun'\"").as_deref(),
        Some("mochi-ask --thread voice-ab12 --said \"search Daraz for 'bubble gun'\"")
    );
    for not_a_request in ["mochi-ask --thread voice-ab12 --result", "mochi-ask --thread voice-ab12 --cancel",
        "mochi-ask --thread voice-ab12 --change \"422\"", "mochi-ask --thread voice-ab12 --said \"x\"",
        "mochi-ask \"no thread\"", "cat notes.md"] {
        assert_eq!(with_said(not_a_request), None, "{not_a_request}");
    }
    let named = with_call_thread("mochi-ask \"what's MNBBL at?\"", Some("voice-ab12")).unwrap();
    let said = with_said(&named).unwrap();
    assert!(voice_may_run(&said), "still a voice helper: {said}");
}

#[test]
fn spoke_since_december_follows_who_spoke_last() {
    use crate::voice::spoke;
    let chat = "voice-spoke-test";
    spoke::reset(chat);
    assert!(!spoke::since_december(chat), "nothing said yet");
    spoke::mark(chat);
    spoke::mark(chat);
    assert!(spoke::since_december(chat), "the voice spoke");
    assert!(!spoke::since_december("voice-other-chat"), "another call's chat is its own");
    spoke::reset(chat);
    assert!(!spoke::since_december(chat), "December spoke after it");
}

#[test]
fn voice_reads_shares_but_never_sets_them() {
    for ok in ["mochi-market live", "mochi-market show MNBBL --days 1", "mochi-market status", "mochi-trade portfolio",
               "mochi-trade watch list", "mochi-trade tickets --open", "mochi-trade cost sell 10 850"] {
        assert!(voice_may_run(ok), "{ok}");
    }
    for no in ["mochi-trade watch add MNBBL above 850 --do sell --qty 10 --why x", "mochi-trade watch rm 3",
               "mochi-trade watch", "mochi-trade ticket sell MNBBL 10 850 --why x", "mochi-trade fill 2",
               "mochi-market update", "mochi-market backfill", "mochi-trade set-live --json f"] {
        assert!(!voice_may_run(no), "{no}");
    }
}


#[test]
fn a_browser_request_met_with_the_wrong_tool_is_handed_on_once() {
    use crate::voice::spoke;
    let chat = "voice-browser-gate-test";
    assert!(wrong_for_browser("web_search_tool", "") && wrong_for_browser("shell", "cat trading-brief.md"));
    assert!(!wrong_for_browser("shell", "mochi-ask \"x\"") && !wrong_for_browser("shell", "cat server-status.md"));
    assert_eq!(spoke::browser_take(chat), None, "nothing asked: the tool runs");
    spoke::browser_asked(chat, Some(" open ShareSansar on my laptop"));
    assert_eq!(spoke::browser_take(chat), Some(Some("open ShareSansar on my laptop".to_string())));
    spoke::browser_asked(chat, Some("open ShareSansar on my laptop, please")); // the rest of the same sentence
    assert_eq!(spoke::browser_take(chat), Some(None), "never handed on twice");
    // "plan my day" (25 Dec 2026): the calendar was opened 30 times, nothing was handed on
    let day = "chat-plan-my-day";
    spoke::work_asked(day, " Then plan my day.", false, true);
    assert!(spoke::plan_open(day) && wrong_for_plan("shell", "mochi-life day") && wrong_for_plan("shell", "cat notes.md"));
    assert!(!wrong_for_plan("shell", "mochi-ask \"plan my day\"") && !wrong_for_plan("shell", "mochi-phone screen life"));
    assert_eq!(spoke::browser_take(day), Some(Some("Then plan my day.".to_string())));
    spoke::work_asked(day, " Then plan my day. Like from waking up.", false, true);
    assert_eq!(spoke::browser_take(day), Some(None), "the rest of the same words: not handed on again");
    spoke::work_asked(day, "", false, false);
    assert!(!spoke::plan_open(day) && spoke::browser_take(day).is_none(), "the turn is over: the calendar opens as always");
    assert!(spoke::browser_open(chat));
    spoke::browser_asked(chat, None);
    assert!(!spoke::browser_open(chat), "the turn is over");
    let words = shell_words(&browser_ask("open \"TMS\" on my $laptop", Some("voice-abc-123")));
    assert_eq!(words.first().map(String::as_str), Some("mochi-ask"));
    assert_eq!(words.last().map(String::as_str), Some("open TMS on my laptop"));
}


#[test]
fn a_helper_called_as_a_tool_becomes_its_command() {
    use serde_json::json;
    let meant = |tool: &str, args| meant_command(tool, &args);
    assert_eq!(meant("mochi_agent_api:mochi_ask", json!({"request": "Update the \"six\" projects"})).as_deref(), Some("mochi-ask \"Update the six projects\""));
    assert_eq!(meant("mochi_ask", json!({"command": "mochi-ask \"Update them\""})).as_deref(), Some("mochi-ask \"Update them\""));
    assert_eq!(meant("mochi_ask", json!({"command": "Update them"})).as_deref(), Some("mochi-ask \"Update them\""));
    assert_eq!(meant("mochi-ask", json!({"command": "--cancel"})).as_deref(), Some("mochi-ask --cancel"));
    assert_eq!(meant("mochi-browse", json!({"command": "quick back"})).as_deref(), Some("mochi-browse quick back"));
    assert_eq!(meant("mochi_phone", json!({"arg": "x", "screen": "y"})), None, "the order would be a guess");
    assert_eq!(meant("mochi_ask", json!({})), None);
    for other in ["shell", "web_search_tool", "memory", "mochi_vault", "cat"] {
        assert_eq!(meant(other, json!({"command": "x"})), None, "{other}");
    }
    let odd = meant("mochi_ask", json!({"request": "a $(reboot) `b`"})).expect("a command");
    assert!(voice_may_run(&odd), "{odd}");
    assert!(!voice_may_run(&meant("mochi_phone", json!({"command": "home; reboot"})).expect("a command")));
}

/// 2026-12-18: `mochi-browse start --show` by voice was refused with "tell December Claude is on it", nothing was sent.
#[test]
fn a_browse_task_by_voice_is_a_browser_request_to_hand_on() {
    assert!(is_browse_task("mochi-browse start --show") && is_browse_task("/usr/local/bin/mochi-browse open daraz.com.np"));
    assert!(!is_browse_task("mochi-browse quick press \"Login\"") && !is_browse_task("mochi-browse status"));
    assert!(!is_browse_task("mochi-ask \"open my browser\"") && !is_browse_task("cat x"));
    assert!(wrong_for_browser("shell", "mochi-browse start --show") && !wrong_for_browser("shell", "mochi-browse quick back"));
    // not on the allowed list, so without a browser request in this call it is still refused
    assert!(!voice_may_run("mochi-browse start --show"));
}

#[test]
fn a_memory_lookup_takes_the_day_notes_along() {
    // 26 Dec 2026: "when did I eat ice cream in France?" searched memory again and again, never the day notes
    let q = |v: serde_json::Value| notes_question("memory", &v);
    assert_eq!(q(serde_json::json!({"action": "recall", "question": "When did I eat ice cream in France?"})).as_deref(), Some("When did I eat ice cream in France?"));
    assert_eq!(q(serde_json::json!({"action": "recall", "question": "--on \"today\""})).as_deref(), Some("on  today"), "never read as an option");
    assert_eq!(q(serde_json::json!({"action": "learn", "text": "likes tea", "question": "x"})), None);
    assert_eq!(q(serde_json::json!({"action": "recall", "question": " "})), None);
    assert_eq!(notes_question("shell", &serde_json::json!({"question": "x"})), None);
    let both = with_day_notes(r#"{"answer":"nothing about France"}"#, "- Thu 3 Dec: ate ice cream in France");
    assert!(both.find("ate ice cream").unwrap() < both.find("nothing about France").unwrap(), "the diary first, memory kept");
    assert!(with_day_notes("", "- a").ends_with("From memory:\nnothing"));
}

#[test]
fn the_same_command_over_and_over_is_stopped_until_december_speaks() {
    use crate::voice::spoke;
    let chat = "voice-going-round";
    let note = "mochi-life note \"<none>\" --as note 2026-12-26-d6b27d09";
    for _ in 0..spoke::SAME_COMMAND {
        assert!(!spoke::going_round(chat, note));
    }
    assert!(spoke::going_round(chat, note), "26 Dec 2026: 45 times in a minute");
    assert!(spoke::going_round(chat, &note.replace(" --as", "  --as")), "spaces make no new command");
    assert!(!spoke::going_round(chat, "mochi-life day"), "another command runs");
    assert!(!spoke::going_round("voice-other", note), "another call has its own count");
    spoke::reset(chat);
    assert!(!spoke::going_round(chat, note), "December said something: it may be tried again");
}

#[test]
fn a_question_for_an_agent_is_handed_on_once_not_the_phone() {
    use crate::voice::spoke;
    let chat = "voice-agent-gate-test";
    assert!(wrong_for_agent("shell", "mochi-phone talk-to SY") && wrong_for_agent("shell", "mochi-phone team"));
    assert!(!wrong_for_agent("shell", "mochi-phone talk-to mochi") && !wrong_for_agent("shell", "mochi-phone screen agents") && !wrong_for_agent("shell", "mochi-ask \"x\""));
    assert!(!spoke::agent_open(chat));
    spoke::agent_asked(chat, Some(" ask SY if they did any research"));
    assert!(spoke::agent_open(chat) && !spoke::browser_open(chat));
    assert_eq!(spoke::agent_take(chat), Some(Some("ask SY if they did any research".to_string())));
    spoke::agent_asked(chat, Some("ask SY if they did any research, please"));
    assert_eq!(spoke::agent_take(chat), Some(None), "never handed on twice");
    // Gemini can end the turn before the command it leads to (28 Dec 2026): the question stays until December speaks again
    spoke::turn_over(chat);
    assert!(spoke::agent_open(chat));
    spoke::new_words(chat);
    assert!(!spoke::agent_open(chat));
    spoke::agent_asked(chat, Some("ask SY about the budget"));
    assert_eq!(spoke::agent_take(chat), Some(Some("ask SY about the budget".to_string())), "a new question is handed on again");
    spoke::new_words(chat);
}

#[test]
fn a_turn_that_ends_before_its_command_forgets_nothing() {
    use crate::voice::spoke;
    let chat = "voice-early-turn-end-test";
    spoke::work_asked(chat, "plan my day", false, true);
    spoke::turn_over(chat);
    assert!(spoke::plan_open(chat) && spoke::browser_open(chat), "nothing said yet: the command is still coming");
    spoke::mark(chat);
    spoke::turn_over(chat);
    assert!(!spoke::plan_open(chat) && !spoke::browser_open(chat), "answered: the calendar opens as always");
    spoke::reset(chat);
}

#[test]
fn a_test_call_has_a_made_up_calendar() {
    let today = chrono::NaiveDate::from_ymd_opt(2026, 12, 27).unwrap();
    let day = practice_calendar("mochi-life day", today).unwrap();
    assert!(day.contains("Sunday 27 December") && day.contains("Meeting with Prabesh") && day.contains("Dinner"));
    assert!(practice_calendar("mochi-life find Prabesh", today).unwrap().contains("14:00"));
    for other in ["mochi-life day friday", "mochi-life move dinner --to 18:30", "mochi-life find \"ice cream\"", "mochi-remind list", ""] {
        assert!(practice_calendar(other, today).is_none(), "{other}");
    }
}
