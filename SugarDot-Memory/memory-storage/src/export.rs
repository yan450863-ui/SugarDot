use crate::{
    SqliteStore, artifacts, decode, encode, ensure_conversation, ensure_scope, messages, sql_error,
    surface,
};
use memory_core::{
    ArchiveState, EXPORT_VERSION, Error, Memory, Message, MessageState, Node, Result, Surface,
    SurfaceRevision, sha256, validate_content, validate_id,
};
use rusqlite::{Connection, params};
use serde::{Deserialize, Serialize};
use std::{
    collections::{HashMap, HashSet},
    fs::OpenOptions,
    path::Path,
    time::Duration,
};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PortableExport {
    pub schema_version: u32,
    pub checksum: String,
    pub contents: ExportContents,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ExportContents {
    pub scope_id: String,
    pub conversations: Vec<ConversationExport>,
    pub messages: Vec<Message>,
    pub source_revisions: Vec<crate::SourceRevision>,
    pub nodes: Vec<Node>,
    pub memories: Vec<Memory>,
    pub relations: Vec<(String, String, String)>,
    pub surface: Surface,
    pub surface_revisions: Vec<SurfaceRevision>,
    pub deleted_sources: Vec<(String, i64)>,
    pub forgotten_fingerprints: Vec<String>,
    pub archived_surface_entries: Vec<(String, String)>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ConversationExport {
    pub id: String,
    pub next_seq: i64,
    pub allow_background: bool,
}

impl SqliteStore {
    pub fn export_scope(&self, scope: &str) -> Result<PortableExport> {
        validate_id(scope)?;
        let db = self.lock()?;
        let mut stmt = db
            .prepare(
                "SELECT id,next_seq,allow_background FROM conversations WHERE scope=?1 ORDER BY id",
            )
            .map_err(sql_error)?;
        let conversations = stmt
            .query_map([scope], |row| {
                Ok(ConversationExport {
                    id: row.get(0)?,
                    next_seq: row.get(1)?,
                    allow_background: row.get(2)?,
                })
            })
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        let mut stmt = db
            .prepare(&format!(
                "SELECT {} FROM messages m WHERE scope=?1 ORDER BY conversation_id,seq",
                messages::COLUMNS
            ))
            .map_err(sql_error)?;
        let mut messages = stmt
            .query_map([scope], messages::map_message)
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        for message in &mut messages {
            if message.state == MessageState::Draft {
                message.state = MessageState::Interrupted;
            }
        }
        let nodes = artifact_payloads(&db, scope, "node")?;
        let memories = artifact_payloads(&db, scope, "memory")?;
        let mut stmt = db.prepare("SELECT from_id,to_id,relation FROM edges WHERE scope=?1 ORDER BY from_id,to_id,relation").map_err(sql_error)?;
        let relations = stmt
            .query_map([scope], |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)))
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        let mut stmt = db
            .prepare("SELECT id,deleted_at FROM deleted_sources WHERE scope=?1 ORDER BY id")
            .map_err(sql_error)?;
        let deleted_sources = stmt
            .query_map([scope], |row| Ok((row.get(0)?, row.get(1)?)))
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        let mut stmt = db
            .prepare(
                "SELECT fingerprint FROM forgotten_memories WHERE scope=?1 ORDER BY fingerprint",
            )
            .map_err(sql_error)?;
        let forgotten_fingerprints = stmt
            .query_map([scope], |row| row.get(0))
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        let mut stmt = db.prepare("SELECT id,surface_origin FROM artifacts WHERE scope=?1 AND surface_origin IS NOT NULL ORDER BY id").map_err(sql_error)?;
        let archived_surface_entries = stmt
            .query_map([scope], |row| Ok((row.get(0)?, row.get(1)?)))
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        let contents = ExportContents {
            scope_id: scope.to_owned(),
            conversations,
            messages,
            nodes,
            memories,
            relations,
            surface: surface::select_surface(&db, scope)?,
            surface_revisions: surface::select_all_revisions(&db, scope)?,
            source_revisions: messages::select_source_revisions(&db, scope, None, i64::MAX, -1)?,
            deleted_sources,
            forgotten_fingerprints,
            archived_surface_entries,
        };
        Ok(PortableExport {
            schema_version: EXPORT_VERSION,
            checksum: sha256(encode(&contents)?),
            contents,
        })
    }

    pub fn import_scope(&self, bundle: &PortableExport, scope: &str, now: i64) -> Result<()> {
        validate_id(scope)?;
        if bundle.schema_version != EXPORT_VERSION
            || bundle.checksum != sha256(encode(&bundle.contents)?)
        {
            return Err(Error::invalid(
                "unsupported export format or checksum mismatch",
            ));
        }
        validate_export(&bundle.contents)?;
        self.write(|db| {
            let has_data: bool = db.query_row("SELECT EXISTS(SELECT 1 FROM profiles WHERE scope=?1)",
                [scope], |row| row.get(0)).map_err(sql_error)?;
            if has_data { return Err(Error::conflict("choose a new scope for transactional import")); }
            ensure_scope(db, scope, now)?;
            for conversation in &bundle.contents.conversations {
                ensure_conversation(db, scope, &conversation.id, now)?;
                db.execute("UPDATE conversations SET next_seq=?3,allow_background=?4 WHERE scope=?1 AND id=?2",
                    params![scope,conversation.id,conversation.next_seq,conversation.allow_background]).map_err(sql_error)?;
            }
            for message in &bundle.contents.messages {
                import_message(db, scope, message)?;
                if message.archive_state == ArchiveState::Archived {
                    db.execute("INSERT INTO archive_cursors(scope,conversation_id,highest_committed_seq) VALUES(?1,?2,?3)
                         ON CONFLICT(scope,conversation_id) DO UPDATE SET highest_committed_seq=max(highest_committed_seq,excluded.highest_committed_seq)",
                        params![scope,message.conversation_id,message.seq]).map_err(sql_error)?;
                }
            }
            for revision in &bundle.contents.source_revisions {
                let mut revision = revision.clone();
                revision.message.scope_id = scope.to_owned();
                messages::write_source_revision(db,&revision)?;
            }
            let mut nodes: Vec<_> = bundle.contents.nodes.iter().collect();
            nodes.sort_by_key(|node| node.level);
            for node in nodes {
                artifacts::write_artifact(db, scope, artifacts::Artifact::Node(node), None, None)?;
            }
            let origins: HashMap<_,_> = bundle.contents.archived_surface_entries.iter().map(|(item,entry)| (item,entry)).collect();
            for memory in &bundle.contents.memories {
                artifacts::write_artifact(db, scope, artifacts::Artifact::Memory(memory), None, origins.get(&memory.id).map(|value| value.as_str()))?;
            }
            for (from,to,kind) in &bundle.contents.relations {
                db.execute("INSERT INTO edges(scope,from_id,to_id,relation) VALUES(?1,?2,?3,?4)",
                    params![scope,from,to,kind]).map_err(sql_error)?;
            }
            for (id,deleted_at) in &bundle.contents.deleted_sources {
                db.execute("INSERT INTO deleted_sources(scope,id,deleted_at) VALUES(?1,?2,?3)",
                    params![scope,id,deleted_at]).map_err(sql_error)?;
            }
            for fingerprint in &bundle.contents.forgotten_fingerprints {
                db.execute("INSERT INTO forgotten_memories(scope,fingerprint) VALUES(?1,?2)",
                    params![scope,fingerprint]).map_err(sql_error)?;
            }
            let current = &bundle.contents.surface;
            db.execute("INSERT INTO surfaces(scope,revision,auto_edit,entries) VALUES(?1,?2,?3,?4)",
                params![scope,crate::integer(current.revision)?,current.auto_edit,encode(&current.entries)?]).map_err(sql_error)?;
            for revision in &bundle.contents.surface_revisions { surface::insert_revision(db, scope, revision)?; }
            Ok(())
        })
    }

    pub fn backup_to(&self, destination: &Path) -> Result<()> {
        OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(destination)
            .map_err(|_| {
                Error::new(
                    "backup_destination",
                    "backup path must be writable and must not already exist",
                )
            })?;
        let db = self.lock()?;
        let mut target = Connection::open(destination).map_err(sql_error)?;
        let backup = rusqlite::backup::Backup::new(&db, &mut target).map_err(sql_error)?;
        backup
            .run_to_completion(100, Duration::from_millis(20), None)
            .map_err(sql_error)
    }
}

