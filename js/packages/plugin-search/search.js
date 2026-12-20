import { catalogueResults, duckResults, publicSearchRoutes } from './public-sources.js'

const PRIVACY_FETCH = Symbol.for('dsh.android.privacyFetch')
const RESPONSE_LIMIT = 2 * 1024 * 1024
const TIMEOUT_MS = 35_000
const PROTOCOL_VERSION = '2025-06-18'
const BUILTIN_SEARCH = 'http://dsh-magpie.internal/android/search'

export class SearchError extends Error {
  constructor(message, code = 'WEB_PROVIDER_ERROR') {
    super(message)
    this.name = 'SearchError'
    this.code = code
  }
}

export function normalizeConfig(value) {
  if (!value || !['magpie', 'tavily', 'deepseek-search'].includes(value.source)) throw new SearchError('请选择有效的搜索来源。')
  if (value.source === 'deepseek-search') {
    // The official key never goes to an editable or redirected origin.
    if (value.baseUrl !== undefined && value.baseUrl !== 'https://api.deepseek.com') {
      throw new SearchError('DeepSeek 官方搜索仅支持官方地址。')
    }
    const maxResults = value.maxResults ?? 6
    if (!Number.isInteger(maxResults) || maxResults < 1 || maxResults > 20) throw new SearchError('最大结果数须为 1 到 20。')
    return { source: value.source, endpoint: 'https://api.deepseek.com/v1/tools/search', maxResults }
  }
  let base
  try { base = new URL(value.baseUrl || (value.source === 'tavily' ? 'https://api.tavily.com' : '')) } catch {
    throw new SearchError('搜索接口地址无效。')
  }
  if (!['https:', 'http:'].includes(base.protocol) || base.username || base.password || base.search || base.hash) {
    throw new SearchError('搜索地址须为 HTTP 或 HTTPS，不能包含账号、查询参数或片段。')
  }
  const maxResults = value.maxResults ?? 6
  if (!Number.isInteger(maxResults) || maxResults < 1 || maxResults > 20) throw new SearchError('搜索结果数量须为 1 到 20。')
  const path = base.pathname.replace(/\/+$/, '')
  if (value.source === 'magpie') {
    base.pathname = path.endsWith('/mcp/magpie/web-search') ? path : path.replace(/\/v\d+$/, '') + '/mcp/magpie/web-search'
  } else base.pathname = path.endsWith('/search') ? path : path + '/search'
  return { source: value.source, endpoint: base.href, maxResults }
}

async function request(url, init, providerId, trackStatistics = true, options = {}) {
  const hook = globalThis[PRIVACY_FETCH]
  if (typeof hook === 'function') return hook(url, init, { kind: 'search', providerId, trackStatistics, ...options })
  if (url === BUILTIN_SEARCH || options.queryInUrl || process.env.DSH_PRIVACY_CONFIG !== undefined) throw new SearchError('全局隐私模块未就绪，搜索请求已停止。', 'WEB_PRIVACY_UNAVAILABLE')
  const { fetch } = await import('undici').catch(error => {
    if (error.code !== 'ERR_MODULE_NOT_FOUND') throw error
    return { fetch: globalThis.fetch }
  })
  return fetch(url, init)
}

function checkStatus(response) {
  if (response.ok) return
  if (response.status === 401 || response.status === 403) throw new SearchError('搜索服务拒绝了凭据，请检查 API Key 和访问权限。', 'WEB_PROVIDER_CREDENTIAL_MISSING')
  if (response.status === 402) throw new SearchError('搜索服务余额不足，请到对应平台查看。', 'WEB_SEARCH_QUOTA')
  if (response.status === 429) throw new SearchError('搜索服务已限流，请稍后重试。', 'WEB_RATE_LIMITED')
  throw new SearchError(`搜索服务返回 HTTP ${response.status}。`)
}

function rpcResult(message, id) {
  if (!message || message.id !== id) return undefined
  if (message.error) throw new SearchError(`搜索 MCP 请求失败（${Number(message.error.code) || 'unknown'}）。`)
  if (message.result === undefined) throw new SearchError('搜索 MCP 响应缺少 result。')
  return message.result
}

function eventResult(event, id) {
  const data = event.split(/\r?\n/).filter(line => line.startsWith('data:')).map(line => line.slice(5).trimStart()).join('\n')
  if (!data || data === '[DONE]') return undefined
  return rpcResult(JSON.parse(data), id)
}

