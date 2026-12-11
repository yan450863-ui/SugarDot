use crate::{SqliteStore, cursor_number, decode, encode, lexical, messages, sql_error};
use memory_core::{
    ArtifactState, Error, HitKind, Memory, Message, Node, Page, Reality, Result, SearchHit,
    SearchRequest, new_id, sha256, validate_id,
};
use rusqlite::{Connection, OptionalExtension, params};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashSet};

#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MemoryPatch {
    pub content: Option<String>,
    pub reality: Option<Reality>,
    pub tags: Option<Vec<String>>,
    pub aliases: Option<Vec<String>>,
    pub pinned: Option<bool>,
    pub mute: Option<bool>,
    pub new_source_ids: Option<Vec<String>>,
}

#[derive(Debug, Clone, Serialize)]
pub struct Topic {
    pub name: String,
    pub nodes: usize,
}

#[derive(Debug, Clone, Serialize)]
pub struct CalendarGroup {
    pub year_month: String,
    pub count: usize,
}

pub(crate) enum Artifact<'a> {
    Node(&'a Node),
    Memory(&'a Memory),
}

impl SqliteStore {
    pub fn node(&self, scope: &str, id: &str) -> Result<Node> {
        validate_id(scope)?;
        validate_id(id)?;
        read_artifact(&*self.lock()?, scope, id, "node")
    }

    pub fn children(
        &self,
        scope: &str,
        parent: Option<&str>,
        topic: Option<&str>,
        cursor: Option<&str>,
        limit: usize,
    ) -> Result<Page<Node>> {
        validate_id(scope)?;
        let db = self.lock()?;
        if let Some(parent) = parent {
            let _: Node = read_artifact(&db, scope, parent, "node")?;
        }
        let mut stmt = db.prepare(
            "SELECT a.rowid,a.body FROM artifacts a WHERE a.scope=?1 AND a.kind='node' AND a.state='active' AND a.rowid>?4
             AND ((?3 IS NULL AND a.parent_id IS ?2) OR (?3 IS NOT NULL
             AND EXISTS(SELECT 1 FROM topic_nodes tn WHERE (tn.scope,tn.node_id)=(a.scope,a.id) AND tn.topic=?3)))
             ORDER BY a.rowid LIMIT ?5",
        ).map_err(sql_error)?;
        let limit = limit.clamp(1, 100);
        json_page(
            &mut stmt,
            params![
                scope,
                parent,
                topic,
                cursor_number(cursor)?,
                (limit + 1) as i64
            ],
            limit,
        )
    }

    pub fn memories(
        &self,
        scope: &str,
        cursor: Option<&str>,
        limit: usize,
    ) -> Result<Page<Memory>> {
        validate_id(scope)?;
        let db = self.lock()?;
        let limit = limit.clamp(1, 100);
        let mut stmt = db.prepare(
            "SELECT rowid,body FROM artifacts WHERE scope=?1 AND kind='memory' AND rowid>?2 ORDER BY rowid LIMIT ?3",
        ).map_err(sql_error)?;
        json_page(
            &mut stmt,
            params![scope, cursor_number(cursor)?, (limit + 1) as i64],
            limit,
        )
    }

    pub fn topics(&self, scope: &str, after: Option<&str>, limit: usize) -> Result<Page<Topic>> {
        validate_id(scope)?;
        let db = self.lock()?;
        let limit = limit.clamp(1, 100);
        let mut stmt = db.prepare("SELECT topic,count(*) FROM topic_nodes WHERE scope=?1 AND topic>?2 GROUP BY topic ORDER BY topic LIMIT ?3")
            .map_err(sql_error)?;
        let mut items = stmt
            .query_map(
                params![scope, after.unwrap_or(""), (limit + 1) as i64],
                |row| {
                    Ok(Topic {
                        name: row.get(0)?,
                        nodes: crate::count(row, 1)?,
                    })
                },
            )
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        let has_next = items.len() > limit;
        items.truncate(limit);
        let next_cursor = items
            .last()
            .filter(|_| has_next)
            .map(|item| item.name.clone());
        Ok(Page { items, next_cursor })
    }

    pub fn calendar(
        &self,
        scope: &str,
        after: Option<&str>,
        limit: usize,
    ) -> Result<Page<CalendarGroup>> {
        validate_id(scope)?;
        let db = self.lock()?;
        let limit = limit.clamp(1, 100);
        let mut stmt = db.prepare(
            "SELECT strftime('%Y-%m',from_time/1000,'unixepoch') AS month,count(*) FROM artifacts
             WHERE scope=?1 AND kind='node' AND level=1 AND month>?2 GROUP BY month ORDER BY month LIMIT ?3",
        ).map_err(sql_error)?;
        let mut items = stmt
            .query_map(
                params![scope, after.unwrap_or(""), (limit + 1) as i64],
                |row| {
                    Ok(CalendarGroup {
                        year_month: row.get(0)?,
                        count: crate::count(row, 1)?,
                    })
                },
            )
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        let has_next = items.len() > limit;
        items.truncate(limit);
        let next_cursor = items
            .last()
            .filter(|_| has_next)
            .map(|item| item.year_month.clone());
        Ok(Page { items, next_cursor })
    }

    pub fn volumes_between(
        &self,
        scope: &str,
        from: i64,
        to: i64,
        cursor: Option<&str>,
        limit: usize,
    ) -> Result<Page<Node>> {
        validate_id(scope)?;
        if from > to {
            return Err(Error::invalid("from must be at or before to"));
        }
        let db = self.lock()?;
        let limit = limit.clamp(1, 100);
        let mut stmt = db
            .prepare(
                "SELECT rowid,body FROM artifacts WHERE scope=?1 AND kind='node' AND level=1
             AND from_time<=?3 AND to_time>=?2 AND rowid>?4 ORDER BY rowid LIMIT ?5",
            )
            .map_err(sql_error)?;
        json_page(
            &mut stmt,
            params![scope, from, to, cursor_number(cursor)?, (limit + 1) as i64],
            limit,
        )
    }

    pub fn artifact_sources(
        &self,
        scope: &str,
        id: &str,
        cursor: Option<&str>,
        limit: usize,
        counter: &dyn memory_core::TokenCounter,
        token_limit: usize,
    ) -> Result<Page<Message>> {
        validate_id(scope)?;
        validate_id(id)?;
        let db = self.lock()?;
        let exists: bool = db
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM artifacts WHERE scope=?1 AND id=?2)",
                params![scope, id],
                |row| row.get(0),
            )
            .map_err(sql_error)?;
        if !exists {
            return Err(Error::missing("memory source node not found"));
        }
        let limit = limit.clamp(1, 100);
        let mut stmt = db.prepare(&format!(
            "SELECT m.rowid,{} FROM artifact_sources s JOIN messages m ON (m.scope,m.id)=(s.scope,s.message_id)
             WHERE s.scope=?1 AND s.artifact_id=?2 AND m.rowid>?3 ORDER BY m.rowid LIMIT ?4", messages::COLUMNS,
        )).map_err(sql_error)?;
        let rows = stmt
            .query_map(
                params![scope, id, cursor_number(cursor)?, (limit + 1) as i64],
                |row| {
                    let rowid = row.get::<_, i64>(0)?;
                    let message = messages::map_message_offset(row, 1)?;
                    Ok((rowid, message))
                },
            )
            .map_err(sql_error)?;
        let mut total = 0usize;
        let mut last = None;
        let mut next_cursor = None;
        let mut items = Vec::new();
        for row in rows {
            let (rowid, message) = row.map_err(sql_error)?;
            let cost = counter.count(&message.content)?;
            if items.len() == limit || total.saturating_add(cost) > token_limit {
                if items.is_empty() {
                    return Err(Error::new(
                        "source_over_budget",
                        "one source message exceeds the read budget",
                    ));
                }
                next_cursor = last;
                break;
            }
            total += cost;
            last = Some(rowid.to_string());
            items.push(message);
        }
        Ok(Page { items, next_cursor })
    }

    pub fn related(&self, scope: &str, id: &str, limit: usize) -> Result<Vec<SearchHit>> {
        validate_id(scope)?;
        validate_id(id)?;
        let db = self.lock()?;
        let mut stmt = db.prepare(
            "WITH related(id) AS (
               SELECT to_id FROM edges WHERE scope=?1 AND from_id=?2
               UNION SELECT from_id FROM edges WHERE scope=?1 AND to_id=?2
               UNION SELECT linked.node_id FROM topic_nodes AS own JOIN topic_nodes AS linked
                   ON (linked.scope,linked.topic)=(own.scope,own.topic) WHERE own.scope=?1 AND own.node_id=?2
             )
             SELECT a.kind,a.body FROM related r JOIN artifacts a ON a.scope=?1 AND a.id=r.id
             WHERE a.id<>?2 AND a.state='active' ORDER BY a.from_time DESC,a.id LIMIT ?3",
        ).map_err(sql_error)?;
        let rows = stmt
            .query_map(params![scope, id, limit.clamp(1, 100) as i64], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
            })
            .map_err(sql_error)?;
        rows.map(|row| {
            let (kind, data) = row.map_err(sql_error)?;
            artifact_hit(&db, scope, &kind, &data, 1.0, "related_topic", 3)
        })
        .collect()
    }

    pub fn patch_memory(
        &self,
        scope: &str,
        id: &str,
        patch: &MemoryPatch,
        now: i64,
    ) -> Result<Memory> {
        validate_id(scope)?;
        validate_id(id)?;
        self.write(|transaction| {
            let mut original: Memory = read_artifact(transaction, scope, id, "memory")?;
            if original.state == ArtifactState::Superseded {
                return Err(Error::conflict("this memory has already been superseded"));
            }
            let mut replacement = original.clone();
            let amended = patch.content.is_some()
                || patch.reality.is_some()
                || patch.new_source_ids.is_some();
            if let Some(content) = &patch.content {
                memory_core::validate_content(content)?;
                replacement.content.clone_from(content);
            }
            if let Some(reality) = patch.reality {
                replacement.reality = reality;
            }
            if replacement.reality == Reality::Verified {
                return Err(Error::invalid(
                    "verified status requires an independent verification workflow",
                ));
            }
            if let Some(source_ids) = &patch.new_source_ids {
                replacement.source_ids.clone_from(source_ids);
            }
            if let Some(tags) = &patch.tags {
                replacement.tags.clone_from(tags);
            }
            if let Some(aliases) = &patch.aliases {
                replacement.aliases.clone_from(aliases);
            }
            if let Some(pinned) = patch.pinned {
                replacement.pinned = pinned;
            }
            if let Some(mute) = patch.mute {
                replacement.state = if mute {
                    ArtifactState::Muted
                } else {
                    ArtifactState::Active
                };
            }
            if amended {
                replacement.id = new_id();
                replacement.supersedes = Some(original.id.clone());
                replacement.valid_from = now.max(original.valid_from);
                replacement.valid_to = None;
                original.valid_to = Some(
                    replacement
                        .valid_from
                        .saturating_sub(1)
                        .max(original.valid_from),
                );
                original.state = ArtifactState::Superseded;
                original.pinned = false;
                update_memory(transaction, scope, &original)?;
                let origin = transaction
                    .query_row(
                        "SELECT origin_job,surface_origin FROM artifacts WHERE scope=?1 AND id=?2",
                        params![scope, id],
                        |row| {
                            Ok((
                                row.get::<_, Option<String>>(0)?,
                                row.get::<_, Option<String>>(1)?,
                            ))
                        },
                    )
                    .map_err(sql_error)?;
                write_artifact(
                    transaction,
                    scope,
                    Artifact::Memory(&replacement),
                    origin.0.as_deref(),
                    origin.1.as_deref(),
                )?;
            } else {
                update_memory(transaction, scope, &replacement)?;
            }
            Ok(replacement)
        })
    }

    pub fn forget_memory(&self, scope: &str, id: &str) -> Result<()> {
        validate_id(scope)?;
        validate_id(id)?;
        self.write(|transaction| {
            let memory: Memory = read_artifact(transaction, scope, id, "memory")?;
            transaction
                .execute(
                    "INSERT OR IGNORE INTO forgotten_memories(scope,fingerprint) VALUES(?1,?2)",
                    params![scope, fingerprint(&memory)],
                )
                .map_err(sql_error)?;
            transaction
                .execute(
                    "DELETE FROM artifacts WHERE scope=?1 AND id=?2",
                    params![scope, id],
                )
                .map_err(sql_error)?;
            transaction
                .execute("DELETE FROM retrieval_traces WHERE scope=?1", [scope])
                .map_err(sql_error)?;
            Ok(())
        })?;
        self.checkpoint()
    }
}

