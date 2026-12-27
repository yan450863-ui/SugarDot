import test from 'node:test'
import assert from 'node:assert/strict'
import { apply } from '../packages/plugin-search/index.js'
import { createPrivacyFetch } from '../packages/bundle-android/privacy-fetch.mjs'
import { parseQuery } from '../packages/plugin-search/query.js'
import { rankSearchResults } from '../packages/plugin-search/results.js'
import { publicSearchRoutes } from '../packages/plugin-search/public-sources.js'

const hook = Symbol.for('dsh.android.privacyFetch')
const rss = rows => new Response(`<rss>${rows.map(([url, title]) => `<item><link>${url}</link><title>${title}</title></item>`).join('')}</rss>`)
const duck = (url, title) => `<div class="result results_links web-result"><a class="result__a" href="//duckduckgo.com/l/?uddg=${encodeURIComponent(url)}&amp;rut=ignore">${title}</a><a class="result__snippet">来源<em>摘要</em></a></div>`

function setup(t, fetch, options = {}) {
  const original = globalThis[hook]
  const vars = { DSH_ANDROID_SEARCH_CONFIG: JSON.stringify({ mode: 'auto', engineFallback: true }),
    DSH_FUNCTION_ROUTES: JSON.stringify({ search: options.routes ?? ['@web'] }) }
  const before = Object.entries(vars).map(([key]) => [key, process.env[key]])
  t.after(() => {
    if (original) globalThis[hook] = original
    else delete globalThis[hook]
    for (const [key, value] of before) if (value === undefined) delete process.env[key]; else process.env[key] = value
  })
  Object.assign(process.env, vars)
  globalThis[hook] = createPrivacyFetch({ getConfig: options.getConfig ?? (() => ({ enabled: true, words: ['MixedCaseMarker'] })),
    seed: Buffer.alloc(32, 8).toString('base64'), statistics: { begin: () => ({ finish() {} }) },
    fetch: (endpoint, init) => fetch(new URL(endpoint), init) })
  let tool
  apply({ web: { registerSearchProvider(v) { tool = v } }, on() {}, effect() {} })
  return (query, maxResults = 1, signal) => tool.search({ query, maxResults }, signal)
}

test('a focused query uses only the matching public catalogue and returns publisher URLs', async t => {
  const cases = [
    ['site:github.com OkHttp', 'api.github.com', 'q', 'OkHttp', { items: [{ full_name: 'square/okhttp', html_url: 'https://other.test/' }] }, 'https://github.com/square/okhttp'],
    ['npm react', 'registry.npmjs.org', 'text', 'react', { objects: [{ package: { name: 'react', version: '19.0' } }] }, 'https://www.npmjs.com/package/react'],
    ['site:zh.wikipedia.org 光合作用', 'zh.wikipedia.org', 'q', '光合作用', { pages: [{ title: '光合作用', key: '光合作用', excerpt: '<span>植物</span>' }] }, 'https://zh.wikipedia.org/wiki/光合作用'],
    ['Wikipedia Android', 'en.wikipedia.org', 'q', 'Android', { pages: [{ title: 'Android', key: 'Android_(operating_system)' }] }, 'https://en.wikipedia.org/wiki/Android_(operating_system)'],
    ['Stack Overflow Android', 'api.stackexchange.com', 'q', 'Android', { items: [{ title: 'Android &amp; Kotlin', question_id: 42 }] }, 'https://stackoverflow.com/questions/42'],
    ['论文 climate after:2025-01-01', 'api.crossref.org', 'query.bibliographic', 'climate', { message: { items: [
      { DOI: '10.1234/wrong', title: ['Climate'], published: { 'date-parts': [[2025]] } },
      { DOI: '10.1234/good', title: ['Climate'], published: { 'date-parts': [[2025, 1, 1]] } },
    ] } }, 'https://doi.org/10.1234/good'],
  ]
  const calls = []
  const search = setup(t, async url => {
    calls.push(url)
    return Response.json(cases.find(row => row[1] === url.hostname)?.[4] ?? {})
  })
  for (const [query, host, key, text, , url] of cases) {
    const result = await search(query)
    assert.equal(calls.length, 1, query)
    assert.equal(calls[0].hostname, host)
    assert.equal(calls.pop().searchParams.get(key), text)
    assert.equal(decodeURI(result.sources[0]?.url), url)
  }
})

