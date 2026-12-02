use crate::{
    AppState,
    api::{ApiJson, ApiResult, context_hits, error_data, idempotency},
    config::Runtime,
};
use axum::{
    extract::State,
    http::HeaderMap,
    response::sse::{Event, KeepAlive, Sse},
};
use futures_util::{Stream, StreamExt};
use memory_core::{
    BuiltContext, ChatMessage, ContentKind, ContextLimits, ContextRequest, Error, Filters, Message,
    MessageState, NewMessage, ProviderEvent, Result, Role, SearchRequest, Storage, SurfaceActor,
    SurfacePatch, Usage, build_context_with_recall, new_id,
};
use memory_providers::ProviderMode;
use memory_storage::{ProviderMeasurement, SqliteStore, SurfaceAccess};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, HashSet},
    convert::Infallible,
    sync::Arc,
    time::{Duration, Instant},
};
use tokio::sync::mpsc;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct ChatRequest {
    scope_id: String,
    conversation_id: String,
    input: String,
    #[serde(default)]
    incognito: bool,
    #[serde(default)]
    include_fiction: bool,
    #[serde(default)]
    kind: ContentKind,
}

pub(crate) async fn stream(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    ApiJson(input): ApiJson<ChatRequest>,
) -> ApiResult<Sse<impl Stream<Item = std::result::Result<Event, Infallible>>>> {
    let runtime = state.runtime.read().await.clone();
    if runtime.chat.is_none() {
        return Err(Error::new(
            "provider_not_configured",
            "select a chat model before sending",
        )
        .into());
    }
    let activity = state.worker.foreground.enter();
    let request_id = idempotency(&headers)?.map_or_else(new_id, |key| {
        format!("chat-{}", memory_core::sha256(format!("chat:{key}")))
    });
    let mut request = ContextRequest {
        scope_id: input.scope_id.clone(),
        conversation_id: input.conversation_id.clone(),
        current_message_id: None,
        current_input: Some(input.input.clone()),
        model_profile: runtime.settings.profile,
        limits: ContextLimits {
            include_fiction: input.include_fiction,
            recall_items: if input.incognito { 0 } else { 8 },
            ..Default::default()
        },
    };
    let tools = if runtime.settings.chat.tools && !input.incognito {
        definitions()
    } else {
        Vec::new()
    };
    let context = if input.incognito {
        let scratch = SqliteStore::in_memory()?;
        build_context_with_recall(&scratch, &*runtime.counter, &request, &tools, None)?
    } else {
        let hits = context_hits(&state, &runtime, &request).await?;
        build_context_with_recall(&*state.store, &*runtime.counter, &request, &tools, hits)?
    };
    let stored = if input.incognito {
        None
    } else {
        let now = state.clock.now_ms();
        let message = NewMessage {
            id: request_id,
            scope_id: input.scope_id,
            conversation_id: input.conversation_id,
            turn_id: new_id(),
            role: Role::User,
            kind: input.kind,
            content: input.input,
            state: MessageState::Complete,
            complete_turn: false,
            created_at: None,
        };
        let (user, draft) = state.store.start_stream(&message, &*runtime.counter, now)?;
        request.current_input = None;
        request.current_message_id = Some(user.id);
        Some(draft)
    };
    let (sender, mut receiver) = mpsc::channel::<Event>(48);
    tokio::spawn(async move {
        let _activity = activity;
        let mut task = ChatTask {
            state,
            runtime,
            request,
            context,
            tools,
            draft: stored,
            sender,
            reply: String::new(),
            patches: Vec::new(),
            usage: Usage::default(),
            last_flush: Instant::now(),
        };
        task.run().await;
    });
    let events = async_stream::stream! {
        while let Some(event) = receiver.recv().await {
            yield Ok(event);
        }
    };
    Ok(Sse::new(events).keep_alive(KeepAlive::new().interval(Duration::from_secs(10))))
}

struct ChatTask {
    state: Arc<AppState>,
    runtime: Arc<Runtime>,
    request: ContextRequest,
    context: BuiltContext,
    tools: Vec<Value>,
    draft: Option<Message>,
    sender: mpsc::Sender<Event>,
    reply: String,
    patches: Vec<SurfacePatch>,
    usage: Usage,
    last_flush: Instant,
}