fn import_message(db: &Connection, scope: &str, message: &Message) -> Result<()> {
    let final_state = if message.state == MessageState::Interrupted {
        2
    } else {
        u8::from(message.complete_turn)
    };
    db.execute(
        "INSERT INTO turns(scope,conversation_id,id,first_seq,last_seq,complete,archive_state) VALUES(?1,?2,?3,?4,?4,?5,?6)
         ON CONFLICT(scope,conversation_id,id) DO UPDATE SET first_seq=min(first_seq,excluded.first_seq),
         last_seq=max(last_seq,excluded.last_seq),complete=max(complete,excluded.complete)",
        params![scope,message.conversation_id,message.turn_id,message.seq,final_state,message.archive_state.as_str()],
    ).map_err(sql_error)?;
    db.execute(
        "INSERT INTO messages(scope,id,conversation_id,turn_id,seq,role,kind,content,state,archive_state,
         created_at,token_count,tokenizer_id,revision,complete_turn,ingest_hash)
         VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16)",
        params![scope,message.id,message.conversation_id,message.turn_id,message.seq,message.role.as_str(),message.kind.as_str(),
            message.content,message.state.as_str(),message.archive_state.as_str(),message.created_at,crate::integer(message.token_count)?,
            message.tokenizer_id,crate::integer(message.revision)?,message.complete_turn,sha256(encode(message)?)],
    ).map_err(sql_error)?;
    if message.state == MessageState::Complete {
        messages::index_message(db, scope, &message.id, &message.content)?;
    }
    Ok(())
}

