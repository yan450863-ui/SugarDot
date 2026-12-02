use memory_core::{
    ArchivePart, Error, Message, Result, SequenceRange, SourceFragment, TokenCounter,
};
use std::collections::HashSet;

pub(crate) fn partition(
    sources: &[Message],
    cap: usize,
    overlap: usize,
    counter: &dyn TokenCounter,
) -> Result<Vec<ArchivePart>> {
    if cap < 192 {
        return Err(Error::new(
            "memory_context_too_small",
            "archive model has insufficient space for input",
        ));
    }
    let owned_cap = cap.saturating_sub(overlap);
    let mut groups = Vec::new();
    let mut part = Vec::new();
    let mut spent = 0usize;
    let mut runs = sources.chunk_by(|left, right| left.turn_id == right.turn_id);
    for turn in runs.by_ref() {
        let mut pieces = Vec::new();
        for source in turn {
            pieces.extend(fragments(source, owned_cap, counter)?);
        }
        let turn_cost = pieces.iter().map(|piece| piece.1).sum::<usize>();
        if !part.is_empty() && turn_cost <= owned_cap && spent.saturating_add(turn_cost) > owned_cap
        {
            groups.push(std::mem::take(&mut part));
            spent = 0;
        }
        for (fragment, cost) in pieces {
            if !part.is_empty() && (spent.saturating_add(cost) > owned_cap || part.len() >= 100) {
                groups.push(std::mem::take(&mut part));
                spent = 0;
            }
            spent += cost;
            part.push(fragment);
        }
    }
    if !part.is_empty() {
        groups.push(part);
    }
    let mut previous: Vec<SourceFragment> = Vec::new();
    let mut result = Vec::new();
    for fragments in groups {
        let mut reference_only = Vec::new();
        let owned: HashSet<_> = fragments
            .iter()
            .map(|fragment| fragment.source_id.as_str())
            .collect();
        let mut reference_tokens = 0usize;
        for fragment in previous.iter().rev() {
            if owned.contains(fragment.source_id.as_str()) {
                continue;
            }
            let cost = cost(counter, fragment)?;
            if reference_tokens.saturating_add(cost) > overlap {
                break;
            }
            reference_tokens += cost;
            reference_only.push(fragment.clone());
        }
        reference_only.reverse();
        let range = SequenceRange {
            from_seq: fragments
                .iter()
                .map(|fragment| fragment.seq)
                .min()
                .unwrap_or(0),
            to_seq: fragments
                .iter()
                .map(|fragment| fragment.seq)
                .max()
                .unwrap_or(0),
        };
        previous.clone_from(&fragments);
        result.push(ArchivePart {
            range,
            fragments,
            reference_only,
        });
    }
    Ok(result)
}

fn fragments(
    source: &Message,
    cap: usize,
    counter: &dyn TokenCounter,
) -> Result<Vec<(SourceFragment, usize)>> {
    let mut fragment = SourceFragment {
        source_id: source.id.clone(),
        seq: source.seq,
        turn_id: source.turn_id.clone(),
        role: source.role,
        kind: source.kind,
        created_at: source.created_at,
        text: source.content.clone(),
    };
    let full = cost(counter, &fragment)?;
    if full <= cap {
        return Ok(vec![(fragment, full)]);
    }
    let boundaries: Vec<_> = source
        .content
        .char_indices()
        .map(|(index, _)| index)
        .chain(std::iter::once(source.content.len()))
        .collect();
    let mut pieces = Vec::new();
    let mut start = 0;
    while start + 1 < boundaries.len() {
        let mut low = start + 1;
        let mut high = (low + cap * 4).min(boundaries.len() - 1);
        let mut best = None;
        while low <= high {
            let middle = low + (high - low) / 2;
            fragment.text = source.content[boundaries[start]..boundaries[middle]].to_owned();
            let count = cost(counter, &fragment)?;
            if count <= cap {
                best = Some((middle, fragment.clone(), count));
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        let (next, part, count) = best.ok_or_else(|| {
            Error::new(
                "memory_context_too_small",
                "source metadata exceeds the archive part budget",
            )
        })?;
        pieces.push((part, count));
        start = next;
    }
    Ok(pieces)
}

fn cost(counter: &dyn TokenCounter, fragment: &SourceFragment) -> Result<usize> {
    let encoded = serde_json::to_string(fragment)
        .map_err(|_| Error::new("serialization_error", "could not encode archive source"))?;
    Ok(counter.count(&encoded)?.saturating_add(8))
}
