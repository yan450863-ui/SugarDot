use crate::{
    ArchiveState, ContentKind, Error, Message, MessageState, Reality, Result, Role, TokenCounter,
    Turn, sha256,
};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

pub const ARCHIVE_SCHEMA_VERSION: u32 = 1;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Schedule {
    #[default]
    Realtime,
    EveryN,
    Idle,
    Manual,
    ArchiveOnly,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct ArchivePolicy {
    pub high_percent: u8,
    pub low_percent: u8,
    pub part_tokens: usize,
    pub overlap_tokens: usize,
    pub retry_limit: u32,
    pub schedule: Schedule,
    pub every_turns: usize,
    pub idle_seconds: u64,
}

impl Default for ArchivePolicy {
    fn default() -> Self {
        Self {
            high_percent: 90,
            low_percent: 40,
            part_tokens: 8192,
            overlap_tokens: 384,
            retry_limit: 3,
            schedule: Schedule::Realtime,
            every_turns: 5,
            idle_seconds: 30,
        }
    }
}

impl ArchivePolicy {
    pub fn validate(self) -> Result<()> {
        if self.low_percent == 0
            || self.low_percent >= self.high_percent
            || self.high_percent >= 100
            || !(256..=262_144).contains(&self.part_tokens)
            || self.overlap_tokens >= self.part_tokens / 2
            || self.retry_limit > 8
            || !(1..=1000).contains(&self.every_turns)
            || !(1..=86_400).contains(&self.idle_seconds)
        {
            return Err(Error::invalid(
                "invalid archive watermarks, part size, retries or schedule",
            ));
        }
        Ok(())
    }

    pub fn marks(self, budget: usize) -> (usize, usize) {
        (
            budget * usize::from(self.high_percent) / 100,
            budget * usize::from(self.low_percent) / 100,
        )
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SequenceRange {
    pub from_seq: i64,
    pub to_seq: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ArchivePlan {
    pub range: SequenceRange,
    pub watermark: i64,
    pub source_hash: String,
    pub source_ids: Vec<String>,
    pub before_tokens: usize,
    pub retained_tokens: usize,
}

pub fn source_hash(messages: &[Message]) -> Result<String> {
    let encoded = serde_json::to_vec(
        &messages
            .iter()
            .map(|message| {
                (
                    &message.id,
                    message.seq,
                    message.revision,
                    message.role,
                    message.kind,
                    message.created_at,
                    &message.content,
                )
            })
            .collect::<Vec<_>>(),
    )
    .map_err(|_| Error::new("serialization_error", "could not hash archive sources"))?;
    Ok(sha256(encoded))
}

pub fn plan_archive(
    turns: &[Turn],
    budget: usize,
    policy: ArchivePolicy,
    counter: &dyn TokenCounter,
    force: bool,
) -> Result<Option<ArchivePlan>> {
    policy.validate()?;
    if budget == 0 {
        return Err(Error::invalid("archive budget must be positive"));
    }
    let (high, low) = policy.marks(budget);
    let mut active = 0usize;
    let mut candidates = Vec::new();
    let mut watermark = 0;
    for turn in turns {
        let complete = turn
            .messages
            .last()
            .is_some_and(|entry| entry.complete_turn)
            && turn
                .messages
                .iter()
                .all(|entry| entry.state == MessageState::Complete);
        if !complete
            || turn
                .messages
                .iter()
                .any(|entry| entry.archive_state == ArchiveState::Archived)
        {
            continue;
        }
        let mut token_total = 0usize;
        for message in &turn.messages {
            if message.archive_state == ArchiveState::Active {
                let tokens = if message.tokenizer_id == counter.id() {
                    message.token_count
                } else {
                    counter.count(&message.content)?
                };
                token_total = token_total.saturating_add(tokens);
            }
            watermark = watermark.max(message.seq);
        }
        active = active.saturating_add(token_total);
        candidates.push((turn, token_total));
    }
    let pending = candidates.iter().any(|(_, tokens)| *tokens == 0);
    if !force && !pending && active < high {
        return Ok(None);
    }
    let mut selected = Vec::new();
    let mut remaining = active;
    for (turn, tokens) in candidates {
        if tokens > 0 && remaining.saturating_sub(tokens) < low {
            break;
        }
        remaining = remaining.saturating_sub(tokens);
        selected.extend(turn.messages.iter().cloned());
    }
    if selected.is_empty() {
        return Ok(None);
    }
    selected.sort_by_key(|message| message.seq);
    Ok(Some(ArchivePlan {
        range: SequenceRange {
            from_seq: selected[0].seq,
            to_seq: selected[selected.len() - 1].seq,
        },
        watermark,
        source_hash: source_hash(&selected)?,
        source_ids: selected.iter().map(|message| message.id.clone()).collect(),
        before_tokens: active,
        retained_tokens: remaining,
    }))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SourceFragment {
    pub source_id: String,
    pub seq: i64,
    pub turn_id: String,
    pub role: Role,
    pub kind: ContentKind,
    pub created_at: i64,
    pub text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ArchivePart {
    pub range: SequenceRange,
    pub fragments: Vec<SourceFragment>,
    #[serde(default)]
    pub reference_only: Vec<SourceFragment>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DraftNode {
    pub local_id: String,
    pub title: String,
    pub summary: String,
    pub source_ids: Vec<String>,
    #[serde(default)]
    pub keywords: Vec<String>,
    #[serde(default)]
    pub triggers: Vec<String>,
    #[serde(default)]
    pub topics: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DraftChapter {
    pub node: DraftNode,
    pub sections: Vec<DraftNode>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DraftMemory {
    pub local_id: String,
    #[serde(rename = "type")]
    pub memory_type: String,
    pub content: String,
    pub reality: Reality,
    pub confidence: f64,
    pub importance: f64,
    pub source_ids: Vec<String>,
    #[serde(default)]
    pub tags: Vec<String>,
    #[serde(default)]
    pub aliases: Vec<String>,
    #[serde(default)]
    pub quote: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DraftRelation {
    pub from_local_id: String,
    pub to_local_id: String,
    pub relation: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct CompactionOutput {
    pub schema_version: u32,
    pub range: SequenceRange,
    pub volume: DraftNode,
    pub chapters: Vec<DraftChapter>,
    pub memories: Vec<DraftMemory>,
    #[serde(default)]
    pub relations: Vec<DraftRelation>,
    #[serde(default)]
    pub open_topics: Vec<DraftNode>,
}

pub fn validate_compaction(output: &CompactionOutput, source: &ArchivePart) -> Result<()> {
    let invalid = |message| Error::new("invalid_compaction", message);
    if output.schema_version != ARCHIVE_SCHEMA_VERSION || output.range != source.range {
        return Err(invalid("archive output has a mismatched schema or range"));
    }
    let allowed: HashSet<_> = source
        .fragments
        .iter()
        .map(|fragment| fragment.source_id.as_str())
        .collect();
    let keys = |ids: &[String]| ids.iter().cloned().collect::<HashSet<_>>();
    let check_refs = |ids: &[String]| {
        if ids.is_empty()
            || ids.len() != keys(ids).len()
            || ids.iter().any(|id| !allowed.contains(id.as_str()))
        {
            Err(invalid(
                "archive output references missing, duplicate or unauthorized sources",
            ))
        } else {
            Ok(())
        }
    };
    check_refs(&output.volume.source_ids)?;
    if output.volume.source_ids.len() != allowed.len() {
        return Err(invalid("the volume must cover every source in the part"));
    }
    let mut unique = HashSet::new();
    unique.insert(output.volume.local_id.clone());
    let mut covered = HashSet::new();
    for chapter in &output.chapters {
        check_refs(&chapter.node.source_ids)?;
        if !unique.insert(chapter.node.local_id.clone()) {
            return Err(invalid("duplicate local archive ID"));
        }
        let mut chapter_sources = HashSet::new();
        for section in &chapter.sections {
            check_refs(&section.source_ids)?;
            chapter_sources.extend(section.source_ids.iter().cloned());
            if !unique.insert(section.local_id.clone()) {
                return Err(invalid("duplicate local archive ID"));
            }
        }
        if chapter_sources != keys(&chapter.node.source_ids) {
            return Err(invalid(
                "chapter sections must cover exactly the chapter's sources",
            ));
        }
        covered.extend(chapter_sources);
    }
    if covered != keys(&output.volume.source_ids) {
        return Err(invalid("chapters must cover every volume source"));
    }
    let source_roles: HashMap<_, _> = source
        .fragments
        .iter()
        .map(|fragment| (fragment.source_id.as_str(), fragment))
        .collect();
    for memory in &output.memories {
        check_refs(&memory.source_ids)?;
        if !unique.insert(memory.local_id.clone()) {
            return Err(invalid("duplicate local archive ID"));
        }
        if memory.reality == Reality::Verified {
            return Err(invalid("a model cannot independently verify a memory"));
        }
        let fragments = memory
            .source_ids
            .iter()
            .filter_map(|id| source_roles.get(id.as_str()));
        let strictly_factual = matches!(
            memory.reality,
            Reality::UserStated | Reality::ExternalSource
        );
        if strictly_factual
            && fragments.clone().any(|fragment| {
                let reality = fragment.kind.reality(fragment.role);
                reality.fictional() || matches!(reality, Reality::Opinion | Reality::Speculation)
            })
        {
            return Err(invalid(
                "a fact cites a source marked as fiction or opinion",
            ));
        }
        if memory.reality == Reality::UserStated
            && !fragments
                .clone()
                .any(|fragment| fragment.role == Role::User)
        {
            return Err(invalid("a user-stated memory requires a user source"));
        }
        if memory.reality == Reality::ExternalSource
            && !fragments
                .clone()
                .any(|fragment| fragment.kind == ContentKind::External)
        {
            return Err(invalid("an external memory requires an external source"));
        }
        if let Some(quote) = memory.quote.as_deref()
            && !source.fragments.iter().any(|fragment| {
                memory.source_ids.contains(&fragment.source_id) && fragment.text.contains(quote)
            })
        {
            return Err(invalid("verbatim quote is missing from its source"));
        }
    }
    for topic in &output.open_topics {
        check_refs(&topic.source_ids)?;
        if !unique.insert(topic.local_id.clone()) {
            return Err(invalid("duplicate local archive ID"));
        }
    }
    for relation in &output.relations {
        if relation.from_local_id == relation.to_local_id
            || !unique.contains(&relation.from_local_id)
            || !unique.contains(&relation.to_local_id)
        {
            return Err(invalid("invalid archive relation endpoint"));
        }
    }
    Ok(())
}
