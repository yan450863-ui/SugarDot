use crate::{AppState, config::Runtime};
use memory_core::{Error, Result, SearchHit, SearchRequest, Storage};
use memory_storage::ProviderMeasurement;
use std::{
    collections::HashMap,
    time::{Duration, Instant},
};

pub(crate) async fn search(
    state: &AppState,
    runtime: &Runtime,
    request: &SearchRequest,
    timeout: Duration,
) -> Result<Vec<SearchHit>> {
    let lexical = state.store.search(request)?;
    let Some(provider) = runtime.embedding.as_ref() else {
        return Ok(lexical);
    };
    if request.query.trim().is_empty() {
        return Ok(lexical);
    }
    let query = request.query.clone();
    let inputs = [query];
    let started = Instant::now();
    let result = tokio::time::timeout(timeout, provider.embed(&inputs)).await;
    state.store.record_usage(
        "embedding",
        &ProviderMeasurement {
            failed: !matches!(result, Ok(Ok(_))),
            estimated_input: inputs[0].len(),
            elapsed_ms: started.elapsed().as_millis() as u64,
            ..Default::default()
        },
    )?;
    let Ok(Ok(mut vectors)) = result else {
        return Ok(lexical);
    };
    let Some(vector) = vectors.pop() else {
        return Ok(lexical);
    };
    let semantic = state
        .store
        .semantic_hits(request, provider.model_id(), &vector)?;
    let mut combined: HashMap<(String, &'static str), SearchHit> = HashMap::new();
    for hits in [lexical, semantic] {
        for (rank, mut hit) in hits.into_iter().enumerate() {
            let gain = 1.0 / (61 + rank) as f64;
            let label = match hit.kind {
                memory_core::HitKind::Node => "node",
                memory_core::HitKind::Memory => "memory",
                memory_core::HitKind::Source => "source",
            };
            let key = (hit.id.clone(), label);
            if let Some(existing) = combined.get_mut(&key) {
                existing.score += gain;
                existing.reason.push_str("+embedding_cosine");
            } else {
                hit.score = gain;
                combined.insert(key, hit);
            }
        }
    }
    let mut hits: Vec<_> = combined.into_values().collect();
    hits.sort_by(|left, right| {
        right
            .score
            .total_cmp(&left.score)
            .then_with(|| left.id.cmp(&right.id))
    });
    hits.truncate(request.limit);
    Ok(hits)
}

pub(crate) async fn index_batch(
    state: &AppState,
    runtime: &Runtime,
    scope: &str,
    limit: usize,
) -> Result<usize> {
    let provider = runtime.embedding.as_ref().ok_or_else(|| {
        Error::new(
            "provider_not_configured",
            "configure an authorized embedding provider first",
        )
    })?;
    let inputs =
        state
            .store
            .missing_embeddings(scope, provider.model_id(), provider.dimension(), limit)?;
    if inputs.is_empty() {
        return Ok(0);
    }
    let texts: Vec<_> = inputs.iter().map(|item| item.text.clone()).collect();
    let started = Instant::now();
    let vectors = provider.embed(&texts).await;
    state.store.record_usage(
        "embedding",
        &ProviderMeasurement {
            failed: vectors.is_err(),
            estimated_input: texts.iter().map(String::len).sum(),
            elapsed_ms: started.elapsed().as_millis() as u64,
            ..Default::default()
        },
    )?;
    state.store.save_embeddings(
        scope,
        provider.model_id(),
        provider.dimension(),
        &inputs,
        &vectors?,
    )
}
