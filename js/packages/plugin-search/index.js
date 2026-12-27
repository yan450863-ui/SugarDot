import { builtinSearch, builtinSearchStatus, normalizeConfig, search, searchEngine, SearchError } from './search.js'
import { mergeRankedSearchResults, rankSearchResults } from './results.js'
import { parseQuery } from './query.js'

export const name = 'android-search'
export const inject = ['web']

function configured(env) {
  try {
    const value = JSON.parse(env.DSH_ANDROID_SEARCH_CONFIG || '{}')
    if (['auto', 'gateway', 'independent'].includes(value?.mode)) {
      if (value.mode !== 'independent' && value.service?.source === 'deepseek-search') {
        // Older or externally supplied preferences must never activate paid official search.
        return { ...value, service: undefined }
      }
      return value
    }
    // Older host fixtures and app builds exported the service directly.
    if (value?.source === 'magpie' || value?.source === 'tavily') {
      return { mode: value.source === 'magpie' ? 'gateway' : 'independent', service: value }
    }
  } catch { /* An invalid configuration has no available search service. */ }
  return {}
}

export function apply(ctx) {
  const current = () => configured(process.env)
  const ordered = (request) => {
    let routes
    try { routes = JSON.parse(process.env.DSH_FUNCTION_ROUTES || '{}') } catch { return undefined }
    const targets = routes.search
    if (!targets?.length || !routes.searchChatModels?.length || !request) return targets
    const chat = ctx.get?.('agents')?.currentInitiator?.()?.session?.requestContext?.()
    if (!chat?.model || chat.provider !== request.llmProvider || !chat.provider?.startsWith('magpie-core-') ||
        !routes.searchChatModels.includes(chat.model)) return targets
    return [chat.model, ...targets.filter(target => target !== chat.model)]
  }
  const usableService = config => {
    try { normalizeConfig(config.service); return true } catch { return false }
  }
  const available = () => current().mode !== undefined
  const serviceKey = () => process.env.DSH_ANDROID_SEARCH_KEY?.trim()
  const status = async () => {
    const config = current()
    if (!config.mode) return { reason: 'disabled' }
    const routes = ordered()
    if (routes) return routes.length ? { source: 'ordered' } : { reason: 'disabled' }
    // No explicitly selected search provider: stay on the bundled, keyless public sources.
    // Do not probe a paid model or a running Magpie gateway just because one exists.
    if (config.mode === 'auto' && config.engineFallback === true && !config.builtinSelected &&
        !config.service) return { source: 'bing' }
    const service = usableService(config)
    if (config.builtinSelected === true) {
      if (config.mode === 'gateway') {
        return await builtinSearchStatus() === 'ready' ? { source: 'builtin-magpie' } : { reason: 'builtin_unavailable' }
      }
      if (config.mode === 'auto' && config.preferConfigured === true &&
          await builtinSearchStatus() === 'ready') return { source: 'builtin-magpie' }
    }
    if (config.mode === 'auto' && config.preferConfigured === true && service && serviceKey()) return { source: config.service.source }
    if (service && serviceKey()) return { source: config.service.source }
    if (config.mode === 'independent' && config.service?.source === 'deepseek-search') {
      return { reason: service ? 'missing_key' : 'configuration' }
    }
    if (config.mode === 'auto' && (!config.service || config.engineFallback === true)) {
      const builtin = await builtinSearchStatus()
      if (builtin === 'ready') return { source: 'builtin-magpie' }
      if (config.engineFallback === true) return { source: 'bing' }
      return { reason: builtin }
    }
    if (config.engineFallback === true) return { source: 'bing' }
    if (usableService(config)) return { reason: 'missing_key' }
    return { reason: 'configuration' }
  }
  const ready = async () => Boolean((await status()).source)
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
    description: { zh: '联网搜索，按来源分类整理摘录，保留原文链接。', en: 'Web search with grouped excerpts and source links.' },
    available,
    ready,
    search: async (request, signal) => {
      signal?.throwIfAborted()
      const config = current()
      const plan = parseQuery(request.query)
      const selection = await status()
      signal?.throwIfAborted()
      const maximum = Math.min(20, request.maxResults ?? config.maxResults ?? config.service?.maxResults ?? 6)
      const candidates = Math.min(20, Math.max(maximum * 2, 10))
      const rank = value => rankSearchResults(value, maximum, plan)
      const engines = (attempt = signal) => searchEngine(plan.wire, attempt, { plan, maximum, count: value => rank(value).sources.length })
      let result
      switch (selection.source) {
        case 'ordered': {
          let last
          for (const target of new Set(ordered(request))) {
            signal?.throwIfAborted()
            try {
              const timeout = AbortSignal.timeout(25000)
              const attempt = signal ? AbortSignal.any([signal, timeout]) : timeout
              if (target === '@web') result = await engines(attempt)
              else if (target === '@magpie') result = await builtinSearch(plan.wire, candidates, attempt)
              else if (target === '@service') {
                if (!usableService(config) || !serviceKey()) throw new SearchError('搜索服务未配置', 'WEB_PROVIDER_UNAVAILABLE')
                result = await search({ ...config.service, maxResults: candidates }, serviceKey(), plan.wire, { signal: attempt })
              } else result = await builtinSearch(plan.wire, candidates, attempt, target)
              const ranked = rank(result)
              if (ranked.sources.length) return ranked
              last = ranked
            } catch (error) {
              if (signal?.aborted || error.code === 'WEB_SEARCH_INVALID_QUERY' || error.code === 'WEB_PRIVACY_UNAVAILABLE' ||
                  (error.code?.startsWith('PRIVACY_') && error.code !== 'PRIVACY_NETWORK')) throw error
              last = error
            }
          }
          if (last instanceof Error) throw last
          return last
        }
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
      if (config.builtinSelected === true && selection.source !== 'builtin-magpie' &&
          await builtinSearchStatus() === 'ready') {
        signal?.throwIfAborted()
        try {
          const fallback = rank(await builtinSearch(plan.wire, candidates, signal))
          if (fallback.sources.length) return fallback
        } catch (error) {
          if (signal?.aborted || error?.code !== 'WEB_PROVIDER_UNAVAILABLE') throw error
        }
      }
      return rank(await engines())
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
          const ready = params.publicOnly === true ? 'public' : await builtinSearchStatus()
          signal.throwIfAborted()
          if (ready === 'ready') return rankSearchResults(await builtinSearch(query, count, signal), count)
          if (params.builtinOnly !== true && (params.publicOnly === true || current().engineFallback === true)) {
            const plan = parseQuery(query)
            const rank = result => rankSearchResults(result, count, plan)
            return rank(await searchEngine(plan.wire, signal, { plan, maximum: count, count: value => rank(value).sources.length }))
          }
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
