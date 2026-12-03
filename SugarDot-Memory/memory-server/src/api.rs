use crate::{
    AppState,
    config::{Runtime, SettingsUpdate, retain_key},
    semantic,
};
use axum::{
    Json, Router,
    extract::{FromRequest, Path, Query, Request, State},
    http::{HeaderMap, StatusCode},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use memory_core::{
    ContextRequest, DEFAULT_SCOPE, Error, MessageState, NewMessage, SearchRequest, Storage,
    SurfaceActor, SurfacePatch, build_context_with_recall, new_id, surface_stats, validate_id,
};
use memory_storage::{MemoryPatch, PortableExport, SourceCorrection, SurfaceAccess};
use serde::{Deserialize, de::DeserializeOwned};
use serde_json::{Value, json};
use std::{sync::Arc, time::Duration};

pub(crate) type ApiResult<T> = std::result::Result<T, ApiError>;
type Data = State<Arc<AppState>>;

pub(crate) struct ApiError(pub Error);

impl From<Error> for ApiError {
    fn from(error: Error) -> Self {
        Self(error)
    }
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        let Self(error) = self;
        let status = match error.code {
            "not_found" => StatusCode::NOT_FOUND,
            "conflict" | "archive_busy" => StatusCode::CONFLICT,
            "forbidden" | "external_authorization_required" => StatusCode::FORBIDDEN,
            "input_too_long" | "context_overflow" | "surface_capacity" | "source_over_budget"
            | "body_too_large" => StatusCode::PAYLOAD_TOO_LARGE,
            "database_busy" | "provider_not_configured" | "credential_missing" => {
                StatusCode::SERVICE_UNAVAILABLE
            }
            "storage_error" | "serialization_error" | "server_setup" | "invalid_stored_data" => {
                StatusCode::INTERNAL_SERVER_ERROR
            }
            _ => StatusCode::BAD_REQUEST,
        };
        let body = error_data(&error);
        (status, Json(body)).into_response()
    }
}

pub(crate) fn error_data(error: &Error) -> Value {
    json!({"code":error.code,"message":error.message,"retryable":error.retryable,"request_id":new_id()})
}

pub(crate) struct ApiJson<T>(pub T);

impl<T, S> FromRequest<S> for ApiJson<T>
where
    T: DeserializeOwned,
    S: Send + Sync,
{
    type Rejection = ApiError;

    async fn from_request(request: Request, state: &S) -> ApiResult<Self> {
        Json::<T>::from_request(request, state)
            .await
            .map(|Json(data)| Self(data))
            .map_err(|error| {
                let code = if error.status() == StatusCode::PAYLOAD_TOO_LARGE {
                    "body_too_large"
                } else {
                    "invalid_request"
                };
                Error::new(code, "request body does not match the JSON contract").into()
            })
    }
}

pub(crate) fn router() -> Router<Arc<AppState>> {
    Router::new()
        .route("/stats", get(stats))
        .route("/messages", get(list_messages).post(append_message))
        .route(
            "/messages/{id}",
            get(read_message)
                .patch(correct_message)
                .delete(delete_message),
        )
        .route("/messages/{id}/revisions", get(source_revisions))
        .route("/context/build", post(context))
        .route("/memory/search", post(search))
        .route("/memory/related", post(related))
        .route("/memory/timeline", post(timeline))
        .route("/memory/embeddings/index", post(index_embeddings))
        .route("/memories", get(memories))
        .route(
            "/memories/{id}",
            axum::routing::patch(patch_memory).delete(delete_memory),
        )
        .route("/library/nodes/{id}", get(node))
        .route("/library/nodes/{id}/children", get(children))
        .route("/library/nodes/{id}/source", get(sources))
        .route("/library/topics", get(topics))
        .route("/library/calendar", get(calendar))
        .route("/surface", get(surface).patch(patch_surface))
        .route("/surface/revisions", get(surface_revisions))
        .route("/surface/rollback", post(rollback))
        .route("/jobs/compact", post(compact))
        .route("/jobs", get(jobs))
        .route("/jobs/{id}/retry", post(retry))
        .route("/jobs/{id}/cancel", post(cancel))
        .route("/settings", get(settings).patch(update_settings))
        .route(
            "/settings/conversation",
            get(conversation_settings).patch(conversation),
        )
        .route("/export", post(export))
        .route("/import", post(import))
        .route("/backup", post(backup))
}

