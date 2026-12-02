mod api;
mod chat;
mod config;
mod semantic;

use api::{ApiError, ApiResult};
use axum::{
    Router,
    extract::{DefaultBodyLimit, Request, State},
    http::{HeaderMap, HeaderValue, StatusCode, header},
    middleware::{self, Next},
    response::{Html, IntoResponse, Response},
    routing::{get, post},
};
pub use config::Settings;
use config::{Resources, Runtime, Secrets};
use memory_core::{Clock, Error, Result, SystemClock, new_id};
use memory_storage::{DATABASE_SCHEMA_VERSION, SqliteStore};
use memory_worker::{ForegroundActivity, Worker};
use serde_json::json;
use std::{path::PathBuf, sync::Arc, time::Duration};
use tokio::sync::{Mutex, RwLock};

const WEB: &str = include_str!("../../memory-web/index.html");
const JAVASCRIPT: &str = include_str!("../../memory-web/app.js");
const STYLE: &str = include_str!("../../memory-web/style.css");

pub struct App {
    state: Arc<AppState>,
}

pub(crate) struct AppState {
    pub store: Arc<SqliteStore>,
    pub clock: Arc<dyn Clock>,
    pub worker: Arc<Worker>,
    pub runtime: RwLock<Arc<Runtime>>,
    pub resources: Resources,
    pub settings_gate: Mutex<()>,
    pub database: PathBuf,
    token: String,
    port: u16,
}

impl App {
    pub fn new(
        store: Arc<SqliteStore>,
        database: PathBuf,
        port: u16,
        token: String,
        override_settings: Option<Settings>,
    ) -> Result<Self> {
        let settings = override_settings
            .or(store.settings("runtime")?)
            .unwrap_or_default();
        let resources = Resources::default();
        let runtime = Arc::new(Runtime::new(
            settings,
            Secrets::default(),
            &resources,
            true,
        )?);
        let clock: Arc<dyn Clock> = Arc::new(SystemClock);
        store.recover_interrupted_work(clock.now_ms())?;
        let worker = Arc::new(Worker {
            store: Arc::clone(&store),
            clock: Arc::clone(&clock),
            foreground: Arc::new(ForegroundActivity::default()),
        });
        Ok(Self {
            state: Arc::new(AppState {
                store,
                clock,
                worker,
                runtime: RwLock::new(runtime),
                resources,
                settings_gate: Mutex::new(()),
                database,
                token,
                port,
            }),
        })
    }

    pub fn router(&self) -> Router {
        Router::new()
            .route("/",get(index))
            .route("/app.js",get(|| async { ([(header::CONTENT_TYPE,"text/javascript; charset=utf-8")],JAVASCRIPT) }))
            .route("/style.css",get(|| async { ([(header::CONTENT_TYPE,"text/css; charset=utf-8")],STYLE) }))
            .route("/health",get(|| async { axum::Json(json!({"status":"ok","api_version":memory_core::API_VERSION,"database_schema_version":DATABASE_SCHEMA_VERSION})) }))
            .nest("/v1", api::router()
                .route("/chat/completions",post(chat::stream))
                .route_layer(middleware::from_fn_with_state(Arc::clone(&self.state),authorize)))
            .fallback(|| async { ApiError::from(Error::missing("endpoint not found")) })
            .layer(DefaultBodyLimit::max(24_000_000))
            .layer(middleware::from_fn_with_state(Arc::clone(&self.state), local_origin))
            .with_state(Arc::clone(&self.state))
    }

    pub fn embedded_router(&self) -> Router {
        Router::new()
            .route("/v1/messages", post(api::append_message))
            .route("/v1/context/build", post(api::context))
            .route_layer(middleware::from_fn_with_state(Arc::clone(&self.state), authorize))
            .layer(middleware::from_fn_with_state(Arc::clone(&self.state), local_origin))
            .with_state(Arc::clone(&self.state))
    }

    pub fn start_worker(&self) -> tokio::task::JoinHandle<()> {
        let state = Arc::clone(&self.state);
        tokio::spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_millis(500));
            interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
            loop {
                interval.tick().await;
                let runtime = state.runtime.read().await.clone();
                if let Err(error) = state
                    .worker
                    .tick(&runtime.plan, runtime.memory.as_ref())
                    .await
                {
                    eprintln!("archive worker: {}", error.code);
                }
            }
        })
    }
}

pub fn local_token() -> String {
    format!("{}{}", new_id(), new_id())
}

async fn index(State(state): State<Arc<AppState>>) -> ApiResult<Response> {
    let cookie = format!(
        "sugardot_session={}; Path=/v1; HttpOnly; SameSite=Strict",
        state.token
    );
    let cookie = HeaderValue::from_str(&cookie)
        .map_err(|_| Error::new("server_setup", "invalid local session"))?;
    let mut response = Html(WEB).into_response();
    response.headers_mut().insert(header::SET_COOKIE, cookie);
    Ok(response)
}

async fn local_origin(
    State(state): State<Arc<AppState>>,
    request: Request,
    next: Next,
) -> Response {
    let host = request
        .headers()
        .get(header::HOST)
        .and_then(|value| value.to_str().ok())
        .unwrap_or_default();
    let ipv4 = format!("127.0.0.1:{}", state.port);
    let name = format!("localhost:{}", state.port);
    let valid_host = host == ipv4 || host == name;
    let valid_origin = match request.headers().get(header::ORIGIN) {
        None => true,
        Some(header) => header
            .to_str()
            .is_ok_and(|origin| origin.strip_prefix("http://") == Some(host)),
    };
    if !valid_host || !valid_origin {
        return ApiError::from(Error::new(
            "forbidden",
            "request host or origin is not the local workspace",
        ))
        .into_response();
    }
    let mut response = next.run(request).await;
    let headers = response.headers_mut();
    headers.insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    headers.insert(header::CONTENT_SECURITY_POLICY,HeaderValue::from_static(
        "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"));
    headers.insert(
        header::X_CONTENT_TYPE_OPTIONS,
        HeaderValue::from_static("nosniff"),
    );
    headers.insert(
        header::REFERRER_POLICY,
        HeaderValue::from_static("no-referrer"),
    );
    response
}

async fn authorize(State(state): State<Arc<AppState>>, request: Request, next: Next) -> Response {
    if bearer(request.headers(), &state.token) || cookie(request.headers(), &state.token) {
        return next.run(request).await;
    }
    (
        StatusCode::UNAUTHORIZED,
        axum::Json(json!({"code":"unauthorized","message":"open the local test page or provide the local bearer token",
            "retryable":false,"request_id":new_id()})),
    ).into_response()
}

fn bearer(headers: &HeaderMap, token: &str) -> bool {
    headers
        .get(header::AUTHORIZATION)
        .and_then(|value| value.to_str().ok())
        .and_then(|value| value.strip_prefix("Bearer "))
        .is_some_and(|candidate| token_matches(candidate, token))
}

fn cookie(headers: &HeaderMap, token: &str) -> bool {
    headers
        .get_all(header::COOKIE)
        .iter()
        .filter_map(|value| value.to_str().ok())
        .flat_map(|value| value.split(';'))
        .filter_map(|pair| pair.trim().strip_prefix("sugardot_session="))
        .any(|candidate| token_matches(candidate, token))
}

fn token_matches(candidate: &str, token: &str) -> bool {
    candidate.len() == token.len()
        && candidate
            .as_bytes()
            .iter()
            .zip(token.as_bytes())
            .fold(0u8, |difference, (left, right)| difference | (left ^ right))
            == 0
}