fn json_page<T: serde::de::DeserializeOwned>(
    stmt: &mut rusqlite::Statement<'_>,
    params: impl rusqlite::Params,
    limit: usize,
) -> Result<Page<T>> {
    let values = stmt
        .query_map(params, |row| {
            Ok((row.get::<_, i64>(0)?, row.get::<_, String>(1)?))
        })
        .map_err(sql_error)?
        .collect::<rusqlite::Result<Vec<_>>>()
        .map_err(sql_error)?;
    let next_cursor = values.get(limit).map(|_| values[limit - 1].0.to_string());
    let items = values
        .into_iter()
        .take(limit)
        .map(|(_, value)| decode(&value))
        .collect::<Result<Vec<_>>>()?;
    Ok(Page { items, next_cursor })
}

pub(crate) fn read_artifact<T: serde::de::DeserializeOwned>(
    db: &Connection,
    scope: &str,
    id: &str,
    kind: &str,
) -> Result<T> {
    let text = db
        .query_row(
            "SELECT body FROM artifacts WHERE scope=?1 AND id=?2 AND kind=?3",
            params![scope, id, kind],
            |row| row.get::<_, String>(0),
        )
        .optional()
        .map_err(sql_error)?
        .ok_or_else(|| Error::missing("memory or library node not found in this scope"))?;
    decode(&text)
}