#[derive(Deserialize)]
#[serde(default, deny_unknown_fields)]
pub(crate) struct Location {
    pub scope_id: String,
    pub conversation_id: String,
    pub cursor: Option<String>,
    pub limit: usize,
    pub token_limit: usize,
    pub topic: Option<String>,
    pub mode: Option<String>,
}

impl Default for Location {
    fn default() -> Self {
        Self {
            scope_id: DEFAULT_SCOPE.to_owned(),
            conversation_id: "chat".to_owned(),
            cursor: None,
            limit: 40,
            token_limit: 8192,
            topic: None,
            mode: None,
        }
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Related {
    scope_id: String,
    id: String,
    #[serde(default = "limit")]
    limit: usize,
}

fn limit() -> usize {
    20
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Timeline {
    scope_id: String,
    from: i64,
    to: i64,
    #[serde(default)]
    cursor: Option<String>,
    #[serde(default = "limit")]
    limit: usize,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Rollback {
    expected_revision: u64,
    to_revision: u64,
    reason: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ConversationSetting {
    scope_id: String,
    conversation_id: String,
    allow_background: bool,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ImportBody {
    scope_id: String,
    bundle: PortableExport,
}

async fn stats(State(state): Data, Query(location): Query<Location>) -> ApiResult<Json<Value>> {
    let runtime = state.runtime.read().await.clone();
    let database = state.store.statistics(&location.scope_id)?;
    let archive = state
        .store
        .archive_stats(&location.scope_id, &location.conversation_id)?;
    let budget = runtime.settings.profile.recent();
    let (high, low) = runtime.settings.archive.marks(budget);
    let executable_bytes = std::env::current_exe()
        .ok()
        .and_then(|path| path.metadata().ok())
        .map(|metadata| metadata.len());
    let database_bytes = state
        .database
        .metadata()
        .map_or(0, |metadata| metadata.len());
    let wal_path = state.database.with_file_name(format!(
        "{}-wal",
        state
            .database
            .file_name()
            .unwrap_or_default()
            .to_string_lossy()
    ));
    let wal_bytes = wal_path.metadata().map_or(0, |metadata| metadata.len());
    Ok(Json(
        json!({"database":database,"database_bytes":database_bytes,"wal_bytes":wal_bytes,"executable_bytes":executable_bytes,
        "archive":archive, "window":{"budget":budget,"high":high,"low":low},
        "surface_budget":runtime.settings.profile.surface()}),
    ))
}

pub(crate) async fn append_message(
    State(state): Data,
    headers: HeaderMap,
    ApiJson(input): ApiJson<NewMessage>,
) -> ApiResult<Json<Value>> {
    let runtime = state.runtime.read().await.clone();
    if input.state == MessageState::Draft {
        return Err(Error::invalid("use the chat stream to create or update drafts").into());
    }
    let input = if let Some(key) = idempotency(&headers)? {
        let mut input = input;
        input.id = format!("req-{}", memory_core::sha256(format!("messages:{key}")));
        input
    } else {
        input
    };
    let message = state
        .store
        .append(&input, &*runtime.counter, state.clock.now_ms())?;
    Ok(Json(json!(message)))
}

async fn list_messages(
    State(state): Data,
    Query(location): Query<Location>,
) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.list_messages(
        &location.scope_id,
        &location.conversation_id,
        location.cursor.as_deref(),
        location.limit
    )?)))
}

async fn read_message(
    State(state): Data,
    Path(id): Path<String>,
    Query(location): Query<Location>,
) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.message(&location.scope_id, &id)?)))
}

async fn source_revisions(
    State(state): Data,
    Path(id): Path<String>,
    Query(location): Query<Location>,
) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.source_revisions(
        &location.scope_id,
        &id,
        location.cursor.as_deref(),
        location.limit
    )?)))
}

async fn correct_message(
    State(state): Data,
    Path(id): Path<String>,
    Query(location): Query<Location>,
    ApiJson(update): ApiJson<SourceCorrection>,
) -> ApiResult<Json<Value>> {
    let runtime = state.runtime.read().await.clone();
    Ok(Json(json!(state.store.correct_source(
        &location.scope_id,
        &id,
        &update,
        &*runtime.counter,
        state.clock.now_ms()
    )?)))
}

async fn delete_message(
    State(state): Data,
    Path(id): Path<String>,
    Query(location): Query<Location>,
) -> ApiResult<StatusCode> {
    state
        .store
        .delete_source(&location.scope_id, &id, state.clock.now_ms())?;
    Ok(StatusCode::NO_CONTENT)
}

