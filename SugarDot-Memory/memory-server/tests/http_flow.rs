use axum::{
    Json, Router,
    http::{StatusCode, header},
    response::IntoResponse,
    routing::post,
};
use chrono::{Local, NaiveDate};
use memory_core::{ChatMessage, ModelProvider, Schedule};
use memory_providers::{Endpoint, MockProvider, ProviderMode};
use memory_server::{App, Settings, local_token};
use memory_storage::SqliteStore;
use reqwest::{Client, Response};
use serde_json::{Value, json};
use std::{
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    },
    time::Duration,
};

struct TestApp {
    url: String,
    token: String,
    client: Client,
    _directory: tempfile::TempDir,
}

impl TestApp {
    async fn start(settings: Settings) -> Self {
        let directory = tempfile::tempdir().unwrap();
        let database = directory.path().join("memory.sqlite3");
        let db = Arc::new(SqliteStore::open(&database).unwrap());
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        let token = local_token();
        let app = App::new(db, database, address.port(), token.clone(), Some(settings)).unwrap();
        app.start_worker();
        tokio::spawn(async move {
            axum::serve(listener, app.router()).await.unwrap();
        });
        Self {
            url: format!("http://{address}/v1"),
            token,
            client: Client::new(),
            _directory: directory,
        }
    }

    async fn get(&self, path: &str) -> Response {
        self.client
            .get(format!("{}{path}", self.url))
            .bearer_auth(&self.token)
            .send()
            .await
            .unwrap()
    }

    async fn post(&self, path: &str, data: &Value) -> Response {
        self.client
            .post(format!("{}{path}", self.url))
            .bearer_auth(&self.token)
            .json(data)
            .send()
            .await
            .unwrap()
    }

    async fn seed(&self) {
        for index in 0..10 {
            for role in ["user", "assistant"] {
                let text = if index == 0 && role == "user" {
                    "南山咖啡。事实记录地点杭州灵隐。"
                } else {
                    "合成记录，准备整理。"
                };
                let response = self.post("/messages",&json!({
                    "id":format!("m{index}-{role}"),"scope_id":"fixture","conversation_id":"chat","turn_id":format!("t{index}"),
                    "role":role,"kind":"text","content":format!("{text}{}","z".repeat(222)),
                    "complete_turn":role=="assistant","created_at":1700000000000i64+index*2000
                })).await;
                assert!(
                    response.status().is_success(),
                    "{}",
                    response.text().await.unwrap()
                );
            }
        }
    }
}

fn settings(memory: Endpoint) -> Settings {
    let mut settings = Settings::default();
    settings.profile.context_limit = 8000;
    settings.archive.schedule = Schedule::Manual;
    settings.memory = memory;
    settings
}

#[tokio::test]
async fn host_api_streams_searches_archives_and_isolates_private_chat() {
    let app = TestApp::start(settings(Endpoint {
        mode: ProviderMode::Mock,
        ..Endpoint::default()
    }))
    .await;
    assert_eq!(
        app.client
            .get(format!("{}/stats", app.url))
            .send()
            .await
            .unwrap()
            .status(),
        StatusCode::UNAUTHORIZED
    );
    assert_eq!(
        app.client
            .get(format!("{}/stats", app.url))
            .bearer_auth(&app.token)
            .header("Origin", "https://outside.invalid")
            .send()
            .await
            .unwrap()
            .status(),
        StatusCode::FORBIDDEN
    );
    app.seed().await;
    let started = app
        .post(
            "/jobs/compact",
            &json!({"scope_id":"fixture","conversation_id":"chat"}),
        )
        .await;
    assert_eq!(started.status(), StatusCode::ACCEPTED);
    let job = wait_state(&app, "committed").await;
    assert!(job["parts"].as_u64().unwrap() >= 1);
    let tree: Value = app
        .get("/library/nodes/root/children?scope_id=fixture")
        .await
        .json()
        .await
        .unwrap();
    let root = tree["items"][0]["id"].as_str().unwrap();
    let chapters: Value = app
        .get(&format!("/library/nodes/{root}/children?scope_id=fixture"))
        .await
        .json()
        .await
        .unwrap();
    let chapter = chapters["items"][0]["id"].as_str().unwrap();
    let sections: Value = app
        .get(&format!(
            "/library/nodes/{chapter}/children?scope_id=fixture"
        ))
        .await
        .json()
        .await
        .unwrap();
    assert_eq!(sections["items"][0]["level"], 3);
    let topics: Value = app
        .get("/library/topics?scope_id=fixture")
        .await
        .json()
        .await
        .unwrap();
    assert!(
        topics["items"]
            .as_array()
            .unwrap()
            .iter()
            .any(|topic| topic["name"] == "模拟归档")
    );
    let calendar: Value = app
        .get("/library/calendar?scope_id=fixture")
        .await
        .json()
        .await
        .unwrap();
    assert_eq!(calendar["items"][0]["year_month"], "2023-11");
    let results: Value = app
        .post(
            "/memory/search",
            &json!({"scope_id":"fixture","query":"灵隐"}),
        )
        .await
        .json()
        .await
        .unwrap();
    assert!(results["items"].as_array().unwrap().iter().any(|hit| {
        hit["source_ids"]
            .as_array()
            .unwrap()
            .contains(&json!("m0-user"))
    }));
    let context: Value = app.post("/context/build",&json!({
        "scope_id":"fixture","conversation_id":"new-chat","current_input":"南山咖啡","model_profile":{"context_limit":8000}
    })).await.json().await.unwrap();
    assert!(
        context["recall_trace"]
            .as_array()
            .unwrap()
            .iter()
            .any(|trace| trace["injected"] == true)
    );
    let stream = app
        .post(
            "/chat/completions",
            &json!({
                "scope_id":"fixture","conversation_id":"new-chat","input":"南山咖啡是什么？"
            }),
        )
        .await
        .text()
        .await
        .unwrap();
    assert!(
        stream.contains("event: delta")
            && stream.contains("event: done")
            && !stream.contains("event: error"),
        "{stream}"
    );
    let private = app.post("/chat/completions",&json!({
        "scope_id":"fixture","conversation_id":"private","input":"临时测试词","incognito":true
    })).await.text().await.unwrap();
    assert!(private.contains("event: done"));
    let private_rows: Value = app
        .get("/messages?scope_id=fixture&conversation_id=private")
        .await
        .json()
        .await
        .unwrap();
    assert_eq!(private_rows["items"], json!([]));
}

