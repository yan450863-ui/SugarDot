use crate::{SqliteStore, artifacts, cursor_number, decode, encode, messages, sql_error};
use memory_core::{
    ArchivePart, ArchivePlan, ArchiveState, ArtifactState, CompactionOutput, DraftNode, Error,
    Memory, Message, Node, Page, Reality, Result, SequenceRange, new_id, source_hash, validate_id,
};
use rusqlite::{Connection, OptionalExtension, Row, params};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashMap, HashSet};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RulesSnapshot {
    pub version: String,
    pub hash: String,
    pub prompt: String,
    pub schema: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Job {
    pub id: String,
    pub scope_id: String,
    pub conversation_id: String,
    pub range: SequenceRange,
    pub watermark: i64,
    pub source_hash: String,
    pub rule_version: String,
    pub rule_hash: String,
    pub state: String,
    pub attempts: u32,
    pub next_attempt_at: i64,
    pub created_at: i64,
    pub updated_at: i64,
    pub last_error: Option<String>,
    pub before_tokens: usize,
    pub retained_tokens: usize,
    pub parts: usize,
    pub validated_parts: usize,
}

pub struct JobWork {
    pub job: Job,
    pub rules: RulesSnapshot,
    pub sources: Vec<Message>,
}

pub struct StoredPart {
    pub ordinal: usize,
    pub input: ArchivePart,
    pub state: String,
    pub output: Option<String>,
}

const JOB_COLUMNS: &str = "j.id,j.scope,j.conversation_id,j.from_seq,j.to_seq,j.watermark,j.source_hash,
    j.rule_version,j.rule_hash,j.state,j.attempts,j.next_attempt_at,j.created_at,j.updated_at,j.last_error,
    j.before_tokens,j.retained_tokens,
    j.finished_parts+(SELECT count(*) FROM job_parts p WHERE (p.scope,p.job_id)=(j.scope,j.id)),
    j.finished_parts+(SELECT count(*) FROM job_parts p WHERE (p.scope,p.job_id)=(j.scope,j.id) AND p.state='validated')";

impl SqliteStore {
    pub fn enqueue(
        &self,
        scope: &str,
        conversation: &str,
        plan: &ArchivePlan,
        rules: &RulesSnapshot,
        now: i64,
    ) -> Result<Job> {
        validate_id(scope)?;
        validate_id(conversation)?;
        if plan.source_ids.is_empty() {
            return Err(Error::invalid("an archive job requires source messages"));
        }
        self.write(|transaction| {
            let duplicate: Option<String> = transaction.query_row(
                "SELECT id FROM jobs WHERE scope=?1 AND conversation_id=?2 AND from_seq=?3 AND to_seq=?4 AND source_hash=?5 AND rule_hash=?6",
                params![scope,conversation,plan.range.from_seq,plan.range.to_seq,plan.source_hash,rules.hash], |row| row.get(0),
            ).optional().map_err(sql_error)?;
            if let Some(id) = duplicate { return select_job(transaction, scope, &id); }
            let overlap: bool = transaction.query_row(
                "SELECT EXISTS(SELECT 1 FROM jobs WHERE scope=?1 AND state IN ('queued','running','retry_wait','staged','validated'))",
                [scope], |row| row.get(0),
            ).map_err(sql_error)?;
            if overlap { return Err(Error::new("archive_busy", "this scope already has an active archive job")); }
            let sources = plan.source_ids.iter().map(|id| messages::select_message(transaction, scope, id)).collect::<Result<Vec<_>>>()?;
            if sources.iter().any(|message| message.conversation_id != conversation || message.seq > plan.watermark
                || message.state != memory_core::MessageState::Complete || message.archive_state == ArchiveState::Archived)
                || source_hash(&sources)? != plan.source_hash
                || sources.first().map(|message| message.seq) != Some(plan.range.from_seq)
                || sources.last().map(|message| message.seq) != Some(plan.range.to_seq)
            { return Err(Error::conflict("archive source set changed before enqueue")); }
            let turns: HashSet<_> = sources.iter().map(|message| message.turn_id.as_str()).collect();
            for turn in turns {
                let count: usize = transaction.query_row(
                    "SELECT count(*) FROM messages m JOIN turns t ON (t.scope,t.conversation_id,t.id)=(m.scope,m.conversation_id,m.turn_id)
                     WHERE m.scope=?1 AND m.conversation_id=?2 AND m.turn_id=?3 AND t.complete=1",
                    params![scope,conversation,turn], |row| crate::count(row,0),
                ).map_err(sql_error)?;
                if count != sources.iter().filter(|message| message.turn_id == turn).count() {
                    return Err(Error::conflict("an archive job cannot split a live turn"));
                }
            }
            let id = new_id();
            transaction.execute(
                "INSERT INTO jobs(scope,id,conversation_id,from_seq,to_seq,watermark,source_hash,rule_hash,rule_version,
                 rule_text,schema_text,state,next_attempt_at,created_at,updated_at,before_tokens,retained_tokens)
                 VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,'queued',?12,?12,?12,?13,?14)",
                params![scope,id,conversation,plan.range.from_seq,plan.range.to_seq,plan.watermark,plan.source_hash,
                    rules.hash,rules.version,rules.prompt,rules.schema,now,crate::integer(plan.before_tokens)?,crate::integer(plan.retained_tokens)?],
            ).map_err(sql_error)?;
            for (position, message) in sources.iter().enumerate() {
                transaction.execute("INSERT INTO job_sources(scope,job_id,message_id,position) VALUES(?1,?2,?3,?4)",
                    params![scope,id,message.id,position as i64]).map_err(sql_error)?;
            }
            select_job(transaction, scope, &id)
        })
    }

    pub fn job(&self, scope: &str, id: &str) -> Result<Job> {
        validate_id(scope)?;
        validate_id(id)?;
        select_job(&*self.lock()?, scope, id)
    }

    pub fn jobs(&self, scope: &str, cursor: Option<&str>, limit: usize) -> Result<Page<Job>> {
        validate_id(scope)?;
        let before = cursor
            .map(|value| cursor_number(Some(value)))
            .transpose()?
            .unwrap_or(i64::MAX);
        let limit = limit.clamp(1, 100);
        let db = self.lock()?;
        let mut stmt = db
            .prepare(&format!(
                "SELECT {JOB_COLUMNS},j.rowid FROM jobs j
            WHERE j.scope=?1 AND j.rowid<?2 ORDER BY j.rowid DESC LIMIT ?3"
            ))
            .map_err(sql_error)?;
        let rows = stmt
            .query_map(params![scope, before, (limit + 1) as i64], |row| {
                Ok((map_job(row)?, row.get::<_, i64>(19)?))
            })
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        let next_cursor = rows.get(limit).map(|_| rows[limit - 1].1.to_string());
        let items = rows.into_iter().take(limit).map(|(job, _)| job).collect();
        Ok(Page { items, next_cursor })
    }

    pub fn claim_job(&self, now: i64) -> Result<Option<JobWork>> {
        self.write(|transaction| {
            let next: Option<(String,String)> = transaction.query_row(
                "SELECT scope,id FROM jobs WHERE state IN ('queued','retry_wait') AND next_attempt_at<=?1 ORDER BY next_attempt_at,rowid LIMIT 1",
                [now], |row| Ok((row.get(0)?,row.get(1)?)),
            ).optional().map_err(sql_error)?;
            let Some((scope,id)) = next else { return Ok(None); };
            transaction.execute("UPDATE jobs SET state='running',attempts=attempts+1,updated_at=?3 WHERE scope=?1 AND id=?2",
                params![scope,id,now]).map_err(sql_error)?;
            let job = select_job(transaction, &scope, &id)?;
            let sources = job_sources(transaction, &job)?;
            let rules = transaction.query_row(
                "SELECT rule_version,rule_hash,rule_text,schema_text FROM jobs WHERE scope=?1 AND id=?2",
                params![scope,id], |row| Ok(RulesSnapshot { version: row.get(0)?, hash: row.get(1)?, prompt: row.get(2)?, schema: row.get(3)? }),
            ).map_err(sql_error)?;
            Ok(Some(JobWork { job, rules, sources }))
        })
    }

    pub fn job_parts(&self, scope: &str, id: &str) -> Result<Vec<StoredPart>> {
        let db = self.lock()?;
        load_parts(&db, scope, id)
    }

    pub fn save_parts(&self, job: &Job, parts: &[ArchivePart]) -> Result<()> {
        self.write(|transaction| {
            let current = select_job(transaction, &job.scope_id, &job.id)?;
            if current.state != "running" || current.attempts != job.attempts {
                return Err(Error::conflict("archive attempt is no longer current"));
            }
            job_sources(transaction, job)?;
            for (ordinal,part) in parts.iter().enumerate() {
                transaction.execute("INSERT OR IGNORE INTO job_parts(scope,job_id,part,state,request) VALUES(?1,?2,?3,'queued',?4)",
                    params![job.scope_id,job.id,ordinal as i64,encode(part)?]).map_err(sql_error)?;
            }
            Ok(())
        })
    }

    pub fn record_part(&self, job: &Job, part: usize, state: &str, output: &str) -> Result<()> {
        if !matches!(state, "staged" | "validated" | "quarantined") || output.len() > 2_000_000 {
            return Err(Error::invalid("invalid archive part state or size"));
        }
        self.write(|transaction| {
            let changed = transaction.execute(
                "UPDATE job_parts SET state=?5,output=?6 WHERE scope=?1 AND job_id=?2 AND part=?3 AND
                 EXISTS(SELECT 1 FROM jobs WHERE scope=?1 AND id=?2 AND attempts=?4 AND state='running')",
                params![job.scope_id,job.id,crate::integer(part)?,job.attempts,state,output],
            ).map_err(sql_error)?;
            if changed != 1 { return Err(Error::conflict("archive attempt was cancelled or replaced")); }
            Ok(())
        })
    }

    pub fn archive_transition(&self, job: &Job, from: &str, to: &str, now: i64) -> Result<()> {
        if !matches!((from, to), ("running", "staged") | ("staged", "validated")) {
            return Err(Error::invalid("invalid archive transition"));
        }
        self.write(|transaction| {
            let changed = transaction.execute(
                "UPDATE jobs SET state=?5,updated_at=?6 WHERE scope=?1 AND id=?2 AND attempts=?3 AND state=?4
                 AND EXISTS(SELECT 1 FROM job_parts WHERE scope=?1 AND job_id=?2)
                 AND NOT EXISTS(SELECT 1 FROM job_parts WHERE scope=?1 AND job_id=?2 AND state<>'validated')",
                params![job.scope_id,job.id,job.attempts,from,to,now],
            ).map_err(sql_error)?;
            if changed != 1 { return Err(Error::conflict("archive parts are incomplete, cancelled or stale")); }
            Ok(())
        })
    }

    pub fn commit_archive(&self, job: &Job, now: i64) -> Result<String> {
        self.write(|transaction| {
            let current = select_job(transaction, &job.scope_id, &job.id)?;
            if current.state == "committed" {
                return transaction.query_row("SELECT id FROM artifacts WHERE scope=?1 AND origin_job=?2 AND level=1",
                    params![job.scope_id,job.id], |row| row.get(0)).map_err(sql_error);
            }
            if current.state != "validated" || current.attempts != job.attempts { return Err(Error::conflict("archive job has not been validated")); }
            let sources = job_sources(transaction, job)?;
            let parts = load_parts(transaction, &job.scope_id, &job.id)?;
            let mut outputs = Vec::new();
            for part in parts {
                if part.state != "validated" { return Err(Error::conflict("archive part has not been validated")); }
                let output: CompactionOutput = decode(part.output.as_deref().ok_or_else(|| Error::conflict("archive part output is missing"))?)?;
                memory_core::validate_compaction(&output, &part.input)?;
                outputs.push(output);
            }
            let volume = commit_artifacts(transaction, job, &sources, outputs)?;
            let turns: HashSet<_> = sources.iter().map(|message| message.turn_id.as_str()).collect();
            for turn in turns {
                messages::set_turn_archive(transaction, &job.scope_id, &job.conversation_id, turn, ArchiveState::Archived)?;
            }
            transaction.execute(
                "INSERT INTO archive_cursors(scope,conversation_id,highest_committed_seq) VALUES(?1,?2,?3)
                 ON CONFLICT(scope,conversation_id) DO UPDATE SET highest_committed_seq=max(highest_committed_seq,excluded.highest_committed_seq)",
                params![job.scope_id,job.conversation_id,job.range.to_seq],
            ).map_err(sql_error)?;
            transaction.execute("UPDATE jobs SET state='committed',last_error=NULL,updated_at=?3,
                finished_parts=(SELECT count(*) FROM job_parts WHERE scope=?1 AND job_id=?2) WHERE scope=?1 AND id=?2",
                params![job.scope_id,job.id,now]).map_err(sql_error)?;
            transaction.execute("DELETE FROM job_parts WHERE scope=?1 AND job_id=?2", params![job.scope_id,job.id]).map_err(sql_error)?;
            Ok(volume)
        })
    }

    pub fn fail_job(&self, job: &Job, code: &str, retry_at: Option<i64>, now: i64) -> Result<()> {
        let state = if retry_at.is_some() {
            "retry_wait"
        } else {
            "failed"
        };
        self.lock()?.execute(
            "UPDATE jobs SET state=?4,last_error=?5,next_attempt_at=?6,updated_at=?7
             WHERE scope=?1 AND id=?2 AND attempts=?3 AND state IN ('running','staged','validated')",
            params![job.scope_id,job.id,job.attempts,state,code,retry_at.unwrap_or(now),now],
        ).map_err(sql_error)?;
        Ok(())
    }

    pub fn cancel_job(&self, scope: &str, id: &str, now: i64) -> Result<Job> {
        self.write(|transaction| {
            let changed = transaction
                .execute(
                    "UPDATE jobs SET state='cancelled',updated_at=?3 WHERE scope=?1 AND id=?2
                AND state IN ('queued','retry_wait','running','staged','validated','failed')",
                    params![scope, id, now],
                )
                .map_err(sql_error)?;
            let job = select_job(transaction, scope, id)?;
            if changed == 0 && job.state != "cancelled" {
                return Err(Error::conflict("a committed job cannot be cancelled"));
            }
            Ok(job)
        })
    }

    pub fn retry_job(&self, scope: &str, id: &str, now: i64) -> Result<Job> {
        self.write(|transaction| {
            let job = select_job(transaction, scope, id)?;
            if job.state == "queued" { return Ok(job); }
            if !matches!(job.state.as_str(), "failed" | "cancelled" | "retry_wait") {
                return Err(Error::conflict("this job cannot be retried in its current state"));
            }
            job_sources(transaction, &job)?;
            transaction.execute("UPDATE jobs SET state='queued',attempts=0,updated_at=?3,next_attempt_at=?3,last_error=NULL
                WHERE scope=?1 AND id=?2", params![scope,id,now]).map_err(sql_error)?;
            select_job(transaction, scope, id)
        })
    }
}

