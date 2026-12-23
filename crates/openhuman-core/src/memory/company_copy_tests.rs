use super::*;

use chrono::Utc;

use crate::memory::lifecycle::hooks::{pre_turn, PreTurnInput};
use crate::memory::test_fixtures::{bind_reference, config_in, stored};

async fn say(config: &Config, who: &ResolvedIdentity, thread: &str, index: u32, text: &str) {
    pre_turn(
        config,
        who,
        PreTurnInput {
            thread_id: thread.into(),
            turn_index: index,
            user_text: text.into(),
            in_prompt_from: 0,
            at: Utc::now(),
            resumed_after_compaction: false,
            observed_actor: None,
        },
    )
    .await;
}

fn params(from: Option<&str>, to: &str) -> CompanyCopyParams {
    CompanyCopyParams { thread_id: "thread-a".into(), from: from.map(str::to_string), to: to.into() }
}

#[tokio::test]
async fn a_chat_is_copied_once_to_its_company_and_nothing_else_is() {
    let tmp = tempfile::tempdir().unwrap();
    let config = config_in(&tmp);
    let engine = bind_reference(&config);
    let me = MemoryIdentity::agent("orchestrator").resolve(&config);
    say(&config, &me, "thread-a", 0, "The JiguBites deals page needs a filter").await;
    say(&config, &me, "thread-a", 2, "Make the filter remember the city").await;
    say(&config, &me, "thread-b", 0, "Remind me to call mum").await;

    assert_eq!(copy(&config, params(None, "jigubites")).await.unwrap().copied, 2);
    assert_eq!(copy(&config, params(None, "jigubites")).await.unwrap().copied, 2, "again: the same two");

    let at = |company: Option<&str>| MetaFilter {
        reach: Some(Reach::subtree(of(&config, company).root().clone())),
        ..MetaFilter::kinds([ItemKind::Conversation])
    };
    let company = stored(&engine, at(Some("jigubites"))).await;
    assert_eq!(company.len(), 2, "a replay is no second copy");
    assert!(company.iter().all(|hit| hit.meta.thread_id.as_deref() == Some("thread-a")));
    assert_eq!(stored(&engine, at(None)).await.len(), 3, "Personal keeps what it had, and sees no company");
    assert!(stored(&engine, at(Some("shares"))).await.is_empty());
}

#[tokio::test]
async fn refuses_what_is_no_move() {
    let tmp = tempfile::tempdir().unwrap();
    let config = config_in(&tmp);
    bind_reference(&config);
    for bad in [params(None, "personal"), params(Some("jigubites"), "jigubites"), params(None, "../etc"), params(None, "")] {
        assert!(copy(&config, bad.clone()).await.is_err(), "{bad:?}");
    }
}
