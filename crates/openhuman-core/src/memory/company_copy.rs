//! A chat's memory, copied to the company it belongs to now.
//!
//! Each of December's companies has its own memory (`super::scope`). When a chat is moved to a company, or an old
//! one is sorted, what memory holds of it is stored again at that company's node. It is read from memory itself, never
//! from the chat file: what was kept out of memory (answers read from the phone) stays out. The first copy stays where
//! it was: nothing is deleted here.

use serde::{Deserialize, Serialize};
use tinymemory_api::{ItemKind, ListRequest, MetaFilter, Reach, WriteOptions};

use crate::agent::companies;
use crate::config::Config;
use crate::memory::engine;
use crate::memory::error::{MemoryError, MemoryResult};
use crate::memory::ops::store_many_on_with;
use crate::memory::scope::{MemoryIdentity, ResolvedIdentity};

/// Items read and stored at a time.
const PAGE: usize = 100;

/// `memory_company_copy` params. `from` and `to` are company ids; `personal` (or no `from`) is the shared memory.
#[derive(Debug, Clone, Deserialize)]
pub struct CompanyCopyParams {
    /// The chat.
    pub thread_id: String,
    /// Where its memory is now.
    #[serde(default)]
    pub from: Option<String>,
    /// Where it belongs.
    pub to: String,
}

/// `memory_company_copy` result.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct CompanyCopyView {
    /// The chat's items memory holds in both places now.
    pub copied: u64,
}

fn of(config: &Config, company: Option<&str>) -> ResolvedIdentity {
    MemoryIdentity::root().for_company(companies::named(company)).resolve(config)
}

/// Copies a chat's conversation items between two companies' memories. Storing one again is a replay, so a second
/// run changes nothing.
///
/// # Errors
///
/// The two are the same, the chat id is blank, memory is off, or the engine refused a page.
pub async fn copy(config: &Config, params: CompanyCopyParams) -> MemoryResult<CompanyCopyView> {
    let (from, to) = (of(config, params.from.as_deref()), of(config, Some(&params.to)));
    let thread_id = params.thread_id.trim();
    if thread_id.is_empty() || from.root() == to.root() {
        return Err(MemoryError::invalid("name a chat and two different companies"));
    }
    if to.root() == of(config, None).root() && params.to != "personal" {
        return Err(MemoryError::invalid(format!("`{}` is no company", params.to)));
    }
    let bound = engine::resolve(config).engine()?;
    let mut request = ListRequest::new(
        MetaFilter {
            thread_id: Some(thread_id.to_string()),
            reach: Some(Reach::subtree(from.root().clone())),
            ..MetaFilter::kinds([ItemKind::Conversation])
        },
        PAGE,
    );
    let mut copied = 0;
    loop {
        let page = bound.engine.export(request.clone()).await?;
        let mut items = Vec::with_capacity(page.items.len());
        for exported in page.items {
            let mut item = exported.item;
            let agent = item.meta().agent_id.clone().unwrap_or_else(|| to.agent_id.clone());
            let node = to
                .layout
                .conversations(&agent)
                .map_err(|error| MemoryError::invalid(error.to_string()))?;
            item.meta_mut().namespace = node;
            items.push(item);
        }
        if !items.is_empty() {
            copied += items.len() as u64;
            store_many_on_with(&bound, items, WriteOptions::visible()).await?;
        }
        match page.next_cursor {
            Some(cursor) => request.cursor = Some(cursor),
            None => break,
        }
    }
    tracing::info!(copied, to = %params.to, "[memory:company] a chat's memory copied");
    Ok(CompanyCopyView { copied })
}

#[cfg(test)]
#[path = "company_copy_tests.rs"]
mod tests;