pub(crate) fn select_pinned(db: &Connection, scope: &str, limit: usize) -> Result<Vec<Memory>> {
    let mut stmt = db
        .prepare(
            "SELECT body FROM artifacts WHERE scope=?1 AND pinned=1 AND state='active'
        AND reality NOT IN ('joke','fiction','dream') ORDER BY from_time DESC,rowid DESC LIMIT ?2",
        )
        .map_err(sql_error)?;
    stmt.query_map(params![scope, limit.min(1000) as i64], |row| {
        row.get::<_, String>(0)
    })
    .map_err(sql_error)?
    .map(|value| decode(&value.map_err(sql_error)?))
    .collect()
}

pub(crate) fn write_artifact(
    db: &Connection,
    scope: &str,
    artifact: Artifact<'_>,
    job: Option<&str>,
    surface_origin: Option<&str>,
) -> Result<()> {
    let (id, kind, parent, level, from, to, nature, state, pinned, body, keywords, sources, topics) =
        match artifact {
            Artifact::Node(node) => (
                &node.id,
                "node",
                node.parent_id.as_deref(),
                node.level,
                node.from_time,
                Some(node.to_time),
                node.reality,
                ArtifactState::Active,
                false,
                encode(node)?,
                node_text(node),
                &node.source_ids,
                node.topics.as_slice(),
            ),
            Artifact::Memory(memory) => {
                let forgotten: bool = db.query_row("SELECT EXISTS(SELECT 1 FROM forgotten_memories WHERE scope=?1 AND fingerprint=?2)",
                params![scope,fingerprint(memory)], |row| row.get(0)).map_err(sql_error)?;
                if forgotten {
                    return Ok(());
                }
                (
                    &memory.id,
                    "memory",
                    None,
                    0,
                    memory.valid_from,
                    memory.valid_to,
                    memory.reality,
                    memory.state,
                    memory.pinned,
                    encode(memory)?,
                    memory_text(memory),
                    &memory.source_ids,
                    &[][..],
                )
            }
        };
    validate_id(id)?;
    let distinct: HashSet<_> = sources.iter().collect();
    if sources.is_empty() || distinct.len() != sources.len() {
        return Err(Error::invalid("unique artifact sources are required"));
    }
    let rowid: i64 = db.query_row(
        "INSERT INTO artifacts(scope,id,kind,parent_id,origin_job,surface_origin,level,from_time,to_time,reality,state,pinned,body)
         VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13) RETURNING rowid",
        params![scope,id,kind,parent,job,surface_origin,level,from,to,nature.as_str(),state.as_str(),pinned,body],
        |row| row.get(0),
    ).map_err(sql_error)?;
    for source in sources {
        db.execute(
            "INSERT INTO artifact_sources(scope,artifact_id,message_id) VALUES(?1,?2,?3)",
            params![scope, id, source],
        )
        .map_err(sql_error)?;
    }
    for topic in topics {
        db.execute(
            "INSERT OR IGNORE INTO topic_nodes(scope,topic,node_id) VALUES(?1,?2,?3)",
            params![scope, topic, id],
        )
        .map_err(sql_error)?;
    }
    db.execute(
        "INSERT INTO artifact_fts(rowid,scope_key,terms) VALUES(?1,?2,?3)",
        params![
            rowid,
            lexical::scope_term(scope),
            lexical::index_text(&keywords)
        ],
    )
    .map_err(sql_error)?;
    Ok(())
}