fn load_parts(db: &Connection, scope: &str, id: &str) -> Result<Vec<StoredPart>> {
    let mut stmt = db.prepare("SELECT part,request,state,output FROM job_parts WHERE scope=?1 AND job_id=?2 ORDER BY part").map_err(sql_error)?;
    stmt.query_map(params![scope, id], |row| {
        Ok((
            crate::count(row, 0)?,
            row.get::<_, String>(1)?,
            row.get::<_, String>(2)?,
            row.get(3)?,
        ))
    })
    .map_err(sql_error)?
    .map(|row| {
        let (ordinal, input, state, output) = row.map_err(sql_error)?;
        Ok(StoredPart {
            ordinal,
            input: decode(&input)?,
            state,
            output,
        })
    })
    .collect()
}

fn select_job(db: &Connection, scope: &str, id: &str) -> Result<Job> {
    db.query_row(
        &format!("SELECT {JOB_COLUMNS} FROM jobs j WHERE j.scope=?1 AND j.id=?2"),
        params![scope, id],
        map_job,
    )
    .optional()
    .map_err(sql_error)?
    .ok_or_else(|| Error::missing("archive job is missing"))
}

fn map_job(row: &Row<'_>) -> rusqlite::Result<Job> {
    Ok(Job {
        id: row.get(0)?,
        scope_id: row.get(1)?,
        conversation_id: row.get(2)?,
        range: SequenceRange {
            from_seq: row.get(3)?,
            to_seq: row.get(4)?,
        },
        watermark: row.get(5)?,
        source_hash: row.get(6)?,
        rule_version: row.get(7)?,
        rule_hash: row.get(8)?,
        state: row.get(9)?,
        attempts: row.get(10)?,
        next_attempt_at: row.get(11)?,
        created_at: row.get(12)?,
        updated_at: row.get(13)?,
        last_error: row.get(14)?,
        before_tokens: crate::count(row, 15)?,
        retained_tokens: crate::count(row, 16)?,
        parts: crate::count(row, 17)?,
        validated_parts: crate::count(row, 18)?,
    })
}

