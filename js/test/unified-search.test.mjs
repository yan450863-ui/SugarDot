import test from 'node:test'
import assert from 'node:assert/strict'
import { createPrivacyFetch } from '../packages/bundle-android/privacy-fetch.mjs'
import { apply } from '../packages/plugin-search/index.js'
import { searchEngine } from '../packages/plugin-search/search.js'
import { parseQuery } from '../packages/plugin-search/query.js'
import { mergeRankedSearchResults, rankSearchResults } from '../packages/plugin-search/results.js'

const hook = Symbol.for('dsh.android.privacyFetch')

test('search prefers configured sources, keeps the switch, and ranks merged results', async context => {
  const previous = process.env.DSH_ANDROID_SEARCH_CONFIG
  const previousHook = globalThis[hook]
  context.after(() => {
    if (previous === undefined) delete process.env.DSH_ANDROID_SEARCH_CONFIG
    else process.env.DSH_ANDROID_SEARCH_CONFIG = previous
    if (previousHook === undefined) delete globalThis[hook]
    else globalThis[hook] = previousHook
  })
  let tool
  const services = new Map()
  const request = { query: 'public test', llmProvider: 'deepseek-account' }
  const first = { url: 'http://example.test/item/?utm_source=feed', title: 'Community public test' }
  const duplicate = { url: 'https://example.test/item', title: 'Community public test', snippet: 'x'.repeat(550) }
  const official = { url: 'https://example.gov/official', title: 'Official public test' }
  apply({
    web: {
      registerSearchProvider: value => { tool = value },
      searchReadyWithProvider: (_id, route) => route === 'deepseek-account',
      searchWithProvider: () => ({ sources: [first, duplicate, official] }),
    },
    provide: (name, value) => services.set(name, value), on() {}, effect() {},
  })
  globalThis[hook] = async url => {
    assert.match(url, /^https:\/\/(cn|www)\.bing\.com\/search\?format=rss$/)
    return new Response('<rss><channel><item><title>Official public test</title><link>https://example.gov/official</link></item></channel></rss>')
  }
  process.env.DSH_ANDROID_SEARCH_CONFIG = JSON.stringify({ mode: 'auto', engineFallback: true, maxResults: 2 })
  const native = await tool.search(request)
  assert.deepEqual(native.sources.map(item => item.url), [official.url])
  assert.equal(services.get('androidSearchOptions')({ n: 12, site: 'example.gov' }, ['public test']).n, 12)
  assert.throws(() => services.get('androidSearchOptions')({ n: 21 }, ['public test']), { code: 'WEB_SEARCH_INVALID_QUERY' })
  assert.equal((await tool.search({ ...request, llmProvider: 'custom' })).sources[0].url, official.url)
  const merged = services.get('androidMergeSearchResults')([{ sources: [first] }, { sources: [duplicate, official] }], 1)
  assert.deepEqual(merged.sources, [official])
  assert.equal(merged.truncated, true)
  delete process.env.DSH_ANDROID_SEARCH_CONFIG
  assert.equal(await tool.ready('custom'), false)
  await assert.rejects(tool.search(request), { code: 'WEB_PROVIDER_UNAVAILABLE' })
})

test('all meaningful query terms are needed before authority can affect ranking', () => {
  for (const [query, home, title, snippet] of [
    ['中国搜索引擎市场份额2025', '中国政府网', '2025 年中国搜索引擎', '各搜索引擎市场份额统计'],
    ['小米汽车2025交付量', '小米汽车官网', '小米汽车 2025 年交付量公布', '年度数据'],
    ['openai api pricing per million tokens', 'OpenAI', 'OpenAI API pricing', 'Rates per million tokens'],
  ]) {
    const candidates = [{ url: 'https://example.gov/', title: home }, { url: 'https://data.example.com/report', title, snippet }]
    const plan = parseQuery(query)
    assert.deepEqual(rankSearchResults({ sources: candidates }, 6, plan).sources.map(s => s.title), [title])
    assert.deepEqual(rankSearchResults({ sources: candidates.slice(0, 1), content: 'upstream answer' }, 6, plan).sources, [])
  }
})

