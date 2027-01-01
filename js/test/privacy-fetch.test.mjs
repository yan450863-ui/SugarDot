import test from 'node:test'
import assert from 'node:assert/strict'
import { createPrivacyFetch } from '../packages/bundle-android/privacy-fetch.mjs'

const seed = Buffer.alloc(32, 7).toString('base64')
const secret = 'sk-test-abcdefghijklmnopqrstuvwxyz0123456789'
const tokenPattern = /\{\{DSH_[A-Z][A-Z0-9_]*_[a-f0-9]{24}\}\}/g
const encoder = new TextEncoder()

function request(secretText = secret) {
  return { method: 'POST', headers: { authorization: 'Bearer actual-network-credential' },
    body: JSON.stringify({ model: 'model-original', messages: [{ role: 'user', content: `Use ${secretText}` }], stream: true }) }
}

function eventsResponse(events, splitBytes = 0) {
  const text = events.map(event => typeof event === 'string' ? `data: ${event}\n\n` : `data: ${JSON.stringify(event)}\n\n`).join('')
  const bytes = encoder.encode(text)
  const body = new ReadableStream({ start(controller) {
    for (let offset = 0; offset < bytes.length; offset += splitBytes || bytes.length) {
      controller.enqueue(bytes.slice(offset, offset + (splitBytes || bytes.length)))
    }
    controller.close()
  } })
  return new Response(body, { headers: { 'content-type': 'text/event-stream', 'content-length': String(bytes.length) } })
}

function parseEvents(text) {
  return text.split('\n\n').flatMap(event => {
    const line = event.split('\n').find(part => part.startsWith('data:'))?.slice(5).trim()
    return line && line !== '[DONE]' ? [JSON.parse(line)] : []
  })
}

test('reports HTTP successes, retries, disabled traffic and blocked requests to statistics', async () => {
  const attempts = []
  let enabled = true
  let status = 429
  const wrapped = createPrivacyFetch({
    seed,
    getConfig: () => ({ enabled, words: ['sample-counting-value'] }),
    fetch: async () => {
      if (status === 0) throw new Error('mock network failure')
      return new Response(null, { status })
    },
    statistics: { begin({ providerId }) {
      return { finish(outcome) { attempts.push({ providerId, ...outcome }) } }
    } },
  })
  const meta = { providerId: 'user-gateway' }
  const url = 'https://provider.test/v1/chat/completions'
  const repeated = request('sample-counting-value and sample-counting-value')
  assert.equal((await wrapped(url, repeated, meta)).status, 429)
  status = 204
  assert.equal((await wrapped(url, repeated, meta)).status, 204)
  await wrapped(url, request('plain text'), meta)
  await assert.rejects(wrapped(url, { ...repeated, body: '{invalid' }, meta), { code: 'PRIVACY_MASK' })
  status = 0
  await assert.rejects(wrapped(url, repeated, meta), { code: 'PRIVACY_NETWORK' })
  status = 204
  enabled = false
  await wrapped(url, repeated, meta)
  assert.equal(attempts[0].metrics.reused, 1)
  assert.equal(attempts[1].metrics.reused, 2)
  assert.equal(attempts[1].metrics.tokens, 2)
  assert.ok(attempts[1].metrics.micros >= 0)
  assert.equal(attempts[5].metrics, undefined)
  assert.deepEqual(attempts.map(({ providerId, enabled, maskedValues, ok }) => [providerId, enabled, maskedValues, ok]), [
    ['user-gateway', true, 2, false],
    ['user-gateway', true, 2, true],
    ['user-gateway', true, 0, true],
    ['user-gateway', true, 0, false],
    ['user-gateway', true, 2, false],
    ['user-gateway', false, 0, true],
  ])
})

test('masks outgoing text and restores JSON while preserving headers and protocol fields', async () => {
  let outgoing
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async (url, init) => {
    assert.equal(url, 'https://provider.test/v1/chat/completions')
    outgoing = init
    const body = JSON.parse(init.body)
    assert.equal(body.model, 'model-original')
    assert.equal(body.messages[0].role, 'user')
    assert.ok(!init.body.includes(secret))
    return Response.json({ choices: [{ message: { role: 'assistant', content: body.messages[0].content } }] })
  } })
  const response = await wrapped('https://provider.test/v1/chat/completions', request())
  assert.equal(outgoing.headers.authorization, 'Bearer actual-network-credential')
  assert.equal((await response.json()).choices[0].message.content, `Use ${secret}`)
})

