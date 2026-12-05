import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { normalizeConfig, parseMagpieResult, search } from '../packages/plugin-search/search.js'
import { apply } from '../packages/plugin-search/index.js'

const hookKey = Symbol.for('dsh.android.privacyFetch')

test('automatic search enables built-in Magpie only when its private service is ready', async context => {
  const statusEnv = {
    DSH_MAGPIE_ONLY: '1', DSH_MAGPIE_SOCKET: 'fixture-socket', DSH_MAGPIE_LOCAL_TOKEN: 'fixture-local-token',
    DSH_ANDROID_SEARCH_CONFIG: JSON.stringify({ mode: 'auto', maxResults: 3 }),
  }
  for (const [key, value] of Object.entries(statusEnv)) {
    const previous = process.env[key]
    context.after(() => { if (previous === undefined) delete process.env[key]; else process.env[key] = previous })
    process.env[key] = value
  }
  const previous = globalThis[hookKey]
  context.after(() => { if (previous === undefined) delete globalThis[hookKey]; else globalThis[hookKey] = previous })
  let ready = false
  let failure = ''
  let provider
  let resolveMethod
  globalThis[hookKey] = async (url, init, options) => {
    assert.equal(url, 'http://dsh-magpie.internal/android/search')
    assert.equal(options.kind, 'search')
    if (init.method === 'GET') {
      assert.equal(options.trackStatistics, false)
      return Response.json({ ready })
    }
    const input = JSON.parse(init.body)
    assert.equal(input.query, 'fixture topic')
    assert.ok([3, 12].includes(input.count))
    assert.equal(new Headers(init.headers).has('authorization'), false)
    if (failure) return Response.json({ code: failure }, { status: failure === 'rate_limited' ? 429 : 502 })
    return Response.json({ sources: [{ url: 'https://example.test/', title: 'Fixture topic', cited_text: 'Snippet' }] })
  }
  apply({ web: { registerSearchProvider(value) { provider = value } }, on(event, callback) {
    if (event === 'sdk-extensions/resolve') resolveMethod = callback
  }, effect() {} })
  const query = { query: 'fixture topic', llmProvider: 'magpie-chat', maxResults: 6 }
  const runTest = () => resolveMethod('android/search/test')({ requestId: 'builtin-test', builtin: true, query: query.query, maxResults: 3 })
  assert.equal(await provider.ready(query.llmProvider), false)
  ready = true
  assert.equal(await provider.ready(query.llmProvider), true)
  assert.equal((await provider.search(query)).sources[0].snippet, 'Snippet')
  assert.equal((await runTest()).sources[0].url, 'https://example.test/')
  failure = 'rate_limited'
  await assert.rejects(runTest(), { code: 'WEB_RATE_LIMITED' })
  failure = 'upstream_credentials'
  await assert.rejects(runTest(), { code: 'WEB_PROVIDER_CREDENTIAL_MISSING' })
  failure = 'network'
  await assert.rejects(provider.search(query), { code: 'WEB_SEARCH_NETWORK' })
})

async function serverFor(context, handler) {
  const server = createServer(handler)
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  context.after(() => { server.closeAllConnections(); server.close() })
  return `http://127.0.0.1:${server.address().port}`
}

test('normalizes search endpoints and refuses credentials in addresses', () => {
  assert.equal(normalizeConfig({ source: 'magpie', baseUrl: 'http://localhost:3425/v1/' }).endpoint, 'http://localhost:3425/mcp/magpie/web-search')
  assert.equal(normalizeConfig({ source: 'magpie', baseUrl: 'https://example.test/proxy/v1' }).endpoint, 'https://example.test/proxy/mcp/magpie/web-search')
  assert.equal(normalizeConfig({ source: 'tavily' }).endpoint, 'https://api.tavily.com/search')
  assert.throws(() => normalizeConfig({ source: 'tavily', baseUrl: 'https://key:secret@example.test' }))
})

test('parses Magpie actual text results and deduplicates URLs', () => {
  const result = parseMagpieResult({ content: [{ type: 'text', text: '1. First — https://example.com/a\nFirst facts.\n\n2. Duplicate — http://example.com/a#section\nOther facts.\n\n3. Second — https://example.org/b\nSecond facts.' }] }, 1)
  assert.equal(result.sources.length, 1)
  assert.equal(result.sources[0].title, 'First')
  assert.equal(result.sources[0].snippet, 'First facts.')
  assert.equal(result.truncated, true)
  const markdown = parseMagpieResult({ content: [{ type: 'text', text: '[First](https://example.com/a)\nFacts\n[Second](https://example.org/b)\nOther facts' }] }, 6)
  assert.equal(markdown.sources.length, 2)
  assert.equal(markdown.sources[0].snippet, 'Facts')
  assert.throws(() => parseMagpieResult({ isError: true, content: [{ text: 'secret' }] }, 6), error => !error.message.includes('secret'))
})

