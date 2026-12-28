import { catalogueResults, duckResults, ianaHelpResults, publicSearchRoutes } from './public-sources.js'

const PRIVACY_FETCH = Symbol.for('dsh.android.privacyFetch')
const RESPONSE_LIMIT = 2 * 1024 * 1024

export class SearchError extends Error {
  constructor(message, code = 'WEB_PROVIDER_ERROR') {
    super(message)
    this.name = 'SearchError'
    this.code = code
  }
}

async function readResponse(response, format) {
  if (!response.body) throw new SearchError('搜索服务没有返回内容。')
  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let received = 0
  let text = ''
  try {
    while (true) {
      const { value, done } = await reader.read()
      received += value?.byteLength ?? 0
      if (received > RESPONSE_LIMIT) throw new SearchError('搜索响应过大，请减少结果数量。')
      text += decoder.decode(value, { stream: !done })
      if (done) break
    }
    return format === 'json' ? JSON.parse(text) : text
  } finally {
    await reader.cancel().catch(() => {})
  }
}

function sourceUrl(value) {
  try {
    const url = new URL(value)
    if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password) return undefined
    url.hash = ''
    return url.href
  } catch { return undefined }
}

function rssText(value) {
  if (!value) return undefined
  const cdata = /^<!\[CDATA\[([\s\S]*?)\]\]>$/u.exec(value)
  const entities = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ' }
  return (cdata?.[1] ?? value).replace(/<\/?(?:b|em|strong|mark|span)\b[^>]*>/giu, '').replace(/<[^>]*>/gu, ' ')
    .replace(/&(#x[0-9a-f]+|#\d+|amp|lt|gt|quot|apos|nbsp);/giu, (_, entity) => {
      if (entity[0] !== '#') return entities[entity.toLowerCase()]
      const hex = entity[1]?.toLowerCase() === 'x'
      const code = Number.parseInt(entity.slice(hex ? 2 : 1), hex ? 16 : 10)
      return code <= 0x10ffff && !(code >= 0xd800 && code <= 0xdfff) ? String.fromCodePoint(code) : ''
    }).trim()
}

