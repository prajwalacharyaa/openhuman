//! December's companies (`~/OpenHuman/projects/companies/<id>/`): which one a chat belongs to.
//!
//! Everything December runs is a company with its own folder and, since 2026-12-23, its own memory
//! (`memory::scope`). A chat belongs to one by its `company:<id>` label in the thread index. The page it was
//! started from puts it there; a chat started anywhere else is sorted once, from its first message, by the words in
//! each company's `company.json`. Nothing fits: Personal, the shared memory as it always was. Plain files, no AI.

use std::path::{Path, PathBuf};

use serde::Deserialize;

/// Personal: everything that belongs to no company.
const PERSONAL: &str = "personal";
const LABEL: &str = "company:";

#[derive(Debug, Deserialize)]
struct Company {
    #[serde(default)]
    words: Vec<String>,
    #[serde(default)]
    hidden: bool,
}

fn folder(workspace_dir: &Path) -> PathBuf {
    workspace_dir.parent().unwrap_or(workspace_dir).join("projects/companies")
}

fn valid(id: &str) -> bool {
    (2..=31).contains(&id.len())
        && !id.starts_with('-')
        && id.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-')
}

fn labelled(labels: &[String]) -> Option<&str> {
    labels.iter().find_map(|label| label.strip_prefix(LABEL)).filter(|id| valid(id))
}

/// The company among a chat's labels; `None` for Personal.
pub(crate) fn labelled_company(labels: &[String]) -> Option<String> {
    labelled(labels).filter(|id| *id != PERSONAL).map(str::to_string)
}

/// `id` when it is a company's (a header or request names it); `None` for Personal and anything else.
pub(crate) fn named(id: Option<&str>) -> Option<String> {
    id.filter(|id| valid(id) && *id != PERSONAL).map(str::to_string)
}

/// The company a chat is labelled with; `None` for Personal and for a chat with no label.
pub(crate) fn of_thread(workspace_dir: &Path, thread: &str) -> Option<String> {
    labelled_company(&super::agent_notes::thread_labels(workspace_dir, thread)?)
}

/// Which company `text` is about, by the companies' own words; the most mentions win. The same rule as `sort` in
/// `mochi_companies.py` (tiny-setup).
fn sort(workspace_dir: &Path, text: &str) -> Option<String> {
    let mut best: Option<(usize, String)> = None;
    let mut dirs: Vec<_> = std::fs::read_dir(folder(workspace_dir)).ok()?.flatten().collect();
    dirs.sort_by_key(std::fs::DirEntry::file_name);
    for dir in dirs {
        let id = dir.file_name().to_string_lossy().to_string();
        if !valid(&id) || id == PERSONAL {
            continue;
        }
        let Some(company) = std::fs::read_to_string(dir.path().join("company.json"))
            .ok()
            .and_then(|raw| serde_json::from_str::<Company>(&raw).ok())
        else {
            continue;
        };
        let words: Vec<String> = company
            .words
            .iter()
            .filter(|word| !word.trim().is_empty())
            .map(|word| word.split_whitespace().map(regex::escape).collect::<Vec<_>>().join(r"[\s-]*"))
            .collect();
        if company.hidden || words.is_empty() {
            continue;
        }
        let Ok(pattern) = regex::Regex::new(&format!(r"(?i)\b(?:{})\b", words.join("|"))) else { continue };
        let found = pattern.find_iter(text).count();
        if found > best.as_ref().map_or(0, |(most, _)| *most) {
            best = Some((found, id));
        }
    }
    best.map(|(_, id)| id)
}

/// The company a turn works for. `first`: the message, when it opens the chat; an unlabelled chat is then sorted and
/// labelled, so it stays where it is until December moves it.
pub(crate) async fn of_turn(workspace_dir: &Path, thread: &str, first: Option<&str>) -> Option<String> {
    let mut labels = super::agent_notes::thread_labels(workspace_dir, thread).unwrap_or_default();
    if labels.iter().any(|label| label.starts_with(LABEL)) {
        return labelled_company(&labels);
    }
    if labels.iter().any(|label| label.starts_with("agent:")) {
        return None; // an agent's chat keeps its own notes (`agent_notes`)
    }
    let company = sort(workspace_dir, first?)?;
    // an old chat whose session was cleaned up also looks new to the engine: only a chat's first message sorts it
    let messages = crate::threads::store::blocking::get_messages(workspace_dir.to_path_buf(), thread.to_string()).await;
    if messages.is_ok_and(|messages| messages.len() > 1) {
        return None;
    }
    labels.push(format!("{LABEL}{company}"));
    if let Err(error) = crate::threads::store::blocking::update_thread_labels(
        workspace_dir.to_path_buf(),
        thread.to_string(),
        labels,
        chrono::Utc::now().to_rfc3339(),
    )
    .await
    {
        // without its label the next turn would not know: better all of this chat in Personal than half of it
        tracing::warn!(%error, "[companies] a new chat could not be labelled; it stays in Personal");
        return None;
    }
    tracing::info!(company = %company, "[companies] a new chat belongs to a company");
    Some(company)
}

#[cfg(test)]
#[path = "companies_tests.rs"]
mod tests;
