use memory_core::*;
use memory_storage::{SqliteStore, SurfaceAccess};

fn message(id: &str, scope: &str, content: &str, kind: ContentKind) -> NewMessage {
    NewMessage {
        id: id.to_owned(),
        scope_id: scope.to_owned(),
        conversation_id: "chat".to_owned(),
        turn_id: id.to_owned(),
        content: content.to_owned(),
        role: Role::User,
        kind,
        complete_turn: true,
        state: MessageState::Complete,
        created_at: None,
    }
}

fn lookup(scope: &str, query: &str) -> SearchRequest {
    SearchRequest {
        scope_id: scope.to_owned(),
        query: query.to_owned(),
        filters: Filters::default(),
        limit: 20,
        depth: 3,
    }
}

#[test]
fn source_indexes_are_scoped_and_removal_purges_surface_and_replay() {
    let store = SqliteStore::in_memory().unwrap();
    let alpha = message(
        "sample",
        "alpha",
        "杭州处于灵隐路，别名南山咖啡。",
        ContentKind::ExplicitMemory,
    );
    let beta = message(
        "sample",
        "beta",
        "这条对话里出现在南京。",
        ContentKind::Text,
    );
    let first = store.append(&alpha, &ByteEstimate, 100).unwrap();
    let again = store.append(&alpha, &ByteEstimate, 110).unwrap();
    assert_eq!(first, again);
    store.append(&beta, &ByteEstimate, 110).unwrap();
    assert!(
        store
            .search(&lookup("alpha", "灵隐"))
            .unwrap()
            .iter()
            .any(|hit| hit.source_ids == ["sample"])
    );
    assert!(
        store
            .search(&lookup("alpha", "灵"))
            .unwrap()
            .iter()
            .any(|hit| hit.source_ids == ["sample"])
    );
    assert!(store.search(&lookup("beta", "灵隐")).unwrap().is_empty());
    let patch = SurfacePatch {
        expected_revision: 0,
        reason: "fixture".to_owned(),
        operations: vec![SurfaceOp::Append {
            entry: SurfaceInput {
                section: "fixture".to_owned(),
                text: "留意灵隐".to_owned(),
                source_refs: vec!["sample".to_owned()],
                kind: Reality::Opinion,
            },
        }],
    };
    store
        .patch_surface(
            "alpha",
            &patch,
            SurfaceAccess {
                actor: SurfaceActor::User,
                authorized_sources: None,
                counter: &ByteEstimate,
                cap: 12_800,
                now: 110,
            },
        )
        .unwrap();
    store.delete_source("alpha", "sample", 120).unwrap();
    assert!(store.surface("alpha").unwrap().entries.is_empty());
    assert!(
        !store
            .surface_revisions("alpha", None, 20)
            .unwrap()
            .items
            .iter()
            .any(|revision| revision.revision == 1)
    );
    assert!(store.search(&lookup("alpha", "灵隐")).unwrap().is_empty());
    assert_eq!(
        store.append(&alpha, &ByteEstimate, 130).unwrap_err().code,
        "conflict"
    );
    assert!(store.message("beta", "sample").is_ok());
}

#[test]
fn export_import_and_sqlite_backup_reopen_with_sources() {
    let dir = tempfile::tempdir().unwrap();
    let primary = dir.path().join("primary.db");
    let backup = dir.path().join("backup.db");
    let store = SqliteStore::open(&primary).unwrap();
    store
        .append(
            &message(
                "original",
                "alpha",
                "我偏爱乌龙茶。",
                ContentKind::ExplicitMemory,
            ),
            &ByteEstimate,
            100,
        )
        .unwrap();
    let exported = store.export_scope("alpha").unwrap();
    store.import_scope(&exported, "restored", 200).unwrap();
    assert_eq!(
        store.message("restored", "original").unwrap().scope_id,
        "restored"
    );
    assert!(
        store
            .search(&lookup("restored", "乌龙"))
            .unwrap()
            .iter()
            .any(|hit| hit.kind == HitKind::Memory)
    );
    let mut tampered = exported.clone();
    tampered.contents.messages[0].content = "changed".to_owned();
    assert!(store.import_scope(&tampered, "tampered", 200).is_err());
    assert!(store.message("tampered", "original").is_err());
    store.backup_to(&backup).unwrap();
    let recovered = SqliteStore::open(&backup).unwrap();
    assert!(
        recovered
            .search(&lookup("alpha", "乌龙"))
            .unwrap()
            .iter()
            .any(|hit| hit.kind == HitKind::Source)
    );
}

