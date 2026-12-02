use async_trait::async_trait;
use memory_core::{
    ARCHIVE_SCHEMA_VERSION, ArchivePart, ChatMessage, ChatStream, CompactionOutput, Completion,
    DraftChapter, DraftMemory, DraftNode, ModelProvider, ProviderError, ProviderEvent,
    ProviderResult, Reality,
};
use serde_json::Value;
use std::{collections::BTreeSet, time::Duration};

pub struct MockProvider;

#[async_trait]
impl ModelProvider for MockProvider {
    async fn chat(
        &self,
        messages: &[ChatMessage],
        _: &[Value],
        output: usize,
    ) -> ProviderResult<ChatStream> {
        let input = messages
            .last()
            .and_then(|message| message.content.as_deref())
            .unwrap_or_default();
        let has_recall = messages
            .iter()
            .filter_map(|message| message.content.as_deref())
            .any(|content| content.starts_with("{\"data_kind\":\"retrieved_memory\""));
        let text = format!(
            "【本地模拟】{}。收到：{}",
            if has_recall {
                "已注入召回资料"
            } else {
                "本轮无历史召回"
            },
            input.chars().take(120).collect::<String>()
        );
        let text: String = text.chars().take(output.max(1)).collect();
        let stream = async_stream::stream! {
            for token in text.chars() {
                tokio::time::sleep(Duration::from_millis(4)).await;
                yield Ok(ProviderEvent::Text(token.to_string()));
            }
            yield Ok(ProviderEvent::Done);
        };
        Ok(Box::pin(stream))
    }

    async fn complete(&self, messages: &[ChatMessage], _: usize) -> ProviderResult<Completion> {
        let input = messages
            .last()
            .and_then(|message| message.content.as_deref())
            .unwrap_or_default();
        let payload: ArchivePart = serde_json::from_str(input).map_err(|_| {
            ProviderError::new(
                "mock_input",
                "the mock archive model expects a structured archive part",
                false,
            )
        })?;
        let mut sources = BTreeSet::new();
        let mut details = Vec::new();
        let mut memories = Vec::new();
        for fragment in &payload.fragments {
            sources.insert(fragment.source_id.clone());
            let reality = fragment.kind.reality(fragment.role);
            let excerpt: String = fragment.text.chars().take(160).collect();
            details.push(excerpt.clone());
            if reality != Reality::Unknown && memories.len() < 64 {
                memories.push(DraftMemory {
                    local_id: format!("fact-{}", memories.len()),
                    memory_type: "mock_excerpt".to_owned(),
                    content: excerpt.clone(),
                    reality,
                    confidence: 1.0,
                    importance: 0.5,
                    source_ids: vec![fragment.source_id.clone()],
                    tags: vec!["模拟归档".to_owned()],
                    aliases: Vec::new(),
                    quote: Some(excerpt),
                });
            }
        }
        let source_ids: Vec<_> = sources.into_iter().collect();
        let summary: String = details.join("\n").chars().take(1100).collect();
        let node = |id: &str, title: &str| DraftNode {
            local_id: id.to_owned(),
            title: title.to_owned(),
            summary: summary.clone(),
            source_ids: source_ids.clone(),
            keywords: Vec::new(),
            triggers: Vec::new(),
            topics: vec!["模拟归档".to_owned()],
        };
        let output = CompactionOutput {
            schema_version: ARCHIVE_SCHEMA_VERSION,
            range: payload.range,
            volume: node("volume", "本地模拟卷"),
            chapters: vec![DraftChapter {
                node: node("chapter", "模拟会话章节"),
                sections: vec![node("section", "模拟来源节")],
            }],
            memories,
            relations: Vec::new(),
            open_topics: Vec::new(),
        };
        let content = serde_json::to_string(&output).map_err(|_| {
            ProviderError::new(
                "mock_output",
                "could not serialize mock archive output",
                false,
            )
        })?;
        Ok(Completion {
            content,
            usage: None,
            estimated_input: input.len(),
        })
    }
}
