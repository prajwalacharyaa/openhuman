//! A call's words (December's requests, what the commands answered, Mochi's retold answers) go to a file inside
//! the encrypted vault, not to the journal: the journal stays readable to root while the vault is locked. The
//! journal gets only the shape ("mochi-ask, 212 chars (words in the vault)"). The phone's Doing list
//! (mochi-activity) and scripts/call-review read this file. Lines look like `journalctl -o short-iso`, so the
//! readers merge them with the journal by time.

use std::io::Write;

/// What a journal line that left its words here ends with.
pub(crate) const IN_THE_VAULT: &str = "(words in the vault)";
const MAX_BYTES: u64 = 5 * 1024 * 1024; // then it becomes call-words.log.1 (one older file kept)

fn path() -> std::path::PathBuf {
    let workspace = std::env::var_os("OPENHUMAN_WORKSPACE")
        .map(std::path::PathBuf::from)
        .unwrap_or_else(|| std::path::PathBuf::from("/home/openhuman/OpenHuman/workspace"));
    workspace.parent().unwrap_or(&workspace).join("logs/call-words.log")
}

/// One line as `journalctl -o short-iso` writes it.
pub(crate) fn format_line(at: chrono::DateTime<chrono::Local>, message: &str) -> String {
    let one_line = message.replace(['\n', '\r'], " ");
    format!("{} mochi-core openhuman[words]: {one_line}\n", at.format("%Y-%m-%dT%H:%M:%S%:z"))
}

/// Append one line; a failure only warns (never stops a call).
pub(crate) fn write(message: &str) {
    let path = path();
    let result = (|| -> std::io::Result<()> {
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        if std::fs::metadata(&path).map(|m| m.len() > MAX_BYTES).unwrap_or(false) {
            std::fs::rename(&path, path.with_extension("log.1"))?;
        }
        use std::os::unix::fs::OpenOptionsExt;
        let mut file = std::fs::OpenOptions::new().create(true).append(true).mode(0o600).open(&path)?;
        file.write_all(format_line(chrono::Local::now(), message).as_bytes())
    })();
    if let Err(e) = result {
        tracing::warn!("[voice-live] the call's words file couldn't be written: {e}");
    }
}

/// The journal's version of a step: the tool, the helper it ran (first word of a command), the size.
pub(crate) fn shape(name: &str, detail: &str) -> String {
    let helper = if name == "shell" { detail.split_whitespace().next().unwrap_or("") } else { "" };
    let helper = if helper.is_empty() { String::new() } else { format!(" {helper},") };
    format!("{name}{helper} {} chars {IN_THE_VAULT}", detail.chars().count())
}

#[cfg(test)]
#[path = "words_log_tests.rs"]
mod tests;
