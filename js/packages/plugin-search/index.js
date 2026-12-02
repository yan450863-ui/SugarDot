import { builtinSearch, builtinSearchStatus, normalizeConfig, search, SearchError } from './search.js'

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
    if (await nativeReady(config, route)) return { source: 'deepseek' }
    if (usableService(config)) return serviceKey() ? { source: config.service.source } : { reason: 'missing_key' }
    if (config.mode === 'auto' && nativeRoutes.has(route)) return { reason: 'native_unavailable' }
    if (config.mode === 'auto' && !config.service) {
      const builtin = await builtinSearchStatus()
      return builtin === 'ready' ? { source: 'builtin-magpie' } : { reason: builtin }
    }
    return { reason: 'configuration' }
  }
  const ready = async route => Boolean((await status(route)).source)
  ctx.provide?.('androidSearchStatus', status)
  const tests = new Map()
  ctx.web.registerSearchProvider({
    id: name,
    description: { zh: '使用当前模型支持的原生搜索或已选搜索服务。', en: 'Search with the current model or the selected search service.' },
    available,
    ready,
    search: async (request, signal) => {
      signal?.throwIfAborted()
      const config = current()
      if (await nativeReady(config, request.llmProvider)) {
        signal?.throwIfAborted()
        const maximum = config.maxResults ?? 6
        return ctx.web.searchWithProvider(nativeSearchProvider,
          { ...request, maxResults: Math.min(maximum, request.maxResults ?? maximum) }, signal)
      }
      if (config.mode === 'auto' && !config.service && process.env.DSH_MAGPIE_ONLY === '1' &&
          process.env.DSH_MAGPIE_SOCKET && process.env.DSH_MAGPIE_LOCAL_TOKEN) {
        const maximum = config.maxResults ?? 6
        return builtinSearch(request.query, Math.min(maximum, request.maxResults ?? maximum), signal)
      }
      if (!usableService(config)) throw new SearchError('当前会话没有可用的搜索服务，请在联网搜索设置中选择来源。', 'WEB_PROVIDER_UNAVAILABLE')
      const maximum = normalizeConfig(config.service).maxResults
      return search({ ...config.service, maxResults: Math.min(maximum, request.maxResults ?? maximum) },
        serviceKey(), request.query, { signal })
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
          if (process.env.DSH_MAGPIE_ONLY !== '1' || !process.env.DSH_MAGPIE_SOCKET || !process.env.DSH_MAGPIE_LOCAL_TOKEN) {
            throw new SearchError('内置 Magpie 搜索服务未就绪。', 'WEB_PROVIDER_UNAVAILABLE')
          }
          const count = params.maxResults
          if (!Number.isInteger(count) || count < 1 || count > 20) throw new SearchError('搜索结果数量无效。', 'WEB_SEARCH_INVALID_QUERY')
          return await builtinSearch(query, count, signal)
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
