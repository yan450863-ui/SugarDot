use crate::{
    SqliteStore, artifacts, cursor_number, decode, encode, ensure_conversation, lexical, sql_error,
    surface,
};
use memory_core::{
    ArchivePlan, ArchiveState, ArchiveStats, ContentKind, Error, Message, MessageState, NewMessage,
    Page, Result, Role, TokenCounter, Turn, new_id, sha256, validate_content, validate_id,
};
use rusqlite::{Connection, OptionalExtension, Row, params};
use serde::{Deserialize, Serialize};
use std::{collections::BTreeMap, io};

pub(crate) const COLUMNS: &str =
    "m.id,m.scope,m.conversation_id,m.turn_id,m.seq,m.role,m.kind,m.content,
    m.state,m.archive_state,m.created_at,m.token_count,m.tokenizer_id,m.revision,m.complete_turn";

#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SourceCorrection {
    pub expected_revision: u64,
    pub content: String,
    pub kind: Option<ContentKind>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SourceRevision {
    pub message: Message,
    pub replaced_at: i64,
}

impl SqliteStore {
    pub fn append(
        &self,
        input: &NewMessage,
        counter: &dyn TokenCounter,
        now: i64,
    ) -> Result<Message> {
        self.write(|transaction| insert(transaction, input, counter, now))
    }

    pub fn append_batch(
        &self,
        inputs: &[NewMessage],
        counter: &dyn TokenCounter,
        now: i64,
    ) -> Result<usize> {
        if inputs.len() > 10_000 {
            return Err(Error::invalid("a batch cannot exceed 10,000 messages"));
        }
        self.write(|transaction| {
            for input in inputs {
                insert(transaction, input, counter, now)?;
            }
            Ok(inputs.len())
        })
    }

    pub fn start_stream(
        &self,
        input: &NewMessage,
        counter: &dyn TokenCounter,
        now: i64,
    ) -> Result<(Message, Message)> {
        if input.role != Role::User || input.state != MessageState::Complete || input.complete_turn
        {
            return Err(Error::invalid(
                "a chat stream must start with a complete user message and open turn",
            ));
        }
        self.write(|transaction| {
            if optional_message(transaction, &input.scope_id, &input.id)?.is_some() {
                return Err(Error::conflict("this chat request ID already exists"));
            }
            let user = insert(transaction, input, counter, now)?;
            let assistant = NewMessage {
                id: new_id(),
                scope_id: input.scope_id.clone(),
                conversation_id: input.conversation_id.clone(),
                turn_id: input.turn_id.clone(),
                role: Role::Assistant,
                kind: ContentKind::Text,
                content: String::new(),
                state: MessageState::Draft,
                complete_turn: false,
                created_at: Some(now),
            };
            let draft = insert(transaction, &assistant, counter, now)?;
            Ok((user, draft))
        })
    }

    pub fn update_stream(
        &self,
        scope: &str,
        id: &str,
        content: &str,
        state: MessageState,
        counter: &dyn TokenCounter,
    ) -> Result<Message> {
        if content.len() > memory_core::MAX_CONTENT_BYTES
            || (state == MessageState::Complete && content.trim().is_empty())
        {
            return Err(Error::invalid("invalid streamed response size or content"));
        }
        let tokens = counter.count(content)?;
        self.write(|transaction| {
            let current = select_message(transaction, scope, id)?;
            if current.state != MessageState::Draft || current.role != Role::Assistant {
                return Err(Error::conflict("stream is no longer in draft state"));
            }
            let complete = state == MessageState::Complete;
            transaction.execute(
                "UPDATE messages SET content=?3, state=?4, complete_turn=?5, token_count=?6, tokenizer_id=?7,
                 revision=revision+1 WHERE scope=?1 AND id=?2",
                params![scope,id,content,state.as_str(),complete,crate::integer(tokens)?,counter.id()],
            ).map_err(sql_error)?;
            let turn_state = match state { MessageState::Draft => 0, MessageState::Complete => 1, MessageState::Interrupted => 2 };
            transaction.execute(
                "UPDATE turns SET complete=?4 WHERE scope=?1 AND conversation_id=?2 AND id=?3",
                params![scope,current.conversation_id,current.turn_id,turn_state],
            ).map_err(sql_error)?;
            if complete {
                index_message(transaction, scope, id, content)?;
            }
            select_message(transaction, scope, id)
        })
    }

