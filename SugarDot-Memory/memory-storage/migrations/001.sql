CREATE TABLE profiles (
    scope TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    persona_id TEXT NOT NULL,
    created_at INTEGER NOT NULL
);

CREATE TABLE conversations (
    scope TEXT NOT NULL REFERENCES profiles(scope),
    id TEXT NOT NULL,
    next_seq INTEGER NOT NULL DEFAULT 1,
    allow_background INTEGER NOT NULL DEFAULT 1 CHECK(allow_background IN (0,1)),
    PRIMARY KEY(scope, id)
) WITHOUT ROWID;

CREATE TABLE turns (
    scope TEXT NOT NULL,
    conversation_id TEXT NOT NULL,
    id TEXT NOT NULL,
    first_seq INTEGER NOT NULL,
    last_seq INTEGER NOT NULL,
    complete INTEGER NOT NULL DEFAULT 0 CHECK(complete IN (0,1,2)),
    archive_state TEXT NOT NULL DEFAULT 'active' CHECK(archive_state IN ('active','pending_archive','archived')),
    PRIMARY KEY(scope, conversation_id, id),
    FOREIGN KEY(scope, conversation_id) REFERENCES conversations(scope, id)
) WITHOUT ROWID;
CREATE INDEX open_turns ON turns(scope, conversation_id) WHERE complete=0;
CREATE INDEX active_turns ON turns(scope, conversation_id, last_seq DESC)
    WHERE complete=1 AND archive_state='active';
CREATE INDEX unarchived_turns ON turns(scope, conversation_id, first_seq)
    WHERE complete=1 AND archive_state<>'archived';

CREATE TABLE messages (
    rowid INTEGER PRIMARY KEY AUTOINCREMENT,
    scope TEXT NOT NULL,
    id TEXT NOT NULL,
    conversation_id TEXT NOT NULL,
    turn_id TEXT NOT NULL,
    seq INTEGER NOT NULL CHECK(seq>0),
    role TEXT NOT NULL CHECK(role IN ('user','assistant','tool')),
    kind TEXT NOT NULL,
    content TEXT NOT NULL,
    state TEXT NOT NULL CHECK(state IN ('draft','interrupted','complete')),
    archive_state TEXT NOT NULL DEFAULT 'active' CHECK(archive_state IN ('active','pending_archive','archived')),
    created_at INTEGER NOT NULL,
    token_count INTEGER NOT NULL CHECK(token_count>=0),
    tokenizer_id TEXT NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    complete_turn INTEGER NOT NULL CHECK(complete_turn IN (0,1)),
    ingest_hash TEXT NOT NULL,
    UNIQUE(scope,id),
    UNIQUE(scope,conversation_id,seq),
    FOREIGN KEY(scope,conversation_id,turn_id) REFERENCES turns(scope,conversation_id,id)
);
CREATE INDEX turn_messages ON messages(scope,conversation_id,turn_id,seq);
CREATE INDEX message_dates ON messages(scope,created_at,seq);
CREATE INDEX message_collection ON messages(scope,conversation_id,archive_state,state);
CREATE VIRTUAL TABLE message_fts USING fts5(scope_key, terms);
INSERT INTO message_fts(message_fts,rank) VALUES('secure-delete',1);
CREATE TRIGGER message_fts_delete AFTER DELETE ON messages
    BEGIN DELETE FROM message_fts WHERE rowid=old.rowid; END;

CREATE TABLE source_revisions (
    scope TEXT NOT NULL,
    message_id TEXT NOT NULL,
    revision INTEGER NOT NULL CHECK(revision>0),
    replaced_at INTEGER NOT NULL,
    body TEXT NOT NULL CHECK(json_valid(body)),
    PRIMARY KEY(scope,message_id,revision),
    FOREIGN KEY(scope,message_id) REFERENCES messages(scope,id) ON DELETE CASCADE
) WITHOUT ROWID;

CREATE TABLE deleted_sources (
    scope TEXT NOT NULL REFERENCES profiles(scope),
    id TEXT NOT NULL,
    deleted_at INTEGER NOT NULL,
    PRIMARY KEY(scope,id)
) WITHOUT ROWID;

