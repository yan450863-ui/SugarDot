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
  for (const item of result.sources ?? []) {
    const url = sourceUrl(item?.url)
    if (!url) continue
    if (plan && !matchSearchSource(plan, url, item)) continue
    const key = `${url.host}${url.pathname.replace(/\/$/, '')}${url.search}`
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
  const content = plan ? undefined : compact(result.content, 600)
  return {
    ...(content && { content }),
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
  return rankSearchResults({ sources, content, truncated: results.some(result => result.truncated) }, maximum)
}