test('quotes, site, exclusions and inclusive publication dates are checked on actual excerpts', () => {
  const plan = parseQuery('openai "api pricing" -preview site:example.com after:2025-01-01 before:2025-12-31')
  const hit = { url: 'https://docs.example.com/pricing', title: 'OpenAI API pricing', publishedAt: '2025-12-31' }
  const sources = [hit, { ...hit, url: 'https://notexample.com' }, { ...hit, url: 'https://example.com/preview', snippet: 'Preview' },
    { ...hit, url: 'https://example.com/undated', publishedAt: undefined }, { ...hit, url: 'https://example.com/old', publishedAt: '2024-12-31' },
    { ...hit, url: 'https://example.com/phrase', title: 'OpenAI pricing for the API' }]
  assert.deepEqual(rankSearchResults({ sources }, 20, plan).sources, [hit])
  assert.throws(() => parseQuery('openai before:2025-02-30'), { code: 'WEB_SEARCH_INVALID_QUERY' })
})

test('engine selects Bing by proxy, falls back to 360, and masks queries before any URL is sent', async context => {
  const previous = globalThis[hook]
  context.after(() => {
    if (previous === undefined) delete globalThis[hook]
    else globalThis[hook] = previous
  })
  const calls = []
  const privateWord = 'synthetic-private-search-word'
  globalThis[hook] = createPrivacyFetch({
    getConfig: () => ({ enabled: true, words: [privateWord] }),
    seed: Buffer.alloc(32, 11).toString('base64'),
    statistics: { begin: () => ({ finish() {} }) },
    fetch: async (endpoint, init) => {
      const url = new URL(endpoint)
      calls.push(url.hostname)
      assert.equal(init.method, 'GET')
      assert.equal(init.body, undefined)
      assert.equal(init.redirect, 'error')
      assert.ok(!url.href.includes(privateWord))
      assert.match(url.searchParams.get('q'), /\{\{DSH_VALUE_[a-f0-9]{24}\}\}/)
      if (url.hostname === 'www.bing.com') return new Response('<html>Verification</html>')
      if (url.hostname === 'cn.bing.com') return new Response('<rss><channel><item><title>Android &amp; Linux</title><link>https://example.gov/docs?a=1&amp;b=2</link></item></channel></rss>')
      assert.equal(url.hostname, 'www.so.com')
      return new Response('<li class="res-list" data-result-type="richsum"><h3 class="res-title"><a data-mdurl="https://example.gov/direct" href="https://www.so.com/redirect">Result <em>title</em></a></h3><span class="res-list-summary" data-result-summary>Source excerpt</span></li>')
    },
  })
  const direct = await searchEngine(privateWord, undefined, {})
  assert.equal(direct.sources[0].title, 'Android & Linux')
  assert.equal(direct.sources[0].url, 'https://example.gov/docs?a=1&b=2')
  const viaProxy = await searchEngine(privateWord, undefined, { HTTPS_PROXY: 'http://localhost:8000' })
  assert.deepEqual(calls, ['cn.bing.com', 'www.bing.com', 'www.so.com'])
  assert.equal(viaProxy.sources[0].url, 'https://example.gov/direct')
  assert.equal(viaProxy.sources[0].snippet, 'Source excerpt')
})

test('empty search distinguishes no upstream sources from candidates filtered out', () => {
  const query = parseQuery('android browser documentation')
  const noUpstream = rankSearchResults({ sources: [] }, 6, query)
  const filtered = rankSearchResults({ sources: [{ url: 'https://example.test', title: 'A calendar' }] }, 6, query)
  assert.match(mergeRankedSearchResults([noUpstream], 6).content, /returned no source candidates/)
  const empty = mergeRankedSearchResults([noUpstream, filtered], 6)
  assert.match(empty.content, /with 1 provider candidates, but none passed/)
  assert.deepEqual(empty.sources, [])
  assert.equal(empty.candidateCount, 1)
})