pub(crate) fn insert_explicit_memory(db: &Connection, message: &Message) -> Result<()> {
    let memory = Memory {
        id: new_id(),
        memory_type: "explicit_memory".to_owned(),
        content: message.content.clone(),
        reality: Reality::UserStated,
        confidence: 1.0,
        importance: 1.0,
        tags: Vec::new(),
        aliases: Vec::new(),
        source_ids: vec![message.id.clone()],
        valid_from: message.created_at,
        valid_to: None,
        supersedes: None,
        pinned: true,
        state: ArtifactState::Active,
    };
    write_artifact(db, &message.scope_id, Artifact::Memory(&memory), None, None)
}

fn update_memory(db: &Connection, scope: &str, memory: &Memory) -> Result<()> {
    let rowid: i64 = db.query_row(
        "UPDATE artifacts SET to_time=?3,reality=?4,state=?5,pinned=?6,body=?7 WHERE scope=?1 AND id=?2 RETURNING rowid",
        params![scope,memory.id,memory.valid_to,memory.reality.as_str(),memory.state.as_str(),memory.pinned,encode(memory)?],
        |row| row.get(0),
    ).map_err(sql_error)?;
    db.execute("DELETE FROM artifact_fts WHERE rowid=?1", [rowid])
        .map_err(sql_error)?;
    db.execute(
        "INSERT INTO artifact_fts(rowid,scope_key,terms) VALUES(?1,?2,?3)",
        params![
            rowid,
            lexical::scope_term(scope),
            lexical::index_text(&memory_text(memory))
        ],
    )
    .map_err(sql_error)?;
    db.execute(
        "DELETE FROM embeddings WHERE scope=?1 AND item_kind='memory' AND item_id=?2",
        params![scope, memory.id],
    )
    .map_err(sql_error)?;
    Ok(())
}

