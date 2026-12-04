import test from 'node:test'
import assert from 'node:assert/strict'
import { apply } from '../packages/plugin-search/index.js'
import { search } from '../packages/plugin-search/search.js'

const hook = Symbol.for('dsh.android.privacyFetch')
const service = { source: 'deepseek-search', baseUrl: 'https://api.deepseek.com', maxResults: 3 }
const officialResult = { title: 'fixture topic', url: 'https://example.test/official', snippet: '', summary: 'excerpt', date: '2026-12-03' }
const kw = { query: 'fixture topic', llmProvider: 'deepseek-account', maxResults: 4 }

function scoped(context) {
  const oldHook = globalThis[hook]
  const names = ['DSH_ANDROID_SEARCH_CONFIG', 'DSH_ANDROID_SEARCH_KEY', 'DSH_MAGPIE_ONLY', 'DSH_MAGPIE_SOCKET', 'DSH_MAGPIE_LOCAL_TOKEN']
  const values = names.map(name => process.env[name])
  context.after(() => {
    if (oldHook === undefined) delete globalThis[hook]
    else globalThis[hook] = oldHook
    names.forEach((name, i) => {
      if (values[i] === undefined) delete process.env[name]
      else process.env[name] = values[i]
    })
  })
}

test('DeepSeek posts only to the official endpoint, does not follow redirects and normalizes citations', async t => {
  scoped(t)
  let calls = 0
  globalThis[hook] = async (url, init, meta) => {
    calls++
    assert.equal(url, 'https://api.deepseek.com/v1/tools/search')
    assert.equal(init.method, 'POST')
    assert.equal(init.redirect, 'error')
    assert.equal(new Headers(init.headers).get('authorization'), 'Bearer fixture-key')
    assert.equal(meta.providerId, 'deepseek-search')
    assert.equal(meta.kind, 'search')
    assert.deepEqual(JSON.parse(init.body), { query: 'fixture topic', count: 3 })
    return Response.json({ results: [officialResult, { url: 'file:///secret' }, { ...officialResult, url: officialResult.url + '#copy' }] })
  }
  assert.deepEqual(await search(service, 'fixture-key', 'fixture topic'), {
    sources: [{ title: 'fixture topic', url: officialResult.url, snippet: 'excerpt', publishedAt: '2026-12-03' }], truncated: false,
  })
  await assert.rejects(search({ ...service, baseUrl: 'https://elsewhere.test' }, 'fixture-key', 'fixture topic'))
  await assert.rejects(search(service, 'fixture-key', '中'.repeat(129)), { code: 'WEB_SEARCH_INVALID_QUERY' })
  assert.equal(calls, 1)
})

test('automatic priority is configurable without duplicate queries on success or charge failures', async t => {
  scoped(t)
  const calls = []
  let officialStatus = 200
  let officialEmpty = false
  let nativeEmpty = false
  let registered
  let status
  apply({
    web: {
      registerSearchProvider(value) { registered = value },
      searchReadyWithProvider(_id, route) { return route === 'deepseek-account' },
      async searchWithProvider() { calls.push('native'); return { sources: nativeEmpty ? [] : [{ title: 'fixture topic', url: 'https://example.test/native' }] } },
    },
    provide(name, fn) { if (name === 'androidSearchStatus') status = fn },
    on() {},
    effect() {},
  })
  globalThis[hook] = async (_url, _init, { providerId }) => {
    assert.equal(providerId, 'deepseek-search')
    calls.push('configured')
    return Response.json({ results: officialEmpty ? [] : [officialResult] }, { status: officialStatus })
  }
  const cfg = (options = {}) => {
    process.env.DSH_ANDROID_SEARCH_CONFIG = JSON.stringify({ mode: 'auto', engineFallback: true, ...options })
  }
  process.env.DSH_ANDROID_SEARCH_KEY = 'fixture-key'
  cfg()
  assert.equal((await registered.search(kw)).sources[0].url, 'https://example.test/native')
  assert.deepEqual(calls.splice(0), ['native'])
  cfg({ service })
  nativeEmpty = true
  assert.equal((await registered.search(kw)).sources[0].url, officialResult.url)
  assert.deepEqual(calls.splice(0), ['native', 'configured'])
  cfg({ service, preferConfigured: true })
  nativeEmpty = false
  assert.equal((await registered.search(kw)).sources[0].url, officialResult.url)
  assert.deepEqual(calls.splice(0), ['configured'])
  officialEmpty = true
  assert.equal((await registered.search(kw)).sources[0].url, 'https://example.test/native')
  assert.deepEqual(calls.splice(0), ['configured', 'native'])
  officialStatus = 402
  await assert.rejects(registered.search(kw), { code: 'WEB_SEARCH_QUOTA' })
  assert.deepEqual(calls.splice(0), ['configured'])
  officialStatus = 401
  await assert.rejects(registered.search(kw), { code: 'WEB_PROVIDER_CREDENTIAL_MISSING' })
  assert.deepEqual(calls.splice(0), ['configured'])
  cfg({ service, mode: 'independent' })
  delete process.env.DSH_ANDROID_SEARCH_KEY
  assert.deepEqual(await status(kw.llmProvider), { reason: 'missing_key' })
  assert.equal(await registered.ready(kw.llmProvider), false)
  await assert.rejects(registered.search(kw), { code: 'WEB_PROVIDER_CREDENTIAL_MISSING' })
  assert.deepEqual(calls.splice(0), [])
})

test('automatic DeepSeek opt-in retains configured built-in Magpie as a fallback', async t => {
  scoped(t)
  const calls = []
  let registered
  apply({ web: { registerSearchProvider(value) { registered = value } }, on() {}, effect() {} })
  process.env.DSH_MAGPIE_ONLY = '1'
  process.env.DSH_MAGPIE_SOCKET = 'local-fixture-socket'
  process.env.DSH_MAGPIE_LOCAL_TOKEN = 'local-fixture-token'
  process.env.DSH_ANDROID_SEARCH_KEY = 'deepseek-fixture-key'
  const config = { mode: 'auto', engineFallback: true, service, preferConfigured: true }
  process.env.DSH_ANDROID_SEARCH_CONFIG = JSON.stringify(config)
  globalThis[hook] = async (url, init, meta) => {
    calls.push([meta.providerId, init.method])
    if (meta.providerId === 'deepseek-search') return Response.json({ results: [] })
    assert.equal(url, 'http://dsh-magpie.internal/android/search')
    assert.equal(new Headers(init.headers).has('authorization'), false)
    if (init.method === 'GET') return Response.json({ ready: true })
    return Response.json({ sources: [{ url: 'https://example.test/magpie', title: 'fixture topic', cited_text: 'Magpie' }] })
  }
  const query = { ...kw, llmProvider: 'another-model' }
  assert.equal((await registered.search(query)).sources[0].url, 'https://example.test/magpie')
  assert.deepEqual(calls.splice(0), [['deepseek-search', 'POST'], ['magpie', 'GET'], ['magpie', 'POST']])
  process.env.DSH_ANDROID_SEARCH_CONFIG = JSON.stringify({ ...config, mode: 'independent' })
  assert.deepEqual((await registered.search(query)).sources, [])
  assert.deepEqual(calls, [['deepseek-search', 'POST']])
})
