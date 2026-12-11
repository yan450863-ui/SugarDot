use crate::Endpoint;
use async_trait::async_trait;
use eventsource_stream::Eventsource;
use futures_util::StreamExt;
use memory_core::{
    ChatMessage, ChatStream, Completion, EmbeddingProvider, Error, ModelProvider, ProviderError,
    ProviderEvent, ProviderResult, Result, TokenCounter, Usage, wire_tokens,
};
use reqwest::{
    Client, Response, Url,
    header::{AUTHORIZATION, HeaderValue, RETRY_AFTER},
};
use serde_json::{Value, json};
use std::{
    net::{IpAddr, Ipv4Addr, SocketAddr},
    sync::Arc,
    time::{Duration, SystemTime},
};

pub fn endpoint_is_local(base_url: &str) -> Result<bool> {
    let url = endpoint_url(base_url)?;
    Ok(local_host(&url))
}

fn local_host(url: &Url) -> bool {
    url.host_str().is_some_and(|host| {
        host == "localhost"
            || host
                .trim_matches(['[', ']'])
                .parse::<IpAddr>()
                .is_ok_and(|ip| ip.is_loopback())
    })
}

fn endpoint_url(base_url: &str) -> Result<Url> {
    let url = Url::parse(base_url).map_err(|_| Error::invalid("invalid provider URL"))?;
    if url.host_str().is_none()
        || !matches!(url.scheme(), "http" | "https")
        || !url.username().is_empty()
        || url.password().is_some()
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return Err(Error::invalid(
            "provide a plain HTTP(S) provider URL without any embedded credentials",
        ));
    }
    if !local_host(&url) && url.scheme() != "https" {
        return Err(Error::invalid("external providers require HTTPS"));
    }
    Ok(url)
}

struct Transport {
    client: Client,
    endpoint: Url,
    auth: Option<HeaderValue>,
}

impl Transport {
    fn new(config: &Endpoint, suffix: &str, key: Option<String>) -> Result<Self> {
        config.validate()?;
        let mut endpoint = endpoint_url(&config.base_url)?;
        let prefix = endpoint.path().trim_end_matches('/');
        let path = if prefix.ends_with(suffix) {
            prefix.to_owned()
        } else {
            format!("{prefix}{suffix}")
        };
        endpoint.set_path(&path);
        let auth = key
            .map(|key| {
                let mut value = HeaderValue::from_str(&format!("Bearer {key}"))
                    .map_err(|_| Error::invalid("invalid provider credentials"))?;
                value.set_sensitive(true);
                Ok::<_, Error>(value)
            })
            .transpose()?;
        let client = Client::builder()
            .timeout(Duration::from_millis(config.timeout_ms))
            .connect_timeout(Duration::from_secs(10))
            .redirect(reqwest::redirect::Policy::none())
            .no_proxy()
            .resolve("localhost", SocketAddr::new(Ipv4Addr::LOCALHOST.into(), 0))
            .build()
            .map_err(|_| Error::new("provider_setup", "could not initialize the model client"))?;
        Ok(Self {
            client,
            endpoint,
            auth,
        })
    }

    async fn post(&self, body: &Value, sse: bool) -> ProviderResult<Response> {
        let request = self.client.post(self.endpoint.clone()).json(body).header(
            "accept",
            if sse {
                "text/event-stream"
            } else {
                "application/json"
            },
        );
        let request = if let Some(auth) = &self.auth {
            request.header(AUTHORIZATION, auth.clone())
        } else {
            request
        };
        let response = request.send().await.map_err(network_error)?;
        if response.status().is_success() {
            return Ok(response);
        }
        let status = response.status().as_u16();
        let retry_after = response
            .headers()
            .get(RETRY_AFTER)
            .and_then(|value| value.to_str().ok())
            .and_then(retry_delay);
        let mut error = match status {
            429 => ProviderError::new("rate_limited", "provider rate limit", true),
            401 | 403 => ProviderError::new(
                "provider_auth",
                "provider rejected the configured credentials",
                false,
            ),
            408 | 425 | 500..=599 => ProviderError::new(
                "provider_unavailable",
                format!("provider returned HTTP {status}"),
                true,
            ),
            400 | 413 | 422 => {
                let data = read_limited(response, 65_536).await.unwrap_or_default();
                let text = String::from_utf8_lossy(&data).to_ascii_lowercase();
                if status == 413
                    || text.contains("context_length")
                    || text.contains("maximum context length")
                    || text.contains("context window")
                    || text.contains("too many tokens")
                {
                    ProviderError::new(
                        "context_overflow",
                        "provider rejected the context length",
                        true,
                    )
                } else {
                    ProviderError::new(
                        "provider_rejected",
                        format!("provider returned HTTP {status}"),
                        false,
                    )
                }
            }
            _ => ProviderError::new(
                "provider_rejected",
                format!("provider returned HTTP {status}"),
                false,
            ),
        };
        error.retry_after = retry_after;
        Err(error)
    }
}

