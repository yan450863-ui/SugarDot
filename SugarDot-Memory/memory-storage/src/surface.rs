use crate::{
    SqliteStore, artifacts, cursor_number, decode, encode, ensure_scope, messages, sql_error,
};
use memory_core::{
    ArtifactState, Error, Memory, Page, Result, Surface, SurfaceActor, SurfacePatch,
    SurfaceRevision, TokenCounter, apply_surface, new_id, rollback_surface, validate_id,
};
use rusqlite::{Connection, OptionalExtension, params};
use std::collections::HashSet;

pub struct SurfaceAccess<'a> {
    pub actor: SurfaceActor,
    pub authorized_sources: Option<&'a HashSet<String>>,
    pub counter: &'a dyn TokenCounter,
    pub cap: usize,
    pub now: i64,
}

impl SqliteStore {
    pub fn patch_surface(
        &self,
        scope: &str,
        patch: &SurfacePatch,
        access: SurfaceAccess<'_>,
    ) -> Result<Surface> {
        let SurfaceAccess {
            actor,
            authorized_sources,
            counter,
            cap,
            now,
        } = access;
        let result = self.write(|transaction| {
            ensure_scope(transaction, scope, now)?;
            let current = select_surface(transaction, scope)?;
            let change = apply_surface(&current, patch, actor, now, counter, cap)?;
            let new_entry_ids: HashSet<_> = change
                .next
                .entries
                .iter()
                .filter(|entry| !current.entries.contains(entry))
                .map(|entry| entry.entry_id.as_str())
                .collect();
            for entry in change
                .next
                .entries
                .iter()
                .filter(|entry| new_entry_ids.contains(entry.entry_id.as_str()))
            {
                for source in &entry.source_refs {
                    let source = messages::select_message(transaction, scope, source)?;
                    if source.state != memory_core::MessageState::Complete {
                        return Err(Error::invalid("persona note sources must be complete"));
                    }
                    if actor == SurfaceActor::Foreground
                        && (authorized_sources.is_none_or(|allowed| !allowed.contains(&source.id))
                            || source.role == memory_core::Role::Tool
                            || matches!(
                                source.kind,
                                memory_core::ContentKind::External
                                    | memory_core::ContentKind::ToolOutput
                            ))
                    {
                        return Err(Error::new(
                            "forbidden",
                            "the model cannot use that source for a persona note",
                        ));
                    }
                }
            }
            for entry in change.archived {
                let memory = Memory {
                    id: new_id(),
                    memory_type: "persona_note".to_owned(),
                    content: entry.text,
                    reality: entry.kind,
                    confidence: 1.0,
                    importance: 0.5,
                    tags: vec![entry.section],
                    aliases: Vec::new(),
                    source_ids: entry.source_refs,
                    valid_from: now,
                    valid_to: None,
                    supersedes: None,
                    pinned: false,
                    state: ArtifactState::Active,
                };
                artifacts::write_artifact(
                    transaction,
                    scope,
                    artifacts::Artifact::Memory(&memory),
                    None,
                    Some(&entry.entry_id),
                )?;
            }
            for id in &change.purged_ids {
                purge_entry(transaction, scope, id)?;
            }
            let revision = SurfaceRevision {
                revision: change.next.revision,
                created_at: now,
                actor,
                reason: patch.reason.clone(),
                snapshot: change.next,
            };
            write_surface(transaction, scope, &revision)?;
            Ok((revision.snapshot, !change.purged_ids.is_empty()))
        })?;
        if result.1 {
            self.checkpoint()?;
        }
        Ok(result.0)
    }

    pub fn surface_revisions(
        &self,
        scope: &str,
        cursor: Option<&str>,
        limit: usize,
    ) -> Result<Page<SurfaceRevision>> {
        validate_id(scope)?;
        let db = self.lock()?;
        let limit = limit.clamp(1, 100);
        let before = cursor
            .map(|value| cursor_number(Some(value)))
            .transpose()?
            .unwrap_or(i64::MAX);
        let mut stmt = db.prepare(
            "SELECT created_at,actor,reason,snapshot FROM surface_revisions WHERE scope=?1 AND revision<?2 ORDER BY revision DESC LIMIT ?3",
        ).map_err(sql_error)?;
        let mut items = stmt
            .query_map(params![scope, before, (limit + 1) as i64], map_revision)
            .map_err(sql_error)?
            .map(|row| revision(row.map_err(sql_error)?))
            .collect::<Result<Vec<_>>>()?;
        let has_next = items.len() > limit;
        items.truncate(limit);
        let next_cursor = items
            .last()
            .filter(|_| has_next)
            .map(|item| item.revision.to_string());
        Ok(Page { items, next_cursor })
    }

    pub fn rollback_notes(
        &self,
        scope: &str,
        to: u64,
        patch_reason: &str,
        expected: u64,
        access: SurfaceAccess<'_>,
    ) -> Result<Surface> {
        if access.actor != SurfaceActor::User {
            return Err(Error::new("forbidden", "only the user can roll back notes"));
        }
        self.write(|transaction| {
            let current = select_surface(transaction, scope)?;
            let old = if to == 0 {
                SurfaceRevision { revision: 0, actor: SurfaceActor::User, reason: "initial".to_owned(), created_at: 0, snapshot: Surface::default() }
            } else {
                transaction.query_row("SELECT created_at,actor,reason,snapshot FROM surface_revisions WHERE scope=?1 AND revision=?2",
                    params![scope,crate::integer(to)?], map_revision).optional().map_err(sql_error)?
                    .map(revision).transpose()?.ok_or_else(|| Error::missing("surface revision is unavailable"))?
            };
            let snapshot = rollback_surface(&current, &old, expected, patch_reason, access.counter, access.cap)?;
            for entry in &snapshot.entries {
                for source in &entry.source_refs { messages::select_message(transaction, scope, source)?; }
            }
            let next = SurfaceRevision { revision: snapshot.revision, created_at: access.now,
                actor: SurfaceActor::User, reason: patch_reason.to_owned(), snapshot };
            ensure_scope(transaction, scope, access.now)?;
            write_surface(transaction, scope, &next)?;
            Ok(next.snapshot)
        })
    }
}