test('Magpie accepts complete final SSE event at EOF', async context => {
  const baseUrl = await serverFor(context, async (request, response) => {
    let body = ''
    for await (const chunk of request) body += chunk
    const message = JSON.parse(body)
    if (message.method === 'notifications/initialized') { response.writeHead(202); response.end(); return }
    response.writeHead(200, { 'content-type': 'text/event-stream' })
    response.end('data: ' + JSON.stringify({ jsonrpc: '2.0', id: message.id, result: message.method === 'initialize'
      ? { protocolVersion: '2025-06-18' } : { structuredContent: { sources: [{ url: 'https://example.com', title: 'Example' }] } } }))
  })
  assert.equal((await search({ source: 'magpie', baseUrl }, 'test-key', 'query')).sources[0].title, 'Example')
})

test('Magpie performs handshake and consumes an SSE tool response', async context => {
  const calls = []
  const baseUrl = await serverFor(context, async (request, response) => {
    let body = ''
    for await (const chunk of request) body += chunk
    const message = JSON.parse(body)
    calls.push(message.method)
    assert.equal(request.url, '/mcp/magpie/web-search')
    assert.equal(request.headers.authorization, 'Bearer test-key')
    if (message.method === 'initialize') {
      response.writeHead(200, { 'content-type': 'application/json', 'mcp-session-id': 'session' })
      response.end(JSON.stringify({ jsonrpc: '2.0', id: 1, result: { protocolVersion: '2025-03-26' } }))
    } else {
      assert.equal(request.headers['mcp-session-id'], 'session')
      assert.equal(request.headers['mcp-protocol-version'], '2025-03-26')
      if (message.method === 'notifications/initialized') { response.writeHead(202); response.end(); return }
      assert.equal(message.params.arguments.query, 'test query')
      response.writeHead(200, { 'content-type': 'text/event-stream' })
      response.write(': keepalive\n\n')
      response.write('data: ' + JSON.stringify({ jsonrpc: '2.0', id: 2, result: { content: [{ type: 'text', text: '1. Example — https://example.com/page\nUseful facts.' }] } }) + '\n\n')
    }
  })
  const result = await search({ source: 'magpie', baseUrl: baseUrl + '/v1', maxResults: 3 }, 'test-key', 'test query')
  assert.equal(result.sources[0].url, 'https://example.com/page')
  assert.deepEqual(calls, ['initialize', 'notifications/initialized', 'tools/call'])
})

test('Tavily uses the privacy hook with the original authentication header', async context => {
  const previous = globalThis[hookKey]
  context.after(() => { if (previous === undefined) delete globalThis[hookKey]; else globalThis[hookKey] = previous })
  globalThis[hookKey] = async (url, init, metadata) => {
    assert.equal(metadata.kind, 'search')
    assert.equal(init.headers.authorization, 'Bearer test-key')
    assert.equal(JSON.parse(init.body).query, 'private-query')
    assert.equal(url, 'https://api.tavily.com/search')
    return Response.json({ results: [{ title: 'Result', url: 'https://example.com', content: 'Snippet' }] })
  }
  const result = await search({ source: 'tavily' }, 'test-key', 'private-query')
  assert.equal(result.sources[0].snippet, 'Snippet')
})

test('configured privacy without a hook fails closed', async context => {
  const previous = process.env.DSH_PRIVACY_CONFIG
  process.env.DSH_PRIVACY_CONFIG = '{"enabled":true}'
  context.after(() => { if (previous === undefined) delete process.env.DSH_PRIVACY_CONFIG; else process.env.DSH_PRIVACY_CONFIG = previous })
  await assert.rejects(search({ source: 'tavily' }, 'test-key', 'query'), { code: 'WEB_PRIVACY_UNAVAILABLE' })
})

test('provider handles cancellation without exposing response body or key', async context => {
  const baseUrl = await serverFor(context, (_request, response) => { response.writeHead(401); response.end('test-key query'); })
  await assert.rejects(search({ source: 'tavily', baseUrl }, 'test-key', 'query'), error => error.code === 'WEB_PROVIDER_CREDENTIAL_MISSING' && !error.message.includes('test-key'))
  const waiting = await serverFor(context, () => {})
  const controller = new AbortController()
  const pending = search({ source: 'tavily', baseUrl: waiting }, 'test-key', 'query', { signal: controller.signal })
  controller.abort()
  await assert.rejects(pending, { code: 'WEB_ABORTED' })
})

test('SDK cancel stops a draft test and keeps provider registration separate', async context => {
  const baseUrl = await serverFor(context, () => {})
  let resolveMethod
  let provider
  let dispose
  apply({ web: { registerSearchProvider(value) { provider = value } }, on(event, callback) { if (event === 'sdk-extensions/resolve') resolveMethod = callback }, effect(callback) { dispose = callback() } })
  context.after(() => dispose())
  assert.equal(provider.id, 'android-search')
  const pending = resolveMethod('android/search/test')({ config: { source: 'tavily', baseUrl }, key: 'test-key', query: 'query', requestId: 'test-1' })
  assert.deepEqual(resolveMethod('android/search/cancel')({ requestId: 'test-1' }), { cancelled: true })
  await assert.rejects(pending, { code: 'WEB_ABORTED' })
  assert.deepEqual(resolveMethod('android/search/cancel')({ requestId: 'test-1' }), { cancelled: false })
})