pub(crate) async fn context(
    State(state): Data,
    ApiJson(request): ApiJson<ContextRequest>,
) -> ApiResult<Json<Value>> {
    let runtime = state.runtime.read().await.clone();
    if request.model_profile.context_limit > runtime.settings.chat.context_limit
        && runtime.settings.chat.mode == memory_providers::ProviderMode::Openai
    {
        return Err(Error::invalid("context profile exceeds the configured model capacity").into());
    }
    let hits = context_hits(&state, &runtime, &request).await?;
    let context = build_context_with_recall(&*state.store, &*runtime.counter, &request, &[], hits)?;
    state.store.record_trace(
        &request.scope_id,
        state.clock.now_ms(),
        &context.recall_trace,
    )?;
    Ok(Json(json!(context)))
}

pub(crate) async fn context_hits(
    state: &AppState,
    runtime: &Runtime,
    request: &ContextRequest,
) -> memory_core::Result<Option<Vec<memory_core::SearchHit>>> {
    if runtime.embedding.is_none()
        || request.limits.recall_items == 0
        || !state
            .store
            .background_allowed(&request.scope_id, &request.conversation_id)?
    {
        return Ok(None);
    }
    let input = match (&request.current_message_id, &request.current_input) {
        (None, Some(text)) => text.clone(),
        (Some(id), None) => {
            let message = state.store.message(&request.scope_id, id)?;
            if message.conversation_id != request.conversation_id
                || message.role != memory_core::Role::User
            {
                return Err(Error::invalid(
                    "current source is not a user message in the conversation",
                ));
            }
            message.content
        }
        _ => return Err(Error::invalid("provide exactly one current input")),
    };
    let request = memory_core::context_search_request(
        &request.scope_id,
        &input,
        request.limits.include_fiction,
    );
    Ok(Some(
        semantic::search(state, runtime, &request, Duration::from_millis(450)).await?,
    ))
}

async fn search(
    State(state): Data,
    ApiJson(request): ApiJson<SearchRequest>,
) -> ApiResult<Json<Value>> {
    let runtime = state.runtime.read().await.clone();
    let results = semantic::search(&state, &runtime, &request, Duration::from_secs(3)).await?;
    Ok(Json(json!({"items":results})))
}

async fn related(State(state): Data, ApiJson(request): ApiJson<Related>) -> ApiResult<Json<Value>> {
    Ok(Json(
        json!({"items":state.store.related(&request.scope_id,&request.id,request.limit)?}),
    ))
}

async fn timeline(
    State(state): Data,
    ApiJson(request): ApiJson<Timeline>,
) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.volumes_between(
        &request.scope_id,
        request.from,
        request.to,
        request.cursor.as_deref(),
        request.limit
    )?)))
}

async fn index_embeddings(
    State(state): Data,
    ApiJson(location): ApiJson<Location>,
) -> ApiResult<Json<Value>> {
    let runtime = state.runtime.read().await.clone();
    Ok(Json(
        json!({"indexed":semantic::index_batch(&state,&runtime,&location.scope_id,location.limit).await?}),
    ))
}

async fn memories(State(state): Data, Query(location): Query<Location>) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.memories(
        &location.scope_id,
        location.cursor.as_deref(),
        location.limit
    )?)))
}

async fn patch_memory(
    State(state): Data,
    Path(id): Path<String>,
    Query(location): Query<Location>,
    ApiJson(patch): ApiJson<MemoryPatch>,
) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.patch_memory(
        &location.scope_id,
        &id,
        &patch,
        state.clock.now_ms()
    )?)))
}

async fn delete_memory(
    State(state): Data,
    Path(id): Path<String>,
    Query(location): Query<Location>,
) -> ApiResult<StatusCode> {
    match location.mode.as_deref() {
        Some("mute") => {
            state.store.patch_memory(
                &location.scope_id,
                &id,
                &MemoryPatch {
                    content: None,
                    reality: None,
                    tags: None,
                    aliases: None,
                    pinned: None,
                    mute: Some(true),
                    new_source_ids: None,
                },
                state.clock.now_ms(),
            )?;
        }
        None | Some("forget") => state.store.forget_memory(&location.scope_id, &id)?,
        Some(_) => {
            return Err(Error::invalid("memory deletion mode must be mute or forget").into());
        }
    }
    Ok(StatusCode::NO_CONTENT)
}