    pub fn list_messages(
        &self,
        scope: &str,
        conversation: &str,
        cursor: Option<&str>,
        limit: usize,
    ) -> Result<Page<Message>> {
        validate_id(scope)?;
        validate_id(conversation)?;
        let cursor = cursor_number(cursor)?;
        let limit = limit.clamp(1, 200);
        let db = self.lock()?;
        let sql = format!(
            "SELECT {COLUMNS} FROM messages m WHERE m.scope=?1 AND m.conversation_id=?2
            AND m.seq>?3 ORDER BY m.seq LIMIT ?4"
        );
        let mut stmt = db.prepare(&sql).map_err(sql_error)?;
        let rows = stmt
            .query_map(
                params![scope, conversation, cursor, (limit + 1) as i64],
                map_message,
            )
            .map_err(sql_error)?;
        let mut items = rows
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        let has_next = items.len() > limit;
        items.truncate(limit);
        let next_cursor = items
            .last()
            .filter(|_| has_next)
            .map(|message| message.seq.to_string());
        Ok(Page { items, next_cursor })
    }

    pub fn unarchived_turns(&self, scope: &str, conversation: &str) -> Result<Vec<Turn>> {
        select_turns(&*self.lock()?, scope, conversation, None)
    }

    pub fn recount_conversation(
        &self,
        scope: &str,
        conversation: &str,
        counter: &dyn TokenCounter,
    ) -> Result<()> {
        let db = self.lock()?;
        let mut stmt = db.prepare("SELECT id,content FROM messages WHERE scope=?1 AND conversation_id=?2
            AND archive_state IN ('active','pending_archive') AND state='complete' AND tokenizer_id<>?3")
            .map_err(sql_error)?;
        let items = stmt
            .query_map(params![scope, conversation, counter.id()], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
            })
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        drop(stmt);
        if items.is_empty() {
            return Ok(());
        }
        drop(db);
        let counted = items
            .into_iter()
            .map(|(id, content)| {
                let count = counter.count(&content)?;
                Ok((id, content, count))
            })
            .collect::<Result<Vec<_>>>()?;
        self.write(|transaction| {
            for (id,content,count) in counted {
                transaction.execute("UPDATE messages SET tokenizer_id=?4,token_count=?5 WHERE scope=?1 AND id=?2 AND content=?3",
                    params![scope,id,content,counter.id(),crate::integer(count)?]).map_err(sql_error)?;
            }
            Ok(())
        })
    }

    pub fn archive_candidates(&self, max: usize) -> Result<Vec<(String, String, usize, i64)>> {
        let db = self.lock()?;
        let mut stmt = db.prepare(
            "SELECT t.scope,t.conversation_id,count(*),max(m.created_at)
             FROM turns t JOIN messages m ON (m.scope,m.conversation_id,m.seq)=(t.scope,t.conversation_id,t.last_seq)
             WHERE t.complete=1 AND t.archive_state<>'archived'
             GROUP BY t.scope,t.conversation_id ORDER BY max(m.created_at), t.scope, t.conversation_id LIMIT ?1",
        ).map_err(sql_error)?;
        stmt.query_map([max.min(10000) as i64], |row| {
            Ok((row.get(0)?, row.get(1)?, crate::count(row, 2)?, row.get(3)?))
        })
        .map_err(sql_error)?
        .collect::<rusqlite::Result<Vec<_>>>()
        .map_err(sql_error)
    }