#[test]
fn correction_keeps_historical_validity_without_default_stale_recall() {
    let store = SqliteStore::in_memory().unwrap();
    store
        .append(
            &message(
                "preference",
                "alpha",
                "我喜欢茉莉茶。",
                ContentKind::ExplicitMemory,
            ),
            &ByteEstimate,
            100,
        )
        .unwrap();
    let before = store.memories("alpha", None, 20).unwrap().items.remove(0);
    let after = store
        .patch_memory(
            "alpha",
            &before.id,
            &memory_storage::MemoryPatch {
                content: Some("我现在喜欢岩茶。".to_owned()),
                reality: None,
                tags: Some(vec!["茶".to_owned()]),
                aliases: Some(vec!["武夷茶".to_owned()]),
                pinned: None,
                mute: None,
                new_source_ids: None,
            },
            300,
        )
        .unwrap();
    assert_eq!(after.supersedes.as_deref(), Some(before.id.as_str()));
    assert!(store.search(&lookup("alpha", "茉莉")).unwrap().is_empty());
    assert!(
        store
            .search(&lookup("alpha", "武夷"))
            .unwrap()
            .iter()
            .any(|hit| hit.id == after.id)
    );
    let mut historical = lookup("alpha", "茉莉");
    historical.filters.to = Some(200);
    assert!(
        store
            .search(&historical)
            .unwrap()
            .iter()
            .any(|hit| hit.id == before.id)
    );
}

#[test]
fn restart_keeps_staged_parts_and_source_deletion_invalidates_the_attempt() {
    use memory_storage::RulesSnapshot;
    let dir = tempfile::tempdir().unwrap();
    let database = dir.path().join("recovery.db");
    let first = SqliteStore::open(&database).unwrap();
    for index in 0..9 {
        first
            .append(
                &message(
                    &format!("turn-{index}"),
                    "fixture",
                    &"x".repeat(100),
                    ContentKind::Text,
                ),
                &ByteEstimate,
                100,
            )
            .unwrap();
    }
    let turns = first.unarchived_turns("fixture", "chat").unwrap();
    let plan = plan_archive(&turns, 1000, ArchivePolicy::default(), &ByteEstimate, false)
        .unwrap()
        .unwrap();
    let rules = RulesSnapshot {
        version: "fixture:1".to_owned(),
        hash: "fixture".to_owned(),
        prompt: "fixture".to_owned(),
        schema: "{}".to_owned(),
    };
    let queued = first
        .enqueue("fixture", "chat", &plan, &rules, 100)
        .unwrap();
    assert_eq!(
        first
            .enqueue("fixture", "chat", &plan, &rules, 100)
            .unwrap()
            .id,
        queued.id
    );
    let claimed = first.claim_job(100).unwrap().unwrap();
    let fragments = claimed
        .sources
        .iter()
        .map(|source| SourceFragment {
            source_id: source.id.clone(),
            seq: source.seq,
            turn_id: source.turn_id.clone(),
            role: source.role,
            kind: source.kind,
            created_at: source.created_at,
            text: source.content.clone(),
        })
        .collect();
    first
        .save_parts(
            &claimed.job,
            &[ArchivePart {
                range: plan.range,
                fragments,
                reference_only: Vec::new(),
            }],
        )
        .unwrap();
    first.record_part(&claimed.job, 0, "staged", "{}").unwrap();
    drop(first);
    let recovered = SqliteStore::open(&database).unwrap();
    recovered.recover_interrupted_work(110).unwrap();
    let resumed = recovered.claim_job(110).unwrap().unwrap();
    assert_eq!(resumed.job.id, queued.id);
    assert_eq!(
        recovered.job_parts("fixture", &resumed.job.id).unwrap()[0].state,
        "staged"
    );
    recovered
        .delete_source("fixture", &resumed.sources[0].id, 120)
        .unwrap();
    assert!(
        recovered
            .record_part(&resumed.job, 0, "validated", "{}")
            .is_err()
    );
    assert!(recovered.job("fixture", &resumed.job.id).is_err());
    assert_eq!(recovered.statistics("fixture").unwrap().messages, 8);
    assert!(
        recovered
            .archive_stats("fixture", "chat")
            .unwrap()
            .pending_messages
            > 0
    );
}

#[test]
fn corrected_sources_are_versioned_and_deletion_removes_their_imported_history() {
    let store = SqliteStore::in_memory().unwrap();
    let input = message(
        "original",
        "alpha",
        "秘密花园旧地址",
        ContentKind::ExplicitMemory,
    );
    let original = store.append(&input, &ByteEstimate, 100).unwrap();
    store
        .correct_source(
            "alpha",
            "original",
            &memory_storage::SourceCorrection {
                expected_revision: original.revision,
                content: "白露街新地址".to_owned(),
                kind: None,
            },
            &ByteEstimate,
            200,
        )
        .unwrap();
    assert!(store.search(&lookup("alpha", "花园")).unwrap().is_empty());
    let old = store
        .source_revisions("alpha", "original", None, 5)
        .unwrap();
    assert_eq!(old.items[0].message.content, input.content);
    store
        .import_scope(&store.export_scope("alpha").unwrap(), "copy", 300)
        .unwrap();
    let copied = store.source_revisions("copy", "original", None, 5).unwrap();
    assert_eq!(copied.items[0].message.scope_id, "copy");
    store.delete_source("copy", "original", 400).unwrap();
    assert!(
        store
            .export_scope("copy")
            .unwrap()
            .contents
            .source_revisions
            .is_empty()
    );
}
