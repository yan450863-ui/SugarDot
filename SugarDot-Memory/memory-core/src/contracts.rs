use crate::{Error, Result, Surface, validate_content, validate_id};
use async_trait::async_trait;
use futures_util::Stream;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{pin::Pin, time::Duration};

macro_rules! labels {
    ($name:ident { $default:ident => $first:literal $(, $variant:ident => $value:literal)* $(,)? }) => {
        #[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
        pub enum $name {
            #[default]
            #[serde(rename = $first)]
            $default,
            $(#[serde(rename = $value)] $variant),*
        }

        impl $name {
            pub fn as_str(self) -> &'static str {
                match self {
                    Self::$default => $first,
                    $(Self::$variant => $value),*
                }
            }

            pub fn parse(label: &str) -> Option<Self> {
                match label {
                    $first => Some(Self::$default),
                    $($value => Some(Self::$variant),)*
                    _ => None,
                }
            }
        }
    };
}

labels!(Role { User => "user", Assistant => "assistant", Tool => "tool" });
labels!(ContentKind {
    Text => "text", ToolOutput => "tool_output", External => "external",
    ExplicitMemory => "explicit_memory", Opinion => "opinion", Speculation => "speculation",
    Joke => "joke", Fiction => "fiction", Dream => "dream",
});
labels!(Reality {
    Unknown => "unknown", UserStated => "user_stated", ExternalSource => "external_source",
    Verified => "verified", Opinion => "opinion", Speculation => "speculation",
    Joke => "joke", Fiction => "fiction", Dream => "dream",
});
labels!(MessageState { Complete => "complete", Draft => "draft", Interrupted => "interrupted" });
labels!(ArchiveState { Active => "active", Pending => "pending_archive", Archived => "archived" });
labels!(ArtifactState { Active => "active", Muted => "muted", Superseded => "superseded" });

impl ContentKind {
    pub fn reality(self, role: Role) -> Reality {
        match self {
            Self::Opinion => Reality::Opinion,
            Self::Speculation => Reality::Speculation,
            Self::Joke => Reality::Joke,
            Self::Fiction => Reality::Fiction,
            Self::Dream => Reality::Dream,
            Self::External => Reality::ExternalSource,
            Self::ExplicitMemory if role == Role::User => Reality::UserStated,
            Self::Text | Self::ToolOutput | Self::ExplicitMemory => Reality::Unknown,
        }
    }
}