    pub fn mark_pending(&self, scope: &str, plan: &ArchivePlan) -> Result<()> {
        self.write(|transaction| {
            for id in &plan.source_ids {
                let source = select_message(transaction, scope, id)?;
                if source.archive_state != ArchiveState::Active { continue; }
                let open_job: bool = transaction.query_row(
                    "SELECT EXISTS(SELECT 1 FROM job_sources s JOIN jobs j ON (j.scope,j.id)=(s.scope,s.job_id)
                     WHERE s.scope=?1 AND s.message_id=?2 AND j.state IN ('queued','running','staged','validated','retry_wait'))",
                    params![scope,source.id], |row| row.get(0),
                ).map_err(sql_error)?;
                if !open_job {
                    set_turn_archive(transaction, scope, &source.conversation_id, &source.turn_id, ArchiveState::Pending)?;
                }
            }
            Ok(())
        })
    }

    pub fn correct_source(
        &self,
        scope: &str,
        id: &str,
        update: &SourceCorrection,
        counter: &dyn TokenCounter,
        now: i64,
    ) -> Result<Message> {
        validate_content(&update.content)?;
        let tokens = counter.count(&update.content)?;
        let corrected = self.write(|transaction| {
            let current = select_message(transaction, scope, id)?;
            if current.revision != update.expected_revision { return Err(Error::conflict("source revision changed")); }
            if current.state == MessageState::Draft { return Err(Error::conflict("a live draft cannot be corrected")); }
            let kind = update.kind.unwrap_or(current.kind);
            if kind == ContentKind::ExplicitMemory && current.role != Role::User {
                return Err(Error::invalid("explicit memories require a user source"));
            }
            write_source_revision(transaction, &SourceRevision { message: current.clone(), replaced_at: now })?;
            invalidate_source(transaction, &current, now)?;
            transaction.execute(
                "UPDATE messages SET content=?3,kind=?4,token_count=?5,tokenizer_id=?6,revision=revision+1 WHERE scope=?1 AND id=?2",
                params![scope,id,update.content,kind.as_str(),crate::integer(tokens)?,counter.id()],
            ).map_err(sql_error)?;
            if current.state == MessageState::Complete { index_message(transaction, scope, id, &update.content)?; }
            let message = select_message(transaction, scope, id)?;
            if kind == ContentKind::ExplicitMemory && message.state == MessageState::Complete {
                artifacts::insert_explicit_memory(transaction, &message)?;
            }
            Ok(message)
        })?;
        self.checkpoint()?;
        Ok(corrected)
    }

    pub fn source_revisions(
        &self,
        scope: &str,
        id: &str,
        cursor: Option<&str>,
        limit: usize,
    ) -> Result<Page<SourceRevision>> {
        validate_id(scope)?;
        validate_id(id)?;
        let db = self.lock()?;
        select_message(&db, scope, id)?;
        let limit = limit.clamp(1, 100);
        let before = cursor
            .map(|cursor| cursor_number(Some(cursor)))
            .transpose()?
            .unwrap_or(i64::MAX);
        let mut items = select_source_revisions(&db, scope, Some(id), before, (limit + 1) as i64)?;
        let more = items.len() > limit;
        items.truncate(limit);
        let next_cursor = items
            .last()
            .filter(|_| more)
            .map(|entry| entry.message.revision.to_string());
        Ok(Page { items, next_cursor })
    }

    pub fn delete_source(&self, scope: &str, id: &str, now: i64) -> Result<()> {
        validate_id(scope)?;
        validate_id(id)?;
        self.write(|transaction| {
            let Some(source) = optional_message(transaction, scope, id)? else {
                if is_deleted(transaction, scope, id)? { return Ok(()); }
                return Err(Error::missing("source not found"));
            };
            if source.state == MessageState::Draft { return Err(Error::conflict("stop the stream before deleting its draft")); }
            invalidate_source(transaction, &source, now)?;
            transaction.execute("DELETE FROM messages WHERE scope=?1 AND id=?2", params![scope,id]).map_err(sql_error)?;
            transaction.execute("INSERT INTO deleted_sources(scope,id,deleted_at) VALUES(?1,?2,?3)", params![scope,id,now]).map_err(sql_error)?;
            let tail: Option<(i64, String)> = transaction.query_row(
                "SELECT seq,id FROM messages WHERE scope=?1 AND conversation_id=?2 AND turn_id=?3 ORDER BY seq DESC LIMIT 1",
                params![scope,source.conversation_id,source.turn_id], |row| Ok((row.get(0)?,row.get(1)?)),
            ).optional().map_err(sql_error)?;
            match tail {
                Some((seq, tail_id)) => {
                    transaction.execute("UPDATE turns SET last_seq=?4 WHERE scope=?1 AND conversation_id=?2 AND id=?3",
                        params![scope,source.conversation_id,source.turn_id,seq]).map_err(sql_error)?;
                    if source.complete_turn {
                        transaction.execute("UPDATE messages SET complete_turn=1 WHERE scope=?1 AND id=?2", params![scope,tail_id]).map_err(sql_error)?;
                    }
                }
                None => {
                    transaction.execute("DELETE FROM turns WHERE scope=?1 AND conversation_id=?2 AND id=?3",
                        params![scope,source.conversation_id,source.turn_id]).map_err(sql_error)?;
                }
            }
            Ok(())
        })?;
        self.checkpoint()
    }

    pub fn checkpoint(&self) -> Result<()> {
        let busy: u32 = self
            .lock()?
            .query_row("PRAGMA wal_checkpoint(TRUNCATE)", [], |row| row.get(0))
            .map_err(sql_error)?;
        if busy != 0 {
            return Err(Error {
                code: "database_busy",
                message: "changes were committed, but the WAL checkpoint is busy".to_owned(),
                retryable: true,
            });
        }
        Ok(())
    }
}