fn artifact_payloads<T: serde::de::DeserializeOwned>(
    db: &Connection,
    scope: &str,
    kind: &str,
) -> Result<Vec<T>> {
    let mut stmt = db
        .prepare("SELECT body FROM artifacts WHERE scope=?1 AND kind=?2 ORDER BY rowid")
        .map_err(sql_error)?;
    stmt.query_map(params![scope, kind], |row| row.get::<_, String>(0))
        .map_err(sql_error)?
        .map(|row| decode(&row.map_err(sql_error)?))
        .collect()
}

fn validate_export(data: &ExportContents) -> Result<()> {
    validate_id(&data.scope_id)?;
    let conversations: HashMap<_, _> = data
        .conversations
        .iter()
        .map(|conversation| (conversation.id.as_str(), conversation.next_seq))
        .collect();
    if conversations.len() != data.conversations.len() {
        return Err(Error::invalid("duplicate conversation in export"));
    }
    for (id, next) in &conversations {
        validate_id(id)?;
        if *next <= 0 {
            return Err(Error::invalid("invalid next conversation sequence"));
        }
    }
    let mut source_ids = HashSet::new();
    let mut positions = HashSet::new();
    let mut turns: HashMap<(&str, &str), (ArchiveState, i64, bool)> = HashMap::new();
    for message in &data.messages {
        validate_id(&message.id)?;
        validate_id(&message.turn_id)?;
        if !message.content.is_empty() || message.state != MessageState::Interrupted {
            validate_content(&message.content)?;
        }
        if message.scope_id != data.scope_id
            || message.seq <= 0
            || message.revision == 0
            || message.state == MessageState::Draft
            || conversations
                .get(message.conversation_id.as_str())
                .is_none_or(|next| message.seq >= *next)
            || !source_ids.insert(message.id.as_str())
            || !positions.insert((message.conversation_id.as_str(), message.seq))
            || (message.complete_turn && message.state != MessageState::Complete)
        {
            return Err(Error::invalid("invalid or cross-scope source in export"));
        }
        let turn = turns
            .entry((&message.conversation_id, &message.turn_id))
            .or_insert((message.archive_state, 0, false));
        if turn.0 != message.archive_state || turn.2 {
            return Err(Error::invalid("invalid turn boundaries in export"));
        }
        turn.1 = message.seq;
        turn.2 = message.complete_turn;
    }
    let references_valid = |refs: &[String]| {
        refs.iter().all(|id| source_ids.contains(id.as_str()))
            && refs.iter().collect::<HashSet<_>>().len() == refs.len()
    };
    let current: HashMap<_, _> = data
        .messages
        .iter()
        .map(|message| (message.id.as_str(), message))
        .collect();
    let mut history = HashSet::new();
    for revision in &data.source_revisions {
        let old = &revision.message;
        let Some(current) = current.get(old.id.as_str()) else {
            return Err(Error::invalid("missing source revision parent"));
        };
        if old.scope_id != data.scope_id
            || old.revision == 0
            || old.revision >= current.revision
            || old.seq != current.seq
            || old.turn_id != current.turn_id
            || old.conversation_id != current.conversation_id
            || old.state == MessageState::Draft
            || !history.insert((&old.id, old.revision))
        {
            return Err(Error::invalid("invalid source revision in export"));
        }
    }
    let mut artifacts = HashSet::new();
    let nodes: HashMap<_, _> = data
        .nodes
        .iter()
        .map(|node| (node.id.as_str(), node))
        .collect();
    for node in &data.nodes {
        validate_id(&node.id)?;
        let valid_parent = match (&node.parent_id, node.level) {
            (None, 1) => true,
            (Some(id), 2 | 3) => nodes
                .get(id.as_str())
                .is_some_and(|parent| parent.level + 1 == node.level && parent.has_children),
            _ => false,
        };
        if !valid_parent
            || !artifacts.insert(node.id.as_str())
            || node.source_ids.is_empty()
            || !references_valid(&node.source_ids)
            || node.from_time > node.to_time
            || node.title.trim().is_empty()
            || node.summary.trim().is_empty()
        {
            return Err(Error::invalid(
                "invalid hierarchy, range or source reference in export",
            ));
        }
    }
    for memory in &data.memories {
        validate_id(&memory.id)?;
        validate_content(&memory.content)?;
        if !artifacts.insert(memory.id.as_str())
            || memory.source_ids.is_empty()
            || !references_valid(&memory.source_ids)
            || !(0.0..=1.0).contains(&memory.confidence)
            || !(0.0..=1.0).contains(&memory.importance)
            || memory.valid_to.is_some_and(|to| to < memory.valid_from)
            || memory.reality == memory_core::Reality::Verified
        {
            return Err(Error::invalid("invalid memory in export"));
        }
    }
    for (from, to, label) in &data.relations {
        if !artifacts.contains(from.as_str())
            || !artifacts.contains(to.as_str())
            || from == to
            || label.len() > 120
        {
            return Err(Error::invalid(
                "invalid or cross-scope relationship in export",
            ));
        }
    }
    let mut revisions = HashSet::new();
    for revision in &data.surface_revisions {
        if revision.snapshot.revision != revision.revision
            || revision.revision > data.surface.revision
            || !revisions.insert(revision.revision)
        {
            return Err(Error::invalid("invalid surface revision history"));
        }
    }
    for snapshot in std::iter::once(&data.surface).chain(
        data.surface_revisions
            .iter()
            .map(|revision| &revision.snapshot),
    ) {
        let mut entries = HashSet::new();
        for entry in &snapshot.entries {
            validate_id(&entry.entry_id)?;
            if !entries.insert(&entry.entry_id)
                || !references_valid(&entry.source_refs)
                || entry.text.trim().is_empty()
            {
                return Err(Error::invalid("invalid surface source mapping"));
            }
        }
    }
    for (id, _) in &data.deleted_sources {
        validate_id(id)?;
        if source_ids.contains(id.as_str()) {
            return Err(Error::invalid(
                "a deleted source is still present in the export",
            ));
        }
    }
    for (memory, entry) in &data.archived_surface_entries {
        validate_id(entry)?;
        if !artifacts.contains(memory.as_str()) || nodes.contains_key(memory.as_str()) {
            return Err(Error::invalid("invalid archived surface reference"));
        }
    }
    Ok(())
}
