mod artifacts;
mod embeddings;
mod export;
mod jobs;
mod lexical;
mod messages;
mod surface;

pub use artifacts::{CalendarGroup, MemoryPatch, Topic};
pub use embeddings::EmbeddingInput;
pub use export::*;
pub use jobs::*;
pub use messages::{SourceCorrection, SourceRevision};
pub use surface::SurfaceAccess;

use memory_core::{
    ArchiveStats, Error, Memory, Message, Result, SearchHit, SearchRequest, Storage, Surface, Turn,
    validate_id,
};
use rusqlite::{Connection, OptionalExtension, Transaction, TransactionBehavior, params};
use serde::{Serialize, de::DeserializeOwned};
use std::{
    path::Path,
    sync::{Mutex, MutexGuard},
    time::Duration,
};

pub const DATABASE_SCHEMA_VERSION: u32 = 1;
const APPLICATION_ID: u32 = 0x53444d45;
const MIGRATION: &str = include_str!("../migrations/001.sql");

pub struct SqliteStore {
    connection: Mutex<Connection>,
}

impl SqliteStore {
    pub fn open(path: &Path) -> Result<Self> {
        let connection = Connection::open(path).map_err(sql_error)?;
        Self::initialize(connection)
    }

    pub fn in_memory() -> Result<Self> {
        Self::initialize(Connection::open_in_memory().map_err(sql_error)?)
    }

    fn initialize(mut connection: Connection) -> Result<Self> {
        connection
            .busy_timeout(Duration::from_secs(5))
            .map_err(sql_error)?;
        let version: u32 = connection
            .pragma_query_value(None, "user_version", |row| row.get(0))
            .map_err(sql_error)?;
        let app_id: u32 = connection
            .pragma_query_value(None, "application_id", |row| row.get(0))
            .map_err(sql_error)?;
        if version > DATABASE_SCHEMA_VERSION || (version != 0 && app_id != APPLICATION_ID) {
            return Err(Error::new(
                "unsupported_database",
                "the database version or application ID is unsupported",
            ));
        }
        if version == 0 {
            let count: i64 = connection
                .query_row(
                    "SELECT count(*) FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%'",
                    [],
                    |row| row.get(0),
                )
                .map_err(sql_error)?;
            if count != 0 || app_id != 0 {
                return Err(Error::new(
                    "unsupported_database",
                    "an unrelated database cannot be initialized as a memory store",
                ));
            }
        }
        connection.execute_batch(
            "PRAGMA journal_mode=WAL; PRAGMA foreign_keys=ON; PRAGMA synchronous=FULL; PRAGMA secure_delete=ON; PRAGMA temp_store=MEMORY;"
        ).map_err(sql_error)?;
        if version == 0 {
            let transaction = connection
                .transaction_with_behavior(TransactionBehavior::Immediate)
                .map_err(sql_error)?;
            transaction.execute_batch(MIGRATION).map_err(sql_error)?;
            transaction
                .pragma_update(None, "application_id", APPLICATION_ID)
                .map_err(sql_error)?;
            transaction
                .pragma_update(None, "user_version", DATABASE_SCHEMA_VERSION)
                .map_err(sql_error)?;
            transaction.commit().map_err(sql_error)?;
        }
        Ok(Self {
            connection: Mutex::new(connection),
        })
    }