pub(crate) fn insert(
    db: &Connection,
    input: &NewMessage,
    counter: &dyn TokenCounter,
    now: i64,
) -> Result<Message> {
    if input.state == MessageState::Draft && input.content.is_empty() {
        let mut checked = input.clone();
        checked.content = "draft".to_owned();
        checked.validate()?;
    } else {
        input.validate()?;
    }
    let hash = sha256(encode(input)?);
    if let Some(original) = db
        .query_row(
            "SELECT ingest_hash FROM messages WHERE scope=?1 AND id=?2",
            params![input.scope_id, input.id],
            |row| row.get::<_, String>(0),
        )
        .optional()
        .map_err(sql_error)?
    {
        if original != hash {
            return Err(Error::conflict(
                "message ID is already used by a different request",
            ));
        }
        return select_message(db, &input.scope_id, &input.id);
    }
    if is_deleted(db, &input.scope_id, &input.id)? {
        return Err(Error::conflict("the source ID was permanently deleted"));
    }
    ensure_conversation(db, &input.scope_id, &input.conversation_id, now)?;
    let prior: Option<i64> = db
        .query_row(
            "SELECT complete FROM turns WHERE scope=?1 AND conversation_id=?2 AND id=?3",
            params![input.scope_id, input.conversation_id, input.turn_id],
            |row| row.get(0),
        )
        .optional()
        .map_err(sql_error)?;
    if prior.is_some_and(|state| state != 0) {
        return Err(Error::conflict("this turn is already closed"));
    }
    if input.complete_turn {
        let blocked: bool = db.query_row(
            "SELECT EXISTS(SELECT 1 FROM messages WHERE scope=?1 AND conversation_id=?2 AND turn_id=?3 AND state<>'complete')",
            params![input.scope_id,input.conversation_id,input.turn_id], |row| row.get(0),
        ).map_err(sql_error)?;
        if blocked {
            return Err(Error::conflict(
                "this turn still contains a draft or interrupted message",
            ));
        }
    }
    let seq: i64 = db.query_row(
        "UPDATE conversations SET next_seq=next_seq+1 WHERE scope=?1 AND id=?2 RETURNING next_seq-1",
        params![input.scope_id,input.conversation_id], |row| row.get(0),
    ).map_err(sql_error)?;
    let final_state = if input.state == MessageState::Interrupted {
        2
    } else {
        u8::from(input.complete_turn)
    };
    db.execute(
        "INSERT INTO turns(scope,conversation_id,id,first_seq,last_seq,complete) VALUES(?1,?2,?3,?4,?4,?5)
         ON CONFLICT(scope,conversation_id,id) DO UPDATE SET last_seq=excluded.last_seq,complete=excluded.complete",
        params![input.scope_id,input.conversation_id,input.turn_id,seq,final_state],
    ).map_err(sql_error)?;
    let tokens = counter.count(&input.content)?;
    db.execute(
        "INSERT INTO messages(scope,id,conversation_id,turn_id,seq,role,kind,content,state,created_at,
         token_count,tokenizer_id,complete_turn,ingest_hash) VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14)",
        params![input.scope_id,input.id,input.conversation_id,input.turn_id,seq,input.role.as_str(),input.kind.as_str(),
            input.content,input.state.as_str(),input.created_at.unwrap_or(now),crate::integer(tokens)?,counter.id(),input.complete_turn,hash],
    ).map_err(sql_error)?;
    if input.state == MessageState::Complete {
        index_message(db, &input.scope_id, &input.id, &input.content)?;
    }
    let message = select_message(db, &input.scope_id, &input.id)?;
    if input.kind == ContentKind::ExplicitMemory && message.state == MessageState::Complete {
        artifacts::insert_explicit_memory(db, &message)?;
    }
    Ok(message)
}