impl ChatTask {
    async fn run(&mut self) {
        let start = Instant::now();
        let estimate = self.context.token_breakdown.serialized_input;
        let outcome = match self.send("context",json!({
            "context":self.context,"mode":self.runtime.settings.chat.mode,"assistant_id":self.draft.as_ref().map(|draft| &draft.id),
        })).await {
            true => self.generate().await,
            false => Err(cancelled()),
        };
        let outcome = match outcome {
            Ok(()) if self.reply.trim().is_empty() => Err(Error::new(
                "provider_empty",
                "provider returned no displayable reply",
            )),
            other => other,
        };
        if let Some(draft) = &self.draft {
            let state = if outcome.is_ok() {
                MessageState::Complete
            } else {
                MessageState::Interrupted
            };
            let persisted = self.state.store.update_stream(
                &draft.scope_id,
                &draft.id,
                &self.reply,
                state,
                &*self.runtime.counter,
            );
            let _ = self.state.store.record_trace(
                &self.request.scope_id,
                self.state.clock.now_ms(),
                &self.context.recall_trace,
            );
            let _ = self.state.store.record_usage(
                "chat",
                &ProviderMeasurement {
                    failed: outcome.is_err(),
                    input_tokens: self.usage.prompt_tokens,
                    output_tokens: self.usage.completion_tokens,
                    estimated_input: estimate,
                    elapsed_ms: start.elapsed().as_millis() as u64,
                },
            );
            if let Err(error) = persisted {
                self.send("error", error_data(&error)).await;
                return;
            }
        }
        if let Err(error) = outcome {
            if error.code != "client_cancelled" {
                self.send("error", error_data(&error)).await;
            }
            return;
        }
        self.apply_patches().await;
        self.send("done",json!({"assistant_id":self.draft.as_ref().map(|draft| &draft.id),
            "usage":self.usage,"incognito":self.draft.is_none(),"mock":self.runtime.settings.chat.mode == ProviderMode::Mock})).await;
    }

    async fn generate(&mut self) -> Result<()> {
        let resource = self.runtime.chat_resource.clone();
        let _permit = tokio::select! {
            permit = resource.acquire_owned() => permit.map_err(|_| Error::new("provider_unavailable","model resource is unavailable"))?,
            _ = self.sender.closed() => return Err(cancelled()),
        };
        let provider =
            self.runtime.chat.clone().ok_or_else(|| {
                Error::new("provider_not_configured", "chat model is unavailable")
            })?;
        let mut conversation = self.context.messages.clone();
        let mut retried = 0;
        let mut tool_cycles = 0;
        let output = self
            .context
            .token_breakdown
            .output
            .min(self.runtime.settings.chat.max_output);
        loop {
            let started = tokio::select! {
                response = provider.chat(&conversation,&self.tools,output) => response,
                _ = self.sender.closed() => return Err(cancelled()),
            };
            let mut upstream = match started {
                Ok(upstream) => upstream,
                Err(error)
                    if error.code == "context_overflow"
                        && self.reply.is_empty()
                        && tool_cycles == 0
                        && retried < 2 =>
                {
                    retried += 1;
                    self.request.limits.recall_items = 0;
                    self.request.limits.max_recent_tokens =
                        Some(self.request.model_profile.recent() / (1 << retried));
                    self.context = if self.draft.is_some() {
                        build_context_with_recall(
                            &*self.state.store,
                            &*self.runtime.counter,
                            &self.request,
                            &self.tools,
                            None,
                        )?
                    } else {
                        let local = SqliteStore::in_memory()?;
                        build_context_with_recall(
                            &local,
                            &*self.runtime.counter,
                            &self.request,
                            &self.tools,
                            None,
                        )?
                    };
                    if !self
                        .send(
                            "context",
                            json!({"context":self.context,"provider_retry":retried}),
                        )
                        .await
                    {
                        return Err(cancelled());
                    }
                    conversation.clone_from(&self.context.messages);
                    continue;
                }
                Err(error) => return Err(error.into()),
            };
            let mut calls: BTreeMap<usize, ToolCall> = BTreeMap::new();
            let mut text = String::new();
            let mut ended = false;
            loop {
                let event = tokio::select! {
                    event = upstream.next() => event,
                    _ = self.sender.closed() => return Err(cancelled()),
                };
                let Some(event) = event else {
                    break;
                };
                match event? {
                    ProviderEvent::Text(delta) => {
                        if self.reply.len().saturating_add(delta.len())
                            > memory_core::MAX_CONTENT_BYTES
                        {
                            return Err(Error::new(
                                "provider_output_too_large",
                                "provider reply exceeds the local size limit",
                            ));
                        }
                        self.reply.push_str(&delta);
                        text.push_str(&delta);
                        self.flush()?;
                        if !self.send("delta", json!({"text":delta})).await {
                            return Err(cancelled());
                        }
                    }
                    ProviderEvent::ToolDelta {
                        index,
                        id,
                        name,
                        arguments,
                    } => {
                        let call = calls.entry(index).or_default();
                        call.id.push_str(&id);
                        call.name.push_str(&name);
                        call.arguments.push_str(&arguments);
                        if call.arguments.len() > 65_536
                            || call.id.len() > 128
                            || call.name.len() > 128
                        {
                            return Err(Error::invalid("provider tool call exceeds limits"));
                        }
                    }
                    ProviderEvent::Usage(value) => {
                        self.usage.prompt_tokens =
                            self.usage.prompt_tokens.saturating_add(value.prompt_tokens);
                        self.usage.completion_tokens = self
                            .usage
                            .completion_tokens
                            .saturating_add(value.completion_tokens);
                        if !self.send("usage", json!(self.usage)).await {
                            return Err(cancelled());
                        }
                    }
                    ProviderEvent::Done => {
                        ended = true;
                        break;
                    }
                }
            }
            if !ended {
                return Err(Error::new(
                    "provider_stream",
                    "provider did not complete the stream",
                ));
            }
            if calls.is_empty() {
                return Ok(());
            }
            if self.tools.is_empty() {
                return Err(Error::new(
                    "forbidden",
                    "this stream does not allow tool calls",
                ));
            }
            tool_cycles += 1;
            if tool_cycles > 3 {
                return Err(Error::new(
                    "tool_limit",
                    "the foreground tool loop limit was reached",
                ));
            }
            let calls: Vec<_> = calls.into_values().collect();
            let definitions: Vec<_> = calls.iter().map(|call| json!({
                "id":call.id,"type":"function","function":{"name":call.name,"arguments":call.arguments}
            })).collect();
            conversation.push(ChatMessage {
                role: "assistant".to_owned(),
                content: (!text.is_empty()).then_some(text),
                tool_calls: Some(json!(definitions)),
                tool_call_id: None,
            });
            for call in calls {
                let result = match self.tool(&call) {
                    Ok(value) => value,
                    Err(error) => error_data(&error),
                };
                conversation.push(ChatMessage {
                    role: "tool".to_owned(),
                    content: Some(result.to_string()),
                    tool_calls: None,
                    tool_call_id: Some(call.id),
                });
            }
        }
    }

