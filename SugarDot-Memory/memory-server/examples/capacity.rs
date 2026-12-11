use memory_core::{
    ArchivePolicy, ByteEstimate, ContentKind, Filters, MessageState, ModelProfile, NewMessage,
    Role, SearchRequest, Storage, SystemClock,
};
use memory_providers::MockProvider;
use memory_storage::SqliteStore;
use memory_worker::{ArchiveModel, ForegroundActivity, PlanSettings, Worker, load_rules};
use serde_json::json;
use std::{
    path::{Path, PathBuf},
    sync::Arc,
    time::Instant,
};
use tokio::sync::Semaphore;

#[tokio::main]
async fn main() {
    let mut args = std::env::args_os().skip(1);
    let directory = PathBuf::from(args.next().expect("provide a benchmark output directory"));
    let count = args
        .next()
        .map(|value| {
            value
                .to_string_lossy()
                .parse::<usize>()
                .expect("provide a message count")
        })
        .unwrap_or(1_000_000);
    assert!((100..=1_000_000).contains(&count));
    std::fs::create_dir_all(&directory).unwrap();
    let database = directory.join("capacity.sqlite3");
    assert!(!database.exists(), "choose a new benchmark directory");
    let store = SqliteStore::open(&database).unwrap();
    let start = Instant::now();
    for base in (0..count).step_by(2000) {
        let end = (base + 2000).min(count);
        let rows: Vec<_> = (base..end)
            .map(|index| {
                let id = format!("msg-{index}");
                NewMessage {
                    scope_id: "capacity".to_owned(),
                    conversation_id: format!("conversation-{}", index / 2000),
                    turn_id: id.clone(),
                    id,
                    role: Role::User,
                    content: format!(
                        "南山咖啡压力夹具 focusword{index} 时间点{} 合成原文",
                        index / 100
                    ),
                    kind: if index.is_multiple_of(10) {
                        ContentKind::ExplicitMemory
                    } else {
                        ContentKind::Text
                    },
                    state: MessageState::Complete,
                    complete_turn: true,
                    created_at: None,
                }
            })
            .collect();
        store
            .append_batch(&rows, &ByteEstimate, 1_700_000_000_000 + base as i64)
            .unwrap();
        if end.is_multiple_of(100_000) || end == count {
            eprintln!("fixture {end}/{count}");
        }
    }
    let write_seconds = start.elapsed().as_secs_f64();
    eprintln!("fixture written in {write_seconds:.3} seconds");
    let size = store.statistics("capacity").unwrap();
    assert_eq!(size.messages, count);
    assert_eq!(size.memories, count.div_ceil(10));
    let mut times = Vec::new();
    for iteration in 0..240 {
        let index = iteration * 7919 % count;
        let request = SearchRequest {
            scope_id: "capacity".to_owned(),
            query: format!("focusword{index}"),
            filters: Filters::default(),
            limit: 20,
            depth: 3,
        };
        let start = Instant::now();
        let results = store.search(&request).unwrap();
        assert!(
            results
                .iter()
                .any(|hit| hit.source_ids.contains(&format!("msg-{index}")))
        );
        if iteration >= 20 {
            times.push(start.elapsed().as_secs_f64() * 1000.0);
        }
    }
    times.sort_by(f64::total_cmp);
    store.checkpoint().unwrap();
    let archive = measure_archive(&directory).await;
    let report = json!({
        "messages":size.messages,"memories":size.memories,"database_bytes":database.metadata().unwrap().len(),
        "write_seconds":write_seconds,"messages_per_second":count as f64 / write_seconds,
        "hot_search_samples":times.len(),"query_shape":"unique keyword lookup with scope filter; 20 warm-up queries",
        "p50_ms":times[times.len()/2],"p95_ms":times[(times.len()*95).div_ceil(100)-1],
        "working_set_bytes":working_set_bytes(),"archive":archive,
    });
    std::fs::write(
        directory.join("capacity-result.json"),
        serde_json::to_string_pretty(&report).unwrap(),
    )
    .unwrap();
    println!("{report:#}");
}

async fn measure_archive(directory: &Path) -> serde_json::Value {
    let store = Arc::new(SqliteStore::open(&directory.join("archive.sqlite3")).unwrap());
    let worker = Worker {
        store: Arc::clone(&store),
        clock: Arc::new(SystemClock),
        foreground: Arc::new(ForegroundActivity::default()),
    };
    let rows: Vec<_> = (0..64)
        .map(|index| NewMessage {
            scope_id: "archive".to_owned(),
            conversation_id: "sample".to_owned(),
            turn_id: format!("turn-{index}"),
            id: format!("message-{index}"),
            role: Role::User,
            kind: ContentKind::Text,
            content: format!("归档吞吐量样本 {index} {}", "x".repeat(620)),
            state: MessageState::Complete,
            complete_turn: true,
            created_at: None,
        })
        .collect();
    store
        .append_batch(&rows, &ByteEstimate, 1_700_000_000_000)
        .unwrap();
    let settings = PlanSettings {
        policy: ArchivePolicy::default(),
        profile: ModelProfile {
            context_limit: 32_000,
            ..Default::default()
        },
        counter: Arc::new(ByteEstimate),
        rules: load_rules(None).unwrap(),
    };
    let model = ArchiveModel {
        provider: Arc::new(MockProvider),
        counter: Arc::new(ByteEstimate),
        context_limit: 128_000,
        max_output: 6400,
        resource: Arc::new(Semaphore::new(1)),
    };
    let start = Instant::now();
    worker.tick(&settings, Some(&model)).await.unwrap();
    let elapsed = start.elapsed().as_secs_f64();
    let stats = store.archive_stats("archive", "sample").unwrap();
    assert!(stats.archived_messages > 0);
    json!({"provider":"deterministic_mock","seed_messages":rows.len(),"archived_messages":stats.archived_messages,
        "seconds":elapsed,"messages_per_second":stats.archived_messages as f64 / elapsed})
}

#[cfg(windows)]
fn working_set_bytes() -> Option<u64> {
    let query = format!("(Get-Process -Id {}).WorkingSet64", std::process::id());
    let output = std::process::Command::new("powershell.exe")
        .args(["-NoProfile", "-Command", &query])
        .output()
        .ok()?;
    String::from_utf8_lossy(&output.stdout).trim().parse().ok()
}

#[cfg(not(windows))]
fn working_set_bytes() -> Option<u64> {
    None
}