pub(crate) fn index_message(db: &Connection, scope: &str, id: &str, body: &str) -> Result<()> {
    let rowid: i64 = db
        .query_row(
            "SELECT rowid FROM messages WHERE scope=?1 AND id=?2",
            params![scope, id],
            |row| row.get(0),
        )
        .map_err(sql_error)?;
    db.execute("DELETE FROM message_fts WHERE rowid=?1", [rowid])
        .map_err(sql_error)?;
    db.execute(
        "INSERT INTO message_fts(rowid,scope_key,terms) VALUES(?1,?2,?3)",
        params![rowid, lexical::scope_term(scope), lexical::index_text(body)],
    )
    .map_err(sql_error)?;
    Ok(())
}

pub(crate) fn select_message(db: &Connection, scope: &str, id: &str) -> Result<Message> {
    optional_message(db, scope, id)?.ok_or_else(|| Error::missing("source not found in this scope"))
}

pub(crate) fn optional_message(db: &Connection, scope: &str, id: &str) -> Result<Option<Message>> {
    db.query_row(
        &format!("SELECT {COLUMNS} FROM messages m WHERE m.scope=?1 AND m.id=?2"),
        params![scope, id],
        map_message,
    )
    .optional()
    .map_err(sql_error)
}

pub(crate) fn map_message(row: &Row<'_>) -> rusqlite::Result<Message> {
    map_message_offset(row, 0)
}

pub(crate) fn map_message_offset(row: &Row<'_>, offset: usize) -> rusqlite::Result<Message> {
    Ok(Message {
        id: row.get(offset)?,
        scope_id: row.get(offset + 1)?,
        conversation_id: row.get(offset + 2)?,
        turn_id: row.get(offset + 3)?,
        seq: row.get(offset + 4)?,
        role: label(row, offset + 5, Role::parse)?,
        kind: label(row, offset + 6, ContentKind::parse)?,
        content: row.get(offset + 7)?,
        state: label(row, offset + 8, MessageState::parse)?,
        archive_state: label(row, offset + 9, ArchiveState::parse)?,
        created_at: row.get(offset + 10)?,
        token_count: crate::count(row, offset + 11)?,
        tokenizer_id: row.get(offset + 12)?,
        revision: crate::unsigned(row, offset + 13)?,
        complete_turn: row.get(offset + 14)?,
    })
}

fn label<T>(
    row: &Row<'_>,
    column: usize,
    parse: impl FnOnce(&str) -> Option<T>,
) -> rusqlite::Result<T> {
    let value: String = row.get(column)?;
    parse(&value).ok_or_else(|| {
        rusqlite::Error::FromSqlConversionFailure(
            column,
            rusqlite::types::Type::Text,
            Box::new(io::Error::new(
                io::ErrorKind::InvalidData,
                "unknown database enum value",
            )),
        )
    })
}