fn fingerprint(memory: &Memory) -> String {
    let sources: BTreeSet<_> = memory.source_ids.iter().collect();
    sha256(format!(
        "{:?}:{}",
        sources,
        memory
            .content
            .split_whitespace()
            .collect::<Vec<_>>()
            .join(" ")
    ))
}

fn node_text(node: &Node) -> String {
    format!(
        "{} {} {} {} {}",
        node.title,
        node.summary,
        node.keywords.join(" "),
        node.triggers.join(" "),
        node.topics.join(" ")
    )
}

fn memory_text(memory: &Memory) -> String {
    format!(
        "{} {} {}",
        memory.content,
        memory.tags.join(" "),
        memory.aliases.join(" ")
    )
}

pub(crate) fn search(db: &Connection, request: &SearchRequest) -> Result<Vec<SearchHit>> {
    let SearchRequest {
        scope_id: scope,
        query,
        filters,
        limit,
        depth,
    } = request;
    let expression = lexical::match_text(scope, query);
    let date_lookup = filters.from.is_some() || filters.to.is_some() || filters.tag.is_some();
    if expression.is_none() && !date_lookup {
        return Ok(Vec::new());
    }
    let from = filters.from.unwrap_or(0);
    let to = filters.to.unwrap_or(i64::MAX);
    let historical = filters.historical || filters.from.is_some() || filters.to.is_some();
    let mut hits = Vec::new();
    if filters.tag.is_none() {
        let (tables, predicate, score, order, reason) = if expression.is_some() {
            (
                "message_fts CROSS JOIN messages m ON message_fts.rowid=m.rowid",
                "AND message_fts MATCH ?6",
                "bm25(message_fts,0.0,1.0)",
                "rank",
                "source_keywords",
            )
        } else {
            (
                "messages m",
                "AND ?6 IS NULL",
                "0.0",
                "m.created_at DESC",
                "source_time",
            )
        };
        let sql = format!(
            "SELECT {},{score} AS rank FROM {tables} WHERE m.scope=?1 AND m.state='complete'
             AND m.created_at BETWEEN ?2 AND ?3 AND (?4 OR m.kind NOT IN ('joke','fiction','dream'))
             AND (?5 IS NULL OR m.conversation_id=?5)
             AND (?8 OR NOT EXISTS(SELECT 1 FROM artifact_sources s JOIN artifacts a ON (a.scope,a.id)=(s.scope,s.artifact_id)
                 WHERE (s.scope,s.message_id)=(m.scope,m.id) AND a.state='superseded'))
             {predicate} ORDER BY {order},m.rowid DESC LIMIT ?7", messages::COLUMNS,
        );
        let mut stmt = db.prepare(&sql).map_err(sql_error)?;
        let rows = stmt
            .query_map(
                params![
                    scope,
                    from,
                    to,
                    filters.include_fiction,
                    filters.conversation_id,
                    expression,
                    *limit as i64,
                    historical
                ],
                |row| Ok((messages::map_message(row)?, row.get::<_, f64>(15)?)),
            )
            .map_err(sql_error)?;
        for (index, row) in rows.enumerate() {
            let (message, _) = row.map_err(sql_error)?;
            hits.push(source_hit(message, 1.0 / (60 + index + 1) as f64, reason));
        }
    }
    let (join, predicate, score, order, reason) = if expression.is_some() {
        (
            "JOIN artifact_fts ON artifact_fts.rowid=a.rowid",
            "AND artifact_fts MATCH ?8",
            "bm25(artifact_fts,0.0,1.0)",
            "rank",
            "directory_keywords",
        )
    } else {
        (
            "",
            "AND ?8 IS NULL",
            "0.0",
            "a.from_time DESC",
            "directory_time_or_tag",
        )
    };
    let sql = format!(
        "SELECT a.kind,a.body,{score} AS rank FROM artifacts a {join}
         WHERE a.scope=?1 AND a.from_time<=?3 AND coalesce(a.to_time,9223372036854775807)>=?2
         AND (?4 OR a.reality NOT IN ('joke','fiction','dream'))
         AND (a.state='active' OR (?6 AND a.state='superseded'))
         AND (?5 IS NULL OR EXISTS(SELECT 1 FROM artifact_sources s JOIN messages m
             ON (m.scope,m.id)=(s.scope,s.message_id) WHERE (s.scope,s.artifact_id)=(a.scope,a.id) AND m.conversation_id=?5))
         AND (?7 IS NULL OR EXISTS(SELECT 1 FROM topic_nodes tn WHERE (tn.scope,tn.node_id)=(a.scope,a.id) AND tn.topic=?7)
             OR EXISTS(SELECT 1 FROM json_each(a.body,'$.tags') WHERE value=?7))
         {predicate} ORDER BY {order},a.rowid DESC LIMIT ?9",
    );
    let mut stmt = db.prepare(&sql).map_err(sql_error)?;
    let rows = stmt
        .query_map(
            params![
                scope,
                from,
                to,
                filters.include_fiction,
                filters.conversation_id,
                historical,
                filters.tag,
                expression,
                *limit as i64
            ],
            |row| Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?)),
        )
        .map_err(sql_error)?;
    for (index, row) in rows.enumerate() {
        let (kind, body) = row.map_err(sql_error)?;
        let score = 1.0 / (60 + index + 1) as f64;
        hits.push(artifact_hit(
            db, scope, &kind, &body, score, reason, *depth,
        )?);
    }
    hits.sort_by(|left, right| {
        right
            .score
            .total_cmp(&left.score)
            .then_with(|| left.id.cmp(&right.id))
    });
    hits.truncate(*limit);
    Ok(hits)
}

