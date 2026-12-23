use super::*;

fn place() -> (tempfile::TempDir, PathBuf) {
    let root = tempfile::tempdir().unwrap();
    let workspace = root.path().join("workspace");
    std::fs::create_dir_all(workspace.join("memory/conversations")).unwrap();
    for (id, raw) in [
        ("jigubites", r#"{"words":["jigubites","jigu bites"]}"#),
        ("shares", r#"{"words":["nepse","share price"]}"#),
        ("old", r#"{"words":["momo"],"hidden":true}"#),
        ("personal", r#"{"words":["call"]}"#),
        ("broken", "{"),
    ] {
        let dir = root.path().join("projects/companies").join(id);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("company.json"), raw).unwrap();
    }
    (root, workspace)
}

#[test]
fn a_message_is_sorted_by_the_companies_words() {
    let (_root, workspace) = place();
    for (text, want) in [
        ("Check the JiguBites logs", Some("jigubites")),
        ("why is jigu-bites slow", Some("jigubites")),
        ("NEPSE and the share price, then jigubites", Some("shares")),
        ("share this photo with Mark", None),
        ("where are the momos", None),
        ("momo near me", None),
        ("remind me to call mum", None),
    ] {
        assert_eq!(sort(&workspace, text).as_deref(), want, "{text}");
    }
}

#[tokio::test]
async fn a_label_decides_and_a_later_message_never_moves_a_chat() {
    let (_root, workspace) = place();
    std::fs::write(
        workspace.join("memory/conversations/threads.jsonl"),
        "{\"op\":\"upsert\",\"thread_id\":\"thread-a\",\"labels\":[\"company:shares\"]}\n\
         {\"op\":\"upsert\",\"thread_id\":\"thread-b\",\"labels\":[\"company:personal\"]}\n\
         {\"op\":\"upsert\",\"thread_id\":\"thread-c\",\"labels\":[\"agent:mark\"]}\n\
         {\"op\":\"upsert\",\"thread_id\":\"thread-d\",\"labels\":[]}\n\
         {\"op\":\"upsert\",\"thread_id\":\"thread-e\",\"labels\":[\"company:../etc\"]}\n",
    )
    .unwrap();
    assert_eq!(of_thread(&workspace, "thread-a").as_deref(), Some("shares"));
    assert_eq!(of_turn(&workspace, "thread-a", Some("the jigubites logs")).await.as_deref(), Some("shares"));
    assert_eq!(of_turn(&workspace, "thread-b", Some("the jigubites logs")).await, None);
    assert_eq!(of_turn(&workspace, "thread-c", Some("the jigubites logs")).await, None);
    assert_eq!(of_turn(&workspace, "thread-d", None).await, None);
    assert_eq!(of_turn(&workspace, "thread-e", Some("the jigubites logs")).await, None);
}
