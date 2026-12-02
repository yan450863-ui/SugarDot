use crate::{Error, Reality, Result, TokenCounter, new_id, validate_id};
use serde::{Deserialize, Serialize};
use std::collections::HashSet;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SurfaceEntry {
    pub entry_id: String,
    pub section: String,
    pub text: String,
    pub source_refs: Vec<String>,
    pub kind: Reality,
    pub locked: bool,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Surface {
    pub revision: u64,
    pub auto_edit: bool,
    pub entries: Vec<SurfaceEntry>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SurfaceRevision {
    pub revision: u64,
    pub created_at: i64,
    pub reason: String,
    pub actor: SurfaceActor,
    pub snapshot: Surface,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SurfaceActor {
    User,
    Foreground,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SurfaceInput {
    pub section: String,
    pub text: String,
    #[serde(default)]
    pub source_refs: Vec<String>,
    #[serde(default)]
    pub kind: Reality,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum SurfaceOp {
    Append {
        entry: SurfaceInput,
    },
    Edit {
        entry_id: String,
        entry: SurfaceInput,
    },
    Delete {
        entry_id: String,
        #[serde(default)]
        purge: bool,
    },
    Archive {
        entry_id: String,
    },
    Rewrite {
        entries: Vec<SurfaceInput>,
    },
    Lock {
        entry_id: String,
        locked: bool,
    },
    AutoEdit {
        enabled: bool,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SurfacePatch {
    pub expected_revision: u64,
    pub reason: String,
    pub operations: Vec<SurfaceOp>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SurfaceStats {
    pub tokens: usize,
    pub limit: usize,
    pub remaining: usize,
    pub used_percent: usize,
    pub recommendation: &'static str,
}

pub struct SurfaceChange {
    pub next: Surface,
    pub archived: Vec<SurfaceEntry>,
    pub purged_ids: Vec<String>,
}

pub fn surface_stats(
    surface: &Surface,
    counter: &dyn TokenCounter,
    cap: usize,
) -> Result<SurfaceStats> {
    let mut tokens = 0usize;
    for entry in &surface.entries {
        let text = serde_json::to_string(&(
            entry.section.as_str(),
            entry.text.as_str(),
            &entry.source_refs,
            entry.kind,
        ))
        .map_err(|_| Error::new("serialization_error", "could not count persona notes"))?;
        tokens = tokens.saturating_add(counter.count(&text)?);
    }
    let used_percent = if cap == 0 && tokens > 0 {
        101
    } else {
        tokens.saturating_mul(100) / cap.max(1)
    };
    let recommendation = match used_percent {
        101.. => "over_capacity",
        95..=100 => "free_space_first",
        85..=94 => "merge_or_archive",
        70..=84 => "capacity_notice",
        _ => "available",
    };
    Ok(SurfaceStats {
        tokens,
        limit: cap,
        remaining: cap.saturating_sub(tokens),
        used_percent,
        recommendation,
    })
}

pub fn apply_surface(
    current: &Surface,
    patch: &SurfacePatch,
    actor: SurfaceActor,
    now: i64,
    counter: &dyn TokenCounter,
    cap: usize,
) -> Result<SurfaceChange> {
    validate_revision(current, patch.expected_revision, &patch.reason)?;
    if patch.operations.is_empty() || patch.operations.len() > 100 {
        return Err(Error::invalid(
            "provide between 1 and 100 surface operations",
        ));
    }
    if actor == SurfaceActor::Foreground && !current.auto_edit {
        return Err(Error::new(
            "forbidden",
            "autonomous surface editing is disabled",
        ));
    }
    let mut next = current.clone();
    let mut archived = Vec::new();
    let mut purged_ids = Vec::new();
    for op in &patch.operations {
        match op {
            SurfaceOp::Append { entry } => {
                next.entries.push(entry_from(entry, new_id(), actor, now)?)
            }
            SurfaceOp::Edit { entry_id, entry } => {
                let index = editable_entry(&next, entry_id)?;
                next.entries[index] = entry_from(entry, entry_id.clone(), actor, now)?;
            }
            SurfaceOp::Delete { entry_id, purge } => {
                if *purge {
                    require_user(actor)?;
                    validate_id(entry_id)?;
                    if let Some(index) = next
                        .entries
                        .iter()
                        .position(|entry| &entry.entry_id == entry_id)
                    {
                        editable_entry(&next, entry_id)?;
                        next.entries.remove(index);
                    }
                    purged_ids.push(entry_id.clone());
                } else {
                    let index = editable_entry(&next, entry_id)?;
                    next.entries.remove(index);
                }
            }
            SurfaceOp::Archive { entry_id } => {
                let index = editable_entry(&next, entry_id)?;
                let entry = next.entries.remove(index);
                if entry.source_refs.is_empty() {
                    return Err(Error::invalid(
                        "archiving a surface entry requires a valid source",
                    ));
                }
                archived.push(entry);
            }
            SurfaceOp::Rewrite { entries } => {
                if entries.len() > 100 {
                    return Err(Error::invalid("surface rewrite exceeds 100 entries"));
                }
                next.entries.retain(|entry| entry.locked);
                for entry in entries {
                    next.entries.push(entry_from(entry, new_id(), actor, now)?);
                }
            }
            SurfaceOp::Lock { entry_id, locked } => {
                require_user(actor)?;
                let entry = next
                    .entries
                    .iter_mut()
                    .find(|entry| &entry.entry_id == entry_id)
                    .ok_or_else(|| Error::missing("surface entry not found"))?;
                entry.locked = *locked;
                entry.updated_at = now;
            }
            SurfaceOp::AutoEdit { enabled } => {
                require_user(actor)?;
                next.auto_edit = *enabled;
            }
        }
    }
    validate_capacity(current, &next, counter, cap)?;
    next.revision += 1;
    Ok(SurfaceChange {
        next,
        archived,
        purged_ids,
    })
}

pub fn rollback_surface(
    current: &Surface,
    revision: &SurfaceRevision,
    expected_revision: u64,
    reason: &str,
    counter: &dyn TokenCounter,
    cap: usize,
) -> Result<Surface> {
    validate_revision(current, expected_revision, reason)?;
    let locked: Vec<_> = current
        .entries
        .iter()
        .filter(|entry| entry.locked)
        .cloned()
        .collect();
    let ids: HashSet<_> = locked.iter().map(|entry| entry.entry_id.as_str()).collect();
    let mut entries = revision.snapshot.entries.clone();
    entries.retain(|entry| !ids.contains(entry.entry_id.as_str()));
    for entry in &mut entries {
        entry.locked = false;
    }
    entries.extend(locked);
    let next = Surface {
        revision: current.revision + 1,
        auto_edit: current.auto_edit,
        entries,
    };
    validate_capacity(current, &next, counter, cap)?;
    Ok(next)
}

fn validate_revision(current: &Surface, expected_revision: u64, reason: &str) -> Result<()> {
    if current.revision != expected_revision {
        return Err(Error::conflict(format!(
            "surface revision is {}",
            current.revision
        )));
    }
    if reason.trim().is_empty() || reason.chars().count() > 400 {
        return Err(Error::invalid("a reason of 1–400 characters is required"));
    }
    Ok(())
}

fn validate_capacity(
    current: &Surface,
    next: &Surface,
    counter: &dyn TokenCounter,
    cap: usize,
) -> Result<()> {
    if next.entries.len() > 1024 {
        return Err(Error::new(
            "surface_capacity",
            "surface entry capacity exceeded",
        ));
    }
    let size = surface_stats(next, counter, cap)?.tokens;
    if size > cap && size > surface_stats(current, counter, cap)?.tokens {
        return Err(Error::new(
            "surface_capacity",
            "persona notes exceed the configured surface budget",
        ));
    }
    Ok(())
}

fn entry_from(
    entry: &SurfaceInput,
    entry_id: String,
    actor: SurfaceActor,
    now: i64,
) -> Result<SurfaceEntry> {
    if entry.section.trim().is_empty()
        || entry.section.chars().count() > 80
        || entry.text.trim().is_empty()
        || entry.text.len() > 64_000
        || entry.source_refs.len() > 32
    {
        return Err(Error::invalid(
            "invalid persona note section, size, or source count",
        ));
    }
    if entry.kind == Reality::Verified {
        return Err(Error::invalid("surface edits cannot assert verified facts"));
    }
    let mut source_refs = entry.source_refs.clone();
    for source in &source_refs {
        validate_id(source)?;
    }
    source_refs.sort_unstable();
    source_refs.dedup();
    Ok(SurfaceEntry {
        entry_id,
        source_refs,
        section: entry.section.clone(),
        text: entry.text.clone(),
        locked: false,
        kind: if actor == SurfaceActor::Foreground {
            Reality::Opinion
        } else {
            entry.kind
        },
        updated_at: now,
    })
}

fn editable_entry(surface: &Surface, id: &str) -> Result<usize> {
    let index = surface
        .entries
        .iter()
        .position(|entry| entry.entry_id == id)
        .ok_or_else(|| Error::missing("surface entry not found"))?;
    if surface.entries[index].locked {
        return Err(Error::new("forbidden", "this entry is locked by the user"));
    }
    Ok(index)
}

fn require_user(actor: SurfaceActor) -> Result<()> {
    if actor != SurfaceActor::User {
        return Err(Error::new(
            "forbidden",
            "this surface operation requires the user",
        ));
    }
    Ok(())
}