pub struct OpenAiModel {
    config: Endpoint,
    transport: Transport,
    counter: Arc<dyn TokenCounter>,
}

impl OpenAiModel {
    pub fn new(
        config: Endpoint,
        counter: Arc<dyn TokenCounter>,
        key: Option<String>,
    ) -> Result<Self> {
        let transport = Transport::new(&config, "/chat/completions", key)?;
        Ok(Self {
            config,
            transport,
            counter,
        })
    }

    fn request(
        &self,
        messages: &[ChatMessage],
        tools: &[Value],
        output: usize,
        stream: bool,
    ) -> ProviderResult<(Value, usize)> {
        let output = output.min(self.config.max_output);
        let mut body = json!({"model": self.config.model, "messages": messages, "max_tokens": output,
            "temperature": self.config.temperature, "stream": stream});
        if !tools.is_empty() && self.config.tools {
            body["tools"] = json!(tools);
        }
        if !stream && self.config.structured_json {
            body["response_format"] = json!({"type":"json_object"});
        }
        if stream && self.config.stream_usage {
            body["stream_options"] = json!({"include_usage":true});
        }
        let (estimated, _) = wire_tokens(&*self.counter, &body, self.config.context_limit, output)?;
        Ok((body, estimated))
    }
}

#[async_trait]
impl ModelProvider for OpenAiModel {
    async fn chat(
        &self,
        messages: &[ChatMessage],
        tools: &[Value],
        output: usize,
    ) -> ProviderResult<ChatStream> {
        let (body, _) = self.request(messages, tools, output, true)?;
        let response = self.transport.post(&body, true).await?;
        if !response
            .headers()
            .get("content-type")
            .and_then(|kind| kind.to_str().ok())
            .is_some_and(|kind| kind.starts_with("text/event-stream"))
        {
            return Err(protocol("provider did not return an SSE response"));
        }
        let stream = async_stream::try_stream! {
            let mut upstream = response.bytes_stream().eventsource();
            let mut finished = false;
            while let Some(event) = upstream.next().await {
                let event = event.map_err(|_| ProviderError::new("provider_stream", "provider stream was interrupted", true))?;
                if event.data == "[DONE]" { finished = true; break; }
                if event.data.len() > 1_048_576 { Err(protocol("provider event exceeded the size limit"))?; }
                let value: Value = serde_json::from_str(&event.data).map_err(|_| protocol("provider returned an invalid SSE event"))?;
                if value.get("error").is_some() { Err(protocol("provider returned an error event"))?; }
                if let Some(usage) = usage(&value) { yield ProviderEvent::Usage(usage); }
                if let Some(choice) = value.get("choices").and_then(|choices| choices.get(0)) {
                    if choice["finish_reason"].as_str().is_some() { finished = true; }
                    if let Some(text) = choice["delta"]["content"].as_str() && !text.is_empty() {
                        yield ProviderEvent::Text(text.to_owned());
                    }
                    if let Some(calls) = choice["delta"]["tool_calls"].as_array() {
                        for call in calls {
                            let index = call["index"].as_u64().unwrap_or(0);
                            if index > 7 { Err(protocol("provider exceeded the tool call limit"))?; }
                            yield ProviderEvent::ToolDelta {
                                index: index as usize, id: call["id"].as_str().unwrap_or_default().to_owned(),
                                name: call["function"]["name"].as_str().unwrap_or_default().to_owned(),
                                arguments: call["function"]["arguments"].as_str().unwrap_or_default().to_owned(),
                            };
                        }
                    }
                }
            }
            if !finished { Err(ProviderError::new("provider_stream", "provider disconnected before completing its reply", true))?; }
            yield ProviderEvent::Done;
        };
        Ok(Box::pin(stream))
    }

    async fn complete(
        &self,
        messages: &[ChatMessage],
        output: usize,
    ) -> ProviderResult<Completion> {
        let (body, estimated_input) = self.request(messages, &[], output, false)?;
        let response = self.transport.post(&body, false).await?;
        let data = read_limited(response, 2_500_000).await?;
        let value: Value = serde_json::from_slice(&data)
            .map_err(|_| protocol("provider did not return valid JSON"))?;
        let content = value["choices"][0]["message"]["content"]
            .as_str()
            .filter(|text| !text.trim().is_empty())
            .ok_or_else(|| protocol("provider returned no model content"))?;
        Ok(Completion {
            content: content.to_owned(),
            usage: usage(&value),
            estimated_input,
        })
    }
}