    fn lock(&self) -> Result<MutexGuard<'_, Connection>> {
        self.connection.lock().map_err(|_| {
            Error::new(
                "storage_unavailable",
                "the database connection is unavailable",
            )
        })
    }

    fn write<T>(&self, operation: impl FnOnce(&Transaction<'_>) -> Result<T>) -> Result<T> {
        let mut connection = self.lock()?;
        let transaction = connection
            .transaction_with_behavior(TransactionBehavior::Immediate)
            .map_err(sql_error)?;
        let result = operation(&transaction)?;
        transaction.commit().map_err(sql_error)?;
        Ok(result)
    }

    pub fn recover_interrupted_work(&self, now: i64) -> Result<()> {
        self.write(|transaction| {
            transaction.execute(
                "UPDATE turns SET complete=2 WHERE complete=0 AND EXISTS(
                    SELECT 1 FROM messages AS m WHERE m.scope=turns.scope AND
                    m.conversation_id=turns.conversation_id AND m.turn_id=turns.id AND m.state='draft')", [],
            ).map_err(sql_error)?;
            transaction.execute("UPDATE messages SET state='interrupted' WHERE state='draft'", []).map_err(sql_error)?;
            transaction.execute(
                "UPDATE jobs SET state='queued', next_attempt_at=?1, updated_at=?1, attempts=max(0,attempts-1)
                WHERE state IN ('running','staged','validated')", [now],
            ).map_err(sql_error)?;
            Ok(())
        })
    }

    pub fn settings<T: DeserializeOwned>(&self, name: &str) -> Result<Option<T>> {
        self.lock()?
            .query_row("SELECT value FROM settings WHERE name=?1", [name], |row| {
                row.get::<_, String>(0)
            })
            .optional()
            .map_err(sql_error)?
            .map(|text| decode(&text))
            .transpose()
    }

    pub fn set_settings(&self, name: &str, value: &impl Serialize) -> Result<()> {
        let value = encode(value)?;
        self.lock()?.execute(
            "INSERT INTO settings(name,value) VALUES(?1,?2) ON CONFLICT(name) DO UPDATE SET value=excluded.value",
            params![name,value],
        ).map_err(sql_error)?;
        Ok(())
    }

    pub fn set_background_access(
        &self,
        scope: &str,
        conversation: &str,
        allowed: bool,
        now: i64,
    ) -> Result<()> {
        validate_id(scope)?;
        validate_id(conversation)?;
        self.write(|transaction| {
            ensure_conversation(transaction, scope, conversation, now)?;
            transaction
                .execute(
                    "UPDATE conversations SET allow_background=?3 WHERE scope=?1 AND id=?2",
                    params![scope, conversation, allowed],
                )
                .map_err(sql_error)?;
            Ok(())
        })
    }

    pub fn background_allowed(&self, scope: &str, conversation: &str) -> Result<bool> {
        self.lock()?
            .query_row(
                "SELECT allow_background FROM conversations WHERE scope=?1 AND id=?2",
                params![scope, conversation],
                |row| row.get(0),
            )
            .optional()
            .map_err(sql_error)
            .map(|setting| setting.unwrap_or(true))
    }

    pub fn record_usage(&self, provider: &str, measurement: &ProviderMeasurement) -> Result<()> {
        self.lock()?.execute(
            "INSERT INTO provider_stats(provider,calls,failures,input_tokens,output_tokens,estimated_input,elapsed_ms)
             VALUES(?1,1,?2,?3,?4,?5,?6) ON CONFLICT(provider) DO UPDATE SET calls=calls+1,
             failures=failures+excluded.failures, input_tokens=input_tokens+excluded.input_tokens,
             output_tokens=output_tokens+excluded.output_tokens, estimated_input=estimated_input+excluded.estimated_input,
             elapsed_ms=elapsed_ms+excluded.elapsed_ms",
            params![provider,measurement.failed,integer(measurement.input_tokens)?,integer(measurement.output_tokens)?,
                integer(measurement.estimated_input)?,integer(measurement.elapsed_ms)?],
        ).map_err(sql_error)?;
        Ok(())
    }

    pub fn statistics(&self, scope: &str) -> Result<DatabaseStats> {
        validate_id(scope)?;
        let db = self.lock()?;
        let table_count = |sql| {
            db.query_row(sql, [scope], |row| count(row, 0))
                .map_err(sql_error)
        };
        let providers = db.prepare(
            "SELECT provider,calls,failures,input_tokens,output_tokens,estimated_input,elapsed_ms FROM provider_stats ORDER BY provider"
        ).map_err(sql_error)?.query_map([], |row| Ok(ProviderTotals {
            provider: row.get(0)?, calls: unsigned(row,1)?, failures: unsigned(row,2)?,
            input_tokens: unsigned(row,3)?, output_tokens: unsigned(row,4)?, estimated_input: count(row,5)?, elapsed_ms: unsigned(row,6)?,
        })).map_err(sql_error)?.collect::<rusqlite::Result<Vec<_>>>().map_err(sql_error)?;
        Ok(DatabaseStats {
            messages: table_count("SELECT count(*) FROM messages WHERE scope=?1")?,
            volumes: table_count("SELECT count(*) FROM artifacts WHERE scope=?1 AND level=1")?,
            memories: table_count(
                "SELECT count(*) FROM artifacts WHERE scope=?1 AND kind='memory'",
            )?,
            pending_jobs: table_count(
                "SELECT count(*) FROM jobs WHERE scope=?1 AND state IN ('queued','running','retry_wait','staged','validated')",
            )?,
            providers,
        })
    }

    pub fn record_trace(
        &self,
        scope: &str,
        now: i64,
        trace: &[memory_core::RecallTrace],
    ) -> Result<()> {
        let metadata: Vec<_> = trace
            .iter()
            .map(|entry| {
                (
                    &entry.hit.id,
                    &entry.hit.source_ids,
                    entry.hit.score,
                    entry.injected,
                    &entry.reason,
                )
            })
            .collect();
        self.write(|transaction| {
            ensure_scope(transaction, scope, now)?;
            transaction.execute("INSERT INTO retrieval_traces(scope,created_at,data) VALUES(?1,?2,?3)",
                params![scope,now,encode(&metadata)?]).map_err(sql_error)?;
            transaction.execute(
                "DELETE FROM retrieval_traces WHERE scope=?1 AND rowid < coalesce(
                 (SELECT min(rowid) FROM (SELECT rowid FROM retrieval_traces WHERE scope=?1 ORDER BY rowid DESC LIMIT 200)),0)",
                [scope],
            ).map_err(sql_error)?;
            Ok(())
        })
    }
}