async fn node(
    State(state): Data,
    Path(id): Path<String>,
    Query(location): Query<Location>,
) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.node(&location.scope_id, &id)?)))
}

async fn children(
    State(state): Data,
    Path(id): Path<String>,
    Query(location): Query<Location>,
) -> ApiResult<Json<Value>> {
    let parent = (id != "root").then_some(id.as_str());
    Ok(Json(json!(state.store.children(
        &location.scope_id,
        parent,
        location.topic.as_deref(),
        location.cursor.as_deref(),
        location.limit
    )?)))
}

async fn sources(
    State(state): Data,
    Path(id): Path<String>,
    Query(location): Query<Location>,
) -> ApiResult<Json<Value>> {
    let runtime = state.runtime.read().await.clone();
    Ok(Json(json!(state.store.artifact_sources(
        &location.scope_id,
        &id,
        location.cursor.as_deref(),
        location.limit,
        &*runtime.counter,
        location.token_limit.clamp(1, 1_048_576)
    )?)))
}

async fn topics(State(state): Data, Query(location): Query<Location>) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.topics(
        &location.scope_id,
        location.cursor.as_deref(),
        location.limit
    )?)))
}

async fn calendar(State(state): Data, Query(location): Query<Location>) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.calendar(
        &location.scope_id,
        location.cursor.as_deref(),
        location.limit
    )?)))
}

pub(crate) async fn surface(
    State(state): Data,
    Query(location): Query<Location>,
) -> ApiResult<Json<Value>> {
    let runtime = state.runtime.read().await.clone();
    let surface = state.store.surface(&location.scope_id)?;
    let stats = surface_stats(
        &surface,
        &*runtime.counter,
        runtime.settings.profile.surface(),
    )?;
    Ok(Json(json!({"surface":surface,"stats":stats})))
}

pub(crate) async fn patch_surface(
    State(state): Data,
    Query(location): Query<Location>,
    ApiJson(patch): ApiJson<SurfacePatch>,
) -> ApiResult<Json<Value>> {
    let runtime = state.runtime.read().await.clone();
    let surface =
        state
            .store
            .patch_surface(&location.scope_id, &patch, user_access(&state, &runtime))?;
    let stats = surface_stats(
        &surface,
        &*runtime.counter,
        runtime.settings.profile.surface(),
    )?;
    Ok(Json(json!({"surface":surface,"stats":stats})))
}

async fn surface_revisions(
    State(state): Data,
    Query(location): Query<Location>,
) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.surface_revisions(
        &location.scope_id,
        location.cursor.as_deref(),
        location.limit
    )?)))
}

async fn rollback(
    State(state): Data,
    Query(location): Query<Location>,
    ApiJson(request): ApiJson<Rollback>,
) -> ApiResult<Json<Value>> {
    let runtime = state.runtime.read().await.clone();
    let surface = state.store.rollback_notes(
        &location.scope_id,
        request.to_revision,
        &request.reason,
        request.expected_revision,
        user_access(&state, &runtime),
    )?;
    let stats = surface_stats(
        &surface,
        &*runtime.counter,
        runtime.settings.profile.surface(),
    )?;
    Ok(Json(json!({"surface":surface,"stats":stats})))
}

fn user_access<'a>(state: &AppState, runtime: &'a Runtime) -> SurfaceAccess<'a> {
    SurfaceAccess {
        actor: SurfaceActor::User,
        authorized_sources: None,
        counter: &*runtime.counter,
        cap: runtime.settings.profile.surface(),
        now: state.clock.now_ms(),
    }
}

async fn compact(
    State(state): Data,
    ApiJson(location): ApiJson<Location>,
) -> ApiResult<(StatusCode, Json<Value>)> {
    let runtime = state.runtime.read().await.clone();
    if runtime.memory.is_none() {
        return Err(Error::new(
            "provider_not_configured",
            "select a memory provider before starting a job",
        )
        .into());
    }
    let job = state.worker.consider(
        &runtime.plan,
        &location.scope_id,
        &location.conversation_id,
        true,
        true,
    )?;
    if let Some(job) = job {
        Ok((
            StatusCode::ACCEPTED,
            Json(json!({"job_id":job.id,"job":job})),
        ))
    } else {
        Err(Error::new(
            "nothing_to_archive",
            "no complete turns can be removed while retaining the protected window",
        )
        .into())
    }
}

async fn jobs(State(state): Data, Query(location): Query<Location>) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.jobs(
        &location.scope_id,
        location.cursor.as_deref(),
        location.limit
    )?)))
}

