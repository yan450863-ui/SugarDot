mod parts;
mod rules;

pub use rules::load_rules;

use memory_core::{
    ArchivePolicy, ChatMessage, Clock, CompactionOutput, ModelProfile, ModelProvider,
    ProviderError, ProviderResult, Result, Schedule, Storage, TokenCounter, plan_archive,
    validate_compaction,
};
use memory_storage::{Job, JobWork, ProviderMeasurement, RulesSnapshot, SqliteStore};
use serde_json::Value;
use std::{
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    },
    time::{Duration, Instant},
};
use tokio::sync::{OwnedSemaphorePermit, Semaphore};

#[derive(Default)]
pub struct ForegroundActivity(AtomicUsize);

impl ForegroundActivity {
    pub fn enter(self: &Arc<Self>) -> ForegroundLease {
        self.0.fetch_add(1, Ordering::AcqRel);
        ForegroundLease(Arc::clone(self))
    }

    fn busy(&self) -> bool {
        self.0.load(Ordering::Acquire) > 0
    }
}

pub struct ForegroundLease(Arc<ForegroundActivity>);

impl Drop for ForegroundLease {
    fn drop(&mut self) {
        self.0.0.fetch_sub(1, Ordering::AcqRel);
    }
}

#[derive(Clone)]
pub struct ArchiveModel {
    pub provider: Arc<dyn ModelProvider>,
    pub counter: Arc<dyn TokenCounter>,
    pub context_limit: usize,
    pub max_output: usize,
    pub resource: Arc<Semaphore>,
}

#[derive(Clone)]
pub struct PlanSettings {
    pub policy: ArchivePolicy,
    pub profile: ModelProfile,
    pub counter: Arc<dyn TokenCounter>,
    pub rules: RulesSnapshot,
}

pub struct Worker {
    pub store: Arc<SqliteStore>,
    pub clock: Arc<dyn Clock>,
    pub foreground: Arc<ForegroundActivity>,
}

impl Worker {
    pub fn consider(
        &self,
        settings: &PlanSettings,
        scope: &str,
        conversation: &str,
        model_enabled: bool,
        force: bool,
    ) -> Result<Option<Job>> {
        let budget = settings.profile.recent();
        self.store
            .recount_conversation(scope, conversation, &*settings.counter)?;
        let stats = self.store.archive_stats(scope, conversation)?;
        let (high, _) = settings.policy.marks(budget);
        if !force && stats.active_tokens < high && stats.pending_messages == 0 {
            return Ok(None);
        }
        let turns = self.store.unarchived_turns(scope, conversation)?;
        let Some(plan) = plan_archive(&turns, budget, settings.policy, &*settings.counter, force)?
        else {
            return Ok(None);
        };
        let enabled = model_enabled
            && self.store.background_allowed(scope, conversation)?
            && settings.policy.schedule != Schedule::ArchiveOnly;
        let job = if enabled {
            match self.store.enqueue(
                scope,
                conversation,
                &plan,
                &settings.rules,
                self.clock.now_ms(),
            ) {
                Ok(job) => Some(job),
                Err(error) if error.code == "archive_busy" && !force => None,
                Err(error) => return Err(error),
            }
        } else {
            None
        };
        if plan.before_tokens > budget
            && job
                .as_ref()
                .is_none_or(|job| matches!(job.state.as_str(), "failed" | "cancelled"))
        {
            self.store.mark_pending(scope, &plan)?;
        }
        Ok(job)
    }

    pub async fn tick(&self, settings: &PlanSettings, model: Option<&ArchiveModel>) -> Result<()> {
        let now = self.clock.now_ms();
        for (scope, conversation, turns, latest) in self.store.archive_candidates(256)? {
            let scheduled = match settings.policy.schedule {
                Schedule::Realtime => true,
                Schedule::EveryN => turns.is_multiple_of(settings.policy.every_turns),
                Schedule::Idle => {
                    now.saturating_sub(latest) >= 1000 * settings.policy.idle_seconds as i64
                }
                Schedule::Manual | Schedule::ArchiveOnly => false,
            };
            self.consider(
                settings,
                &scope,
                &conversation,
                model.is_some() && scheduled,
                false,
            )?;
        }
        if self.foreground.busy() {
            return Ok(());
        }
        let Some(model) = model else {
            return Ok(());
        };
        let Some(work) = self.store.claim_job(self.clock.now_ms())? else {
            return Ok(());
        };
        if let Err(error) = self.perform(settings.policy, model, &work).await {
            let now = self.clock.now_ms();
            let retry =
                (error.retryable && work.job.attempts <= settings.policy.retry_limit).then(|| {
                    let backoff = Duration::from_secs(2u64.pow(work.job.attempts.min(20)));
                    let delay = error
                        .retry_after
                        .map_or(backoff, |required| required.max(backoff));
                    now.saturating_add(i64::try_from(delay.as_millis()).unwrap_or(i64::MAX))
                });
            self.store.fail_job(&work.job, error.code, retry, now)?;
            if retry.is_none() {
                let _ = self.consider(
                    settings,
                    &work.job.scope_id,
                    &work.job.conversation_id,
                    false,
                    false,
                );
            }
        }
        Ok(())
    }