fn job_sources(db: &Connection, job: &Job) -> Result<Vec<Message>> {
    let sql = format!(
        "SELECT {} FROM job_sources s JOIN messages m ON (m.scope,m.id)=(s.scope,s.message_id)
        WHERE s.scope=?1 AND s.job_id=?2 ORDER BY s.position",
        messages::COLUMNS
    );
    let mut stmt = db.prepare(&sql).map_err(sql_error)?;
    let sources = stmt
        .query_map(params![job.scope_id, job.id], messages::map_message)
        .map_err(sql_error)?
        .collect::<rusqlite::Result<Vec<_>>>()
        .map_err(sql_error)?;
    if sources.is_empty()
        || sources
            .iter()
            .any(|message| message.archive_state == ArchiveState::Archived)
        || source_hash(&sources)? != job.source_hash
    {
        return Err(Error::conflict(
            "archive sources changed since the job froze them",
        ));
    }
    Ok(sources)
}

fn commit_artifacts(
    db: &Connection,
    job: &Job,
    messages: &[Message],
    outputs: Vec<CompactionOutput>,
) -> Result<String> {
    let scope = &job.scope_id;
    let sources: HashMap<_, _> = messages
        .iter()
        .map(|message| (message.id.as_str(), message))
        .collect();
    let first = outputs
        .first()
        .ok_or_else(|| Error::conflict("archive output is empty"))?;
    let volume_draft = DraftNode {
        local_id: String::new(),
        title: first.volume.title.clone(),
        summary: outputs
            .iter()
            .map(|output| output.volume.summary.as_str())
            .collect::<Vec<_>>()
            .join("\n")
            .chars()
            .take(6000)
            .collect(),
        source_ids: messages.iter().map(|message| message.id.clone()).collect(),
        keywords: combine_labels(outputs.iter().map(|output| &output.volume.keywords)),
        triggers: combine_labels(outputs.iter().map(|output| &output.volume.triggers)),
        topics: combine_labels(outputs.iter().map(|output| &output.volume.topics)),
    };
    let volume = persist_node(db, job, &sources, volume_draft, 1, None, true)?;
    let mut stored_memories = HashSet::new();
    for output in outputs {
        let mut local_ids = HashMap::from([(output.volume.local_id, volume.clone())]);
        for chapter in output.chapters {
            let local = chapter.node.local_id.clone();
            let id = persist_node(db, job, &sources, chapter.node, 2, Some(&volume), true)?;
            local_ids.insert(local, id.clone());
            for section in chapter.sections {
                let local = section.local_id.clone();
                local_ids.insert(
                    local,
                    persist_node(db, job, &sources, section, 3, Some(&id), false)?,
                );
            }
        }
        for memory in output.memories {
            let id = new_id();
            let mut key_sources = memory.source_ids.clone();
            key_sources.sort_unstable();
            if !stored_memories.insert((key_sources, memory.content.clone())) {
                continue;
            }
            let valid_from = memory
                .source_ids
                .iter()
                .filter_map(|id| sources.get(id.as_str()))
                .map(|source| source.created_at)
                .min()
                .unwrap_or(0);
            let detail = Memory {
                id: id.clone(),
                memory_type: memory.memory_type,
                content: memory.content,
                reality: memory.reality,
                confidence: memory.confidence,
                importance: memory.importance,
                tags: memory.tags,
                aliases: memory.aliases,
                source_ids: memory.source_ids,
                valid_from,
                valid_to: None,
                supersedes: None,
                pinned: false,
                state: ArtifactState::Active,
            };
            artifacts::write_artifact(
                db,
                scope,
                artifacts::Artifact::Memory(&detail),
                Some(&job.id),
                None,
            )?;
            local_ids.insert(memory.local_id, id);
        }
        for topic in output.open_topics {
            let id = new_id();
            let topic_date = topic
                .source_ids
                .iter()
                .filter_map(|id| sources.get(id.as_str()))
                .map(|source| source.created_at)
                .min()
                .unwrap_or(0);
            let topic_memory = Memory {
                id: id.clone(),
                memory_type: "open_topic".to_owned(),
                content: format!("{}\n{}", topic.title, topic.summary),
                reality: Reality::Unknown,
                confidence: 0.5,
                importance: 0.5,
                tags: topic.topics,
                aliases: topic.keywords,
                source_ids: topic.source_ids,
                valid_from: topic_date,
                valid_to: None,
                supersedes: None,
                pinned: false,
                state: ArtifactState::Active,
            };
            artifacts::write_artifact(
                db,
                scope,
                artifacts::Artifact::Memory(&topic_memory),
                Some(&job.id),
                None,
            )?;
            local_ids.insert(topic.local_id, id);
        }
        for relation in output.relations {
            if let (Some(from), Some(to)) = (
                local_ids.get(&relation.from_local_id),
                local_ids.get(&relation.to_local_id),
            ) {
                db.execute("INSERT OR IGNORE INTO edges(scope,from_id,to_id,relation)
                    SELECT ?1,?2,?3,?4 WHERE EXISTS(SELECT 1 FROM artifacts WHERE scope=?1 AND id=?2)
                    AND EXISTS(SELECT 1 FROM artifacts WHERE scope=?1 AND id=?3)",
                    params![scope,from,to,relation.relation]).map_err(sql_error)?;
            }
        }
    }
    Ok(volume)
}