CREATE TABLE jobs (
    rowid INTEGER PRIMARY KEY AUTOINCREMENT,
    scope TEXT NOT NULL,
    id TEXT NOT NULL,
    conversation_id TEXT NOT NULL,
    from_seq INTEGER NOT NULL,
    to_seq INTEGER NOT NULL,
    watermark INTEGER NOT NULL,
    source_hash TEXT NOT NULL,
    rule_hash TEXT NOT NULL,
    rule_version TEXT NOT NULL,
    rule_text TEXT NOT NULL,
    schema_text TEXT NOT NULL,
    state TEXT NOT NULL CHECK(state IN ('queued','running','staged','validated','committed','retry_wait','failed','cancelled')),
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    last_error TEXT,
    before_tokens INTEGER NOT NULL,
    retained_tokens INTEGER NOT NULL,
    finished_parts INTEGER NOT NULL DEFAULT 0,
    UNIQUE(scope,id),
    UNIQUE(scope,conversation_id,from_seq,to_seq,source_hash,rule_hash),
    FOREIGN KEY(scope,conversation_id) REFERENCES conversations(scope,id)
);
CREATE UNIQUE INDEX scope_job ON jobs(scope) WHERE state IN ('queued','running','staged','validated','retry_wait');
CREATE INDEX runnable_jobs ON jobs(next_attempt_at,rowid) WHERE state IN ('queued','retry_wait');
CREATE TABLE job_sources (
    scope TEXT NOT NULL,
    job_id TEXT NOT NULL,
    message_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    PRIMARY KEY(scope,job_id,position),
    UNIQUE(scope,job_id,message_id),
    FOREIGN KEY(scope,job_id) REFERENCES jobs(scope,id) ON DELETE CASCADE,
    FOREIGN KEY(scope,message_id) REFERENCES messages(scope,id)
) WITHOUT ROWID;
CREATE INDEX jobs_by_source ON job_sources(scope,message_id,job_id);
CREATE TABLE job_parts (
    scope TEXT NOT NULL,
    job_id TEXT NOT NULL,
    part INTEGER NOT NULL,
    state TEXT NOT NULL CHECK(state IN ('queued','staged','validated','quarantined')),
    request TEXT NOT NULL CHECK(json_valid(request)),
    output TEXT,
    PRIMARY KEY(scope,job_id,part),
    FOREIGN KEY(scope,job_id) REFERENCES jobs(scope,id) ON DELETE CASCADE
) WITHOUT ROWID;
CREATE TABLE archive_cursors (
    scope TEXT NOT NULL,
    conversation_id TEXT NOT NULL,
    highest_committed_seq INTEGER NOT NULL,
    PRIMARY KEY(scope,conversation_id),
    FOREIGN KEY(scope,conversation_id) REFERENCES conversations(scope,id)
) WITHOUT ROWID;

CREATE TABLE artifacts (
    rowid INTEGER PRIMARY KEY AUTOINCREMENT,
    scope TEXT NOT NULL REFERENCES profiles(scope),
    id TEXT NOT NULL,
    kind TEXT NOT NULL CHECK(kind IN ('node','memory')),
    parent_id TEXT,
    origin_job TEXT,
    surface_origin TEXT,
    level INTEGER NOT NULL DEFAULT 0 CHECK(level BETWEEN 0 AND 3),
    from_time INTEGER NOT NULL,
    to_time INTEGER,
    reality TEXT NOT NULL,
    state TEXT NOT NULL DEFAULT 'active' CHECK(state IN ('active','muted','superseded')),
    pinned INTEGER NOT NULL DEFAULT 0 CHECK(pinned IN (0,1)),
    body TEXT NOT NULL CHECK(json_valid(body)),
    UNIQUE(scope,id),
    FOREIGN KEY(scope,parent_id) REFERENCES artifacts(scope,id) ON DELETE CASCADE,
    FOREIGN KEY(scope,origin_job) REFERENCES jobs(scope,id) ON DELETE CASCADE
);
CREATE INDEX directory_nodes ON artifacts(scope,kind,parent_id,rowid);
CREATE INDEX artifact_dates ON artifacts(scope,kind,from_time,rowid);
CREATE INDEX pinned_artifacts ON artifacts(scope,pinned,from_time DESC) WHERE state='active';
CREATE INDEX artifacts_by_job ON artifacts(scope,origin_job);
CREATE INDEX artifacts_by_surface ON artifacts(scope,surface_origin);
CREATE VIRTUAL TABLE artifact_fts USING fts5(scope_key, terms);
INSERT INTO artifact_fts(artifact_fts,rank) VALUES('secure-delete',1);
CREATE TRIGGER artifact_fts_delete AFTER DELETE ON artifacts
    BEGIN DELETE FROM artifact_fts WHERE rowid=old.rowid; END;
