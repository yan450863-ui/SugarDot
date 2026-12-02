use crate::{SqliteStore, artifacts, messages, sql_error};
use memory_core::{Error, Result, SearchHit, SearchRequest, sha256, validate_id};
use rusqlite::{Connection, OptionalExtension, params};

#[derive(Clone)]
pub struct EmbeddingInput {
    pub id: String,
    pub kind: String,
    pub text: String,
}

impl SqliteStore {
    pub fn missing_embeddings(
        &self,
        scope: &str,
        model: &str,
        dimension: usize,
        limit: usize,
    ) -> Result<Vec<EmbeddingInput>> {
        validate_id(scope)?;
        let db = self.lock()?;
        let limit = limit.clamp(1, 32);
        let mut stmt = db.prepare(
            "SELECT a.id,a.kind,CASE WHEN a.kind='memory' THEN json_extract(a.body,'$.content')
             ELSE json_extract(a.body,'$.title')||' '||json_extract(a.body,'$.summary') END
             FROM artifacts a LEFT JOIN embeddings e ON (e.scope,e.item_kind,e.item_id)=(a.scope,a.kind,a.id)
             AND e.model_id=?2 AND e.dimension=?3 WHERE a.scope=?1 AND a.state='active' AND e.item_id IS NULL
             AND NOT EXISTS(SELECT 1 FROM artifact_sources s JOIN messages m ON (m.scope,m.id)=(s.scope,s.message_id)
                 JOIN conversations c ON (c.scope,c.id)=(m.scope,m.conversation_id)
                 WHERE (s.scope,s.artifact_id)=(a.scope,a.id) AND c.allow_background=0)
             ORDER BY a.rowid LIMIT ?4",
        ).map_err(sql_error)?;
        let mut found = stmt
            .query_map(
                params![scope, model, crate::integer(dimension)?, limit as i64],
                |row| {
                    Ok(EmbeddingInput {
                        id: row.get(0)?,
                        kind: row.get(1)?,
                        text: row.get(2)?,
                    })
                },
            )
            .map_err(sql_error)?
            .collect::<rusqlite::Result<Vec<_>>>()
            .map_err(sql_error)?;
        if found.len() < limit {
            let mut stmt = db.prepare(
                "SELECT m.id,m.content FROM messages m JOIN conversations c ON (c.scope,c.id)=(m.scope,m.conversation_id)
                 LEFT JOIN embeddings e ON (e.scope,e.item_id)=(m.scope,m.id) AND e.item_kind='source'
                 AND e.model_id=?2 AND e.dimension=?3 WHERE m.scope=?1 AND c.allow_background=1 AND m.state='complete'
                 AND e.item_id IS NULL ORDER BY m.rowid LIMIT ?4",
            ).map_err(sql_error)?;
            found.extend(
                stmt.query_map(
                    params![
                        scope,
                        model,
                        crate::integer(dimension)?,
                        (limit - found.len()) as i64
                    ],
                    |row| {
                        Ok(EmbeddingInput {
                            id: row.get(0)?,
                            kind: "source".to_owned(),
                            text: row.get(1)?,
                        })
                    },
                )
                .map_err(sql_error)?
                .collect::<rusqlite::Result<Vec<_>>>()
                .map_err(sql_error)?,
            );
        }
        for item in &mut found {
            item.text = bounded(&item.text);
        }
        Ok(found)
    }

    pub fn save_embeddings(
        &self,
        scope: &str,
        model: &str,
        dimension: usize,
        input: &[EmbeddingInput],
        vectors: &[Vec<f32>],
    ) -> Result<usize> {
        validate_id(scope)?;
        if input.len() != vectors.len()
            || !(1..=8192).contains(&dimension)
            || vectors.iter().any(|vector| {
                vector.len() != dimension || vector.iter().any(|value| !value.is_finite())
            })
        {
            return Err(Error::invalid("invalid embedding results"));
        }
        self.write(|db| {
            let mut saved = 0;
            for (item,vector) in input.iter().zip(vectors) {
                let Some(current) = current_for_embedding(db, scope, item)? else { continue; };
                if bounded(&current) != item.text { continue; }
                let bytes: Vec<_> = vector.iter().flat_map(|value| value.to_le_bytes()).collect();
                db.execute("INSERT INTO embeddings(scope,item_id,item_kind,model_id,dimension,content_hash,vector)
                    VALUES(?1,?2,?3,?4,?5,?6,?7) ON CONFLICT(scope,item_kind,item_id) DO UPDATE SET
                    model_id=excluded.model_id,dimension=excluded.dimension,content_hash=excluded.content_hash,vector=excluded.vector",
                    params![scope,item.id,item.kind,model,dimension as i64,sha256(&item.text),bytes]).map_err(sql_error)?;
                saved += 1;
            }
            Ok(saved)
        })
    }

