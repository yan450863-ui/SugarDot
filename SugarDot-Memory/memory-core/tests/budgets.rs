use memory_core::*;

fn turn(seq: i64, tokens: usize, state: MessageState, closed: bool) -> Turn {
    let turn_id = format!("turn-{seq}");
    Turn {
        turn_id: turn_id.clone(),
        messages: vec![Message {
            id: format!("message-{seq}"),
            scope_id: "fixture".to_owned(),
            conversation_id: "single".to_owned(),
            turn_id,
            seq,
            role: Role::User,
            kind: ContentKind::Text,
            content: "sample".to_owned(),
            state,
            archive_state: ArchiveState::Active,
            created_at: seq,
            token_count: tokens,
            tokenizer_id: ByteEstimate.id().to_owned(),
            revision: 1,
            complete_turn: closed,
        }],
    }
}

#[test]
fn archive_threshold_and_complete_turn_boundaries() {
    let mut turns: Vec<_> = (1..9)
        .map(|seq| turn(seq, 100, MessageState::Complete, true))
        .collect();
    turns.push(turn(9, 99, MessageState::Complete, true));
    turns.push(turn(10, 30_000, MessageState::Draft, false));
    let policy = ArchivePolicy::default();
    assert!(
        plan_archive(&turns, 1000, policy, &ByteEstimate, false)
            .unwrap()
            .is_none()
    );
    turns[8].messages[0].token_count = 100;
    let plan = plan_archive(&turns, 1000, policy, &ByteEstimate, false)
        .unwrap()
        .unwrap();
    assert_eq!(plan.before_tokens, 900);
    assert_eq!(plan.retained_tokens, 400);
    assert_eq!(plan.watermark, 9);
    assert_eq!(
        plan.range,
        SequenceRange {
            from_seq: 1,
            to_seq: 5
        }
    );
    assert!(
        plan_archive(&turns, 1100, policy, &ByteEstimate, false)
            .unwrap()
            .is_none()
    );
    assert_eq!(ModelProfile::default().recent(), 83200);
    assert_eq!(policy.marks(83200), (74880, 33280));
    assert_eq!(ModelProfile::default().surface(), 12800);
}

#[test]
fn notes_enforce_capacity_revision_lock_and_actor() {
    let note = |text: &str| SurfaceInput {
        section: "style".to_owned(),
        text: text.to_owned(),
        source_refs: Vec::new(),
        kind: Reality::Opinion,
    };
    let default = Surface::default();
    let patch = SurfacePatch {
        expected_revision: 0,
        reason: "fixture".to_owned(),
        operations: vec![SurfaceOp::Append {
            entry: note("少一些冷笑话"),
        }],
    };
    assert_eq!(
        apply_surface(
            &default,
            &patch,
            SurfaceActor::Foreground,
            10,
            &ByteEstimate,
            12_800
        )
        .err()
        .unwrap()
        .code,
        "forbidden"
    );
    let notes = apply_surface(
        &default,
        &patch,
        SurfaceActor::User,
        10,
        &ByteEstimate,
        12_800,
    )
    .unwrap()
    .next;
    assert_eq!(
        apply_surface(
            &notes,
            &patch,
            SurfaceActor::User,
            10,
            &ByteEstimate,
            12_800
        )
        .err()
        .unwrap()
        .code,
        "conflict"
    );
    assert_eq!(
        apply_surface(&default, &patch, SurfaceActor::User, 10, &ByteEstimate, 1)
            .err()
            .unwrap()
            .code,
        "surface_capacity"
    );
    let id = notes.entries[0].entry_id.clone();
    let lock = SurfacePatch {
        expected_revision: 1,
        reason: "fixture".to_owned(),
        operations: vec![
            SurfaceOp::Lock {
                entry_id: id,
                locked: true,
            },
            SurfaceOp::AutoEdit { enabled: true },
        ],
    };
    let notes = apply_surface(&notes, &lock, SurfaceActor::User, 11, &ByteEstimate, 12_800)
        .unwrap()
        .next;
    let rewrite = SurfacePatch {
        expected_revision: 2,
        reason: "fixture".to_owned(),
        operations: vec![SurfaceOp::Rewrite {
            entries: vec![note("保留自己的话题")],
        }],
    };
    let notes = apply_surface(
        &notes,
        &rewrite,
        SurfaceActor::Foreground,
        12,
        &ByteEstimate,
        12_800,
    )
    .unwrap()
    .next;
    assert_eq!(notes.entries.len(), 2);
    assert!(notes.entries[0].locked);
    assert_eq!(notes.entries[0].text, "少一些冷笑话");
    assert!(
        surface_stats(&notes, &ByteEstimate, 2)
            .unwrap()
            .used_percent
            > 100
    );
}

#[test]
fn structured_reality_rejects_spoofed_facts_and_invalid_sources() {
    let fragment = SourceFragment {
        source_id: "p".to_owned(),
        seq: 1,
        turn_id: "t".to_owned(),
        role: Role::User,
        kind: ContentKind::Joke,
        created_at: 1,
        text: "猫统治世界".to_owned(),
    };
    let range = SequenceRange {
        from_seq: 1,
        to_seq: 1,
    };
    let part = ArchivePart {
        range: range.clone(),
        fragments: vec![fragment],
        reference_only: Vec::new(),
    };
    let node = |id: &str| DraftNode {
        local_id: id.to_owned(),
        title: "玩笑".to_owned(),
        summary: "猫统治世界".to_owned(),
        source_ids: vec!["p".to_owned()],
        keywords: Vec::new(),
        triggers: Vec::new(),
        topics: Vec::new(),
    };
    let mut output = CompactionOutput {
        schema_version: 1,
        range,
        volume: node("v"),
        chapters: vec![DraftChapter {
            node: node("c"),
            sections: vec![node("s")],
        }],
        memories: vec![DraftMemory {
            local_id: "m".to_owned(),
            memory_type: "fixture".to_owned(),
            content: "猫统治世界".to_owned(),
            reality: Reality::Joke,
            confidence: 0.9,
            importance: 0.5,
            source_ids: vec!["p".to_owned()],
            tags: Vec::new(),
            aliases: Vec::new(),
            quote: Some("猫统治世界".to_owned()),
        }],
        open_topics: Vec::new(),
        relations: Vec::new(),
    };
    validate_compaction(&output, &part).unwrap();
    for false_label in [Reality::UserStated, Reality::Verified] {
        output.memories[0].reality = false_label;
        assert!(validate_compaction(&output, &part).is_err());
    }
    output.memories[0].reality = Reality::Joke;
    output.memories[0].source_ids = vec!["other-scope".to_owned()];
    assert!(validate_compaction(&output, &part).is_err());
}