test('configuration errors and malformed protected bodies fail before any network call', async () => {
  let calls = 0
  const upstream = async () => { calls++; return Response.json({}) }
  for (const getConfig of [() => { throw new Error(secret) }, () => ({ enabled: 'true' })]) {
    const wrapped = createPrivacyFetch({ seed, getConfig, fetch: upstream })
    await assert.rejects(wrapped('https://provider.test', request()), error => error.code === 'PRIVACY_CONFIG' && !error.message.includes(secret))
  }
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: upstream })
  await assert.rejects(wrapped('https://provider.test', { method: 'POST', body: '{broken' }), { code: 'PRIVACY_MASK' })
  const noSeed = createPrivacyFetch({ seed: '', getConfig: () => ({ enabled: true }), fetch: upstream })
  await assert.rejects(noSeed('https://provider.test', request()), { code: 'PRIVACY_SEED' })
  assert.equal(calls, 0)
})

test('disabled mode passes bytes through and toggling off still restores earlier placeholders', async () => {
  let enabled = false
  let savedToken
  let mode = 'disabled'
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled }), fetch: async (url, init) => {
    if (mode === 'disabled') assert.equal(init.body, request().body)
    if (mode === 'enabled') {
      savedToken = init.body.match(tokenPattern)[0]
      assert.ok(!init.body.includes(secret))
    }
    return Response.json({ choices: [{ message: { content: savedToken ?? 'normal' } }] })
  } })
  assert.equal((await (await wrapped('https://provider.test', request())).json()).choices[0].message.content, 'normal')
  enabled = true
  mode = 'enabled'
  await (await wrapped('https://provider.test', request())).json()
  enabled = false
  mode = 'disabled'
  assert.equal((await (await wrapped('https://provider.test', request())).json()).choices[0].message.content, secret)
})

test('chat SSE buffers split placeholders, including UTF-8 network byte boundaries', async () => {
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async (url, init) => {
    const token = init.body.match(tokenPattern)[0]
    return eventsResponse([
      { choices: [{ index: 0, delta: { content: `中文 ${token.slice(0, 2)}` }, finish_reason: null }] },
      { choices: [{ index: 0, delta: { content: token.slice(2, 14) }, finish_reason: null }] },
      { choices: [{ index: 0, delta: { content: token.slice(14) + ' 完成' }, finish_reason: null }] },
      { choices: [{ index: 0, delta: {}, finish_reason: 'stop' }] }, '[DONE]',
    ], 3)
  } })
  const response = await wrapped('https://provider.test', request())
  assert.equal(response.headers.get('content-length'), null)
  const events = parseEvents(await response.text())
  assert.equal(events.map(event => event.choices?.[0]?.delta?.content ?? '').join(''), `中文 ${secret} 完成`)
})

test('concurrent chat tool arguments never join placeholders across calls and retain JSON escaping', async () => {
  const escapedSecret = 'a-password"with\\slash\nand newline'
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true, words: [escapedSecret] }), fetch: async (url, init) => {
    const token = init.body.match(tokenPattern)[0]
    return eventsResponse([
      { choices: [{ index: 0, delta: { tool_calls: [{ index: 0, id: 'call_a', type: 'function', function: { name: 'write', arguments: `{"value":"${token.slice(0, 15)}` } }] } }] },
      { choices: [{ index: 0, delta: { tool_calls: [{ index: 1, id: 'call_b', type: 'function', function: { name: 'write', arguments: '{"other":"unrelated"}' } }] } }] },
      { choices: [{ index: 0, delta: { tool_calls: [{ index: 0, function: { arguments: token.slice(15) + '"}' } }] } }] },
      { choices: [{ index: 0, delta: {}, finish_reason: 'tool_calls' }] }, '[DONE]',
    ])
  } })
  const events = parseEvents(await (await wrapped('https://provider.test', request(escapedSecret))).text())
  const values = new Map()
  for (const event of events) for (const tool of event.choices?.[0]?.delta?.tool_calls ?? []) {
    values.set(tool.index, (values.get(tool.index) ?? '') + tool.function.arguments)
  }
  assert.deepEqual(JSON.parse(values.get(0)), { value: escapedSecret })
  assert.deepEqual(JSON.parse(values.get(1)), { other: 'unrelated' })
})