    fn tool(&mut self, call: &ToolCall) -> Result<Value> {
        let args: Value = serde_json::from_str(&call.arguments)
            .map_err(|_| Error::invalid("tool arguments must be JSON"))?;
        let scope = &self.request.scope_id;
        let id = || {
            args["id"]
                .as_str()
                .ok_or_else(|| Error::invalid("a source or node ID is required"))
        };
        match call.name.as_str() {
            "memory_search" => {
                let request = SearchRequest {
                    scope_id: scope.clone(),
                    query: args["query"].as_str().unwrap_or_default().to_owned(),
                    limit: 4,
                    depth: 3,
                    filters: Filters {
                        include_fiction: self.request.limits.include_fiction,
                        ..Default::default()
                    },
                };
                Ok(json!(self.state.store.search(&request)?))
            }
            "memory_expand" => Ok(json!(self.state.store.children(
                scope,
                Some(id()?),
                None,
                args["cursor"].as_str(),
                4
            )?)),
            "memory_read" => {
                let id = id()?;
                let budget = self
                    .request
                    .model_profile
                    .tokens(self.request.model_profile.budget.tool)
                    / 2;
                if let Ok(source) = self.state.store.message(scope, id) {
                    if source.reality().fictional() && !self.request.limits.include_fiction {
                        return Err(Error::new(
                            "forbidden",
                            "fictional source requires explicit recall authorization",
                        ));
                    }
                    if self.runtime.counter.count(&source.content)? > budget {
                        return Err(Error::new(
                            "source_over_budget",
                            "source exceeds the tool read budget",
                        ));
                    }
                    return Ok(json!(source));
                }
                if !self.request.limits.include_fiction
                    && self
                        .state
                        .store
                        .node(scope, id)
                        .is_ok_and(|node| node.reality.fictional())
                {
                    return Err(Error::new(
                        "forbidden",
                        "fictional source requires explicit recall authorization",
                    ));
                }
                let mut page = self.state.store.artifact_sources(
                    scope,
                    id,
                    args["cursor"].as_str(),
                    2,
                    &*self.runtime.counter,
                    budget,
                )?;
                if !self.request.limits.include_fiction {
                    page.items.retain(|source| !source.reality().fictional());
                }
                Ok(json!(page))
            }
            "memory_related" => {
                let mut hits = self.state.store.related(scope, id()?, 4)?;
                if !self.request.limits.include_fiction {
                    hits.retain(|hit| !hit.reality.fictional());
                }
                Ok(json!(hits))
            }
            "memory_timeline" => {
                let mut page = self.state.store.volumes_between(
                    scope,
                    args["from"].as_i64().unwrap_or(0),
                    args["to"].as_i64().unwrap_or(i64::MAX),
                    args["cursor"].as_str(),
                    4,
                )?;
                if !self.request.limits.include_fiction {
                    page.items.retain(|node| !node.reality.fictional());
                }
                Ok(json!(page))
            }
            "surface_patch" => {
                if !self.state.store.surface(scope)?.auto_edit {
                    return Err(Error::new("forbidden", "autonomous notes are disabled"));
                }
                if !self.patches.is_empty() {
                    return Err(Error::conflict("one surface patch is allowed per reply"));
                }
                let patch: SurfacePatch = serde_json::from_value(args)
                    .map_err(|_| Error::invalid("invalid surface patch"))?;
                self.patches.push(patch);
                Ok(json!({"pending":true,"stage":"after_successful_reply"}))
            }
            _ => Err(Error::new(
                "forbidden",
                "this tool is not available to the foreground model",
            )),
        }
    }

