use memory_core::{
    ArchivePolicy, ByteEstimate, ContentKind, MessageState, ModelProfile, NewMessage, Role,
    Storage, SystemClock,
};
use memory_storage::SqliteStore;
use memory_worker::{ForegroundActivity, PlanSettings, Worker, load_rules};
use std::sync::Arc;

#[tokio::test]
async fn large_offline_turns_stay_searchable_after_degradation() {
    let store = Arc::new(SqliteStore::in_memory().unwrap());
    let mut rows = Vec::new();
    for index in 0..10 {
        rows.push(NewMessage {
            id: format!("old-{index}"),
            scope_id: "offline".to_owned(),
            conversation_id: "chat".to_owned(),
            turn_id: format!("t-{index}"),
            role: Role::User,
            kind: ContentKind::Text,
            content: format!("海棠旧消息 {index} {}", "x".repeat(800)),
            state: MessageState::Complete,
            complete_turn: true,
            created_at: None,
        });
    }
    store.append_batch(&rows, &ByteEstimate, 100).unwrap();
    let worker = Worker {
        store: store.clone(),
        clock: Arc::new(SystemClock),
        foreground: Arc::new(ForegroundActivity::default()),
    };
    let settings = PlanSettings {
        policy: ArchivePolicy::default(),
        profile: ModelProfile {
            context_limit: 8000,
            ..Default::default()
        },
        counter: Arc::new(ByteEstimate),
        rules: load_rules(None).unwrap(),
    };
    worker.tick(&settings, None).await.unwrap();
    let archive = store.archive_stats("offline", "chat").unwrap();
    assert!(archive.pending_messages > 0);
    assert!(archive.active_tokens >= settings.policy.marks(settings.profile.recent()).1);
    assert_eq!(archive.archived_messages, 0);
    assert_eq!(store.statistics("offline").unwrap().volumes, 0);
    assert_eq!(
        store.message("offline", "old-0").unwrap().archive_state,
        memory_core::ArchiveState::Pending
    );
    let hits = store
        .search(&memory_core::SearchRequest {
            scope_id: "offline".to_owned(),
            query: "海棠".to_owned(),
            filters: Default::default(),
            limit: 20,
            depth: 3,
        })
        .unwrap();
    assert!(hits.iter().any(|hit| hit.id == "old-0"));
}