test('masking precedes catalogue conversion, strict endpoint checks and GET without credentials', async t => {
  const calls = []
  const search = setup(t, async (url, init) => {
    calls.push({ url, init })
    return Response.json({ objects: [{ package: { name: 'test', description: 'MixedCaseMarker' } }] })
  })
  await search('npm MixedCaseMarker -internal site:npmjs.com')
  assert.equal(calls.length, 1)
  const [{ url, init }] = calls
  assert.equal(init.method, 'GET')
  assert.equal(init.redirect, 'error')
  assert.equal(init.body, undefined)
  assert.equal(new Headers(init.headers).has('authorization'), false)
  assert.match(url.searchParams.get('text'), /^\{\{DSH_VALUE_[a-f0-9]{24}\}\}$/)
  for (const endpoint of ['https://registry.npmjs.org/-/v1/search?size=10&extra=1', 'https://api.github.com/search/repositories?per_page=10',
    'https://registry.npmjs.org.evil.test/-/v1/search?size=10']) {
    await assert.rejects(globalThis[hook](endpoint, { method: 'POST', body: '{"query":"test"}' },
      { kind: 'search', providerId: 'npm', queryInUrl: true }), { code: 'PRIVACY_SEARCH_REQUEST' })
  }
  assert.equal(calls.length, 1)
})

test('sparse sources combine direct links, drop unsafe redirects and promote an official Chinese notice', async t => {
  const calls = []
  const query = '电热毯 3C认证 新规'
  const search = setup(t, async url => {
    calls.push(url.hostname)
    if (url.hostname === 'html.duckduckgo.com') return new Response(
      duck('https://www.cnca.gov.cn/report?utm_source=feed', '关于发布电<em>热毯</em>强制性产品认证实施规则的公告') +
      duck('javascript:alert(1)', query) + duck('https://name:password@invalid.test', query) + duck('https://other.test/', '电热毯'))
    return rss([['https://www.cnca.gov.cn/report', query], ['https://example.test/article', query]])
  })
  const result = await search(query, 2)
  assert.deepEqual(calls, ['html.duckduckgo.com', 'www.bing.com'])
  assert.equal(result.candidateCount, 4)
  assert.deepEqual(result.sources.map(s => s.url), ['https://www.cnca.gov.cn/report', 'https://example.test/article'])
  assert.match(result.sources[0].title, /关于发布电热毯/)
  assert.equal(result.sources[0].snippet, '来源摘要')
})

test('a slow source is cancelled once the backup provides enough distinct hits', async t => {
  let first, calls = 0
  const search = setup(t, async (url, init) => {
    calls++
    if (url.hostname === 'api.github.com') {
      first = init.signal
      return new Promise((_, reject) => first.addEventListener('abort', () => reject(first.reason), { once: true }))
    }
    return rss([['https://github.com/square/okhttp', 'OkHttp']])
  })
  assert.equal((await search('OkHttp site:github.com')).sources.length, 1)
  assert.equal(calls, 2)
  assert.ok(first.aborted)
})

test('caller cancellation discards partial results and privacy errors stop even an ordered fallback', async t => {
  const controller = new AbortController()
  let calls = 0
  const search = setup(t, async () => {
    if (++calls === 1) return rss([['https://example.test/', 'Android']])
    controller.abort()
    return new Response('blocked', { status: 429 })
  })
  await assert.rejects(search('Android', 3, controller.signal), { name: 'AbortError' })
  assert.equal(calls, 2)
  let reads = 0
  const fail = setup(t, () => { calls++ }, { routes: ['@web', '@service'], getConfig: () => { reads++; throw new Error('unavailable') } })
  await assert.rejects(fail('Android'), { code: 'PRIVACY_CONFIG' })
  assert.equal(reads, 1)
  assert.equal(calls, 2)
})