test('provider readiness and saved result limit remain independent', async context => {
  const previousConfig = process.env.DSH_ANDROID_SEARCH_CONFIG
  const previousKey = process.env.DSH_ANDROID_SEARCH_KEY
  const previousHook = globalThis[hookKey]
  context.after(() => {
    if (previousConfig === undefined) delete process.env.DSH_ANDROID_SEARCH_CONFIG; else process.env.DSH_ANDROID_SEARCH_CONFIG = previousConfig
    if (previousKey === undefined) delete process.env.DSH_ANDROID_SEARCH_KEY; else process.env.DSH_ANDROID_SEARCH_KEY = previousKey
    if (previousHook === undefined) delete globalThis[hookKey]; else globalThis[hookKey] = previousHook
  })
  process.env.DSH_ANDROID_SEARCH_CONFIG = JSON.stringify({ source: 'tavily', maxResults: 3 })
  delete process.env.DSH_ANDROID_SEARCH_KEY
  let provider
  const services = new Map()
  apply({ web: { registerSearchProvider(value) { provider = value } }, provide: (name, value) => services.set(name, value), on() {}, effect() {} })
  assert.equal(provider.available(), true)
  assert.equal(await provider.ready(), false)
  process.env.DSH_ANDROID_SEARCH_KEY = 'test-key'
  globalThis[hookKey] = async (_url, init) => {
    assert.equal(JSON.parse(init.body).max_results, 10)
    return Response.json({ results: Array.from({ length: 5 }, (_value, index) => ({ url: `https://example.com/${index}`, title: 'Query result' })) })
  }
  const { n } = services.get('androidSearchOptions')({}, ['query'])
  const result = await provider.search({ query: 'query', maxResults: n })
  assert.equal(result.sources.length, 3)
  assert.equal(result.truncated, true)
})

test('a draft endpoint never borrows the saved search key', async context => {
  const previous = process.env.DSH_ANDROID_SEARCH_KEY
  process.env.DSH_ANDROID_SEARCH_KEY = 'saved-key'
  context.after(() => {
    if (previous === undefined) delete process.env.DSH_ANDROID_SEARCH_KEY
    else process.env.DSH_ANDROID_SEARCH_KEY = previous
  })
  let calls = 0
  const baseUrl = await serverFor(context, (_request, response) => { calls++; response.end('{}') })
  let resolveMethod
  apply({ web: { registerSearchProvider() {} }, on(event, callback) { if (event === 'sdk-extensions/resolve') resolveMethod = callback }, effect() {} })
  await assert.rejects(resolveMethod('android/search/test')({
    config: { source: 'tavily', baseUrl }, requestId: 'draft-without-key',
  }), { code: 'WEB_PROVIDER_CREDENTIAL_MISSING' })
  assert.equal(calls, 0)
})

test('automatic search uses only the configured backup on official and other models', async context => {
  const previousConfig = process.env.DSH_ANDROID_SEARCH_CONFIG
  const previousKey = process.env.DSH_ANDROID_SEARCH_KEY
  const previousHook = globalThis[hookKey]
  context.after(() => {
    if (previousConfig === undefined) delete process.env.DSH_ANDROID_SEARCH_CONFIG; else process.env.DSH_ANDROID_SEARCH_CONFIG = previousConfig
    if (previousKey === undefined) delete process.env.DSH_ANDROID_SEARCH_KEY; else process.env.DSH_ANDROID_SEARCH_KEY = previousKey
    if (previousHook === undefined) delete globalThis[hookKey]; else globalThis[hookKey] = previousHook
  })
  let provider
  let backupCalls = 0
  apply({ web: {
    registerSearchProvider(value) { provider = value },
    searchReadyWithProvider() { assert.fail('must not check official model search') },
    searchWithProvider() { assert.fail('must not call official model search') },
  }, on() {}, effect() {} })
  globalThis[hookKey] = async (url, init, metadata) => {
    backupCalls++
    assert.equal(url, 'https://chosen.test/search')
    assert.equal(metadata.kind, 'search')
    assert.equal(JSON.parse(init.body).query, 'fixture query')
    return Response.json({ results: [{ url: 'https://example.test/result', title: 'Fixture query' }] })
  }
  process.env.DSH_ANDROID_SEARCH_KEY = 'backup-key'
  const service = { source: 'tavily', baseUrl: 'https://chosen.test', maxResults: 3 }
  process.env.DSH_ANDROID_SEARCH_CONFIG = JSON.stringify({ mode: 'auto', service })
  for (const llmProvider of ['custom-model', 'deepseek-account', 'deepseek-official']) {
    assert.equal((await provider.search({ query: 'fixture query', llmProvider })).sources.length, 1)
  }
  assert.equal(backupCalls, 3)
})
