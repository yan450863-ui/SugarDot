import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { test } from 'node:test'
import { recentHistoryStart } from '../packages/plugin-workspace/recent-history.js'

test('automatic compaction keeps two user turns even with steering and recovery', () => {
  const events = []
  const nodes = []
  const turn = () => events.push({ type: 'turn/start' })
  const surface = (type, data = {}) => { nodes.push(events.length); events.push({ type, data }) }
  const user = (text, kind = 'user') => surface('user/message', { source: { kind }, content: [{ type: 'text', text }] })
  turn(); user('old'); surface('assistant/message')
  turn(); user('keep first'); surface('assistant/message'); surface('tool/result')
  turn(); user('latest'); user('steer'); user('context', 'runtime-context')
  turn(); user('[DSH] Continue'); surface('assistant/message')
  assert.equal(recentHistoryStart({ surface: { nodes }, eventAt: n => events[n] }), 2)
})

test('wire output shrinks for one request only, without dropping input or posting an overfull request', async () => {
  const { OwcProfilesAdapter, ConcurrencyLimiter, resolveProfiles } = await import(pathToFileURL(resolve(process.env.DSH_STAGE_NM, '@snnh/dsh-llm-service-lite/lib/index.js')))
  const bodies = []
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const chunk of req) raw += chunk
    bodies.push(JSON.parse(raw))
    res.writeHead(200, { 'content-type': 'text/event-stream' })
    res.end('data: {"choices":[{"index":0,"delta":{"content":"ok"},"finish_reason":"stop"}]}\n\ndata: [DONE]\n\n')
  })
  await new Promise(r => server.listen(0, '127.0.0.1', r))
  try {
    const profiles = resolveProfiles({ 'magpie-core-test': { interfaceType: 'openai-chat-completions', baseURL: `http://127.0.0.1:${server.address().port}/v1`, models: [{ id: 'm', contextWindow: 8192, defaults: { maxTokens: 2048 } }] } })
    const adapter = new OwcProfilesAdapter({ profiles: () => profiles, limiter: () => new ConcurrencyLimiter(1), resolveApiKey: async () => undefined })
    const messages = [{ role: 'user', content: [{ type: 'text', text: 'preserved' }] }]
    const run = async androidInputTokens => { for await (const chunk of adapter.stream({ provider: 'magpie-core-test', model: 'm', messages, maxTokens: 2048, androidInputTokens })) assert.notEqual(chunk.reason?.kind, 'error') }
    await run(7992); await run(500)
    await assert.rejects(run(8192), /fills this model's context/)
    assert.deepEqual(bodies.map(b => b.max_tokens), [200, 2048])
    assert.ok(bodies.every(b => b.messages[0].content === 'preserved' && !('androidInputTokens' in b)))
  } finally { await new Promise(r => server.close(r)) }
})