pub(crate) fn select_turns(
    db: &Connection,
    scope: &str,
    conversation: &str,
    recent: Option<usize>,
) -> Result<Vec<Turn>> {
    validate_id(scope)?;
    validate_id(conversation)?;
    let select = if recent.is_some() {
        "SELECT id FROM turns WHERE scope=?1 AND conversation_id=?2 AND complete=1 AND archive_state='active' ORDER BY last_seq DESC LIMIT ?3"
    } else {
        "SELECT id FROM turns WHERE scope=?1 AND conversation_id=?2 AND complete=1 AND archive_state<>'archived' ORDER BY first_seq LIMIT ?3"
    };
    let sql = format!(
        "SELECT {COLUMNS} FROM messages m WHERE m.scope=?1 AND m.conversation_id=?2 AND m.turn_id IN ({select}) ORDER BY m.seq"
    );
    let mut stmt = db.prepare(&sql).map_err(sql_error)?;
    let rows = stmt
        .query_map(
            params![
                scope,
                conversation,
                recent.unwrap_or(100_000).min(100_000) as i64
            ],
            map_message,
        )
        .map_err(sql_error)?;
    let mut out: Vec<Turn> = Vec::new();
    let mut groups: BTreeMap<String, usize> = BTreeMap::new();
    for message in rows {
        let message = message.map_err(sql_error)?;
        let index = *groups.entry(message.turn_id.clone()).or_insert_with(|| {
            out.push(Turn {
                turn_id: message.turn_id.clone(),
                messages: Vec::new(),
            });
            out.len() - 1
        });
        out[index].messages.push(message);
    }
    Ok(out)
}