pub struct OpenAiEmbedding {
    config: Endpoint,
    transport: Transport,
    model_id: String,
}

impl OpenAiEmbedding {
    pub fn new(config: Endpoint, key: Option<String>) -> Result<Self> {
        if config.embedding_dimension == 0 {
            return Err(Error::invalid("embedding dimension is required"));
        }
        let transport = Transport::new(&config, "/embeddings", key)?;
        let model_id = format!(
            "{}:{}:unit-l2",
            config.model,
            memory_core::sha256(transport.endpoint.as_str())
        );
        Ok(Self {
            config,
            transport,
            model_id,
        })
    }
}

#[async_trait]
impl EmbeddingProvider for OpenAiEmbedding {
    fn model_id(&self) -> &str {
        &self.model_id
    }
    fn dimension(&self) -> usize {
        self.config.embedding_dimension
    }

    async fn embed(&self, inputs: &[String]) -> ProviderResult<Vec<Vec<f32>>> {
        if inputs.is_empty() || inputs.len() > 32 || inputs.iter().any(|input| input.len() > 65_536)
        {
            return Err(ProviderError::new(
                "invalid_request",
                "embedding input exceeds limits",
                false,
            ));
        }
        let request = json!({"model":self.config.model, "input":inputs, "encoding_format":"float"});
        let response = self.transport.post(&request, false).await?;
        let data = read_limited(response, 12_000_000).await?;
        let value: Value =
            serde_json::from_slice(&data).map_err(|_| protocol("invalid embedding JSON"))?;
        let rows = value["data"]
            .as_array()
            .filter(|rows| rows.len() == inputs.len())
            .ok_or_else(|| protocol("provider returned a mismatched embedding count"))?;
        let mut embeddings = vec![Vec::new(); inputs.len()];
        for row in rows {
            let index = row["index"]
                .as_u64()
                .and_then(|value| usize::try_from(value).ok())
                .filter(|index| *index < inputs.len())
                .ok_or_else(|| protocol("embedding response index is invalid"))?;
            if !embeddings[index].is_empty() {
                return Err(protocol("duplicate embedding index"));
            }
            let values = row["embedding"]
                .as_array()
                .filter(|values| values.len() == self.dimension())
                .ok_or_else(|| {
                    protocol("embedding vector dimension does not match configuration")
                })?;
            let vector: Vec<f32> = values
                .iter()
                .map(|value| {
                    value
                        .as_f64()
                        .map(|value| value as f32)
                        .filter(|value| value.is_finite())
                        .ok_or_else(|| protocol("embedding contains non-finite values"))
                })
                .collect::<ProviderResult<_>>()?;
            let norm = vector
                .iter()
                .map(|value| f64::from(*value).powi(2))
                .sum::<f64>()
                .sqrt();
            if norm == 0.0 {
                return Err(protocol("embedding has zero norm"));
            }
            embeddings[index] = vector
                .iter()
                .map(|value| (f64::from(*value) / norm) as f32)
                .collect();
        }
        Ok(embeddings)
    }
}

fn usage(value: &Value) -> Option<Usage> {
    Some(Usage {
        prompt_tokens: value["usage"]["prompt_tokens"].as_u64()?,
        completion_tokens: value["usage"]["completion_tokens"].as_u64().unwrap_or(0),
    })
}

async fn read_limited(response: Response, limit: usize) -> ProviderResult<Vec<u8>> {
    let mut result = Vec::new();
    let mut stream = response.bytes_stream();
    while let Some(bytes) = stream.next().await {
        let bytes = bytes.map_err(network_error)?;
        if result.len().saturating_add(bytes.len()) > limit {
            return Err(protocol("provider response exceeds the size limit"));
        }
        result.extend_from_slice(&bytes);
    }
    Ok(result)
}

fn retry_delay(value: &str) -> Option<Duration> {
    if let Ok(seconds) = value.trim().parse::<u64>() {
        return Some(Duration::from_secs(seconds));
    }
    httpdate::parse_http_date(value)
        .ok()
        .map(|time| time.duration_since(SystemTime::now()).unwrap_or_default())
}

fn protocol(message: &str) -> ProviderError {
    ProviderError::new("provider_protocol", message, true)
}

fn network_error(error: reqwest::Error) -> ProviderError {
    let (code, message) = if error.is_timeout() {
        ("provider_timeout", "model request timed out")
    } else {
        (
            "provider_network",
            "model provider could not be reached or disconnected",
        )
    };
    ProviderError::new(code, message, true)
}
