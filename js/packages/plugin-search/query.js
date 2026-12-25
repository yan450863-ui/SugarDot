import { SearchError } from './search.js'
import { matchesCatalogue } from './public-sources.js'

// The Android Node build can SIGSEGV while iterating Intl.Segmenter, before JS can catch it.
const stop = new Set(['a', 'an', 'and', 'for', 'in', 'of', 'on', 'per', 'the', 'to', 'what', 'is', 'how', '的', '了', '在', '和', '是', '为', '有', '多少', '什么', '年'])
const normalize = text => String(text ?? '').normalize('NFKC').toLowerCase().replace(/\s+/gu, ' ').trim()
const bad = message => { throw new SearchError(message, 'WEB_SEARCH_INVALID_QUERY') }
const hostPattern = /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/i
const dateValue = value => {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value ?? '')) return undefined
  const date = new Date(`${value}T00:00:00Z`)
  return Number.isFinite(+date) && date.toISOString().slice(0, 10) === value ? value : undefined
}

// Preserve the provider query. Split only the local relevance terms at script boundaries.
const tokens = value => (value.match(/\p{Script=Han}+|(?:(?!\p{Script=Han})[\p{L}\p{M}\p{N}_])+/gu) ?? [])
  .filter(word => !stop.has(word))

// A Chinese query may span the title and excerpt. Cover the run with meaningful
// substrings, allowing particles between them without requiring a dictionary.
function matchesHan(text, term) {
  if (text.includes(term)) return true
  const chars = Array.from(term)
  if (chars.length < 3 || chars.length > 96) return false
  const reachable = new Set([0])
  for (let i = 0; i < chars.length; i++) {
    if (!reachable.has(i)) continue
    let part = ''
    for (let j = i; j < chars.length; j++) {
      part += chars[j]
      const found = text.includes(part)
      if (stop.has(part) || (j > i && found)) reachable.add(j + 1)
      if (!found && j > i) break
    }
  }
  return reachable.has(chars.length)
}

export function parseQuery(query, args = {}) {
  if (typeof query !== 'string' || !query.trim() || query.length > 1000) bad('搜索词须为 1 至 1000 个字符。')
  // Keep case on the wire so case-sensitive privacy words are masked before a GET.
  const input = query.replace(/[“”]/g, '"').trim()
  if ((input.match(/"/g)?.length ?? 0) % 2) bad('搜索短语的引号必须成对。')
  const parts = input.match(/-?"[^"]+"|[^\s"]+/g) ?? []
  const hosts = new Set(), excluded = [], phrases = [], words = []
  let after, before
  const addSite = value => {
    const host = normalize(value)
    if (!hostPattern.test(host)) bad('site 须为域名，例如 openai.com。')
    hosts.add(host)
  }
  const addDate = (kind, raw) => {
    const date = dateValue(raw)
    if (!date) bad('时间范围须使用 YYYY-MM-DD。')
    if (kind === 'after') after = !after || date > after ? date : after
    else before = !before || date < before ? date : before
  }
  if (args.site !== undefined) addSite(args.site)
  for (const kind of ['after', 'before']) if (args[kind] !== undefined) addDate(kind, args[kind])
  const terms = []
  for (const original of parts) {
    const part = normalize(original)
    if (part.startsWith('site:')) addSite(part.slice(5))
    else if (part.startsWith('after:')) addDate('after', part.slice(6))
    else if (part.startsWith('before:')) addDate('before', part.slice(7))
    else if (part.startsWith('-') && part.length > 1) { excluded.push(part.slice(1).replaceAll('"', '')); terms.push(original) }
    else if (part.startsWith('"')) { phrases.push(part.slice(1, -1)); terms.push(original) }
    else if (!['and', 'or', 'not'].includes(part)) { words.push(...tokens(part)); terms.push(original) }
  }
  const required = [...new Set(words)]
  if (hosts.size > 1 || (after && before && after > before)) bad('搜索站点或时间范围互相冲突。')
  if (!(required.length || phrases.length || hosts.size)) bad('请提供关键词、引号短语或站点。')
  if (required.length + phrases.length + excluded.length > 24) bad('搜索词过多，请聚焦到 24 项以内。')
  const site = [...hosts][0]
  const wire = [...terms, ...(site ? [`site:${site}`] : []), ...(after ? [`after:${after}`] : []), ...(before ? [`before:${before}`] : [])].join(' ')
  return { required, phrases, excluded, site, after, before, wire }
}

const has = (text, term) => {
  if (!text.includes(term)) return false
  if (/[\p{Script=Han}]/u.test(term)) return true
  const escaped = term.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  return new RegExp(`(?:^|[^a-z0-9])${escaped}(?:$|[^a-z0-9])`, 'u').test(text)
}

export function matchSearchSource(plan, url, item) {
  if (plan.site && url.hostname !== plan.site && !url.hostname.endsWith(`.${plan.site}`)) return false
  if (plan.after || plan.before) {
    const raw = item.publishedAt
    const date = typeof raw === 'string' && raw.length < 120 && (dateValue(raw) ?? (() => {
      const time = new Date(raw)
      return Number.isFinite(+time) ? time.toISOString().slice(0, 10) : undefined
    })())
    if (!date || (plan.after && date < plan.after) || (plan.before && date > plan.before)) return false
  }
  const title = normalize(item.title), snippet = normalize(`${item.summary ?? ''} ${item.snippet ?? ''}`)
  const text = `${title} ${snippet}`
  const certification = plan.required.includes('认证') && /(?:3c|ccc)\s*认证|强制性产品认证/u.test(text)
  return plan.required.every(term =>
    ((term === '3c' || term === 'ccc') && certification) ||
    (term === '新规' && /新版.{0,18}规则|新.{0,5}规定|调整.{0,24}认证实施要求|发布.{0,60}认证实施规则/u.test(text)) ||
    (plan.site && (has(url.hostname, term) || has(normalize(url.pathname.replace(/[-_]/g, ' ')), term))) ||
    matchesCatalogue(url.hostname, term, plan) ||
    (/^\p{Script=Han}+$/u.test(term) ? matchesHan(text, term) : has(text, term))) &&
    plan.phrases.every(term => has(title, term) || has(snippet, term)) &&
    plan.excluded.every(term => !has(title, term) && !has(snippet, term))
}