#[tokio::test]
async fn context_recall_prefers_the_explicit_calendar_day() {
    let app = TestApp::start(settings(Endpoint::default())).await;
    for (id, day) in [("inside", 29), ("outside", 28)] {
        let created_at = NaiveDate::from_ymd_opt(2024, 2, day)
            .unwrap()
            .and_hms_opt(12, 0, 0)
            .unwrap()
            .and_local_timezone(Local)
            .single()
            .unwrap()
            .timestamp_millis();
        app.post(
            "/messages",
            &json!({"id":id,"scope_id":"fixture","conversation_id":"saved","turn_id":id,
                "role":"user","content":"紫藤，合成花园记录。","complete_turn":true,"created_at":created_at}),
        )
        .await
        .error_for_status()
        .unwrap();
    }
    for (input, reason) in [
        ("回忆2024年2月29日的紫藤", "source_keywords"),
        ("2024-02-29 zxq", "source_time"),
    ] {
        let context: Value = app
            .post(
                "/context/build",
                &json!({"scope_id":"fixture","conversation_id":"new-chat","current_input":input}),
            )
            .await
            .error_for_status()
            .unwrap()
            .json()
            .await
            .unwrap();
        let trace = context["recall_trace"].as_array().unwrap();
        assert_eq!(trace.len(), 1, "{context}");
        assert_eq!(trace[0]["injected"], true);
        assert_eq!(trace[0]["hit"]["source_ids"], json!(["inside"]));
        assert_eq!(trace[0]["hit"]["reason"], reason);
    }
}