    async fn perform(
        &self,
        policy: ArchivePolicy,
        model: &ArchiveModel,
        work: &JobWork,
    ) -> ProviderResult<()> {
        let job = &work.job;
        let schema: Value = serde_json::from_str(&work.rules.schema)
            .map_err(|_| ProviderError::new("invalid_rules", "archive schema is invalid", false))?;
        let validator = jsonschema::validator_for(&schema).map_err(|_| {
            ProviderError::new(
                "invalid_rules",
                "archive schema could not be compiled",
                false,
            )
        })?;
        let compressed_schema = schema.to_string();
        let instruction = format!("{}\nJSON Schema: {compressed_schema}", work.rules.prompt);
        let prior_parts = self.store.job_parts(&job.scope_id, &job.id)?;
        if prior_parts.is_empty() {
            let overhead = model.counter.count(&instruction)?.saturating_add(512);
            let part_budget = model
                .context_limit
                .saturating_sub(model.max_output)
                .saturating_sub(overhead)
                .saturating_sub(model.context_limit / 20)
                .min(policy.part_tokens);
            let parts = parts::partition(
                &work.sources,
                part_budget,
                policy.overlap_tokens.min(part_budget / 4),
                &*model.counter,
            )?;
            self.store.save_parts(job, &parts)?;
        }
        for part in self.store.job_parts(&job.scope_id, &job.id)? {
            if part.state == "validated" {
                continue;
            }
            if part.state == "staged"
                && let Some(output) = part.output.as_deref()
            {
                if validate_output(&validator, &part.input, output).is_ok() {
                    self.store
                        .record_part(job, part.ordinal, "validated", output)?;
                    continue;
                }
                self.store
                    .record_part(job, part.ordinal, "quarantined", output)?;
            }
            let payload = serde_json::to_string(&part.input).map_err(|_| {
                ProviderError::new(
                    "serialization_error",
                    "archive part could not be serialized",
                    false,
                )
            })?;
            let messages = [
                ChatMessage::text("system", &instruction),
                ChatMessage::text("user", payload),
            ];
            let _permit = self.wait_for_resource(job, &model.resource).await?;
            let begin = Instant::now();
            let completion = tokio::select! {
                response = model.provider.complete(&messages,model.max_output) => response,
                error = self.wait_until_cancelled(job) => Err(error),
            };
            let usage = completion
                .as_ref()
                .ok()
                .and_then(|completion| completion.usage)
                .unwrap_or_default();
            self.store.record_usage(
                "memory",
                &ProviderMeasurement {
                    failed: completion.is_err(),
                    input_tokens: usage.prompt_tokens,
                    output_tokens: usage.completion_tokens,
                    estimated_input: completion
                        .as_ref()
                        .ok()
                        .map_or(0, |result| result.estimated_input),
                    elapsed_ms: begin.elapsed().as_millis() as u64,
                },
            )?;
            let content = completion?.content;
            self.store
                .record_part(job, part.ordinal, "staged", &content)?;
            if let Err(error) = validate_output(&validator, &part.input, &content) {
                self.store
                    .record_part(job, part.ordinal, "quarantined", &content)?;
                return Err(error);
            }
            self.store
                .record_part(job, part.ordinal, "validated", &content)?;
        }
        self.store
            .archive_transition(job, "running", "staged", self.clock.now_ms())?;
        self.store
            .archive_transition(job, "staged", "validated", self.clock.now_ms())?;
        self.store.commit_archive(job, self.clock.now_ms())?;
        Ok(())
    }

    async fn wait_for_resource(
        &self,
        job: &Job,
        resource: &Arc<Semaphore>,
    ) -> ProviderResult<OwnedSemaphorePermit> {
        loop {
            self.verify_job(job)?;
            if !self.foreground.busy()
                && let Ok(permit) = Arc::clone(resource).try_acquire_owned()
            {
                return Ok(permit);
            }
            tokio::time::sleep(Duration::from_millis(100)).await;
        }
    }

    fn verify_job(&self, job: &Job) -> ProviderResult<()> {
        let current = self.store.job(&job.scope_id, &job.id)?;
        if current.state != "running" || current.attempts != job.attempts {
            return Err(ProviderError::new(
                "job_cancelled",
                "archive job is no longer active",
                false,
            ));
        }
        if !self
            .store
            .background_allowed(&job.scope_id, &job.conversation_id)?
        {
            return Err(ProviderError::new(
                "background_excluded",
                "this conversation is excluded from model processing",
                false,
            ));
        }
        Ok(())
    }

    async fn wait_until_cancelled(&self, job: &Job) -> ProviderError {
        loop {
            tokio::time::sleep(Duration::from_millis(150)).await;
            if let Err(error) = self.verify_job(job) {
                return error;
            }
        }
    }
}

fn validate_output(
    validator: &jsonschema::Validator,
    part: &memory_core::ArchivePart,
    text: &str,
) -> ProviderResult<()> {
    let parsing_error = || {
        ProviderError::new(
            "invalid_compaction",
            "archive model output does not match the schema",
            true,
        )
    };
    let value: Value = serde_json::from_str(text).map_err(|_| parsing_error())?;
    if !validator.is_valid(&value) {
        return Err(parsing_error());
    }
    let output: CompactionOutput = serde_json::from_value(value).map_err(|_| parsing_error())?;
    validate_compaction(&output, part)
        .map_err(|error| ProviderError::new(error.code, error.message, true))
}
