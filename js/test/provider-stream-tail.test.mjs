// Exercises the real staged adapter via a local mock SSE provider.
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { resolve } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'

const nm = process.env.DSH_STAGE_NM ?? fileURLToPath(new URL('../../toolchains/out/engine-build/stage/node_modules', import.meta.url))
const { OwcProfilesAdapter, ConcurrencyLimiter, resolveProfiles } =
  await import(pathToFileURL(resolve(nm, '@snnh/dsh-llm-service-lite/lib/index.js')))

const turn = async (t, handler, { interfaceType = 'openai-chat-completions', streamIdleTimeoutMs = 4000, signal } = {}) => {
  const server = createServer((req, res) => {
    req.resume()
    req.on('end', () => {
      res.writeHead(200, { 'content-type': 'text/event-stream' })
      handler((frame) => res.write(`data: ${typeof frame === 'string' ? frame : JSON.stringify(frame)}\n\n`), res)
    })
  })
  await new Promise((r) => server.listen(0, '127.0.0.1', r))
  t.after(() => {
    server.closeAllConnections()
    return new Promise((r) => server.close(r))
  })
  const profiles = resolveProfiles({ mock: {
    baseURL: `http://127.0.0.1:${server.address().port}/v1`, apiKey: 'test-only',
    interfaceType, ...(interfaceType === 'openai-chat-completions' ? { includeUsage: true } : {}), streamIdleTimeoutMs, models: [{ id: 'test' }],
  } })
  const limiter = new ConcurrencyLimiter(1)
  const adapter = new OwcProfilesAdapter({ profiles: () => profiles, limiter: () => limiter, resolveApiKey: async (p) => p.apiKey })
  const chunks = []
  let error
  const start = performance.now()
  try {
    for await (const chunk of adapter.stream({
      provider: 'mock', model: 'test', signal, messages: [{ role: 'user', content: [{ type: 'text', text: 'test' }] }],
    })) chunks.push(chunk)
  } catch (e) { error = e }
  assert.equal(limiter.running, 0)
  return { chunks, error, elapsedMs: performance.now() - start }
}
const chat = (delta, finish_reason = null) => ({ choices: [{ index: 0, delta, finish_reason }] })
const toolDelta = (args, initial = false) => ({ tool_calls: [{
  index: 0, ...(initial ? { id: 'call_1' } : {}), function: { ...(initial ? { name: 'lookup' } : {}), arguments: args },
}] })

test('tool_calls terminal frame releases one complete tool even when HTTP is left open', { timeout: 5500 }, async (t) => {
  const { chunks, error, elapsedMs } = await turn(t, (send) => {
    send(chat(toolDelta('{"x":', true)))
    send(chat(toolDelta('1}')))
    send(chat({}, 'tool_calls'))
  })
  assert.ifError(error)
  assert.ok(elapsedMs < 2500, elapsedMs)
  const calls = chunks.filter((c) => c.type === 'block-end' && c.block.type === 'tool-call')
  assert.equal(calls.length, 1)
  assert.deepEqual(JSON.parse(calls[0].block.arguments), { x: 1 })
  assert.equal(chunks.at(-1).reason.kind, 'tool-calls')
})

test('Chat keeps a separately delivered usage tail on an open response', { timeout: 5500 }, async (t) => {
  const { chunks, error } = await turn(t, (send) => {
    send(chat({ content: 'OK' }, 'stop'))
    setTimeout(() => send({ choices: [], usage: { prompt_tokens: 12, completion_tokens: 2 } }), 50)
  })
  assert.ifError(error)
  assert.equal(chunks.find((c) => c.type === 'usage').usage.totalTokens, 14)
  assert.equal(chunks.at(-1).reason.kind, 'stop')
})

test('Responses completion closes without HTTP EOF and retains final output and usage', { timeout: 5500 }, async (t) => {
  const { chunks, error, elapsedMs } = await turn(t, (send) => {
    send({ type: 'response.completed', response: { id: 'resp_1', status: 'completed',
      usage: { input_tokens: 12, output_tokens: 2, total_tokens: 14 },
      output: [{ id: 'm1', type: 'message', role: 'assistant', content: [{ type: 'output_text', text: 'OK' }] }],
    } })
  }, { interfaceType: 'openai-responses' })
  assert.ifError(error)
  assert.ok(elapsedMs < 2000, elapsedMs)
  assert.equal(chunks.find((c) => c.type === 'block-end').block.text, 'OK')
  assert.equal(chunks.find((c) => c.type === 'usage').usage.totalTokens, 14)
  assert.equal(chunks.at(-1).reason.kind, 'stop')
})

test('no terminal event means a genuine idle timeout, never a finished tool call', { timeout: 3000 }, async (t) => {
  const { chunks, error } = await turn(t, (send) => send(chat(toolDelta('{"x":', true))), { streamIdleTimeoutMs: 250 })
  assert.equal(error?.code, 'TIMEOUT')
  assert.ok(chunks.some((c) => c.type === 'tool-call-delta'))
  assert.ok(!chunks.some((c) => c.type === 'block-end' || c.type === 'finish'))
})

test('before a terminal event the usual idle window still applies', { timeout: 5000 }, async (t) => {
  const { chunks, error } = await turn(t, (send, res) => {
    send(chat({ reasoning_content: 'Checking' }))
    setTimeout(() => {
      send(chat({ content: 'OK' }, 'stop'))
      send('[DONE]')
      res.end()
    }, 900)
  }, { streamIdleTimeoutMs: 3000 })
  assert.ifError(error)
  assert.equal(chunks.at(-1).reason.kind, 'stop')
})