async fn retry(
    State(state): Data,
    Path(id): Path<String>,
    Query(location): Query<Location>,
) -> ApiResult<Json<Value>> {
    let runtime = state.runtime.read().await;
    if runtime.memory.is_none() {
        return Err(Error::new(
            "provider_not_configured",
            "select a memory provider before retrying",
        )
        .into());
    }
    Ok(Json(json!(state.store.retry_job(
        &location.scope_id,
        &id,
        state.clock.now_ms()
    )?)))
}

async fn cancel(
    State(state): Data,
    Path(id): Path<String>,
    Query(location): Query<Location>,
) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.cancel_job(
        &location.scope_id,
        &id,
        state.clock.now_ms()
    )?)))
}

async fn settings(State(state): Data) -> Json<Value> {
    let runtime = state.runtime.read().await;
    settings_body(&runtime)
}

async fn update_settings(
    State(state): Data,
    ApiJson(mut input): ApiJson<SettingsUpdate>,
) -> ApiResult<Json<Value>> {
    let _gate = state.settings_gate.lock().await;
    let previous = state.runtime.read().await.clone();
    retain_key(
        &mut input.write_credentials.chat,
        &previous.secrets.chat,
        &input.settings.chat,
        &previous.settings.chat,
    );
    retain_key(
        &mut input.write_credentials.memory,
        &previous.secrets.memory,
        &input.settings.memory,
        &previous.settings.memory,
    );
    retain_key(
        &mut input.write_credentials.embedding,
        &previous.secrets.embedding,
        &input.settings.embedding,
        &previous.settings.embedding,
    );
    let next = Runtime::new(
        input.settings,
        input.write_credentials,
        &state.resources,
        false,
    )?;
    state.store.set_settings("runtime", &next.settings)?;
    let response = settings_body(&next);
    *state.runtime.write().await = Arc::new(next);
    Ok(response)
}

fn settings_body(runtime: &Runtime) -> Json<Value> {
    Json(json!({"settings":runtime.settings,
        "providers":{"chat_ready":runtime.chat.is_some(),"memory_ready":runtime.memory.is_some(),"embedding_ready":runtime.embedding.is_some()},
        "rules":{"version":runtime.plan.rules.version,"hash":runtime.plan.rules.hash},
        "tokenizer":{"id":runtime.counter.id(),"exact_text_tokenizer":runtime.counter.exact()},"warnings":runtime.warnings}))
}

async fn conversation(
    State(state): Data,
    ApiJson(input): ApiJson<ConversationSetting>,
) -> ApiResult<StatusCode> {
    state.store.set_background_access(
        &input.scope_id,
        &input.conversation_id,
        input.allow_background,
        state.clock.now_ms(),
    )?;
    Ok(StatusCode::NO_CONTENT)
}

async fn conversation_settings(
    State(state): Data,
    Query(location): Query<Location>,
) -> ApiResult<Json<Value>> {
    let allowed = state
        .store
        .background_allowed(&location.scope_id, &location.conversation_id)?;
    Ok(Json(json!({"allow_background": allowed})))
}

async fn export(
    State(state): Data,
    ApiJson(location): ApiJson<Location>,
) -> ApiResult<Json<Value>> {
    Ok(Json(json!(state.store.export_scope(&location.scope_id)?)))
}

async fn import(State(state): Data, ApiJson(input): ApiJson<ImportBody>) -> ApiResult<StatusCode> {
    state
        .store
        .import_scope(&input.bundle, &input.scope_id, state.clock.now_ms())?;
    Ok(StatusCode::CREATED)
}

async fn backup(State(state): Data) -> ApiResult<Json<Value>> {
    let dir = state
        .database
        .parent()
        .ok_or_else(|| Error::new("server_setup", "database path has no parent"))?
        .join("backups");
    std::fs::create_dir_all(&dir).map_err(|_| {
        Error::new(
            "backup_destination",
            "could not create the backup directory",
        )
    })?;
    let destination = dir.join(format!("{}.sqlite3", new_id()));
    state.store.backup_to(&destination)?;
    Ok(Json(json!({"path":destination})))
}

pub(crate) fn idempotency(headers: &HeaderMap) -> ApiResult<Option<&str>> {
    headers
        .get("idempotency-key")
        .map(|key| {
            let key = key
                .to_str()
                .map_err(|_| Error::invalid("invalid idempotency key"))?;
            validate_id(key)?;
            Ok(key)
        })
        .transpose()
}
