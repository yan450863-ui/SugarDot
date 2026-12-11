mod mock;
mod openai;

pub use mock::MockProvider;
pub use openai::{OpenAiEmbedding, OpenAiModel, endpoint_is_local};

use memory_core::{ByteEstimate, Error, Result, TokenCounter, sha256};
use serde::{Deserialize, Serialize};
use std::{fs, path::PathBuf, sync::Arc};
use tokenizers::Tokenizer;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ProviderMode {
    #[default]
    Disabled,
    Mock,
    Openai,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct Endpoint {
    pub mode: ProviderMode,
    pub base_url: String,
    pub model: String,
    pub key_env: Option<String>,
    pub timeout_ms: u64,
    pub context_limit: usize,
    pub max_output: usize,
    pub temperature: f32,
    pub resource_group: String,
    pub allow_external: bool,
    pub tools: bool,
    pub structured_json: bool,
    pub stream_usage: bool,
    pub tokenizer_file: Option<PathBuf>,
    pub tokenizer_model: Option<String>,
    pub embedding_dimension: usize,
}

impl Default for Endpoint {
    fn default() -> Self {
        Self {
            mode: ProviderMode::Disabled,
            base_url: String::new(),
            model: String::new(),
            key_env: None,
            timeout_ms: 60_000,
            context_limit: 128_000,
            max_output: 6400,
            temperature: 0.2,
            resource_group: "default".to_owned(),
            allow_external: false,
            tools: false,
            structured_json: false,
            stream_usage: false,
            tokenizer_file: None,
            tokenizer_model: None,
            embedding_dimension: 0,
        }
    }
}

impl Endpoint {
    pub fn validate(&self) -> Result<()> {
        memory_core::validate_id(&self.resource_group)?;
        if !(500..=600_000).contains(&self.timeout_ms)
            || !(512..=2_000_000).contains(&self.context_limit)
            || self.max_output == 0
            || self.max_output >= self.context_limit
            || !(0.0..=2.0).contains(&self.temperature)
            || self.model.chars().count() > 160
            || self.embedding_dimension > 8192
        {
            return Err(Error::invalid("invalid provider limits or model settings"));
        }
        let local = if self.base_url.is_empty() {
            true
        } else {
            endpoint_is_local(&self.base_url)?
        };
        if self.mode == ProviderMode::Openai {
            if self.model.trim().is_empty() {
                return Err(Error::invalid(
                    "an OpenAI-compatible endpoint requires a model ID",
                ));
            }
            if self.base_url.is_empty() {
                return Err(Error::invalid(
                    "an OpenAI-compatible endpoint requires a base URL",
                ));
            }
            if !local && !self.allow_external {
                return Err(Error::new(
                    "external_authorization_required",
                    "explicitly authorize private data transfer to enable this external provider",
                ));
            }
        }
        if let Some(name) = self.key_env.as_deref()
            && (name.is_empty()
                || name.len() > 128
                || !name
                    .bytes()
                    .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_'))
        {
            return Err(Error::invalid("invalid provider credential reference"));
        }
        Ok(())
    }

    pub fn credential(&self) -> Result<Option<String>> {
        self.key_env
            .as_ref()
            .map(|name| {
                std::env::var(name)
                    .ok()
                    .filter(|value| !value.is_empty())
                    .ok_or_else(|| {
                        Error::new(
                            "credential_missing",
                            "the provider credential environment variable is missing",
                        )
                    })
            })
            .transpose()
    }

    pub fn counter(&self) -> Result<Arc<dyn TokenCounter>> {
        let Some(path) = self.tokenizer_file.as_ref() else {
            return Ok(Arc::new(ByteEstimate));
        };
        if self.tokenizer_model.as_deref() != Some(&self.model) || self.model.is_empty() {
            return Err(Error::invalid(
                "the tokenizer must explicitly match the configured model ID",
            ));
        }
        let file =
            fs::read(path).map_err(|_| Error::invalid("tokenizer file could not be read"))?;
        if file.len() > 100_000_000 {
            return Err(Error::invalid("tokenizer file exceeds 100 MB"));
        }
        let mut tokenizer =
            Tokenizer::from_bytes(&file).map_err(|_| Error::invalid("invalid tokenizer JSON"))?;
        tokenizer
            .with_truncation(None)
            .map_err(|_| Error::invalid("could not disable tokenizer truncation"))?;
        tokenizer.with_padding(None);
        Ok(Arc::new(FileTokenCounter {
            id: format!("{}:{}", self.model, sha256(&file)),
            tokenizer,
        }))
    }
}

struct FileTokenCounter {
    id: String,
    tokenizer: Tokenizer,
}

impl TokenCounter for FileTokenCounter {
    fn count(&self, text: &str) -> Result<usize> {
        self.tokenizer
            .encode(text, false)
            .map(|encoding| encoding.get_ids().len())
            .map_err(|_| {
                Error::new(
                    "tokenizer_error",
                    "configured tokenizer could not encode the request",
                )
            })
    }

    fn id(&self) -> &str {
        &self.id
    }

    fn exact(&self) -> bool {
        true
    }
}
