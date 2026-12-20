import { matchSearchSource } from './query.js'

const TRACKING = /^(utm_.+|gclid|fbclid|msclkid)$/i
const REFERENCE_HOSTS = ['who.int', 'europa.eu', 'doi.org', 'w3.org', 'rfc-editor.org', 'developer.mozilla.org', 'developer.android.com', 'developer.android.google.cn']

function compact(value, limit) {
  if (typeof value !== 'string') return undefined
  const chars = Array.from(value.replace(/\s+/gu, ' ').trim())
  if (!chars.length) return undefined
  return chars.length <= limit ? chars.join('') : chars.slice(0, limit - 1).join('') + '…'
}

function sourceUrl(value) {
  try {
    const url = new URL(value)
    if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password || url.href.length > 2048) return
    url.hash = ''
    for (const key of [...url.searchParams.keys()]) {
      if (TRACKING.test(key)) url.searchParams.delete(key)
    }
    return url
  } catch { return undefined }
}

// Prefer institutional or reference sources when present. Domain signals say nothing about whether a claim is true.
function trust(url) {
  const host = url.hostname.toLowerCase().replace(/\.$/, '')
  if (/(?:^|\.)gov(?:\.[a-z]{2})?$/.test(host) || REFERENCE_HOSTS.some(name => host === name || host.endsWith(`.${name}`))) return 2
  return /(?:^|\.)(?:edu(?:\.[a-z]{2})?|ac\.[a-z]{2})$/.test(host) ? 1 : 0
}

export function rankSearchResults(result, maximum, plan) {
  const byUrl = new Map()
  const candidates = Array.isArray(result.sources) ? result.sources : []
  for (const item of candidates) {
    const url = sourceUrl(item?.url)
    if (!url) continue
    if (plan && !matchSearchSource(plan, url, item)) continue
    // Use a sorted copy only for comparison. The citation must keep its original parameter order.
    const params = new URLSearchParams(url.search)
    params.sort()
    const key = `${url.host}${url.pathname.replace(/\/$/, '')}?${params}`
    const title = compact(item.title, 160)
    const snippet = compact(item.summary || item.snippet, 320)
    const publishedAt = compact(item.publishedAt, 40)
    const previous = byUrl.get(key)
    if (previous) {
      if (url.protocol === 'https:') previous.url = url.href
      previous.title ??= title
      if ((snippet?.length ?? 0) > (previous.snippet?.length ?? 0)) previous.snippet = snippet
      previous.publishedAt ??= publishedAt
      continue
    }
    byUrl.set(key, { url: url.href, title, snippet, publishedAt, score: trust(url) })
  }
  const sorted = [...byUrl.values()].sort((a, b) => b.score - a.score)
  // Keep the best hit from each publisher first within the same authority tier.
  if (plan && !plan.site && sorted.length > maximum) {
    const hosts = new Set()
    for (const hit of sorted) {
      const host = new URL(hit.url).hostname.replace(/^(?:m|www)\./, '')
      if (hosts.has(host)) hit.score -= 0.5
      hosts.add(host)
    }
    sorted.sort((a, b) => b.score - a.score)
  }
  const content = plan ? undefined : compact(result.content, 600)
  return {
    ...(content && { content }),
    candidateCount: candidates.length,
    sources: sorted.slice(0, maximum).map(({ url, title, snippet, publishedAt }) => ({
      url, ...(title && { title }), ...(snippet && { snippet }), ...(publishedAt && { publishedAt }),
    })),
    truncated: sorted.length > maximum || (!plan && Boolean(result.truncated)),
  }
}

export function mergeRankedSearchResults(results, maximum) {
  const sources = []
  const width = Math.max(0, ...results.map(result => result.sources.length))
  for (let index = 0; index < width; index++) {
    for (const result of results) if (result.sources[index]) sources.push(result.sources[index])
  }
  const content = [...new Set(results.map(result => result.content).filter(Boolean))].join(' ')
  const result = rankSearchResults({ sources, content, truncated: results.some(result => result.truncated) }, maximum)
  result.candidateCount = results.reduce((count, entry) => count +
    (Number.isSafeInteger(entry.candidateCount) && entry.candidateCount >= entry.sources.length ? entry.candidateCount : entry.sources.length), 0)
  if (result.sources.length === 0) {
    const reason = result.candidateCount === 0
      ? 'Search completed, but the provider returned no source candidates.'
      : `Search completed with ${result.candidateCount} provider candidates, but none passed the query and source checks.`
    result.content = result.content ? `${reason} ${result.content}` : reason
  }
  return result
}