async function readResponse(response, id, format = 'json') {
  try { checkStatus(response) } catch (error) { await response.body?.cancel(); throw error }
  if (!response.body) throw new SearchError('搜索服务没有返回内容。')
  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  const eventStream = response.headers.get('content-type')?.includes('text/event-stream')
  let received = 0
  let text = ''
  try {
    while (true) {
      const { value, done } = await reader.read()
      received += value?.byteLength ?? 0
      if (received > RESPONSE_LIMIT) throw new SearchError('搜索响应过大，请减少结果数量。')
      text += decoder.decode(value, { stream: !done })
      if (eventStream) {
        let boundary
        while ((boundary = /\r?\n\r?\n/.exec(text))) {
          const event = text.slice(0, boundary.index)
          text = text.slice(boundary.index + boundary[0].length)
          const result = eventResult(event, id)
          if (result !== undefined) return result
        }
      }
      if (done) break
    }
    if (eventStream) {
      const result = eventResult(text, id)
      if (result !== undefined) return result
      throw new SearchError('搜索事件流未返回对应的结果。')
    }
    if (format === 'text') return text
    const document = JSON.parse(text)
    if (id === undefined) return document
    const result = rpcResult(document, id)
    if (result === undefined) throw new SearchError('搜索 MCP 响应标识不匹配。')
    return result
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

function normalizeSources(items, maximum) {
  const sources = []
  const seen = new Set()
  for (const item of items) {
    if (!item || typeof item !== 'object') continue
    const url = sourceUrl(item.url ?? item.URL)
    if (!url) continue
    const key = url.replace(/^http:/, 'https:').replace(/\/$/, '')
    if (seen.has(key)) continue
    seen.add(key)
    const title = item.title ?? item.Title
    const snippet = item.snippet ?? item.content ?? item.text ?? item.Text
    const publishedAt = item.publishedAt ?? item.published_at ?? item.published_date
    sources.push({ url,
      ...(typeof title === 'string' && title.trim() ? { title: title.trim().slice(0, 400) } : {}),
      ...(typeof snippet === 'string' && snippet.trim() ? { snippet: snippet.trim().slice(0, 3000) } : {}),
      ...(typeof publishedAt === 'string' ? { publishedAt: publishedAt.slice(0, 119) } : {}),
    })
  }
  return { sources: sources.slice(0, maximum), truncated: sources.length > maximum }
}

export function parseMagpieResult(result, maximum) {
  if (result?.isError) throw new SearchError('Magpie 搜索失败，请检查网关的搜索来源和额度。')
  const structured = result?.structuredContent
  const items = structured?.sources ?? structured?.results ?? structured?.hits
  if (Array.isArray(items)) return normalizeSources(items, maximum)
  const text = (result?.content ?? []).filter(block => block.type === 'text' && typeof block.text === 'string').map(block => block.text).join('\n')
  const numbered = [...text.matchAll(/^\s*\d+[.)]\s+(.+?)\s+[—–]\s+(https?:\/\/\S+)\s*$/gm)]
  if (numbered.length) {
    return normalizeSources(numbered.map((match, index) => ({
      title: match[1], url: match[2], snippet: text.slice(match.index + match[0].length, numbered[index + 1]?.index ?? text.length).trim(),
    })), maximum)
  }
  const found = []
  const pattern = /\[([^\]\n]+)\]\((https?:\/\/[^\s)]+)\)|https?:\/\/[^\s<>"\])]+/g
  const matches = [...text.matchAll(pattern)]
  for (let index = 0; index < matches.length; index++) {
    const match = matches[index]
    const url = (match[2] || match[0]).replace(/[.,;。；，]+$/, '')
    const lineStart = text.lastIndexOf('\n', match.index) + 1
    const prefix = text.slice(lineStart, match.index).replace(/^\s*(?:\d+[.)]|[-*])\s*/, '').replace(/\s*[—–:-]\s*$/, '').trim()
    const next = matches[index + 1]?.index
    const nextLine = next === undefined ? text.length : text.lastIndexOf('\n', next) + 1
    const end = nextLine > match.index ? nextLine : next ?? text.length
    found.push({ url, title: match[1] || prefix || url, snippet: text.slice(match.index + match[0].length, end).trim() })
  }
  if (!found.length) throw new SearchError('Magpie 未返回带网址的搜索结果，请检查搜索来源。')
  return normalizeSources(found, maximum)
}