async function engineRequest(route, query, signal) {
  const { id, endpoint, label, format } = route
  const timeout = AbortSignal.timeout(4_500)
  const combined = signal ? AbortSignal.any([signal, timeout]) : timeout
  try {
    const accept = { json: 'application/json', html: 'text/html', rss: 'application/rss+xml, application/xml, text/xml' }[format]
    const request = globalThis[PRIVACY_FETCH]
    if (typeof request !== 'function') throw new SearchError('全局隐私模块未就绪，搜索请求已停止。', 'WEB_PRIVACY_UNAVAILABLE')
    const response = await request(endpoint, {
      method: 'POST', redirect: 'error', signal: combined,
      headers: { accept, 'user-agent': 'SugarDot/4 (https://github.com/yan450863-ui/SugarDot)' },
      body: JSON.stringify({ query }),
    }, { kind: 'search', providerId: id, trackStatistics: true, restoreResponse: false, queryInUrl: true })
    if (response.status !== 200) {
      await response.body?.cancel()
      throw new SearchError(`${label} 搜索暂不可用（HTTP ${response.status}）。`, 'WEB_SEARCH_ENGINE_UNAVAILABLE')
    }
    if (format === 'json') {
      const sources = catalogueResults(route, await readResponse(response, 'json'), rssText)
      if (!sources) throw new SearchError(`${label} 未返回有效的搜索结果。`, 'WEB_SEARCH_ENGINE_UNAVAILABLE')
      return sources
    }
    const xml = await readResponse(response, 'text')
    if (id === 'iana') return ianaHelpResults(xml, rssText)
    if (id === 'ddg') {
      const sources = duckResults(xml, rssText)
      if (!sources.length && !/class=["'][^"']*\bno-results\b/i.test(xml)) {
        throw new SearchError('DuckDuckGo 未返回可提取的来源链接。', 'WEB_SEARCH_ENGINE_UNAVAILABLE')
      }
      return sources
    }
    if (!/<rss(?:\s|>)/i.test(xml) || !/<\/rss>/i.test(xml)) {
      throw new SearchError(`${label} 没有返回搜索结果。可能遇到验证页或网络限制。`, 'WEB_SEARCH_ENGINE_UNAVAILABLE')
    }
    const sources = []
    for (const [, item] of xml.matchAll(/<item\b[^>]*>([\s\S]*?)<\/item>/gi)) {
      const field = tag => rssText(new RegExp(`<${tag}\\b[^>]*>([\\s\\S]*?)<\\/${tag}>`, 'i').exec(item)?.[1]?.trim())
      let url = sourceUrl(field('link'))
      if (url && id === 'bingNews') {
        const link = new URL(url)
        if (link.hostname === 'www.bing.com' && link.pathname === '/news/apiclick.aspx') {
          url = sourceUrl(link.searchParams.get('url'))
        }
      }
      if (url) sources.push({ url, title: field('title'), snippet: rssText(field('description')), publishedAt: field('pubDate'),
        news: id === 'bingNews' || id === 'googleNews' })
      if (sources.length >= 60) break
    }
    return sources
  } catch (error) {
    if (signal?.aborted) signal.throwIfAborted()
    if (error?.code === 'WEB_PRIVACY_UNAVAILABLE' || (error?.code?.startsWith('PRIVACY_') && error.code !== 'PRIVACY_NETWORK')) throw error
    if (error?.code === 'WEB_SEARCH_ENGINE_UNAVAILABLE') throw error
    if (error instanceof SearchError) throw new SearchError(`${label} ${error.message}`, 'WEB_SEARCH_ENGINE_UNAVAILABLE')
    throw new SearchError(timeout.aborted ? `${label} 搜索超时。` : `无法连接 ${label} 搜索，请检查网络或系统代理。`, 'WEB_SEARCH_ENGINE_UNAVAILABLE')
  }
}

// Keep the fast path to one request. Start a second source only on a slow,
// failed or sparse response. A caller's cancellation always outranks partial hits.
// Per transport only. Never retain requests, domains or proxy addresses.
const health = new Map()
let transport

export function weightedRoutes(routes, proxy, now = Date.now()) {
  const score = r => {
    const sample = health.get(`${proxy}:${r.id}`)
    const base = r.catalogue || r.format === 'json' ? 100 : 0
    return base + (sample && now < sample.until ? sample.weight : 0)
  }
  return [...routes].sort((a,b) => score(b) - score(a))
}
export function recordRoute(proxy, id, hits, elapsed, now = Date.now()) {
  const key = `${proxy}:${id}`
  const prior = health.get(key)
  const quality = hits < 0 ? -45 : hits === 0 ? -4 : 8 + Math.min(6,hits) - Math.min(8,elapsed/500)
  health.set(key, {weight:quality + (prior && prior.until > now ? prior.weight * .35 : 0), until:now + (hits < 0 ? 90000 : 300000)})
}
export async function searchEngine(query, signal, { plan, maximum = 1, count = value => value.sources.length } = {}) {
  if (typeof query !== 'string' || !query.trim() || query.length > 1000) {
    throw new SearchError('搜索词不能为空且不能超过 1000 个字符。', 'WEB_SEARCH_INVALID_QUERY')
  }
  signal?.throwIfAborted()
  const proxy = process.env.DSH_NETWORK_MODE ?? Boolean(process.env.HTTPS_PROXY || process.env.https_proxy)
  if (transport !== globalThis[PRIVACY_FETCH]) { health.clear(); transport = globalThis[PRIVACY_FETCH] }
  const routes = weightedRoutes(publicSearchRoutes(query, plan),proxy)
  const stop = new AbortController()
  const combined = signal ? AbortSignal.any([signal, stop.signal]) : stop.signal
  const pending = new Map(), batches = [], failures = new Set()
  let next = 0, limit = routes.length, matches = 0
  let deadline = performance.now() + 8_000
  const launch = () => {
    const index = next++
    const started = performance.now()
    pending.set(index, engineRequest(routes[index], query.trim(), combined).then(
      sources => ({ index, sources, started }), error => ({ index, error, started })))
  }
  const value = { sources: [], truncated: false }
  try {
    while (next < limit || pending.size) {
      signal?.throwIfAborted()
      const remaining = deadline - performance.now()
      if (remaining <= 0) { failures.add('综合搜索超时。'); break }
      if (!pending.size) launch()
      // Give a specialist a chance to finish before sharing a targeted query with the web.
      const grace = next === 1 && routes[0].catalogue ? 1600 : 500
      const delay = pending.size === 1 && next < limit ? Math.min(grace, remaining) : remaining
      let timer, cancel
      const wake = new Promise(resolve => {
        cancel = () => resolve(undefined)
        timer = setTimeout(cancel, delay)
        signal?.addEventListener('abort', cancel, { once: true })
      })
      const event = await Promise.race([...pending.values(), wake])
      clearTimeout(timer)
      signal?.removeEventListener('abort', cancel)
      signal?.throwIfAborted()
      if (!event) {
        if (performance.now() < deadline && pending.size < 2 && next < limit) launch()
        continue
      }
      pending.delete(event.index)
      if (event.error) {
        if (event.error.code !== 'WEB_SEARCH_ENGINE_UNAVAILABLE') throw event.error
        recordRoute(proxy,routes[event.index].id,-1,performance.now()-event.started)
        failures.add(event.error.message)
      } else {
        recordRoute(proxy,routes[event.index].id,Number(count({...value,sources:event.sources})),performance.now()-event.started)
        batches[event.index] = event.sources
        // Stable provider order even if the requests finish out of order.
        value.sources = batches.flat()
        const hits = Number(count(value))
        if (hits >= maximum || (hits && routes[event.index].catalogue && plan?.site)) return value
        if (hits && !matches) {
          deadline = Math.min(deadline, performance.now() + 1_400)
          limit = Math.min(limit, next + (pending.size ? 1 : 2))
        }
        matches = hits
      }
      if (next < limit) launch()
    }
    if (matches || batches.length) return value
    throw new SearchError([...failures].join(' ') + ' 可能需要网页验证，请稍后重试。', 'WEB_SEARCH_ENGINE_UNAVAILABLE')
  } finally {
    stop.abort()
  }
}
