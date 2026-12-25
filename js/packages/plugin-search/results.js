import { matchSearchSource } from './query.js'

const TRACKING = /^(utm_.+|gclid|fbclid|msclkid)$/i
const REFERENCE_HOSTS = ['who.int', 'europa.eu', 'doi.org', 'w3.org', 'rfc-editor.org', 'developer.mozilla.org', 'developer.android.com', 'developer.android.google.cn']

function compact(value, limit) {
  if (typeof value !== 'string') return undefined
  const chars = Array.from(value.replace(/\s+/gu, ' ').trim())
  if (!chars.length) return undefined
  return chars.length <= limit ? chars.join('') : chars.slice(0, limit - 1).join('') + '…'
}

// Only use visible text for matching. Strip inline highlights without splitting Chinese words.
function visible(value) {
  if (typeof value !== 'string') return ''
  return value.slice(0, 16000)
    .replace(/<(script|style)\b[^>]*>[\s\S]*?<\/\1\s*>/gi, ' ')
    .replace(/<\/?(?:b|i|em|strong|mark|span)\b[^>]*>/gi, '')
    .replace(/<\/?[a-z][^>]{0,1024}>|&nbsp;|[\u0000-\u001f]+/gi, ' ')
    .replace(/&(#x[0-9a-f]{1,6}|#\d{1,7}|amp|lt|gt|quot|apos);/gi, (_match, entity) => {
      const named = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" }
      if (entity[0] !== '#') return named[entity.toLowerCase()]
      const number = entity[1]?.toLowerCase() === 'x' ? Number.parseInt(entity.slice(2), 16) : Number(entity.slice(1))
      return Number.isSafeInteger(number) && number > 0 && number <= 0x10ffff && !(number >= 0xd800 && number <= 0xdfff)
        ? String.fromCodePoint(number) : ' '
    })
    .replace(/\s+/gu, ' ').trim()
}

const fingerprint = value => value.normalize('NFKC').toLowerCase().replace(/[\s。！？.!?]+$/u, '')

function excerpt(text, title) {
  const seen = new Set([fingerprint(title)])
  const parts = text.split(/(?<=[。！？])\s*|(?<=[.!?])\s+/u).filter(part => {
    const key = fingerprint(part)
    if (!key || seen.has(key)) return false
    seen.add(key)
    return true
  })
  return compact((parts.length ? parts : [text]).join(' '), 320)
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

// Labels describe the source, not the accuracy of its claims.
function classify(host, news) {
  if (/(?:^|\.)gov(?:\.[a-z]{2})?$/.test(host)) return ['政府网站', 3]
  if (/(?:^|\.)(?:edu(?:\.[a-z]{2})?|ac\.[a-z]{2}|doi\.org)$/.test(host)) return ['学术资料', 2]
  if (REFERENCE_HOSTS.some(name => host === name || host.endsWith(`.${name}`))) return ['参考文档', 2]
  if (/(?:^|\.)(?:github\.com|npmjs\.com)$/.test(host)) return ['项目与软件包', 1]
  if (/(?:^|\.)stackoverflow\.com$/.test(host)) return ['社区问答', 0]
  if (/(?:^|\.)wikipedia\.org$/.test(host)) return ['百科', 0]
  if (news || host.startsWith('news.')) return ['新闻报道', host === 'news.google.com' ? -1 : 0]
  return ['网页', 0]
}

function overview(hits, count) {
  if (!hits.length) return count === 0
    ? 'Search completed, but the provider returned no source candidates.'
    : `Search completed with ${count} provider candidates, but none passed the query and source checks.`
  const groups = new Map()
  for (const [index, hit] of hits.entries()) {
    if (!groups.has(hit.group)) groups.set(hit.group, [])
    groups.get(hit.group).push(index + 1)
  }
  const lines = []
  for (const [group, indices] of groups) {
    const first = hits[indices[0] - 1]
    const sample = compact(first.snippet || first.title || first.host, 80)
    lines.push(`${group} [${indices.join(', ')}] · ${first.host} — ${sample}`)
  }
  return `来源分组（按下方序号，每组摘录首条，未经核实）\n${lines.join('\n')}`
}

export function rankSearchResults(result, maximum, plan) {
  const byUrl = new Map()
  const candidates = Array.isArray(result.sources) ? result.sources : []
  for (const item of candidates) {
    const url = sourceUrl(item?.url)
    if (!url) continue
    const cleanTitle = visible(item.title)
    const text = visible(item.summary) || visible(item.snippet)
    if (plan && !matchSearchSource(plan, url, { title: cleanTitle, snippet: text, publishedAt: item.publishedAt })) continue
    // Use a sorted copy only for comparison. The citation must keep its original parameter order.
    const params = new URLSearchParams(url.search)
    params.sort()
    const key = `${url.host}${url.pathname.replace(/\/$/, '')}?${params}`
    const title = compact(cleanTitle, 160)
    const snippet = excerpt(text, cleanTitle)
    const publishedAt = compact(item.publishedAt, 40)
    const previous = byUrl.get(key)
    if (previous) {
      if (url.protocol === 'https:') previous.url = url.href
      previous.title ??= title
      if ((snippet?.length ?? 0) > (previous.snippet?.length ?? 0)) previous.snippet = snippet
      previous.publishedAt ??= publishedAt
      continue
    }
    const host = url.hostname.replace(/^(?:m|www)\.|\.$/g, '')
    const [group, base] = classify(host, item.news)
    const terms = plan?.site ? plan.required ?? [] : []
    const score = base + (plan?.site === url.hostname ? 2 : 0) + terms.reduce((n, term) => n +
      (cleanTitle.toLowerCase().includes(term) ? 2 : 0) + (url.pathname.toLowerCase().split(/[/_-]/).includes(term) ? 3 : 0), 0)
    byUrl.set(key, { url: url.href, title, snippet, publishedAt, host, group, score })
  }
  const sorted = [...byUrl.values()].sort((a, b) => b.score - a.score)
  // Keep the best hit from each publisher first within the same authority tier.
  if (!plan?.site) {
    const hosts = new Set(), headlines = new Set()
    for (const hit of sorted) {
      const headline = fingerprint(hit.title ?? '').replace(/(?:\s+[-|–—]\s+|_)[^_]{1,24}$/u, '')
      if (hosts.has(hit.host)) hit.score -= 0.25
      if (headline.length >= 10 && headlines.has(headline)) hit.score -= 0.5
      hosts.add(hit.host)
      headlines.add(headline)
    }
    sorted.sort((a, b) => b.score - a.score)
  }
  const hits = sorted.slice(0, maximum)
  const candidateCount = Math.max(candidates.length, result.candidateCount ?? 0)
  return {
    content: overview(hits, candidateCount),
    candidateCount,
    sources: hits.map(({ url, title, snippet, publishedAt, group }) => ({
      url, ...(title && { title }), ...(snippet && { snippet }), ...(publishedAt && { publishedAt }),
      ...(group === '新闻报道' && { news: true }),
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
  // Rebuild the overview after combining queries. Per-query indices would point at the wrong articles.
  const candidateCount = results.reduce((count, entry) => count +
    (Number.isSafeInteger(entry.candidateCount) && entry.candidateCount >= entry.sources.length ? entry.candidateCount : entry.sources.length), 0)
  return { ...rankSearchResults({ sources, candidateCount, truncated: results.some(result => result.truncated) }, maximum), candidateCount }
}