async function magpieSearch(config, key, query, signal) {
  const headers = { 'content-type': 'application/json', accept: 'application/json, text/event-stream', authorization: `Bearer ${key}` }
  const post = async message => request(config.endpoint, { method: 'POST', redirect: 'error', headers,
    body: JSON.stringify(message), signal }, 'magpie', message.method === 'tools/call')
  const initialized = await post({ jsonrpc: '2.0', id: 1, method: 'initialize', params: {
    protocolVersion: PROTOCOL_VERSION, capabilities: {}, clientInfo: { name: 'dsh-android-search', version: '0.1.0' },
  } })
  const session = initialized.headers.get('mcp-session-id')
  const result = await readResponse(initialized, 1)
  if (session) headers['Mcp-Session-Id'] = session
  headers['MCP-Protocol-Version'] = result.protocolVersion || PROTOCOL_VERSION
  const notification = await post({ jsonrpc: '2.0', method: 'notifications/initialized' })
  await notification.body?.cancel()
  checkStatus(notification)
  const response = await post({ jsonrpc: '2.0', id: 2, method: 'tools/call', params: {
    name: 'web_search', arguments: { query, count: config.maxResults },
  } })
  return parseMagpieResult(await readResponse(response, 2), config.maxResults)
}

export async function search(config, key, query, { signal } = {}) {
  const resolved = normalizeConfig(config)
  if (typeof key !== 'string' || !key.trim()) throw new SearchError('请先配置搜索服务的 API Key。', 'WEB_PROVIDER_CREDENTIAL_MISSING')
  if (typeof query !== 'string' || !query.trim() || query.length > 8000) throw new SearchError('搜索词不能为空且不能超过 8000 个字符。')
  const term = query.trim()
  const deepseek = resolved.source === 'deepseek-search'
  if (deepseek && [...term].length > 128) {
    throw new SearchError('DeepSeek 官方搜索最多支持 128 个字符，请用更短的关键词重试。', 'WEB_SEARCH_INVALID_QUERY')
  }
  const timeout = AbortSignal.timeout(TIMEOUT_MS)
  const combined = signal ? AbortSignal.any([signal, timeout]) : timeout
  try {
    combined.throwIfAborted()
    if (resolved.source === 'magpie') return await magpieSearch(resolved, key.trim(), query.trim(), combined)
    const response = await request(resolved.endpoint, {
      method: 'POST', redirect: 'error', signal: combined,
      headers: { 'content-type': 'application/json', accept: 'application/json', authorization: `Bearer ${key.trim()}` },
      body: JSON.stringify(deepseek
        ? { query: term, count: resolved.maxResults }
        : { query: term, max_results: resolved.maxResults, search_depth: 'basic' }),
    }, resolved.source)
    const result = await readResponse(response)
    if (!Array.isArray(result?.results)) throw new SearchError('搜索响应缺少结果列表。')
    const items = deepseek ? result.results.map(item => ({
      url: item?.url, title: item?.title, snippet: item?.snippet || item?.summary, publishedAt: item?.date,
    })) : result.results
    return normalizeSources(items, resolved.maxResults)
  } catch (error) {
    if (combined.aborted) throw new SearchError(signal?.aborted ? '搜索已取消。' : '搜索超时，请稍后重试。', 'WEB_ABORTED')
    if (error instanceof SearchError) throw error
    throw new SearchError('无法完成搜索，请检查接口地址、网络和服务配置。')
  }
}

export async function builtinSearchStatus() {
  if (process.env.DSH_MAGPIE_ONLY !== '1') return 'no_source'
  if (!process.env.DSH_MAGPIE_SOCKET || !process.env.DSH_MAGPIE_LOCAL_TOKEN) return 'local_unavailable'
  try {
    const response = await request(BUILTIN_SEARCH, { method: 'GET', signal: AbortSignal.timeout(1500) }, 'magpie', false)
    if (!response.ok) { await response.body?.cancel(); return 'local_unavailable' }
    return (await readResponse(response))?.ready === true ? 'ready' : 'no_source'
  } catch {
    return 'local_unavailable'
  }
}