pub(crate) fn set_turn_archive(
    db: &Connection,
    scope: &str,
    conversation: &str,
    turn: &str,
    state: ArchiveState,
) -> Result<()> {
    let values = params![scope, conversation, turn, state.as_str()];
    db.execute("UPDATE turns SET archive_state=?4 WHERE scope=?1 AND conversation_id=?2 AND id=?3 AND complete=1", values).map_err(sql_error)?;
    db.execute("UPDATE messages SET archive_state=?4 WHERE scope=?1 AND conversation_id=?2 AND turn_id=?3 AND
        EXISTS(SELECT 1 FROM turns WHERE scope=?1 AND conversation_id=?2 AND id=?3 AND complete=1)", values).map_err(sql_error)?;
    Ok(())
}

pub(crate) fn archive_stats(
    db: &Connection,
    scope: &str,
    conversation: &str,
) -> Result<ArchiveStats> {
    db.query_row(
        "SELECT coalesce(sum(CASE WHEN m.archive_state='active' THEN m.token_count ELSE 0 END),0),
            coalesce(sum(CASE WHEN m.archive_state='pending_archive' THEN m.token_count ELSE 0 END),0),
            coalesce(sum(m.archive_state='pending_archive'),0),coalesce(sum(m.archive_state='archived'),0)
         FROM messages m JOIN turns t ON (t.scope,t.conversation_id,t.id)=(m.scope,m.conversation_id,m.turn_id)
         WHERE m.scope=?1 AND m.conversation_id=?2 AND t.complete=1",
        params![scope,conversation], |row| Ok(ArchiveStats { active_tokens: crate::count(row,0)?, pending_tokens: crate::count(row,1)?,
            pending_messages: crate::count(row,2)?, archived_messages: crate::count(row,3)? }),
    ).map_err(sql_error)
}

pub(crate) fn is_deleted(db: &Connection, scope: &str, id: &str) -> Result<bool> {
    db.query_row(
        "SELECT EXISTS(SELECT 1 FROM deleted_sources WHERE scope=?1 AND id=?2)",
        params![scope, id],
        |row| row.get(0),
    )
    .map_err(sql_error)
}

pub(crate) fn write_source_revision(db: &Connection, revision: &SourceRevision) -> Result<()> {
    let message = &revision.message;
    db.execute("INSERT INTO source_revisions(scope,message_id,revision,replaced_at,body) VALUES(?1,?2,?3,?4,?5)",
        params![message.scope_id,message.id,crate::integer(message.revision)?,revision.replaced_at,encode(message)?]).map_err(sql_error)?;
    Ok(())
}

pub(crate) fn select_source_revisions(
    db: &Connection,
    scope: &str,
    id: Option<&str>,
    before: i64,
    limit: i64,
) -> Result<Vec<SourceRevision>> {
    let mut stmt = db.prepare("SELECT replaced_at,body FROM source_revisions WHERE scope=?1 AND (?2 IS NULL OR message_id=?2)
        AND revision<?3 ORDER BY message_id,revision DESC LIMIT ?4").map_err(sql_error)?;
    stmt.query_map(params![scope, id, before, limit], |row| {
        Ok((row.get::<_, i64>(0)?, row.get::<_, String>(1)?))
    })
    .map_err(sql_error)?
    .map(|row| {
        let (replaced_at, body) = row.map_err(sql_error)?;
        Ok(SourceRevision {
            message: decode(&body)?,
            replaced_at,
        })
    })
    .collect()
}

fn invalidate_source(db: &Connection, message: &Message, now: i64) -> Result<()> {
    let scope = &message.scope_id;
    let old_job_ids = {
        let mut stmt = db
            .prepare("SELECT job_id FROM job_sources WHERE scope=?1 AND message_id=?2")
            .map_err(sql_error)?;
        stmt.query_map(params![scope, message.id], |row| row.get::<_, String>(0))
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?
    };
    for job in old_job_ids {
        let mut stmt = db.prepare("SELECT DISTINCT m.conversation_id,m.turn_id
            FROM job_sources s JOIN messages m ON (m.scope,m.id)=(s.scope,s.message_id) WHERE s.scope=?1 AND s.job_id=?2").map_err(sql_error)?;
        let turns = stmt
            .query_map(params![scope, job], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
            })
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        for (conversation, turn) in turns {
            set_turn_archive(db, scope, &conversation, &turn, ArchiveState::Pending)?;
        }
        db.execute(
            "DELETE FROM jobs WHERE scope=?1 AND id=?2",
            params![scope, job],
        )
        .map_err(sql_error)?;
    }
    let mut stmt = db
        .prepare(
            "SELECT DISTINCT m.conversation_id,m.turn_id
        FROM artifact_sources hit JOIN artifacts a ON (a.scope,a.id)=(hit.scope,hit.artifact_id)
        JOIN artifact_sources other ON (other.scope,other.artifact_id)=(a.scope,a.id)
        JOIN messages m ON (m.scope,m.id)=(other.scope,other.message_id)
        WHERE hit.scope=?1 AND hit.message_id=?2 AND a.level=1 AND a.origin_job IS NULL",
        )
        .map_err(sql_error)?;
    let orphaned_turns = stmt
        .query_map(params![scope, message.id], |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
        })
        .map_err(sql_error)?
        .collect::<rusqlite::Result<Vec<_>>>()
        .map_err(sql_error)?;
    drop(stmt);
    for (conversation, turn) in orphaned_turns {
        set_turn_archive(db, scope, &conversation, &turn, ArchiveState::Pending)?;
    }
    db.execute(
        "DELETE FROM artifacts WHERE scope=?1 AND id IN
        (SELECT artifact_id FROM artifact_sources WHERE scope=?1 AND message_id=?2)",
        params![scope, message.id],
    )
    .map_err(sql_error)?;
    db.execute(
        "DELETE FROM embeddings WHERE scope=?1 AND item_kind='source' AND item_id=?2",
        params![scope, message.id],
    )
    .map_err(sql_error)?;
    db.execute("DELETE FROM retrieval_traces WHERE scope=?1", [scope])
        .map_err(sql_error)?;
    db.execute(
        "UPDATE archive_cursors SET highest_committed_seq=coalesce((SELECT max(m.seq) FROM messages m
         WHERE (m.scope,m.conversation_id)=(archive_cursors.scope,archive_cursors.conversation_id)
         AND m.archive_state='archived' AND m.id<>?2),0) WHERE scope=?1",
        params![scope,message.id],
    ).map_err(sql_error)?;
    surface::purge_source(db, scope, &message.id, now)?;
    Ok(())
}
