import { builtinSearch, builtinSearchStatus, normalizeConfig, search, searchEngine, SearchError } from './search.js'
import { mergeRankedSearchResults, rankSearchResults } from './results.js'
import { parseQuery } from './query.js'

export const name = 'android-search'
export const inject = ['web']

const nativeSearchProvider = 'deepseek-official'
const nativeRoutes = new Set(['deepseek-official', 'deepseek-account'])

function configured(env) {
  try {
    const value = JSON.parse(env.DSH_ANDROID_SEARCH_CONFIG || '{}')
    if (['auto', 'gateway', 'independent'].includes(value?.mode)) return value
    // Older host fixtures and app builds exported the service directly.
    if (value?.source === 'magpie' || value?.source === 'tavily') {
      return { mode: value.source === 'magpie' ? 'gateway' : 'independent', service: value }
    }
  } catch { /* An invalid configuration has no available search service. */ }
  return {}
}

export function apply(ctx) {
  const current = () => configured(process.env)
  const usableService = config => {
    try { normalizeConfig(config.service); return true } catch { return false }
  }
  const available = () => current().mode !== undefined
  const nativeReady = (config, route) => config.mode === 'auto' && nativeRoutes.has(route) &&
    typeof ctx.web.searchWithProvider === 'function' && typeof ctx.web.searchReadyWithProvider === 'function' &&
    ctx.web.searchReadyWithProvider(nativeSearchProvider, route)
  const serviceKey = () => process.env.DSH_ANDROID_SEARCH_KEY?.trim()
  const status = async route => {
    const config = current()
    if (!config.mode) return { reason: 'disabled' }
    const service = usableService(config)
    if (config.builtinSelected === true) {
      if (config.mode === 'gateway') {
        return await builtinSearchStatus() === 'ready' ? { source: 'builtin-magpie' } : { reason: 'builtin_unavailable' }
      }
      if (config.mode === 'auto' && config.preferConfigured === true &&
          await builtinSearchStatus() === 'ready') return { source: 'builtin-magpie' }
    }
    if (config.mode === 'auto' && config.preferConfigured === true && service && serviceKey()) return { source: config.service.source }
    if (await nativeReady(config, route)) return { source: 'deepseek' }
    if (service && serviceKey()) return { source: config.service.source }
    if (config.mode === 'independent' && config.service?.source === 'deepseek-search') {
      return { reason: service ? 'missing_key' : 'configuration' }
    }
    if (config.mode === 'auto' && (!config.service || config.engineFallback === true)) {
      const builtin = await builtinSearchStatus()
      if (builtin === 'ready') return { source: 'builtin-magpie' }
      if (config.engineFallback === true) return { source: 'bing' }
      return { reason: nativeRoutes.has(route) ? 'native_unavailable' : builtin }
    }
    if (config.engineFallback === true) return { source: 'bing' }
    if (usableService(config)) return { reason: 'missing_key' }
    return { reason: 'configuration' }
  }
  const ready = async route => Boolean((await status(route)).source)
  ctx.provide?.('androidSearchStatus', status)
  ctx.provide?.('androidSearchOptions', (args, queries) => {
    const n = args.n ?? current().maxResults ?? current().service?.maxResults ?? 6
    if (!Number.isInteger(n) || n < 1 || n > 20) throw new SearchError('n 须为 1 到 20。', 'WEB_SEARCH_INVALID_QUERY')
    return { queries: queries.map(query => parseQuery(query, args).wire), n }
  })
  ctx.provide?.('androidMergeSearchResults', mergeRankedSearchResults)
  const bySession = new WeakMap()
  ctx.provide?.('androidRecordSearch', (session, sources) => { if (session) bySession.set(session, sources) })
  ctx.provide?.('androidRecentSearch', session => bySession.get(session))
  const tests = new Map()
  ctx.web.registerSearchProvider({
    id: name,
    description: { zh: '统一联网搜索，返回排序后的摘要与链接。', en: 'Unified web search returning ranked excerpts and source links.' },
    available,
    ready,
    search: async (request, signal) => {
      signal?.throwIfAborted()
      const config = current()
      const plan = parseQuery(request.query)
      const selection = await status(request.llmProvider)
      signal?.throwIfAborted()
      const maximum = Math.min(20, request.maxResults ?? config.maxResults ?? config.service?.maxResults ?? 6)
      const candidates = Math.min(20, Math.max(maximum * 2, 10))
      const rank = value => rankSearchResults(value, maximum, plan)
      const engines = () => searchEngine(plan.wire, signal, process.env, value => rank(value).sources.length > 0)
      let result
      switch (selection.source) {
        case 'deepseek':
          result = await ctx.web.searchWithProvider(nativeSearchProvider, { ...request, maxResults: candidates }, signal)
          break
        case 'builtin-magpie':
          try { result = await builtinSearch(plan.wire, candidates, signal) }
          catch (error) {
            if (config.engineFallback !== true || error?.code !== 'WEB_PROVIDER_UNAVAILABLE') throw error
            return rank(await engines())
          }
          break
        case 'magpie': case 'tavily': case 'deepseek-search':
          result = await search({ ...config.service, maxResults: candidates }, serviceKey(), plan.wire, { signal })
          break
        case 'bing':
          result = await engines()
          break
        default:
          if (selection.reason === 'builtin_unavailable') throw new SearchError('Magpie 整合搜索未就绪，请先在模型服务里配置支持联网的供应商。', 'WEB_PROVIDER_UNAVAILABLE')
          if (selection.reason === 'missing_key') throw new SearchError('请先配置搜索服务的 API Key。', 'WEB_PROVIDER_CREDENTIAL_MISSING')
          throw new SearchError('当前会话没有可用的搜索服务，请在联网搜索设置中选择来源。', 'WEB_PROVIDER_UNAVAILABLE')
      }
      const ranked = rank(result)
      if (ranked.sources.length || selection.source === 'bing' || config.engineFallback !== true || config.mode !== 'auto') return ranked
      if (selection.source === 'builtin-magpie' && config.builtinSelected === true && config.preferConfigured === true &&
          await nativeReady(config, request.llmProvider)) {
        signal?.throwIfAborted()
        const fallback = rank(await ctx.web.searchWithProvider(nativeSearchProvider, { ...request, maxResults: candidates }, signal))
        if (fallback.sources.length) return fallback
      }
      if (selection.source === 'deepseek' && usableService(config) && serviceKey()) {
        const secondary = rank(await search({ ...config.service, maxResults: candidates }, serviceKey(), plan.wire, { signal }))
        if (secondary.sources.length) return secondary
      }
      if (config.preferConfigured === true && ['magpie', 'tavily', 'deepseek-search'].includes(selection.source)
          && await nativeReady(config, request.llmProvider)) {
        signal?.throwIfAborted()
        const secondary = rank(await ctx.web.searchWithProvider(nativeSearchProvider, { ...request, maxResults: candidates }, signal))
        if (secondary.sources.length) return secondary
      }
      if ((config.builtinSelected === true || config.service?.source === 'deepseek-search') && selection.source !== 'builtin-magpie' &&
          await builtinSearchStatus() === 'ready') {
        signal?.throwIfAborted()
        try {
          const fallback = rank(await builtinSearch(plan.wire, candidates, signal))
          if (fallback.sources.length) return fallback
        } catch (error) {
          if (signal?.aborted || error?.code !== 'WEB_PROVIDER_UNAVAILABLE') throw error
        }
      }
      try { return rank(await engines()) }
      catch (error) {
        if (signal?.aborted || error?.code !== 'WEB_SEARCH_ENGINE_UNAVAILABLE') throw error
        return ranked
      }
    },
  })
  const methods = new Map([
    ['android/search/test', async (params, lifetime) => {
      const requestId = params?.requestId
      if (typeof requestId !== 'string' || !requestId || requestId.length > 128) throw new SearchError('搜索测试缺少 requestId。')
      if (tests.has(requestId) || tests.size >= 4) throw new SearchError('已有搜索测试正在运行。')
      const controller = new AbortController()
      tests.set(requestId, controller)
      try {
        const signal = lifetime ? AbortSignal.any([controller.signal, lifetime]) : controller.signal
        const query = params.query ?? 'Android developer documentation'
        if (params.builtin === true) {
          const count = params.maxResults
          if (!Number.isInteger(count) || count < 1 || count > 20) throw new SearchError('搜索结果数量无效。', 'WEB_SEARCH_INVALID_QUERY')
          const ready = await builtinSearchStatus()
          signal.throwIfAborted()
          if (ready === 'ready') return rankSearchResults(await builtinSearch(query, count, signal), count)
          if (params.builtinOnly !== true && current().engineFallback === true) return rankSearchResults(await searchEngine(query, signal), count)
          throw new SearchError('内置 Magpie 搜索服务未就绪。', 'WEB_PROVIDER_UNAVAILABLE')
        }
        const draft = params.config != null
        return await search(draft ? params.config : current().service, draft ? params.key : serviceKey(), query, { signal })
      } finally { tests.delete(requestId) }
    }],
    ['android/search/cancel', params => {
      const controller = tests.get(params?.requestId)
      controller?.abort()
      return { cancelled: Boolean(controller) }
    }],
  ])
  ctx.on('sdk-extensions/resolve', method => methods.get(method))
  ctx.effect(() => () => { for (const controller of tests.values()) controller.abort(); tests.clear() }, 'android-search: tests')
}