    pub fn semantic_hits(
        &self,
        request: &SearchRequest,
        model: &str,
        query: &[f32],
    ) -> Result<Vec<SearchHit>> {
        request.validate()?;
        if query.is_empty() || query.len() > 8192 || query.iter().any(|value| !value.is_finite()) {
            return Err(Error::invalid("invalid query embedding"));
        }
        let db = self.lock()?;
        let mut stmt = db.prepare(
            "SELECT item_id,item_kind,vector FROM embeddings WHERE scope=?1 AND model_id=?2 AND dimension=?3
            ORDER BY item_kind,item_id LIMIT ?4",
        ).map_err(sql_error)?;
        let scan_limit = (8_388_608 / (query.len() * 4)).clamp(64, 4096) as i64;
        let rows = stmt
            .query_map(
                params![request.scope_id, model, query.len() as i64, scan_limit],
                |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, Vec<u8>>(2)?,
                    ))
                },
            )
            .map_err(sql_error)?;
        let mut ranked = Vec::new();
        for row in rows {
            let (id, kind, memory) = row.map_err(sql_error)?;
            let score: f32 = memory
                .chunks_exact(4)
                .zip(query)
                .map(|(bytes, weight)| {
                    let value = f32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
                    value * weight
                })
                .sum();
            if memory.len() == query.len() * 4 && score >= 0.3 {
                ranked.push((id, kind, score));
            }
        }
        ranked.sort_by(|left, right| {
            right
                .2
                .total_cmp(&left.2)
                .then_with(|| left.0.cmp(&right.0))
        });
        let mut out = Vec::new();
        let scope = &request.scope_id;
        for (id, kind, score) in ranked.into_iter().take(request.limit.saturating_mul(8)) {
            let hit = if kind == "source" {
                let Some(message) = messages::optional_message(&db, scope, &id)? else {
                    continue;
                };
                if request.filters.tag.is_some()
                    || request
                        .filters
                        .conversation_id
                        .as_ref()
                        .is_some_and(|convo| *convo != message.conversation_id)
                {
                    continue;
                }
                artifacts::source_hit(message, f64::from(score), "embedding_cosine")
            } else {
                let text: Option<String> = db.query_row("SELECT body FROM artifacts a
                    WHERE scope=?1 AND id=?2 AND state='active'
                    AND (?3 IS NULL OR EXISTS(SELECT 1 FROM artifact_sources s JOIN messages m ON (s.scope,s.message_id)=(m.scope,m.id)
                        WHERE (s.scope,s.artifact_id)=(a.scope,a.id) AND m.conversation_id=?3))
                    AND (?4 IS NULL OR EXISTS(SELECT 1 FROM topic_nodes WHERE scope=?1 AND node_id=?2 AND topic=?4)
                        OR EXISTS(SELECT 1 FROM json_each(a.body,'$.tags') WHERE value=?4))",
                    params![scope,id,request.filters.conversation_id,request.filters.tag], |row| row.get(0)).optional().map_err(sql_error)?;
                let Some(text) = text else {
                    continue;
                };
                artifacts::artifact_hit(
                    &db,
                    scope,
                    &kind,
                    &text,
                    f64::from(score),
                    "embedding_cosine",
                    request.depth,
                )?
            };
            if (!request.filters.include_fiction && hit.reality.fictional())
                || request.filters.from.is_some_and(|from| hit.to_time < from)
                || request.filters.to.is_some_and(|to| hit.from_time > to)
            {
                continue;
            }
            out.push(hit);
            if out.len() == request.limit {
                break;
            }
        }
        Ok(out)
    }
}

fn bounded(text: &str) -> String {
    text.chars().take(8192).collect()
}

fn current_for_embedding(
    db: &Connection,
    scope: &str,
    item: &EmbeddingInput,
) -> Result<Option<String>> {
    let sql = if item.kind == "source" {
        "SELECT m.content FROM messages m JOIN conversations c ON (c.scope,c.id)=(m.scope,m.conversation_id)
         WHERE m.scope=?1 AND m.id=?2 AND c.allow_background=1 AND m.state='complete' AND ?3='source'"
    } else {
        "SELECT CASE WHEN a.kind='memory' THEN json_extract(a.body,'$.content')
            ELSE json_extract(a.body,'$.title')||' '||json_extract(a.body,'$.summary') END FROM artifacts a
         WHERE a.scope=?1 AND a.id=?2 AND a.kind=?3 AND a.state='active' AND NOT EXISTS(
            SELECT 1 FROM artifact_sources s JOIN messages m ON (m.scope,m.id)=(s.scope,s.message_id)
            JOIN conversations c ON (c.scope,c.id)=(m.scope,m.conversation_id)
            WHERE (s.scope,s.artifact_id)=(a.scope,a.id) AND c.allow_background=0)"
    };
    db.query_row(sql, params![scope, item.id, item.kind], |row| row.get(0))
        .optional()
        .map_err(sql_error)
}