test('a catalogue error can fall back, unrelated site limits never contact it, and empty results survive a blocked source', async t => {
  const calls = []
  const search = setup(t, async url => {
    calls.push(url.hostname)
    if (url.hostname === 'api.github.com') return new Response('quota', { status: 429 })
    if (url.pathname === '/search') return rss([['https://github.com/owner/sample', 'sample']])
    return new Response('challenge', { status: 202 })
  })
  assert.equal((await search('GitHub sample')).sources.length, 1)
  assert.equal(calls.shift(), 'api.github.com')
  calls.length = 0
  const miss = await search('GitHub sample site:example.org')
  assert.ok(!calls.includes('api.github.com'))
  assert.equal(miss.sources.length, 0)
  assert.equal(miss.candidateCount, 1)
})

test('dates prefer news, and URL deduplication preserves the citation and publisher diversity', () => {
  const plan = parseQuery('Android after:2025-01-01')
  assert.deepEqual(publicSearchRoutes(plan.wire, plan).slice(0, 2).map(r => r.id), ['bingNews', 'googleNews'])
  const urls = ['https://a.test/1?z=1&a=2', 'https://a.test/1?a=2&z=1', 'https://a.test/2', 'https://b.test/1']
  const sources = urls.map(url => ({ url, title: 'Android', publishedAt: '2025-01-02' }))
  assert.deepEqual(rankSearchResults({ sources }, 2, plan).sources.map(x => x.url), [urls[1], urls[3]])
})

test('IANA site search filters the official directory locally and never forwards the query', async t => {
  const calls = []
  const search = setup(t, async url => {
    calls.push(url.href)
    return new Response('<a href="/help/example-domains">Example domains</a><a href="/help/other">Other</a>' +
      '<a href="https://elsewhere.test/help/example-domains">Example domains</a>')
  })
  const result = await search('IANA Example Domains site:iana.org', 5)
  assert.deepEqual(calls, ['https://www.iana.org/help'])
  assert.deepEqual(result.sources.map(it => it.url), ['https://www.iana.org/help/example-domains'])
})

test('unconfigured chat and the free-source probe never contact a model or a paid API', async t => {
  const hits = []
  const query = 'OpenHarmony ArkUI'
  const request = setup(t, (url, init) => {
    hits.push(url.hostname)
    assert.equal(new Headers(init.headers).has('authorization'), false)
    if (url.hostname === 'html.duckduckgo.com') return new Response(duck('https://docs.openharmony.cn/', query))
    return rss([])
  })
  delete process.env.DSH_FUNCTION_ROUTES
  const previousFetch = globalThis[hook]
  const providers = []
  globalThis[hook] = (url, init, meta) => {
    providers.push(meta.providerId)
    return previousFetch(url, init, meta)
  }
  const result = await request(query)
  assert.equal(result.sources[0]?.url,'https://docs.openharmony.cn/')
  // A removed legacy fallback can leave the preference flag set, with no selected gateway.
  process.env.DSH_ANDROID_SEARCH_CONFIG = JSON.stringify({mode:'auto',engineFallback:true,
    preferConfigured:true,service:{source:'deepseek-search'}})
  assert.equal((await request(query)).sources[0]?.url,'https://docs.openharmony.cn/')
  let resolve
  apply({ web: {registerSearchProvider(){}}, on(name, fn){if(name==='sdk-extensions/resolve')resolve=fn},effect(){} })
  const check = await resolve('android/search/test')({requestId:'free-test',query,maxResults:1,builtin:true,publicOnly:true})
  assert.equal(check.sources[0]?.url,'https://docs.openharmony.cn/')
  assert(hits.length>=3)
  assert(providers.every(Boolean))
  assert(hits.every(host=>['html.duckduckgo.com','www.bing.com'].includes(host)))
  assert(!providers.some(p=>['magpie','deepseek-search','tavily'].includes(p)))
})