pub(crate) fn select_surface(db: &Connection, scope: &str) -> Result<Surface> {
    let current = db
        .query_row(
            "SELECT revision,auto_edit,entries FROM surfaces WHERE scope=?1",
            [scope],
            |row| {
                Ok((
                    crate::unsigned(row, 0)?,
                    row.get::<_, bool>(1)?,
                    row.get::<_, String>(2)?,
                ))
            },
        )
        .optional()
        .map_err(sql_error)?;
    if let Some((revision, auto_edit, entries)) = current {
        Ok(Surface {
            revision,
            auto_edit,
            entries: decode(&entries)?,
        })
    } else {
        Ok(Surface::default())
    }
}

pub(crate) fn write_surface(
    db: &Connection,
    scope: &str,
    revision: &SurfaceRevision,
) -> Result<()> {
    let snapshot = &revision.snapshot;
    db.execute("INSERT INTO surfaces(scope,revision,auto_edit,entries) VALUES(?1,?2,?3,?4)
        ON CONFLICT(scope) DO UPDATE SET revision=excluded.revision,auto_edit=excluded.auto_edit,entries=excluded.entries",
        params![scope,crate::integer(snapshot.revision)?,snapshot.auto_edit,encode(&snapshot.entries)?]).map_err(sql_error)?;
    insert_revision(db, scope, revision)
}

pub(crate) fn insert_revision(db: &Connection, scope: &str, item: &SurfaceRevision) -> Result<()> {
    db.execute("INSERT INTO surface_revisions(scope,revision,created_at,actor,reason,snapshot) VALUES(?1,?2,?3,?4,?5,?6)",
        params![scope,crate::integer(item.revision)?,item.created_at,
            if item.actor == SurfaceActor::User { "user" } else { "foreground" },item.reason,encode(&item.snapshot)?]).map_err(sql_error)?;
    Ok(())
}

pub(crate) fn select_all_revisions(db: &Connection, scope: &str) -> Result<Vec<SurfaceRevision>> {
    let mut stmt = db.prepare("SELECT created_at,actor,reason,snapshot FROM surface_revisions WHERE scope=?1 ORDER BY revision").map_err(sql_error)?;
    stmt.query_map([scope], map_revision)
        .map_err(sql_error)?
        .map(|row| revision(row.map_err(sql_error)?))
        .collect()
}

fn map_revision(row: &rusqlite::Row<'_>) -> rusqlite::Result<(i64, String, String, String)> {
    Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?))
}

fn revision(row: (i64, String, String, String)) -> Result<SurfaceRevision> {
    let snapshot: Surface = decode(&row.3)?;
    Ok(SurfaceRevision {
        revision: snapshot.revision,
        created_at: row.0,
        actor: if row.1 == "user" {
            SurfaceActor::User
        } else {
            SurfaceActor::Foreground
        },
        reason: row.2,
        snapshot,
    })
}

fn purge_entry(db: &Connection, scope: &str, entry: &str) -> Result<()> {
    db.execute(
        "DELETE FROM surface_revisions WHERE scope=?1 AND EXISTS(
        SELECT 1 FROM json_each(snapshot,'$.entries') WHERE json_extract(value,'$.entry_id')=?2)",
        params![scope, entry],
    )
    .map_err(sql_error)?;
    db.execute(
        "DELETE FROM artifacts WHERE scope=?1 AND surface_origin=?2",
        params![scope, entry],
    )
    .map_err(sql_error)?;
    db.execute("DELETE FROM retrieval_traces WHERE scope=?1", [scope])
        .map_err(sql_error)?;
    Ok(())
}

pub(crate) fn purge_source(db: &Connection, scope: &str, source: &str, now: i64) -> Result<()> {
    let mut surface = select_surface(db, scope)?;
    let mut affected: HashSet<String> = surface
        .entries
        .iter()
        .filter(|entry| entry.source_refs.iter().any(|id| id == source))
        .map(|entry| entry.entry_id.clone())
        .collect();
    let mut stmt = db.prepare(
        "SELECT DISTINCT json_extract(e.value,'$.entry_id') FROM surface_revisions sr,
        json_each(sr.snapshot,'$.entries') e, json_each(e.value,'$.source_refs') r WHERE sr.scope=?1 AND r.value=?2",
    ).map_err(sql_error)?;
    for row in stmt
        .query_map(params![scope, source], |row| row.get::<_, String>(0))
        .map_err(sql_error)?
    {
        affected.insert(row.map_err(sql_error)?);
    }
    drop(stmt);
    if affected.is_empty() {
        return Ok(());
    }
    for id in &affected {
        purge_entry(db, scope, id)?;
    }
    surface
        .entries
        .retain(|entry| !affected.contains(&entry.entry_id));
    surface.revision += 1;
    write_surface(
        db,
        scope,
        &SurfaceRevision {
            revision: surface.revision,
            created_at: now,
            actor: SurfaceActor::User,
            reason: "source_invalidated".to_owned(),
            snapshot: surface,
        },
    )
}