test('Android search handles mixed scripts without touching the native segmenter', async t => {
  const original = Object.getOwnPropertyDescriptor(Intl, 'Segmenter')
  Object.defineProperty(Intl, 'Segmenter', { configurable: true, get() { throw new Error('unsafe Android segmenter') } })
  t.after(() => Object.defineProperty(Intl, 'Segmenter', original))
  const safe = await import('../packages/plugin-search/query.js?android-regression')
  const plan = safe.parseQuery('中文搜索Android２０２６ site:example.com')
  assert.deepEqual(plan.required, ['中文搜索', 'android2026'])
  const url = new URL('https://example.com')
  assert.ok(safe.matchSearchSource(plan, url, { title: '中文 Android2026', snippet: '搜索功能' }))
  assert.equal(safe.matchSearchSource(plan, url, { title: '中文 Android2026' }), false)
})

test('Chinese fallback extracts mobile source and reports blocked redirects', async t => {
  const previous = globalThis[hook]
  t.after(() => { globalThis[hook] = previous })
  let blocked = false
  globalThis[hook] = async url => url.includes('m.so.com') && !blocked
    ? new Response('<div data-pcurl="https://example.org/blanket" class="g-card res-list"><a><h3 class="res-title"><em>电热毯</em>新规</h3></a><div class=summary>3C认证</div></div>')
    : new Response('', {status:302})
  const q = '电热毯 3C认证 新规'
  const result = rankSearchResults(await searchEngine(q, undefined, {}), 3, parseQuery(q))
  assert.equal(result.sources[0].url, 'https://example.org/blanket')
  blocked = true
  await assert.rejects(searchEngine(q, undefined, {}), /验证/)
})

test('news fallbacks keep the privacy boundary and unwrap Bing source links', async t => {
  const previous = globalThis[hook]
  t.after(() => { globalThis[hook] = previous })
  const calls = []
  let google = false
  globalThis[hook] = createPrivacyFetch({
    getConfig: () => ({ enabled: true, words: ['private-sample'] }), seed: Buffer.alloc(32, 7).toString('base64'),
    statistics: { begin: () => ({ finish() {} }) },
    fetch: async (endpoint, init) => {
      const u = new URL(endpoint)
      calls.push(u.hostname)
      assert.equal(init.redirect, 'error')
      assert.match(u.searchParams.get('q'), /\{\{DSH_VALUE_/)
      assert.ok(!u.href.includes('private-sample'))
      if (u.pathname !== '/news/search' && u.hostname !== 'news.google.com' || google && u.hostname !== 'news.google.com') return new Response('', { status: 302 })
      const link = google ? 'https://news.google.com/rss/articles/abc' : 'https://www.bing.com/news/apiclick.aspx?url=https%3A%2F%2Fexample.org%2Fnews'
      return new Response(`<rss><item><title>调整电热毯CCC认证实施要求</title><link>${link}</link></item></rss>`)
    },
  })
  const query = '电热毯 3C认证 新规'
  const run = async () => rankSearchResults(await searchEngine(query + ' private-sample', undefined, {}), 3, parseQuery(query))
  assert.equal((await run()).sources[0].url, 'https://example.org/news')
  google = true
  assert.equal((await run()).sources[0].url, 'https://news.google.com/rss/articles/abc')
  assert.equal(calls.at(-1), 'news.google.com')
  await assert.rejects(globalThis[hook]('https://news.google.com/other', {method:'POST', body:'{"query":"x"}'}, {kind:'search', providerId:'googleNews', queryInUrl:true}), {code:'PRIVACY_SEARCH_REQUEST'})
})
