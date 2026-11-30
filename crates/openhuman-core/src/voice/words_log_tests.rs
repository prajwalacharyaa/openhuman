use super::*;
use chrono::TimeZone;

#[test]
fn a_line_reads_like_the_journal() {
    let at = chrono::Local.with_ymd_and_hms(2026, 11, 30, 11, 40, 5).unwrap();
    let line = format_line(at, "[voice-live] tool shell: mochi-ask \"two\nlines\"");
    assert!(line.starts_with("2026-11-30T11:40:05"));
    assert!(line.ends_with(" mochi-core openhuman[words]: [voice-live] tool shell: mochi-ask \"two lines\"\n"));
    assert_eq!(line.matches('\n').count(), 1);
}

#[test]
fn the_journal_gets_no_words() {
    let s = shape("shell", "mochi-ask \"my bank password is in the drawer\"");
    assert_eq!(s, "shell mochi-ask, 45 chars (words in the vault)");
    assert!(!s.contains("bank"));
    let s = shape("web_search_tool", "weather in Pokhara today");
    assert_eq!(s, "web_search_tool 24 chars (words in the vault)");
    // the readers' patterns for a step with words must not match the shape line
    assert!(!format!("[voice-live] tool {s}").contains(": "));
}