    async fn apply_patches(&mut self) {
        let Some(draft) = &self.draft else {
            return;
        };
        let ids: HashSet<_> = self
            .request
            .current_message_id
            .iter()
            .cloned()
            .chain(std::iter::once(draft.id.clone()))
            .collect();
        for patch in std::mem::take(&mut self.patches) {
            let result = self
                .state
                .store
                .patch_surface(
                    &draft.scope_id,
                    &patch,
                    SurfaceAccess {
                        actor: SurfaceActor::Foreground,
                        authorized_sources: Some(&ids),
                        counter: &*self.runtime.counter,
                        cap: self.request.model_profile.surface(),
                        now: self.state.clock.now_ms(),
                    },
                )
                .map(|result| json!({"revision":result.revision}))
                .unwrap_or_else(|error| error_data(&error));
            self.send("surface", result).await;
        }
    }

    fn flush(&mut self) -> Result<()> {
        if self.last_flush.elapsed() >= Duration::from_millis(175)
            && let Some(draft) = &self.draft
        {
            self.state.store.update_stream(
                &draft.scope_id,
                &draft.id,
                &self.reply,
                MessageState::Draft,
                &*self.runtime.counter,
            )?;
            self.last_flush = Instant::now();
        }
        Ok(())
    }

    async fn send(&self, name: &'static str, payload: Value) -> bool {
        self.sender
            .send(Event::default().event(name).data(payload.to_string()))
            .await
            .is_ok()
    }
}

#[derive(Default)]
struct ToolCall {
    id: String,
    name: String,
    arguments: String,
}

fn cancelled() -> Error {
    Error::new("client_cancelled", "the client stopped streaming")
}

fn definitions() -> Vec<Value> {
    [
        ("memory_search","Search scope memory by text",json!({"query":{"type":"string"}}),vec!["query"]),
        ("memory_expand","Expand a library volume or chapter",json!({"id":{"type":"string"},"cursor":{"type":"string"}}),vec!["id"]),
        ("memory_read","Read paginated source data",json!({"id":{"type":"string"},"cursor":{"type":"string"}}),vec!["id"]),
        ("memory_related","Read explicitly related memory",json!({"id":{"type":"string"}}),vec!["id"]),
        ("memory_timeline","List volumes by Unix milliseconds",json!({"from":{"type":"integer"},"to":{"type":"integer"}}),vec!["from","to"]),
        ("surface_patch","Propose a persona note patch after the reply",json!({
            "expected_revision":{"type":"integer"},"reason":{"type":"string"},"operations":{"type":"array","items":{"type":"object"}}
        }),vec!["expected_revision","reason","operations"]),
    ].into_iter().map(|(name,description,properties,required)| json!({
        "type":"function","function":{"name":name,"description":description,
        "parameters":{"type":"object","properties":properties,"required":required,"additionalProperties":false}}
    })).collect()
}
