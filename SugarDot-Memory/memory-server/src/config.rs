use memory_core::{
    ArchivePolicy, EmbeddingProvider, Error, ModelProfile, ModelProvider, Result, TokenCounter,
};
use memory_providers::{Endpoint, MockProvider, OpenAiEmbedding, OpenAiModel, ProviderMode};
use memory_worker::{ArchiveModel, PlanSettings, load_rules};
use serde::{Deserialize, Serialize};
use std::{
    collections::HashMap,
    path::PathBuf,
    sync::{Arc, Mutex},
};
use tokio::sync::Semaphore;

#[derive(Clone, Serialize, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct Settings {
    pub profile: ModelProfile,
    pub archive: ArchivePolicy,
    pub chat: Endpoint,
    pub memory: Endpoint,
    pub embedding: Endpoint,
    pub rules_dir: Option<PathBuf>,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            profile: ModelProfile::default(),
            archive: ArchivePolicy::default(),
            chat: Endpoint {
                mode: ProviderMode::Mock,
                ..Endpoint::default()
            },
            memory: Endpoint::default(),
            embedding: Endpoint::default(),
            rules_dir: None,
        }
    }
}

#[derive(Default, Clone, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct Secrets {
    pub chat: Option<String>,
    pub memory: Option<String>,
    pub embedding: Option<String>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SettingsUpdate {
    pub settings: Settings,
    #[serde(default)]
    pub write_credentials: Secrets,
}

#[derive(Default)]
pub(crate) struct Resources(Mutex<HashMap<String, Arc<Semaphore>>>);

impl Resources {
    pub fn group(&self, config: &Endpoint) -> Result<Arc<Semaphore>> {
        let mut groups = self
            .0
            .lock()
            .map_err(|_| Error::new("resource_unavailable", "provider resources unavailable"))?;
        Ok(Arc::clone(
            groups
                .entry(config.resource_group.clone())
                .or_insert_with(|| Arc::new(Semaphore::new(1))),
        ))
    }
}

pub(crate) struct Runtime {
    pub settings: Settings,
    pub plan: PlanSettings,
    pub chat: Option<Arc<dyn ModelProvider>>,
    pub memory: Option<ArchiveModel>,
    pub embedding: Option<Arc<dyn EmbeddingProvider>>,
    pub counter: Arc<dyn TokenCounter>,
    pub chat_resource: Arc<Semaphore>,
    pub warnings: Vec<&'static str>,
    pub secrets: Secrets,
}

impl Runtime {
    pub fn new(
        settings: Settings,
        secrets: Secrets,
        resources: &Resources,
        reopening: bool,
    ) -> Result<Self> {
        settings.profile.validate()?;
        settings.archive.validate()?;
        settings.chat.validate()?;
        settings.memory.validate()?;
        settings.embedding.validate()?;
        if settings.chat.mode == ProviderMode::Openai
            && settings.profile.context_limit > settings.chat.context_limit
        {
            return Err(Error::invalid(
                "the context profile exceeds the chat provider capacity",
            ));
        }
        let mut warnings = Vec::new();
        let counter = load_counter(&settings.chat, reopening, &mut warnings)?;
        let chat = load_model(
            &settings.chat,
            &counter,
            secrets.chat.clone(),
            reopening,
            &mut warnings,
        )?;
        let memory_counter = load_counter(&settings.memory, reopening, &mut warnings)?;
        let memory = load_model(
            &settings.memory,
            &memory_counter,
            secrets.memory.clone(),
            reopening,
            &mut warnings,
        )?
        .map(|provider| -> Result<ArchiveModel> {
            Ok(ArchiveModel {
                provider,
                counter: memory_counter,
                resource: resources.group(&settings.memory)?,
                context_limit: settings.memory.context_limit,
                max_output: settings.memory.max_output,
            })
        })
        .transpose()?;
        let embedding = match settings.embedding.mode {
            ProviderMode::Disabled => None,
            ProviderMode::Mock => {
                return Err(Error::invalid(
                    "embedding mode requires an OpenAI-compatible endpoint",
                ));
            }
            ProviderMode::Openai => match key(&settings.embedding, secrets.embedding.clone()) {
                Ok(key) => Some(
                    Arc::new(OpenAiEmbedding::new(settings.embedding.clone(), key)?)
                        as Arc<dyn EmbeddingProvider>,
                ),
                Err(error) if reopening && error.code == "credential_missing" => {
                    warnings.push("embedding_credential_missing");
                    None
                }
                Err(error) => return Err(error),
            },
        };
        let chat_resource = resources.group(&settings.chat)?;
        let rules = load_rules(settings.rules_dir.as_deref())?;
        let plan = PlanSettings {
            policy: settings.archive,
            profile: settings.profile,
            counter: Arc::clone(&counter),
            rules,
        };
        Ok(Self {
            settings,
            plan,
            chat,
            memory,
            embedding,
            counter,
            chat_resource,
            warnings,
            secrets,
        })
    }
}

fn load_counter(
    config: &Endpoint,
    reopening: bool,
    warnings: &mut Vec<&'static str>,
) -> Result<Arc<dyn TokenCounter>> {
    match config.counter() {
        Ok(counter) => Ok(counter),
        Err(_) if reopening => {
            warnings.push("tokenizer_unavailable_using_estimate");
            Ok(Arc::new(memory_core::ByteEstimate))
        }
        Err(error) => Err(error),
    }
}

fn load_model(
    config: &Endpoint,
    counter: &Arc<dyn TokenCounter>,
    secret: Option<String>,
    reopening: bool,
    warnings: &mut Vec<&'static str>,
) -> Result<Option<Arc<dyn ModelProvider>>> {
    match config.mode {
        ProviderMode::Disabled => Ok(None),
        ProviderMode::Mock => Ok(Some(Arc::new(MockProvider))),
        ProviderMode::Openai => match key(config, secret) {
            Ok(key) => Ok(Some(Arc::new(OpenAiModel::new(
                config.clone(),
                Arc::clone(counter),
                key,
            )?))),
            Err(error) if reopening && error.code == "credential_missing" => {
                warnings.push("model_credential_missing");
                Ok(None)
            }
            Err(error) => Err(error),
        },
    }
}

fn key(config: &Endpoint, secret: Option<String>) -> Result<Option<String>> {
    match secret {
        Some(value) if !value.is_empty() => Ok(Some(value)),
        _ => config.credential(),
    }
}

pub(crate) fn retain_key(
    replacement: &mut Option<String>,
    existing: &Option<String>,
    next: &Endpoint,
    before: &Endpoint,
) {
    if replacement.is_none()
        && next.base_url == before.base_url
        && next.key_env == before.key_env
        && next.mode == before.mode
    {
        replacement.clone_from(existing);
    }
}