test('Responses and Anthropic streams restore text and encoded tool arguments independently', async () => {
  for (const kind of ['responses', 'anthropic']) {
    const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async (url, init) => {
      const token = init.body.match(tokenPattern)[0]
      const chunks = kind === 'responses' ? [
        { type: 'response.function_call_arguments.delta', item_id: 'call_1', output_index: 0, delta: `{"key":"${token.slice(0, 12)}` },
        { type: 'response.output_text.delta', item_id: 'message_2', output_index: 1, content_index: 0, delta: 'separate' },
        { type: 'response.function_call_arguments.delta', item_id: 'call_1', output_index: 0, delta: token.slice(12) + '"}' },
        { type: 'response.completed', response: { status: 'completed' } },
      ] : [
        { type: 'content_block_delta', index: 0, delta: { type: 'input_json_delta', partial_json: `{"key":"${token.slice(0, 12)}` } },
        { type: 'content_block_delta', index: 1, delta: { type: 'text_delta', text: 'separate' } },
        { type: 'content_block_delta', index: 0, delta: { type: 'input_json_delta', partial_json: token.slice(12) + '"}' } },
        { type: 'content_block_stop', index: 0 }, { type: 'message_stop' },
      ]
      return eventsResponse(chunks)
    } })
    const events = parseEvents(await (await wrapped('https://provider.test', request())).text())
    const argumentsText = events.map(event => kind === 'responses' ?
      (event.type === 'response.function_call_arguments.delta' ? event.delta : '') : (event.delta?.partial_json ?? '')).join('')
    assert.deepEqual(JSON.parse(argumentsText), { key: secret })
  }
})

test('Tavily body credentials are sent unchanged while search query and JSON result are masked and restored', async () => {
  const key = 'tvly-test-query-credential-1234567890'
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async (url, init) => {
    const body = JSON.parse(init.body)
    assert.equal(body.api_key, key)
    assert.ok(!body.query.includes(secret))
    return Response.json({ results: [{ title: body.query, content: body.query }] })
  } })
  const response = await wrapped('https://search.test/search', { method: 'POST', body: JSON.stringify({ api_key: key, query: secret }) }, { kind: 'search' })
  assert.equal((await response.json()).results[0].content, secret)
})

test('cancellation releases a waiting upstream stream without waiting for another SSE chunk', async () => {
  let cancelled = false
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async () =>
    new Response(new ReadableStream({ cancel() { cancelled = true } }), { headers: { 'content-type': 'text/event-stream' } }) })
  const response = await wrapped('https://provider.test', request())
  const reader = response.body.getReader()
  const waiting = reader.read()
  await new Promise(resolve => setTimeout(resolve, 5))
  await reader.cancel()
  await waiting
  assert.equal(cancelled, true)
})

test('aborted protected requests never reach the upstream and malformed SSE stops safely', async () => {
  const controller = new AbortController()
  controller.abort()
  let calls = 0
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async () => {
    calls++
    return new Response('data: {broken\n\n', { headers: { 'content-type': 'text/event-stream' } })
  } })
  await assert.rejects(wrapped('https://provider.test', { ...request(), signal: controller.signal }), { name: 'AbortError' })
  assert.equal(calls, 0)
  const response = await wrapped('https://provider.test', request())
  await assert.rejects(response.text(), { code: 'PRIVACY_RESPONSE' })
})

test('request objects preserve authentication while replacing only their JSON body', async () => {
  const input = new Request('https://provider.test/v1/responses', {
    ...request(), headers: { authorization: 'Bearer request-object-credential', 'content-type': 'application/json' },
  })
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async (url, init) => {
    assert.equal(url, input)
    assert.equal(new Headers(init.headers).get('authorization'), 'Bearer request-object-credential')
    assert.ok(!init.body.includes(secret))
    return Response.json({ output_text: JSON.parse(init.body).messages[0].content })
  } })
  assert.equal((await (await wrapped(input)).json()).output_text, `Use ${secret}`)
})

test('stream state follows each choice even when another choice finishes earlier', async () => {
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async (url, init) => {
    const token = init.body.match(tokenPattern)[0]
    return eventsResponse([
      { choices: [{ index: 1, delta: { content: token.slice(0, 8) }, finish_reason: null }] },
      { choices: [{ index: 0, delta: { content: 'first choice' }, finish_reason: 'stop' }] },
      { choices: [{ index: 1, delta: { content: token.slice(8) }, finish_reason: null }] },
      { choices: [{ index: 1, delta: {}, finish_reason: 'stop' }] }, '[DONE]',
    ])
  } })
  const events = parseEvents(await (await wrapped('https://provider.test', request())).text())
  const text = events.flatMap(event => event.choices ?? []).filter(choice => choice.index === 1)
    .map(choice => choice.delta.content ?? '').join('')
  assert.equal(text, secret)
})