CREATE TABLE artifact_sources (
    scope TEXT NOT NULL,
    artifact_id TEXT NOT NULL,
    message_id TEXT NOT NULL,
    PRIMARY KEY(scope,artifact_id,message_id),
    FOREIGN KEY(scope,artifact_id) REFERENCES artifacts(scope,id) ON DELETE CASCADE,
    FOREIGN KEY(scope,message_id) REFERENCES messages(scope,id)
) WITHOUT ROWID;
CREATE INDEX artifacts_by_source ON artifact_sources(scope,message_id,artifact_id);
CREATE TABLE topic_nodes (
    scope TEXT NOT NULL,
    topic TEXT NOT NULL,
    node_id TEXT NOT NULL,
    PRIMARY KEY(scope,topic,node_id),
    FOREIGN KEY(scope,node_id) REFERENCES artifacts(scope,id) ON DELETE CASCADE
) WITHOUT ROWID;
CREATE INDEX topics_by_node ON topic_nodes(scope,node_id,topic);
CREATE TABLE edges (
    scope TEXT NOT NULL,
    from_id TEXT NOT NULL,
    to_id TEXT NOT NULL,
    relation TEXT NOT NULL,
    PRIMARY KEY(scope,from_id,to_id,relation),
    FOREIGN KEY(scope,from_id) REFERENCES artifacts(scope,id) ON DELETE CASCADE,
    FOREIGN KEY(scope,to_id) REFERENCES artifacts(scope,id) ON DELETE CASCADE
) WITHOUT ROWID;
CREATE TABLE forgotten_memories (
    scope TEXT NOT NULL REFERENCES profiles(scope),
    fingerprint TEXT NOT NULL,
    PRIMARY KEY(scope,fingerprint)
) WITHOUT ROWID;

CREATE TABLE embeddings (
    scope TEXT NOT NULL REFERENCES profiles(scope),
    item_id TEXT NOT NULL,
    item_kind TEXT NOT NULL CHECK(item_kind IN ('source','memory','node')),
    model_id TEXT NOT NULL,
    dimension INTEGER NOT NULL CHECK(dimension>0),
    content_hash TEXT NOT NULL,
    vector BLOB NOT NULL,
    PRIMARY KEY(scope,item_kind,item_id)
) WITHOUT ROWID;
CREATE INDEX embedding_model ON embeddings(scope,model_id,dimension,item_kind,item_id);
CREATE TRIGGER artifact_embedding_delete AFTER DELETE ON artifacts
    BEGIN DELETE FROM embeddings WHERE scope=old.scope AND item_id=old.id AND item_kind=old.kind; END;
CREATE TRIGGER message_embedding_delete AFTER DELETE ON messages
    BEGIN DELETE FROM embeddings WHERE scope=old.scope AND item_id=old.id AND item_kind='source'; END;

CREATE TABLE surfaces (
    scope TEXT PRIMARY KEY REFERENCES profiles(scope),
    revision INTEGER NOT NULL,
    auto_edit INTEGER NOT NULL CHECK(auto_edit IN (0,1)),
    entries TEXT NOT NULL CHECK(json_valid(entries))
) WITHOUT ROWID;
CREATE TABLE surface_revisions (
    scope TEXT NOT NULL REFERENCES profiles(scope),
    revision INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    actor TEXT NOT NULL,
    reason TEXT NOT NULL,
    snapshot TEXT NOT NULL CHECK(json_valid(snapshot)),
    PRIMARY KEY(scope,revision)
) WITHOUT ROWID;
CREATE TABLE settings (
    name TEXT PRIMARY KEY,
    value TEXT NOT NULL CHECK(json_valid(value))
) WITHOUT ROWID;
CREATE TABLE provider_stats (
    provider TEXT PRIMARY KEY,
    calls INTEGER NOT NULL DEFAULT 0,
    failures INTEGER NOT NULL DEFAULT 0,
    input_tokens INTEGER NOT NULL DEFAULT 0,
    output_tokens INTEGER NOT NULL DEFAULT 0,
    estimated_input INTEGER NOT NULL DEFAULT 0,
    elapsed_ms INTEGER NOT NULL DEFAULT 0
) WITHOUT ROWID;
CREATE TABLE retrieval_traces (
    rowid INTEGER PRIMARY KEY AUTOINCREMENT,
    scope TEXT NOT NULL REFERENCES profiles(scope),
    created_at INTEGER NOT NULL,
    data TEXT NOT NULL CHECK(json_valid(data))
);
CREATE INDEX recall_trace_scope ON retrieval_traces(scope,rowid);
