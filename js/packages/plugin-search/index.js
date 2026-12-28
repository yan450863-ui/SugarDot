import { searchEngine, SearchError } from './search.js'
import { mergeRankedSearchResults, rankSearchResults } from './results.js'
import { parseQuery } from './query.js'

export const name = 'android-search'
export const inject = ['web']

// Only the phone's explicit public-search switch enables chat and test requests.
function current() {
  try {
    const value = JSON.parse(process.env.DSH_ANDROID_SEARCH_CONFIG || 'null')
    if (value?.mode === 'auto' && value.engineFallback === true) return { maxResults: value.maxResults ?? 6 }
  } catch { /* Invalid or missing configuration keeps search disabled. */ }
}

function resultLimit(value) {
  if (!Number.isInteger(value) || value < 1 || value > 20) throw new SearchError('搜索结果数量须为 1 到 20。', 'WEB_SEARCH_INVALID_QUERY')
  return value
}

async function publicSearch({ query, maxResults }, signal) {
  signal?.throwIfAborted()
  const config = current()
  if (!config) throw new SearchError('联网搜索已关闭。', 'WEB_PROVIDER_UNAVAILABLE')
  const maximum = resultLimit(maxResults ?? config.maxResults)
  const plan = parseQuery(query)
  const rank = value => rankSearchResults(value, maximum, plan)
  const result = await searchEngine(plan.wire, signal, { plan, maximum, count: value => rank(value).sources.length })
  signal?.throwIfAborted()
  return rank(result)
}

export function apply(ctx) {
  const available = () => current() !== undefined
  ctx.provide?.('androidSearchStatus', async () => available() ? { source: 'public' } : { reason: 'disabled' })
  ctx.provide?.('androidSearchOptions', (args, queries) => {
    const n = resultLimit(args.n ?? current()?.maxResults ?? 6)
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
    ready: async () => available(),
    search: publicSearch,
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
        return await publicSearch({ query, maxResults: params.maxResults }, signal)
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