pub(crate) fn artifact_hit(
    db: &Connection,
    scope: &str,
    kind: &str,
    data: &str,
    score: f64,
    reason: &str,
    depth: usize,
) -> Result<SearchHit> {
    if kind == "memory" {
        let memory: Memory = decode(data)?;
        return Ok(SearchHit {
            id: memory.id,
            kind: HitKind::Memory,
            title: memory.memory_type,
            summary: memory.content.chars().take(800).collect(),
            source_ids: memory.source_ids,
            reality: memory.reality,
            has_children: false,
            score: score * (1.1 + memory.importance * 0.3 + if memory.pinned { 0.2 } else { 0.0 }),
            path: Vec::new(),
            reason: reason.to_owned(),
            from_time: memory.valid_from,
            to_time: memory.valid_to.unwrap_or(memory.valid_from),
        });
    }
    let node: Node = decode(data)?;
    let mut path = Vec::new();
    let mut parent = node.parent_id.clone();
    for _ in 0..depth.min(3) {
        let Some(id) = parent else { break };
        let ancestor: Node = read_artifact(db, scope, &id, "node")?;
        path.push(ancestor.title);
        parent = ancestor.parent_id;
    }
    path.reverse();
    path.push(node.title.clone());
    Ok(SearchHit {
        id: node.id,
        kind: HitKind::Node,
        title: node.title,
        summary: node.summary,
        source_ids: node.source_ids,
        reality: node.reality,
        has_children: node.has_children,
        score,
        path,
        reason: reason.to_owned(),
        from_time: node.from_time,
        to_time: node.to_time,
    })
}

pub(crate) fn source_hit(message: Message, score: f64, reason: &str) -> SearchHit {
    let reality = message.reality();
    SearchHit {
        id: message.id.clone(),
        kind: HitKind::Source,
        title: format!("{} · #{}", message.role.as_str(), message.seq),
        summary: message.content.chars().take(800).collect(),
        source_ids: vec![message.id],
        reality,
        has_children: false,
        score,
        path: vec![message.conversation_id],
        reason: reason.to_owned(),
        from_time: message.created_at,
        to_time: message.created_at,
    }
}
