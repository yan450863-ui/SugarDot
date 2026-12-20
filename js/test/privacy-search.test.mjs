import test from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createPrivacyFetch } from '../packages/bundle-android/privacy-fetch.mjs'
import { createPrivacyStats } from '../packages/bundle-android/privacy-stats.mjs'
import { search } from '../packages/plugin-search/search.js'

test('search uses the privacy hook over real local HTTP and respects switch and fail-closed settings', async context => {
  const hook = Symbol.for('dsh.android.privacyFetch')
  const previous = globalThis[hook]
  let enabled = true
  let broken = false
  const requests = []
  const credential = 'synthetic-search-credential-only'
  const secret = 'sk-' + 'LocalPrivacySearchFixture0123456789'
  const query = `Find documentation for token ${secret}`
  const server = createServer((request, response) => {
    const chunks = []
    request.on('data', chunk => chunks.push(chunk))
    request.on('end', () => {
      const body = Buffer.concat(chunks).toString('utf8')
      const parsed = JSON.parse(body)
      requests.push({ method: request.method, path: request.url, authorization: request.headers.authorization, body, parsed })
      response.writeHead(200, { 'content-type': 'application/json' })
      response.end(JSON.stringify({ results: [{ title: parsed.query,
        content: `Result for ${parsed.query}`, url: 'https://example.com/search-result' }] }))
    })
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  context.after(async () => {
    if (previous === undefined) delete globalThis[hook]
    else globalThis[hook] = previous
    server.closeAllConnections()
    await new Promise(resolve => server.close(resolve))
  })
  globalThis[hook] = createPrivacyFetch({ seed: Buffer.alloc(32, 13).toString('base64'),
    getConfig() {
      if (broken) throw new Error('Synthetic unreadable privacy configuration')
      return { enabled }
    }, fetch: globalThis.fetch.bind(globalThis) })
  const config = { source: 'tavily', baseUrl: `http://127.0.0.1:${server.address().port}`, maxResults: 3 }

  const masked = await search(config, credential, query)
  assert.equal(requests.length, 1)
  assert.equal(requests[0].method, 'POST')
  assert.equal(requests[0].path, '/search')
  assert.equal(requests[0].authorization, `Bearer ${credential}`)
  assert.equal(requests[0].parsed.max_results, 3)
  assert.ok(!requests[0].body.includes(secret))
  assert.match(requests[0].parsed.query, /\{\{DSH_VALUE_[a-f0-9]{24}\}\}/)
  assert.equal(masked.sources[0].title, query)
  assert.equal(masked.sources[0].snippet, `Result for ${query}`)

  enabled = false
  const plain = await search(config, credential, query)
  assert.equal(requests.length, 2)
  assert.equal(requests[1].parsed.query, query)
  assert.equal(requests[1].authorization, `Bearer ${credential}`)
  assert.equal(plain.sources[0].title, query)
  assert.equal(plain.sources[0].snippet, `Result for ${query}`)

  enabled = true
  broken = true
  const beforeFailure = requests.length
  await assert.rejects(search(config, credential, query), error =>
    error.code === 'WEB_PROVIDER_ERROR' && !error.message.includes(secret) && !error.message.includes(credential))
  assert.equal(requests.length, beforeFailure)
})

test('public engine transport masks the query and strips provider credentials', async () => {
  let received
  const transport = createPrivacyFetch({
    seed: Buffer.alloc(32, 21).toString('base64'),
    getConfig: () => ({ enabled: true, words: ['private-query-word'] }),
    fetch: async (url, init) => {
      received = { url: new URL(url), init }
      return new Response('<rss></rss>')
    },
  })
  await transport('https://www.bing.com/search?format=rss', {
    method: 'POST',
    headers: { authorization: 'Bearer synthetic-provider-secret', 'content-type': 'application/json' },
    body: JSON.stringify({ query: 'public private-query-word' }),
  }, { kind: 'search', providerId: 'bing', queryInUrl: true })
  assert.equal(received.init.method, 'GET')
  assert.equal(received.init.redirect, 'error')
  assert.equal(received.init.credentials, 'omit')
  assert.equal(received.init.body, undefined)
  assert.equal(received.init.headers.has('authorization'), false)
  assert.match(received.url.searchParams.get('q'), /\{\{DSH_VALUE_[a-f0-9]{24}\}\}/)
  assert.ok(!received.url.href.includes('private-query-word'))
})

test('Magpie and Tavily persist separate search totals and exclude MCP handshakes', async context => {
  const hook = Symbol.for('dsh.android.privacyFetch')
  const previous = globalThis[hook]
  const directory = mkdtempSync(join(tmpdir(), 'dsh-privacy-integration-'))
  const epoch = 'a'.repeat(32)
  writeFileSync(join(directory, 'epoch'), epoch)
  let enabled = true
  const marker = 'synthetic-private-search-term'
  const credential = 'sample-search-service-key'
  const seen = []
  const server = createServer(async (request, response) => {
    const chunks = []
    for await (const chunk of request) chunks.push(chunk)
    const body = JSON.parse(Buffer.concat(chunks).toString('utf8'))
    const query = body.query ?? body.params?.arguments?.query
    seen.push({ method: body.method ?? 'tavily', query })
    if (body.method === 'notifications/initialized') {
      response.writeHead(202).end()
      return
    }
    const source = { title: query, url: 'https://example.com' }
    const data = body.method === 'initialize'
      ? { jsonrpc: '2.0', id: body.id, result: { protocolVersion: '2025-06-18' } }
      : body.method === 'tools/call'
        ? { jsonrpc: '2.0', id: body.id, result: { structuredContent: { sources: [source] } } }
        : { results: [source] }
    response.writeHead(200, { 'content-type': 'application/json' }).end(JSON.stringify(data))
  })
  server.listen(0, '127.0.0.1')
  context.after(async () => {
    if (previous === undefined) delete globalThis[hook]
    else globalThis[hook] = previous
    server.closeAllConnections()
    await new Promise(resolve => server.close(resolve))
    rmSync(directory, { recursive: true, force: true })
  })
  await once(server, 'listening')
  globalThis[hook] = createPrivacyFetch({ seed: Buffer.alloc(32, 13).toString('base64'),
    getConfig: () => ({ enabled, words: [marker] }), statistics: createPrivacyStats({ directory }) })
  const baseUrl = `http://127.0.0.1:${server.address().port}`
  const query = `${marker} ${marker}`
  assert.equal((await search({ source: 'magpie', baseUrl }, credential, query)).sources[0].title, query)
  assert.equal((await search({ source: 'tavily', baseUrl }, credential, 'public term')).sources[0].title, 'public term')
  enabled = false
  await search({ source: 'tavily', baseUrl }, credential, query)
  assert.deepEqual(seen.map(item => item.method), ['initialize', 'notifications/initialized', 'tools/call', 'tavily', 'tavily'])
  assert.ok(!seen[2].query.includes(marker))
  assert.equal(seen[4].query, query)
  const snapshot = readdirSync(directory).find(name => name.startsWith(`counts-${epoch}-`))
  assert.ok(snapshot)
  const persisted = readFileSync(join(directory, snapshot), 'utf8')
  assert.ok(!persisted.includes(marker) && !persisted.includes(credential) && !persisted.includes('{{DSH_VALUE_'))
  assert.deepEqual(JSON.parse(persisted).rows, [
    { kind: 'search', providerId: 'magpie', checked: 1, maskedRequests: 1, maskedValues: 2, unchanged: 0, disabled: 0, failed: 0 },
    { kind: 'search', providerId: 'tavily', checked: 1, maskedRequests: 0, maskedValues: 0, unchanged: 1, disabled: 1, failed: 0 },
  ])
})
