import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { mkdirSync, mkdtempSync, readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const stage = process.env.DSH_STAGE_NM
assert.ok(stage, 'DSH_STAGE_NM must name an isolated stage with patch 25 applied')
const directory = mkdtempSync(join(tmpdir(), 'dsh-privacy-adapters-'))
process.env.DSH_PRIVACY_CONFIG = join(directory, 'privacy.json')
process.env.DSH_PRIVACY_SEED = Buffer.alloc(32, 21).toString('base64')
process.env.DSH_HOME = directory
const statsDirectory = join(directory, 'privacy-stats')
mkdirSync(statsDirectory)
writeFileSync(join(statsDirectory, 'epoch'), '1'.repeat(32))
process.env.DSH_PRIVACY_STATS_DIR = statsDirectory
const modules = resolve(stage)
const lite = await import(pathToFileURL(join(modules, '@snnh/dsh-llm-service-lite/lib/index.js')).href)
const { BlockAssembler } = await import(pathToFileURL(join(modules, '@deepseek-ai/dsh-llm/lib/index.js')).href)
const deepseek = await import(pathToFileURL(join(modules, '@deepseek-ai/dsh-llm-deepseek/lib/index.js')).href)
const search = await import(pathToFileURL(join(modules, '@deepseek-ai/dsh-web-search-deepseek/lib/index.js')).href)
const secret = 'sk-test' + 'a1b2c3d4e5f6g7h8'.repeat(3)
const password = 'Tide\\path"quoted\nvalue'
const prompt = `API_KEY=${secret}\nPrivate value is ${password}`
writeFileSync(process.env.DSH_PRIVACY_CONFIG, JSON.stringify({ version: 1, enabled: true, personal: false, words: [password] }))
const messages = [{ role: 'user', content: [{ type: 'text', text: prompt }] }]
const pattern = /\{\{DSH_[A-Z][A-Z0-9_]*_[a-f0-9]{24}\}\}/g

function checkRequest(body, headers, authHeader) {
  assert.equal(headers[authHeader], authHeader === 'authorization' ? `Bearer ${secret}` : secret)
  assert.ok(!body.includes(secret), 'The adapter sent the raw key in its request body')
  assert.ok(!body.includes('quoted'), 'The adapter sent the raw password in its request body')
  const tokens = [...new Set(body.match(pattern))]
  assert.equal(tokens.length, 2)
  return tokens
}

async function serve(handler) {
  const failures = []
  const server = createServer((request, response) => {
    let body = ''
    request.setEncoding('utf8')
    request.on('data', chunk => { body += chunk })
    request.on('end', () => {
      try { handler(body, request, response) }
      catch (error) { failures.push(error); response.writeHead(500); response.end('fixture failure') }
    })
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  return { url: `http://127.0.0.1:${server.address().port}`, failures,
    close: () => new Promise(resolve => { server.close(resolve); server.closeAllConnections() }) }
}

function event(response, value) {
  response.write(`data: ${JSON.stringify(value)}\n\n`)
}

function halves(value) {
  const at = value.indexOf('{{DSH_') + 9
  return [value.slice(0, at), value.slice(at)]
}

function assertRestored(chunks) {
  const text = chunks.filter(chunk => chunk.type === 'text-delta').map(chunk => chunk.text).join('')
  assert.equal(text, `echo ${secret}`)
  const block = chunks.findLast(chunk => chunk.type === 'block-end' && chunk.block.type === 'tool-call')?.block
  assert.ok(block, 'Expected a completed tool call from the real adapter')
  assert.equal(block.name, 'probe')
  assert.deepEqual(JSON.parse(block.arguments), { password })
}

async function collect(adapter, model = 'privacy-test', provider = 'test') {
  return Array.fromAsync(adapter.stream({ provider, model, messages, maxTokens: 100 }))
}

function assertCounts(kind, providerId, { checked, maskedValues, failed = 0 }) {
  const shards = readdirSync(statsDirectory).filter(name => name.startsWith('counts-'))
  const rows = shards.flatMap(name => JSON.parse(readFileSync(join(statsDirectory, name), 'utf8')).rows)
  const matches = rows.filter(row => row.kind === kind && row.providerId === providerId)
  assert.equal(matches.length, 1)
  const { micros, reused, ...counts } = matches[0]
  assert.ok(Number.isSafeInteger(micros) && micros >= 0)
  assert.ok(reused >= 0 && reused <= maskedValues)
  assert.deepEqual(counts, { kind, providerId, checked, maskedRequests: checked, maskedValues,
    unchanged: 0, disabled: 0, failed, measured: checked, tokens: maskedValues, lookups: 0, hits: 0 })
}

test('Chat adapter masks the request and restores split text and JSON tool arguments', async () => {
  const fixture = await serve((body, request, response) => {
    assert.equal(request.url, '/v1/chat/completions')
    const tokens = checkRequest(body, request.headers, 'authorization')
    response.writeHead(200, { 'content-type': 'text/event-stream' })
    for (const content of halves(`echo ${tokens[0]}`)) event(response, { choices: [{ index: 0, delta: { content } }] })
    for (const [index, argumentsDelta] of halves(JSON.stringify({ password: tokens[1] })).entries()) {
      event(response, { choices: [{ index: 0, delta: { tool_calls: [{ index: 0, ...(index === 0 ? { id: 'call_1', type: 'function' } : {}), function: { ...(index === 0 ? { name: 'probe' } : {}), arguments: argumentsDelta } }] } }] })
    }
    event(response, { choices: [{ index: 0, delta: {}, finish_reason: 'tool_calls' }] })
    response.end('data: [DONE]\n\n')
  })
  try {
    const profiles = lite.resolveProfiles({ test: { interfaceType: 'openai-chat-completions', baseURL: fixture.url + '/v1', apiKey: secret, models: [{ id: 'privacy-test' }] } })
    const limiter = new lite.ConcurrencyLimiter(1)
    assertRestored(await collect(new lite.OwcProfilesAdapter({ profiles: () => profiles, limiter: () => limiter, resolveApiKey: async () => secret })))
    assertCounts('model', 'test', { checked: 1, maskedValues: 2 })
    assert.deepEqual(fixture.failures, [])
  } finally { await fixture.close() }
})

test('Responses adapter masks the request and restores deltas and final function-call blocks', async () => {
  const fixture = await serve((body, request, response) => {
    assert.equal(request.url, '/v1/responses')
    const tokens = checkRequest(body, request.headers, 'authorization')
    response.writeHead(200, { 'content-type': 'text/event-stream' })
    event(response, { type: 'response.created', response: { id: 'response_1' } })
    event(response, { type: 'response.output_item.added', output_index: 0, item: { id: 'message_1', type: 'message', role: 'assistant', content: [] } })
    for (const delta of halves(`echo ${tokens[0]}`)) event(response, { type: 'response.output_text.delta', item_id: 'message_1', output_index: 0, content_index: 0, delta })
    event(response, { type: 'response.output_item.added', output_index: 1, item: { id: 'function_1', type: 'function_call', call_id: 'call_1', name: 'probe', arguments: '' } })
    const args = JSON.stringify({ password: tokens[1] })
    for (const delta of halves(args)) event(response, { type: 'response.function_call_arguments.delta', item_id: 'function_1', output_index: 1, delta })
    event(response, { type: 'response.function_call_arguments.done', item_id: 'function_1', output_index: 1, arguments: args })
    event(response, { type: 'response.completed', response: { id: 'response_1', status: 'completed', output: [], usage: { input_tokens: 10, output_tokens: 10 } } })
    response.end()
  })
  try {
    const provider = 'responses-provider'
    const profiles = lite.resolveProfiles({ [provider]: { interfaceType: 'openai-responses', baseURL: fixture.url + '/v1', apiKey: secret,
      models: [{ id: 'privacy-test-responses' }, { id: 'privacy-test-other-model' }] } })
    const limiter = new lite.ConcurrencyLimiter(1)
    const adapter = new lite.OwcProfilesAdapter({ profiles: () => profiles, limiter: () => limiter, resolveApiKey: async () => secret })
    assertRestored(await collect(adapter, 'privacy-test-responses', provider))
    assertRestored(await collect(adapter, 'privacy-test-other-model', provider))
    assertCounts('model', provider, { checked: 2, maskedValues: 4 })
    assert.deepEqual(fixture.failures, [])
  } finally { await fixture.close() }
})

test('Chat adapter retry counts the rejected HTTP attempt without inflating successful sends', async () => {
  let requests = 0
  const fixture = await serve((body, request, response) => {
    requests += 1
    const tokens = checkRequest(body, request.headers, 'authorization')
    if (requests > 1) {
      const assistant = JSON.parse(body).messages.find(message => message.role === 'assistant')
      assert.equal(assistant.reasoning, requests === 2 ? 'thinking about it' : undefined)
    }
    if (requests === 2) {
      response.writeHead(400, { 'content-type': 'application/json' })
      response.end(JSON.stringify({ error: { message: 'property reasoning is unsupported' } }))
      return
    }
    response.writeHead(200, { 'content-type': 'text/event-stream' })
    if (requests === 1) {
      event(response, { choices: [{ index: 0, delta: { reasoning: 'thinking about it' } }] })
      event(response, { choices: [{ index: 0, delta: { tool_calls: [{ index: 0, id: 'call_1', type: 'function',
        function: { name: 'probe', arguments: '{}' } }] }, finish_reason: 'tool_calls' }] })
    } else {
      event(response, { choices: [{ index: 0, delta: { content: `echo ${tokens[0]}` }, finish_reason: 'stop' }] })
    }
    response.end('data: [DONE]\n\n')
  })
  try {
    const provider = 'retry-provider'
    const model = 'privacy-test'
    const profiles = lite.resolveProfiles({ [provider]: { interfaceType: 'openai-chat-completions', baseURL: fixture.url + '/v1',
      apiKey: secret, models: [{ id: model }] } })
    const limiter = new lite.ConcurrencyLimiter(1)
    const adapter = new lite.OwcProfilesAdapter({ profiles: () => profiles, limiter: () => limiter, resolveApiKey: async () => secret })
    const assembler = new BlockAssembler()
    for (const part of await collect(adapter, model, provider)) assembler.push(part)
    const reply = assembler.message({ provider, model, replayState: assembler.replayState })
    const history = [...messages, reply, { role: 'tool', toolCallId: 'call_1', content: [{ type: 'text', text: '{}' }] }]
    const chunks = await Array.fromAsync(adapter.stream({ provider, model, messages: history, maxTokens: 100 }))
    assert.equal(chunks.filter(chunk => chunk.type === 'text-delta').map(chunk => chunk.text).join(''), `echo ${secret}`)
    assert.deepEqual(fixture.failures, [])
    assert.equal(requests, 3)
    assertCounts('model', provider, { checked: 2, maskedValues: 4, failed: 1 })
  } finally { await fixture.close() }
})

test('DeepSeek Messages adapter uses the protected boundary with its native tool protocol', async () => {
  const fixture = await serve((body, request, response) => {
    assert.ok(request.url.endsWith('/messages'))
    const tokens = checkRequest(body, request.headers, 'x-api-key')
    response.writeHead(200, { 'content-type': 'text/event-stream' })
    event(response, { type: 'message_start', message: { id: 'message_1', type: 'message', role: 'assistant', model: 'privacy-test', content: [], usage: { input_tokens: 10, output_tokens: 0 } } })
    event(response, { type: 'content_block_start', index: 0, content_block: { type: 'text', text: '' } })
    for (const text of halves(`echo ${tokens[0]}`)) event(response, { type: 'content_block_delta', index: 0, delta: { type: 'text_delta', text } })
    event(response, { type: 'content_block_stop', index: 0 })
    event(response, { type: 'content_block_start', index: 1, content_block: { type: 'tool_use', id: 'call_1', name: 'probe', input: {} } })
    for (const partial_json of halves(JSON.stringify({ password: tokens[1] }))) event(response, { type: 'content_block_delta', index: 1, delta: { type: 'input_json_delta', partial_json } })
    event(response, { type: 'content_block_stop', index: 1 })
    event(response, { type: 'message_delta', delta: { stop_reason: 'tool_use' }, usage: { output_tokens: 10 } })
    event(response, { type: 'message_stop' })
    response.end()
  })
  try {
    const options = deepseek.resolveAdapterOptions({ baseURL: fixture.url + '/anthropic', models: [{ id: 'privacy-test' }] })
    const adapter = new deepseek.DeepSeekAdapter({ options: () => options, resolveAuth: async () => ({ headers: { 'x-api-key': secret } }), resolveUserId: () => 'privacy-test', resolveFiles: () => ({}), prepareExtensions: async () => ({ fields: {}, accept: async () => {} }) })
    assertRestored(await collect(adapter, 'privacy-test', 'deepseek-fixture'))
    assertCounts('model', 'deepseek-fixture', { checked: 1, maskedValues: 2 })
    assert.deepEqual(fixture.failures, [])
  } finally { await fixture.close() }
})

test('DeepSeek search masks the query and restores the JSON result', async () => {
  const fixture = await serve((body, request, response) => {
    assert.equal(request.url, '/search/messages')
    const tokens = checkRequest(body, request.headers, 'x-api-key')
    response.writeHead(200, { 'content-type': 'application/json' })
    response.end(JSON.stringify({ content: [{ type: 'web_search_tool_result', content: [{ type: 'web_search_result', url: 'https://example.com/result', title: 'echo ' + tokens[0], snippet: tokens[1] }] }] }))
  })
  try {
    const provider = new search.DeepSeekSearchProvider(() => ({ baseURL: fixture.url + '/search', apiKey: secret, model: 'privacy-test', maxTokens: 100, maxUses: 1, apiVersion: '2023-06-01' }))
    const result = await provider.search({ query: prompt })
    assert.equal(result.sources[0].title, `echo ${secret}`)
    assert.equal(result.sources[0].snippet, password)
    assertCounts('search', 'deepseek', { checked: 1, maskedValues: 2 })
    assert.deepEqual(fixture.failures, [])
  } finally { await fixture.close() }
})

