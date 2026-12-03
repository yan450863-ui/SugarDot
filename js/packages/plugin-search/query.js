import { SearchError } from './search.js'

const segmenter = new Intl.Segmenter('zh', { granularity: 'word' })
const stop = new Set(['a', 'an', 'and', 'for', 'in', 'of', 'on', 'per', 'the', 'to', 'what', 'is', 'how', '的', '了', '在', '和', '是', '为', '有', '多少', '什么', '年'])
const normalize = text => String(text ?? '').normalize('NFKC').toLowerCase().replace(/\s+/gu, ' ').trim()
const bad = message => { throw new SearchError(message, 'WEB_SEARCH_INVALID_QUERY') }
const hostPattern = /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/i
const dateValue = value => {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value ?? '')) return undefined
  const date = new Date(`${value}T00:00:00Z`)
  return Number.isFinite(+date) && date.toISOString().slice(0, 10) === value ? value : undefined
}

const tokens = value => [...segmenter.segment(value.replace(/([\p{Script=Han}])([a-z\d])/giu, '$1 $2').replace(/([a-z\d])([\p{Script=Han}])/giu, '$1 $2'))]
  .filter(part => part.isWordLike && !stop.has(part.segment)).map(part => part.segment)

export function parseQuery(query, args = {}) {
  if (typeof query !== 'string' || !query.trim() || query.length > 1000) bad('搜索词须为 1 至 1000 个字符。')
  const input = normalize(query.replace(/[“”]/g, '"'))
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
  for (const part of parts) {
    if (part.startsWith('site:')) addSite(part.slice(5))
    else if (part.startsWith('after:')) addDate('after', part.slice(6))
    else if (part.startsWith('before:')) addDate('before', part.slice(7))
    else if (part.startsWith('-') && part.length > 1) { excluded.push(part.slice(1).replaceAll('"', '')); terms.push(part) }
    else if (part.startsWith('"')) { phrases.push(part.slice(1, -1)); terms.push(part) }
    else if (!['and', 'or', 'not'].includes(part)) { words.push(...tokens(part)); terms.push(part) }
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
  return plan.required.every(term => has(`${title} ${snippet}`, term)) &&
    plan.phrases.every(term => has(title, term) || has(snippet, term)) &&
    plan.excluded.every(term => !has(title, term) && !has(snippet, term))
}