export async function builtinSearch(query, count, signal, target) {
  if (typeof query !== 'string' || !query.trim() || query.length > 8000) throw new SearchError('搜索词不能为空且不能超过 8000 个字符。')
  const timeout = AbortSignal.timeout(TIMEOUT_MS)
  const combined = signal ? AbortSignal.any([signal, timeout]) : timeout
  try {
    const response = await request(BUILTIN_SEARCH, {
      method: 'POST', signal: combined, headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ query: query.trim(), count, target }),
    }, 'magpie')
    if (!response.ok) {
      let code
      try { code = (await readResponse(new Response(response.body)))?.code } catch { /* fixed fallback below */ }
      switch (code) {
        case 'no_source': throw new SearchError('内置 Magpie 没有可用的联网搜索来源。', 'WEB_PROVIDER_UNAVAILABLE')
        case 'rate_limited': throw new SearchError('搜索服务已限流，请稍后再试。', 'WEB_RATE_LIMITED')
        case 'upstream_credentials': throw new SearchError('搜索来源拒绝了凭据，请检查搜索服务的密钥和权限。', 'WEB_PROVIDER_CREDENTIAL_MISSING')
        case 'upstream_quota': throw new SearchError('搜索服务的额度不足。', 'WEB_SEARCH_QUOTA')
        case 'network': throw new SearchError('内置 Magpie 无法连接搜索服务，请检查网络。', 'WEB_SEARCH_NETWORK')
        case 'timeout': throw new SearchError('搜索服务响应超时。', 'WEB_ABORTED')
        case 'invalid_query': throw new SearchError('搜索词或结果数量无效。', 'WEB_SEARCH_INVALID_QUERY')
        default: throw new SearchError('内置 Magpie 搜索失败，请检查搜索来源。')
      }
    }
    const result = await readResponse(response)
    if (!Array.isArray(result?.sources)) throw new SearchError('内置 Magpie 响应缺少搜索结果。')
    return normalizeSources(result.sources.map(hit => ({ ...hit, snippet: hit?.cited_text })), count)
  } catch (error) {
    if (combined.aborted) throw new SearchError(signal?.aborted ? '搜索已取消。' : '搜索超时，请稍后重试。', 'WEB_ABORTED')
    if (error instanceof SearchError) throw error
    if (error?.code === 'PRIVACY_NETWORK') throw new SearchError('无法连接内置 Magpie 搜索服务。', 'WEB_SEARCH_NETWORK')
    if (typeof error?.code === 'string' && error.code.startsWith('PRIVACY_')) throw error
    throw new SearchError('无法连接内置 Magpie 搜索服务。', 'WEB_SEARCH_NETWORK')
  }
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