impl Storage for SqliteStore {
    fn message(&self, scope: &str, id: &str) -> Result<Message> {
        validate_id(scope)?;
        validate_id(id)?;
        messages::select_message(&*self.lock()?, scope, id)
    }

    fn recent_turns(&self, scope: &str, conversation: &str, max_turns: usize) -> Result<Vec<Turn>> {
        messages::select_turns(&*self.lock()?, scope, conversation, Some(max_turns))
    }

    fn search(&self, request: &SearchRequest) -> Result<Vec<SearchHit>> {
        request.validate()?;
        artifacts::search(&*self.lock()?, request)
    }

    fn pinned(&self, scope: &str, limit: usize) -> Result<Vec<Memory>> {
        artifacts::select_pinned(&*self.lock()?, scope, limit)
    }

    fn surface(&self, scope: &str) -> Result<Surface> {
        validate_id(scope)?;
        surface::select_surface(&*self.lock()?, scope)
    }

    fn archive_stats(&self, scope: &str, conversation: &str) -> Result<ArchiveStats> {
        messages::archive_stats(&*self.lock()?, scope, conversation)
    }
}

#[derive(Debug, Clone, Default, Serialize)]
pub struct ProviderMeasurement {
    pub failed: bool,
    pub input_tokens: u64,
    pub output_tokens: u64,
    pub estimated_input: usize,
    pub elapsed_ms: u64,
}

#[derive(Debug, Clone, Serialize)]
pub struct ProviderTotals {
    pub provider: String,
    pub calls: u64,
    pub failures: u64,
    pub input_tokens: u64,
    pub output_tokens: u64,
    pub estimated_input: usize,
    pub elapsed_ms: u64,
}

#[derive(Debug, Clone, Serialize)]
pub struct DatabaseStats {
    pub messages: usize,
    pub volumes: usize,
    pub memories: usize,
    pub pending_jobs: usize,
    pub providers: Vec<ProviderTotals>,
}

pub(crate) fn ensure_scope(connection: &Connection, scope: &str, now: i64) -> Result<()> {
    validate_id(scope)?;
    connection.execute("INSERT OR IGNORE INTO profiles(scope,user_id,persona_id,created_at) VALUES(?1,?1,?1,?2)",
        params![scope,now]).map_err(sql_error)?;
    Ok(())
}

pub(crate) fn ensure_conversation(
    connection: &Connection,
    scope: &str,
    conversation: &str,
    now: i64,
) -> Result<()> {
    ensure_scope(connection, scope, now)?;
    connection
        .execute(
            "INSERT OR IGNORE INTO conversations(scope,id) VALUES(?1,?2)",
            params![scope, conversation],
        )
        .map_err(sql_error)?;
    Ok(())
}

pub(crate) fn encode(value: &impl Serialize) -> Result<String> {
    serde_json::to_string(value)
        .map_err(|_| Error::new("serialization_error", "could not serialize database data"))
}

pub(crate) fn decode<T: DeserializeOwned>(text: &str) -> Result<T> {
    serde_json::from_str(text).map_err(|_| {
        Error::new(
            "invalid_stored_data",
            "database contains invalid structured data",
        )
    })
}

pub(crate) fn sql_error(error: rusqlite::Error) -> Error {
    use rusqlite::ErrorCode;
    match error.sqlite_error_code() {
        Some(ErrorCode::DatabaseBusy | ErrorCode::DatabaseLocked) => Error {
            code: "database_busy",
            message: "database is busy".to_owned(),
            retryable: true,
        },
        Some(ErrorCode::ConstraintViolation) => {
            Error::conflict("database relationship or uniqueness constraint rejected the operation")
        }
        _ => {
            if cfg!(debug_assertions) {
                eprintln!(
                    "SQLite error: {}",
                    error
                        .sqlite_error_code()
                        .map_or_else(|| "query".to_owned(), |code| format!("{code:?}"))
                );
            }
            Error::new("storage_error", "database operation failed")
        }
    }
}

pub(crate) fn cursor_number(cursor: Option<&str>) -> Result<i64> {
    cursor
        .unwrap_or("0")
        .parse::<i64>()
        .ok()
        .filter(|value| *value >= 0)
        .ok_or_else(|| Error::invalid("incorrect pagination cursor"))
}

fn count(row: &rusqlite::Row<'_>, index: usize) -> rusqlite::Result<usize> {
    let value: i64 = row.get(index)?;
    usize::try_from(value).map_err(|_| rusqlite::Error::IntegralValueOutOfRange(index, value))
}

fn unsigned(row: &rusqlite::Row<'_>, index: usize) -> rusqlite::Result<u64> {
    let value: i64 = row.get(index)?;
    u64::try_from(value).map_err(|_| rusqlite::Error::IntegralValueOutOfRange(index, value))
}

fn integer(value: impl TryInto<i64>) -> Result<i64> {
    value
        .try_into()
        .map_err(|_| Error::invalid("numeric value exceeds database range"))
}