#[tokio::test]
async fn compatible_chat_sse_and_embeddings_work_with_synthetic_endpoints() {
    let provider = Router::new()
        .route(
            "/v1/chat/completions",
            post(|Json(payload): Json<Value>| async move {
                assert_eq!(payload["model"], "synthetic-chat");
                assert_eq!(payload["stream"], true);
                (
                    [(header::CONTENT_TYPE, "text/event-stream")],
                    concat!(
                        "data: {\"choices\":[{\"delta\":{\"content\":\"合成\"}}]}\r\n\r\n",
                        "data: {\"choices\":[{\"delta\":{\"content\":\"回复\"},\"finish_reason\":\"stop\"}]}\r\n\r\n",
                        "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":17,\"completion_tokens\":2}}\r\n\r\n",
                        "data: [DONE]\r\n\r\n",
                    ),
                )
            }),
        )
        .route(
            "/v1/embeddings",
            post(|Json(payload): Json<Value>| async move {
                assert_eq!(payload["model"], "synthetic-embedding");
                let data: Vec<_> = payload["input"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .enumerate()
                    .rev()
                    .map(|(index, text)| {
                        let vector = if text == "蓝杯留在窗边" || text == "ceramic" {
                            [3.0, 0.0]
                        } else {
                            [0.0, 4.0]
                        };
                        json!({"index":index,"embedding":vector})
                    })
                    .collect();
                Json(json!({"data":data}))
            }),
        );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let base_url = format!("http://{}/v1", listener.local_addr().unwrap());
    tokio::spawn(async move {
        axum::serve(listener, provider).await.unwrap();
    });
    let mut config = settings(Endpoint::default());
    config.chat = Endpoint {
        mode: ProviderMode::Openai,
        base_url: base_url.clone(),
        model: "synthetic-chat".to_owned(),
        stream_usage: true,
        ..Endpoint::default()
    };
    config.embedding = Endpoint {
        mode: ProviderMode::Openai,
        base_url,
        model: "synthetic-embedding".to_owned(),
        embedding_dimension: 2,
        ..Endpoint::default()
    };
    let app = TestApp::start(config).await;
    for (id, content) in [("cup", "蓝杯留在窗边"), ("sky", "午后晴朗")] {
        app.post(
            "/messages",
            &json!({"id":id,"scope_id":"fixture","conversation_id":"saved","turn_id":id,
                "role":"user","content":content,"complete_turn":true}),
        )
        .await
        .error_for_status()
        .unwrap();
    }
    let index: Value = app
        .post("/memory/embeddings/index", &json!({"scope_id":"fixture"}))
        .await
        .error_for_status()
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(index["indexed"], 2);
    let hits: Value = app
        .post(
            "/memory/search",
            &json!({"scope_id":"fixture","query":"ceramic"}),
        )
        .await
        .error_for_status()
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(hits["items"].as_array().unwrap().len(), 1, "{hits}");
    assert_eq!(hits["items"][0]["source_ids"], json!(["cup"]));
    assert_eq!(hits["items"][0]["reason"], "embedding_cosine");

    let stream = app
        .post(
            "/chat/completions",
            &json!({"scope_id":"fixture","conversation_id":"stream","input":"ceramic"}),
        )
        .await
        .error_for_status()
        .unwrap()
        .text()
        .await
        .unwrap();
    assert!(!stream.contains("event: error"), "{stream}");
    assert!(
        stream.contains("event: done") && stream.contains("event: usage"),
        "{stream}"
    );
    assert!(
        stream.contains("embedding_cosine") && stream.contains("\"prompt_tokens\":17"),
        "{stream}"
    );
    let messages: Value = app
        .get("/messages?scope_id=fixture&conversation_id=stream")
        .await
        .json()
        .await
        .unwrap();
    assert_eq!(messages["items"][1]["content"], "合成回复");
    assert_eq!(messages["items"][1]["state"], "complete");
}

#[tokio::test]
async fn compatible_endpoint_retries_429_and_validates_the_real_http_response() {
    let attempts = Arc::new(AtomicUsize::new(0));
    let count = attempts.clone();
    let fake = Router::new().route("/v1/chat/completions",post(move |Json(payload): Json<Value>| {
        let count = count.clone();
        async move {
            if count.fetch_add(1,Ordering::SeqCst) == 0 {
                return (StatusCode::TOO_MANY_REQUESTS,[(header::RETRY_AFTER,"3")]).into_response();
            }
            let messages: Vec<ChatMessage> = serde_json::from_value(payload["messages"].clone()).unwrap();
            let completion = MockProvider.complete(&messages,2000).await.unwrap();
            Json(json!({"choices":[{"message":{"content":completion.content}}],"usage":{"prompt_tokens":42,"completion_tokens":17}})).into_response()
        }
    }));
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let endpoint = format!("http://{}/v1", listener.local_addr().unwrap());
    tokio::spawn(async move {
        axum::serve(listener, fake).await.unwrap();
    });
    let app = TestApp::start(settings(Endpoint {
        mode: ProviderMode::Openai,
        base_url: endpoint,
        model: "synthetic".to_owned(),
        ..Endpoint::default()
    }))
    .await;
    app.seed().await;
    let started = app
        .post(
            "/jobs/compact",
            &json!({"scope_id":"fixture","conversation_id":"chat"}),
        )
        .await;
    assert_eq!(started.status(), StatusCode::ACCEPTED);
    let waiting = wait_state(&app, "retry_wait").await;
    assert_eq!(waiting["last_error"], "rate_limited");
    assert!(
        waiting["next_attempt_at"].as_i64().unwrap() - waiting["updated_at"].as_i64().unwrap()
            >= 3000
    );
    wait_state(&app, "committed").await;
    assert!(attempts.load(Ordering::SeqCst) >= 2);
    let stats: Value = app
        .get("/stats?scope_id=fixture")
        .await
        .json()
        .await
        .unwrap();
    assert!(
        stats["database"]["providers"][0]["input_tokens"]
            .as_u64()
            .unwrap()
            >= 42
    );
}

async fn wait_state(app: &TestApp, expected: &str) -> Value {
    let started = tokio::time::Instant::now();
    loop {
        let body: Value = app
            .get("/jobs?scope_id=fixture")
            .await
            .json()
            .await
            .unwrap();
        let current = &body["items"][0];
        if current["state"] == expected {
            return current.clone();
        }
        assert!(
            started.elapsed() < Duration::from_secs(15),
            "expected {expected}: {body}"
        );
        tokio::time::sleep(Duration::from_millis(80)).await;
    }
}