function soResults(html) {
  const sources = []
  const cards = html.split(/<li\b[^>]*\bclass=["']res-list["'\s][^>]*>/gi)
  for (const card of cards.slice(1)) {
    const anchor = /<h3\b[^>]*\bclass=["'][^"']*\bres-title\b[^"']*["'][^>]*>\s*<a\b([^>]*)>([\s\S]*?)<\/a>/i.exec(card)
    if (!anchor) continue
    const attrs = anchor[1]
    const direct = /\bdata-mdurl=["']([^"']+)["']/i.exec(attrs)?.[1]
    const url = sourceUrl(rssText(direct ?? /\bhref=["']([^"']+)["']/i.exec(attrs)?.[1]))
    // A tracking redirect without a known destination is not a source citation.
    if (!url || (!direct && new URL(url).hostname === 'www.so.com')) continue
    const excerpt = /<span\b[^>]*\bclass=["'][^"']*\bres-list-summary\b[^"']*["'][^>]*>([\s\S]*?)<\/span>/i.exec(card)?.[1]
    sources.push({ url, title: rssText(anchor[2]), snippet: rssText(excerpt) })
  }
  return sources
}

function mobileResults(html) {
  const sources = []
  for (const card of html.split(/<div\b(?=[^>]{0,600}\bdata-pcurl=)/gi).slice(1, 61)) {
    const attr = card.slice(0, card.indexOf('>'))
    const url = sourceUrl(rssText(/\bdata-pcurl=["']([^"']+)["']/i.exec(attr)?.[1]))
    if (!url || /^(www|m)\.so\.com$/i.test(new URL(url).hostname)) continue
    const title = rssText(/<h3\b[^>]*\bres-title\b[^>]*>([\s\S]{1,2048}?)<\/h3>/i.exec(card)?.[1])
    if (!title) continue
    const snippet = rssText(/<(?:div|p|span)\b[^>]*class=["']?(?:res-)?summary\b[^>]*>([\s\S]{1,4096}?)<\/(?:div|p|span)>/i.exec(card)?.[1])
    sources.push({ url, title, snippet })
  }
  return sources
}

async function engineRequest(route, query, signal) {
  const { id, endpoint, label, format } = route
  const timeout = AbortSignal.timeout(4_500)
  const combined = signal ? AbortSignal.any([signal, timeout]) : timeout
  try {
    const accept = { json: 'application/json', html: 'text/html', rss: 'application/rss+xml, application/xml, text/xml' }[format]
    const response = await request(endpoint, {
      method: 'POST', redirect: 'error', signal: combined,
      headers: { accept, 'user-agent': 'SugarDot/4 (https://github.com/yan450863-ui/SugarDot)' },
      body: JSON.stringify({ query }),
    }, id, true, { restoreResponse: false, queryInUrl: true })
    if (response.status !== 200) {
      await response.body?.cancel()
      throw new SearchError(`${label} 搜索暂不可用（HTTP ${response.status}）。`, 'WEB_SEARCH_ENGINE_UNAVAILABLE')
    }
    if (format === 'json') {
      const sources = catalogueResults(route, await readResponse(response), rssText)
      if (!sources) throw new SearchError(`${label} 未返回有效的搜索结果。`, 'WEB_SEARCH_ENGINE_UNAVAILABLE')
      return sources
    }
    const xml = await readResponse(response, undefined, 'text')
    if (id === 'ddg') {
      const sources = duckResults(xml, rssText)
      if (!sources.length && !/class=["'][^"']*\bno-results\b/i.test(xml)) {
        throw new SearchError('DuckDuckGo 未返回可提取的来源链接。', 'WEB_SEARCH_ENGINE_UNAVAILABLE')
      }
      return sources
    }
    if (id === 'so360') {
      const sources = endpoint === 'https://m.so.com/s' ? mobileResults(xml) : soResults(xml)
      if (!sources.length) throw new SearchError('360 未返回可提取的来源链接。', 'WEB_SEARCH_ENGINE_UNAVAILABLE')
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
      if (url) sources.push({ url, title: field('title'), snippet: rssText(field('description')), publishedAt: field('pubDate') })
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
export async function searchEngine(query, signal, env = process.env, count = value => value.sources.length, { plan, maximum = 1 } = {}) {
  if (typeof query !== 'string' || !query.trim() || query.length > 1000) {
    throw new SearchError('搜索词不能为空且不能超过 1000 个字符。', 'WEB_SEARCH_INVALID_QUERY')
  }
  signal?.throwIfAborted()
  const routes = publicSearchRoutes(query, env, plan)
  const stop = new AbortController()
  const combined = signal ? AbortSignal.any([signal, stop.signal]) : stop.signal
  const pending = new Map(), batches = [], failures = new Set()
  let next = 0, limit = routes.length, matches = 0
  let deadline = performance.now() + 8_000
  const launch = () => {
    const index = next++
    pending.set(index, engineRequest(routes[index], query.trim(), combined).then(
      sources => ({ index, sources }), error => ({ index, error })))
  }
  const value = { sources: [], truncated: false }
  try {
    while (next < limit || pending.size) {
      signal?.throwIfAborted()
      const remaining = deadline - performance.now()
      if (remaining <= 0) { failures.add('综合搜索超时。'); break }
      if (!pending.size) launch()
      const delay = pending.size === 1 && next < limit ? Math.min(400, remaining) : remaining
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
        failures.add(event.error.message)
      } else {
        batches[event.index] = event.sources
        // Stable provider order even if the requests finish out of order.
        value.sources = batches.flat()
        const hits = Number(count(value))
        if (hits >= maximum) return value
        if (hits && !matches) {
          deadline = Math.min(deadline, performance.now() + 1_400)
          limit = Math.min(limit, next + (pending.size ? 1 : 2))
        }
        matches = hits
      }
      if (next < limit) launch()
    }
    if (matches || batches.length) return value
    throw new SearchError([...failures].join(' ') + ' 可能需要网页验证，请稍后重试或切换搜索服务。', 'WEB_SEARCH_ENGINE_UNAVAILABLE')
  } finally {
    stop.abort()
  }
}