fn combine_labels<'a>(parts: impl Iterator<Item = &'a Vec<String>>) -> Vec<String> {
    parts
        .flatten()
        .cloned()
        .collect::<BTreeSet<_>>()
        .into_iter()
        .take(40)
        .collect()
}

fn persist_node(
    db: &Connection,
    job: &Job,
    sources: &HashMap<&str, &Message>,
    draft: DraftNode,
    level: u8,
    parent_id: Option<&str>,
    has_children: bool,
) -> Result<String> {
    let refs = draft
        .source_ids
        .iter()
        .map(|id| {
            sources
                .get(id.as_str())
                .copied()
                .ok_or_else(|| Error::conflict("archive node references an invalid source"))
        })
        .collect::<Result<Vec<_>>>()?;
    let from_time = refs
        .iter()
        .map(|message| message.created_at)
        .min()
        .unwrap_or(0);
    let to_time = refs
        .iter()
        .map(|message| message.created_at)
        .max()
        .unwrap_or(0);
    let reality = refs
        .iter()
        .map(|message| message.reality())
        .find(|kind| kind.fictional())
        .unwrap_or(Reality::Unknown);
    let topics = draft
        .topics
        .iter()
        .chain(draft.keywords.iter())
        .cloned()
        .collect::<BTreeSet<_>>()
        .into_iter()
        .take(40)
        .collect();
    let id = new_id();
    let node = Node {
        id: id.clone(),
        parent_id: parent_id.map(str::to_owned),
        level,
        title: draft.title,
        summary: draft.summary,
        keywords: draft.keywords,
        triggers: draft.triggers,
        topics,
        from_time,
        to_time,
        source_ids: draft.source_ids,
        reality,
        rule_version: job.rule_version.clone(),
        has_children,
    };
    artifacts::write_artifact(
        db,
        &job.scope_id,
        artifacts::Artifact::Node(&node),
        Some(&job.id),
        None,
    )?;
    Ok(id)
}