test('text error responses are restored and transport exceptions never echo protected payloads', async () => {
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async (url, init) => {
    const token = init.body.match(tokenPattern)[0]
    return new Response(`Rejected ${token}`, { status: 400, headers: { 'content-type': 'text/plain' } })
  } })
  const response = await wrapped('https://provider.test', request())
  assert.equal(response.status, 400)
  assert.equal(await response.text(), `Rejected ${secret}`)
  const failed = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async () => { throw new Error(secret) } })
  await assert.rejects(failed('https://provider.test', request()), error => error.code === 'PRIVACY_NETWORK' && !error.message.includes(secret))
})

test('abort signals cancel a blocked upstream body and expose only AbortError', async () => {
  const abort = new AbortController()
  let cancelled = false
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async () =>
    new Response(new ReadableStream({ cancel() { cancelled = true } }), { headers: { 'content-type': 'text/event-stream' } }) })
  const response = await wrapped('https://provider.test', { ...request(), signal: abort.signal })
  const reading = response.text()
  abort.abort(new Error(secret))
  await assert.rejects(reading, error => error.name === 'AbortError' && !error.message.includes(secret))
  assert.equal(cancelled, true)
})

test('thinking placeholders remain untouched when their signature arrives after text', async () => {
  let token
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async (url, init) => {
    token = init.body.match(tokenPattern)[0]
    return eventsResponse([
      { type: 'content_block_start', index: 0, content_block: { type: 'thinking', thinking: '' } },
      { type: 'content_block_delta', index: 0, delta: { type: 'thinking_delta', thinking: token.slice(0, 12) } },
      { type: 'content_block_delta', index: 0, delta: { type: 'thinking_delta', thinking: token.slice(12) } },
      { type: 'content_block_delta', index: 0, delta: { type: 'signature_delta', signature: 'unchanged-signature' } },
      { type: 'content_block_stop', index: 0 },
      { type: 'content_block_delta', index: 1, delta: { type: 'text_delta', text: token } },
      { type: 'message_stop' },
    ])
  } })
  const events = parseEvents(await (await wrapped('https://provider.test', request())).text())
  assert.equal(events.map(event => event.delta?.thinking ?? '').join(''), token)
  assert.equal(events.find(event => event.delta?.signature)?.delta.signature, 'unchanged-signature')
  assert.equal(events.find(event => event.delta?.text)?.delta.text, secret)
})

test('sensitive signed history blocks before sending with a recoverable user-facing error', async () => {
  let calls = 0
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async () => { calls++; return Response.json({}) } })
  await assert.rejects(wrapped('https://provider.test', { method: 'POST', body: JSON.stringify({ messages: [{ role: 'assistant',
    content: [{ type: 'thinking', thinking: `The key is ${secret}`, signature: 'signed-before-masking' }] }] }) }), error =>
    error.code === 'PRIVACY_SIGNED_CONTENT' && error.message.includes('新建会话') && !error.message.includes(secret))
  assert.equal(calls, 0)
})

test('unfinished placeholder tails flush without repeating tool names, ids, or thought deltas', async () => {
  const wrapped = createPrivacyFetch({ seed, getConfig: () => ({ enabled: true }), fetch: async () => eventsResponse([
    { choices: [{ index: 0, delta: { reasoning_content: 'signed thought', tool_calls: [{ index: 0, id: 'call_1',
      type: 'function', function: { name: 'write', arguments: '{"text":"{{DSH_' } }] } }] },
    { choices: [{ index: 0, delta: {}, finish_reason: 'length' }] }, '[DONE]',
  ]) })
  const events = parseEvents(await (await wrapped('https://provider.test', request())).text())
  const tools = events.flatMap(event => event.choices?.[0]?.delta?.tool_calls ?? [])
  assert.equal(tools.map(tool => tool.function.name ?? '').join(''), 'write')
  assert.equal(tools.map(tool => tool.id ?? '').join(''), 'call_1')
  assert.equal(tools.map(tool => tool.function.arguments ?? '').join(''), '{"text":"{{DSH_')
  assert.equal(events.map(event => event.choices?.[0]?.delta?.reasoning_content ?? '').join(''), 'signed thought')
})