impl Reality {
    pub fn fictional(self) -> bool {
        matches!(self, Self::Joke | Self::Fiction | Self::Dream)
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NewMessage {
    pub id: String,
    pub scope_id: String,
    pub conversation_id: String,
    pub turn_id: String,
    pub role: Role,
    #[serde(default)]
    pub kind: ContentKind,
    pub content: String,
    #[serde(default)]
    pub state: MessageState,
    #[serde(default)]
    pub complete_turn: bool,
    #[serde(default)]
    pub created_at: Option<i64>,
}

impl NewMessage {
    pub fn validate(&self) -> Result<()> {
        validate_id(&self.id)?;
        validate_id(&self.scope_id)?;
        validate_id(&self.conversation_id)?;
        validate_id(&self.turn_id)?;
        validate_content(&self.content)?;
        if self.complete_turn && self.state != MessageState::Complete {
            return Err(Error::invalid(
                "a draft or interrupted message cannot close a turn",
            ));
        }
        if self
            .created_at
            .is_some_and(|time| !(0..=253_402_300_799_999).contains(&time))
        {
            return Err(Error::invalid(
                "created_at must be a valid Unix timestamp in milliseconds",
            ));
        }
        if self.kind == ContentKind::ExplicitMemory && self.role != Role::User {
            return Err(Error::invalid("explicit memories require a user message"));
        }
        Ok(())
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Message {
    pub id: String,
    pub scope_id: String,
    pub conversation_id: String,
    pub turn_id: String,
    pub seq: i64,
    pub role: Role,
    pub kind: ContentKind,
    pub content: String,
    pub state: MessageState,
    pub archive_state: ArchiveState,
    pub created_at: i64,
    pub token_count: usize,
    pub tokenizer_id: String,
    pub revision: u64,
    pub complete_turn: bool,
}

impl Message {
    pub fn reality(&self) -> Reality {
        self.kind.reality(self.role)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Page<T> {
    pub items: Vec<T>,
    pub next_cursor: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct Filters {
    pub from: Option<i64>,
    pub to: Option<i64>,
    pub tag: Option<String>,
    pub conversation_id: Option<String>,
    pub include_fiction: bool,
    pub historical: bool,
}

impl Filters {
    pub fn validate(&self) -> Result<()> {
        if let (Some(from), Some(to)) = (self.from, self.to)
            && from > to
        {
            return Err(Error::invalid("from must be at or before to"));
        }
        if let Some(conversation_id) = self.conversation_id.as_deref() {
            validate_id(conversation_id)?;
        }
        if self
            .tag
            .as_ref()
            .is_some_and(|tag| tag.chars().count() > 120)
        {
            return Err(Error::invalid("tag is too long"));
        }
        Ok(())
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SearchRequest {
    pub scope_id: String,
    #[serde(default)]
    pub query: String,
    #[serde(default)]
    pub filters: Filters,
    #[serde(default = "search_limit")]
    pub limit: usize,
    #[serde(default = "search_depth")]
    pub depth: usize,
}

fn search_limit() -> usize {
    20
}

fn search_depth() -> usize {
    3
}

impl SearchRequest {
    pub fn validate(&self) -> Result<()> {
        validate_id(&self.scope_id)?;
        self.filters.validate()?;
        if self.query.chars().count() > 500 || !(1..=100).contains(&self.limit) || self.depth > 3 {
            return Err(Error::invalid(
                "search query, limit or depth exceeds its allowed range",
            ));
        }
        Ok(())
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HitKind {
    Source,
    Node,
    Memory,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SearchHit {
    pub id: String,
    pub kind: HitKind,
    pub title: String,
    pub summary: String,
    pub source_ids: Vec<String>,
    pub reality: Reality,
    pub has_children: bool,
    pub score: f64,
    pub path: Vec<String>,
    pub reason: String,
    pub from_time: i64,
    pub to_time: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Node {
    pub id: String,
    pub parent_id: Option<String>,
    pub level: u8,
    pub title: String,
    pub summary: String,
    pub keywords: Vec<String>,
    pub triggers: Vec<String>,
    pub topics: Vec<String>,
    pub from_time: i64,
    pub to_time: i64,
    pub source_ids: Vec<String>,
    pub reality: Reality,
    pub rule_version: String,
    pub has_children: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Memory {
    pub id: String,
    pub memory_type: String,
    pub content: String,
    pub reality: Reality,
    pub confidence: f64,
    pub importance: f64,
    pub tags: Vec<String>,
    pub aliases: Vec<String>,
    pub source_ids: Vec<String>,
    pub valid_from: i64,
    pub valid_to: Option<i64>,
    pub supersedes: Option<String>,
    pub pinned: bool,
    pub state: ArtifactState,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Turn {
    pub turn_id: String,
    pub messages: Vec<Message>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct ArchiveStats {
    pub active_tokens: usize,
    pub pending_tokens: usize,
    pub pending_messages: usize,
    pub archived_messages: usize,
}

pub trait Storage: Send + Sync {
    fn message(&self, scope: &str, id: &str) -> Result<Message>;
    fn recent_turns(&self, scope: &str, conversation: &str, max_turns: usize) -> Result<Vec<Turn>>;
    fn search(&self, request: &SearchRequest) -> Result<Vec<SearchHit>>;
    fn pinned(&self, scope: &str, limit: usize) -> Result<Vec<Memory>>;
    fn surface(&self, scope: &str) -> Result<Surface>;
    fn archive_stats(&self, scope: &str, conversation: &str) -> Result<ArchiveStats>;
}

pub trait Clock: Send + Sync {
    fn now_ms(&self) -> i64;
}

#[derive(Clone, Copy)]
pub struct SystemClock;

impl Clock for SystemClock {
    fn now_ms(&self) -> i64 {
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap_or_default()
            .as_millis() as i64
    }
}

pub trait TokenCounter: Send + Sync {
    fn count(&self, text: &str) -> Result<usize>;
    fn id(&self) -> &str;
    fn exact(&self) -> bool;
}

#[derive(Clone, Copy)]
pub struct ByteEstimate;

impl TokenCounter for ByteEstimate {
    fn count(&self, text: &str) -> Result<usize> {
        Ok(text.len())
    }

    fn id(&self) -> &str {
        "utf8-byte-estimate"
    }

    fn exact(&self) -> bool {
        false
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChatMessage {
    pub role: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub content: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tool_calls: Option<Value>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tool_call_id: Option<String>,
}

impl ChatMessage {
    pub fn text(role: &str, content: impl Into<String>) -> Self {
        Self {
            role: role.to_owned(),
            content: Some(content.into()),
            tool_calls: None,
            tool_call_id: None,
        }
    }
}

#[derive(Debug, Clone, Copy, Default, Serialize, Deserialize)]
pub struct Usage {
    pub prompt_tokens: u64,
    pub completion_tokens: u64,
}

#[derive(Debug, Clone)]
pub enum ProviderEvent {
    Text(String),
    ToolDelta {
        index: usize,
        id: String,
        name: String,
        arguments: String,
    },
    Usage(Usage),
    Done,
}

#[derive(Debug, Clone, thiserror::Error)]
#[error("{message}")]
pub struct ProviderError {
    pub code: &'static str,
    pub message: String,
    pub retryable: bool,
    pub retry_after: Option<Duration>,
}

impl ProviderError {
    pub fn new(code: &'static str, message: impl Into<String>, retryable: bool) -> Self {
        Self {
            code,
            message: message.into(),
            retryable,
            retry_after: None,
        }
    }
}

impl From<Error> for ProviderError {
    fn from(error: Error) -> Self {
        Self::new(error.code, error.message, error.retryable)
    }
}

impl From<ProviderError> for Error {
    fn from(error: ProviderError) -> Self {
        Self {
            code: error.code,
            message: error.message,
            retryable: error.retryable,
        }
    }
}

pub type ProviderResult<T> = std::result::Result<T, ProviderError>;
pub type ChatStream = Pin<Box<dyn Stream<Item = ProviderResult<ProviderEvent>> + Send>>;

#[derive(Debug, Clone)]
pub struct Completion {
    pub content: String,
    pub usage: Option<Usage>,
    pub estimated_input: usize,
}

#[async_trait]
pub trait ModelProvider: Send + Sync {
    async fn chat(
        &self,
        messages: &[ChatMessage],
        tools: &[Value],
        output: usize,
    ) -> ProviderResult<ChatStream>;
    async fn complete(&self, messages: &[ChatMessage], output: usize)
    -> ProviderResult<Completion>;
}

#[async_trait]
pub trait EmbeddingProvider: Send + Sync {
    fn model_id(&self) -> &str;
    fn dimension(&self) -> usize;
    async fn embed(&self, inputs: &[String]) -> ProviderResult<Vec<Vec<f32>>>;
}
