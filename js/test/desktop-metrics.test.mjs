import test from 'node:test'
import assert from 'node:assert/strict'
import { realpath } from 'node:fs/promises'
import { desktopMetrics, codexMetrics } from '../packages/dsh-next-remote-bridge/metrics.js'
import { desktopChannel } from '../packages/dsh-next-remote-bridge/desktop.js'

const root = await realpath('.')
const event = (seq, type, time, data = {}) => ({ seq, type, time, data: { turn: 1, step: 1, ...data } })
const usage = { inputTokens: 100, cacheReadTokens: 800, cacheWriteTokens: 100, outputTokens: 20 }
const message = { content: [{ type: 'text', text: 'answer' }] }
const start = [event(0, 'turn/start', 1000), event(1, 'user/message', 1100,
  { source: { kind: 'user' }, content: [{ type: 'text', text: 'prompt' }] }), event(2, 'step/start', 1300)]
const answer = event(3, 'assistant/message', 2500, { usage, message, stream: [
  { type: 'text-chunks', time0: 1500, dt: [200, 800], texts: ['hidden stream'] }] })
const parts = { systemTokens: 120, toolsTokens: 220, messageTokens: 660, raw: 'secret' }
const values = { contextPressure: { projectedTokens: 1100, pressureTokens: 1000, contextWindow: 32000 },
  contextBreakdown: parts, tokenUsage: { uncachedInputTokens: 100, cacheReadTokens: 800, cacheWriteTokens: 100, outputTokens: 20 } }
const reply = seq => ({ seq, role: 'assistant' })

test('short burst after a long wait falls back to this request without changing output or latency', () => {
  for (const [begin, ms, estimated] of [[1300, 8450, true], [8500, 250, false]]) {
    const result = event(3, 'assistant/message', 9750, { message, usage: { outputTokens: 392 },
      stream: [{ type: 'text-chunks', time0: 9500, dt: [250] }] })
    const events = [start[0], start[1], event(2, 'step/start', begin), result]
    for (const seq of [3, 4]) {
      const last = reply(seq)
      desktopMetrics(events, {}, [last])
      const s = last.stats
      assert.deepEqual([s.timed, s.ms, s.estimated, s.latency], [392, ms, estimated, 8400])
      if (seq === 3) events.push({ ...result, seq: 4, time: 12000 })
    }
  }
})

test('two steps, one visible footer, separate cache reports and no time spent in tools', () => {
  const first = reply(3), last = reply(8)
  const info = desktopMetrics([...start, answer, event(4, 'tool/call', 2600, { arguments: 'secret' }),
    event(5, 'todo/write', 3400, { todos: [{ status: 'completed', content: 'secret' }, {}] }),
    event(6, 'compaction/summary', 4000), event(7, 'step/start', 9900, { step: 2 }),
    event(8, 'assistant/message', 11900, { step: 2, message, usage: { inputTokens: 300, outputTokens: 40, reasoningTokens: 10 },
      stream: [{ type: 'text-chunks', time0: 10200, dt: [400] }] }), event(9, 'turn/end', 12000)], values, [first, last])
  assert.equal(first.stats, undefined)
  const s = last.stats
  assert.deepEqual(s.usage, { uncached: 400, output: 60, read: 800, write: 100, reasoning: 10, reportedInput: 1000, missing: 1, writtenReports: 1 })
  assert.deepEqual([s.start, s.end, s.latency, s.timed, s.ms, s.estimated, s.partial], [1100, 12000, 400, 60, 3000, true, false])
  assert.deepEqual([info.calls, info.tools, info.compactions, info.done, info.tasks], [2, 1, 1, 1, 2])
  assert.deepEqual([info.contextTokens, info.window, info.estimated], [1100, 32000, true])
  assert.deepEqual(info.parts, { system: 120, tools: 220, chat: 660 })
  assert.doesNotMatch(JSON.stringify([info, last]), /secret|hidden stream/)
})

test('settlement replaces an attempt, only a matching retry makes a second charge', () => {
  const attempt = event(3, 'assistant/attempt', 1800, { stream: [{ type: 'chunk', chunk: { type: 'usage', usage } }] })
  for (const [step, calls] of [[2, 1], [1, 2]]) {
    const info = desktopMetrics([...start, attempt, event(4, 'llm/retry-started', 1900, { step }), { ...answer, seq: 5 }], {}, [reply(5)])
    assert.equal(info.calls, calls)
    assert.equal(info.usage.output, 20 * calls)
  }
})

test('bad deltas and no matching start do not create a speed, zero cache is a real report', () => {
  const last = reply(4)
  desktopMetrics([...start, answer, event(4, 'assistant/message', 4000, { step: 2, message,
    usage: { ...usage, cacheReadTokens: 0 }, stream: [{ type: 'text-chunks', time0: 3000, dt: [-3, 500] }] })], {}, [last])
  assert.equal(last.stats.partial, true)
  assert.equal(last.stats.timed, 20)
  assert.equal(last.stats.usage.reportedInput, 1200)
  assert.equal(last.stats.usage.missing, 0)
  const none = reply(3)
  desktopMetrics([...start, event(3, 'assistant/message', 1500, { message })], {}, [none])
  assert.equal(none.stats, undefined)
})

test('projection only is distinct from a per-turn cache report', () => {
  const summary = desktopMetrics([], values, [])
  assert.equal(summary.usage.read, 800)
  assert.equal(summary.usage.missing, 1)
  assert.equal(desktopMetrics([...start, answer], values, []).usage.output, 20)
})

test('retry wait and model-only history rewrites do not affect transcript totals or latency', () => {
  const last = reply(6)
  const attempt = event(3, 'assistant/attempt', 2300, { usage: { inputTokens: 60, cacheReadTokens: 40, outputTokens: 20 }, firstTokenTime: 1450 })
  const events = [...start, attempt, event(4, 'llm/retry-started', 9000),
    event(6, 'assistant/message', 10000, { message, firstTokenTime: 9500, usage: { inputTokens: 100, cacheReadTokens: 0, outputTokens: 30 } }),
    { ...answer, seq: 7, surfaceOp: { op: 'replace' } }]
  const summary = desktopMetrics(events, {}, [last])
  assert.deepEqual([summary.calls, summary.usage.output, summary.usage.read, summary.usage.reportedInput], [2, 50, 40, 200])
  assert.deepEqual([last.stats.timed, last.stats.ms, last.stats.latency, last.stats.estimated], [50, 2000, 8400, true])
})

test('empty headers keep the last usable stream report and incomplete timing falls back to request duration', () => {
  const last = reply(3)
  const report = event(3, 'assistant/message', 2500, { message, usage: {}, stream: [
    { type: 'text-chunks', time0: 1500, dt: [400] },
    { type: 'tool-call-chunks', time0: 2000 },
    { type: 'chunk', chunk: { type: 'usage', usage } },
    { type: 'chunk', chunk: { type: 'usage', usage: null } }
  ] })
  const info = desktopMetrics([...start, report], {}, [last])
  assert.equal(info.usage.output, 20)
  assert.equal(info.usage.read, 800)
  assert.deepEqual([last.stats.ms, last.stats.estimated], [1200, true])
})

test('invalid usage placeholders preserve real counters and a missing attempt does not charge retry wait', () => {
  const last = reply(5)
  const report = event(5, 'assistant/message', 11000, { message, usage: { totalTokens: 1020 }, stream: [
    { type: 'chunk', chunk: { type: 'usage', usage } },
    { type: 'chunk', chunk: { type: 'usage', usage: { outputTokens: -1, inputTokens: null } } }
  ] })
  const result = desktopMetrics([...start, event(4, 'llm/retry-started', 10000), report], {}, [last])
  assert.equal(result.calls, 1)
  assert.deepEqual([last.stats.usage.read, last.stats.timed, last.stats.ms], [800, 20, 1000])
})

test('request retries expose only a safe cause, reset on reply and distinguish terminal errors', () => {
  const failure = { status: 429, code: 'private', message: 'private' }
  const retry = event(3, 'llm/retry', 1400, { retry: 2, maxRetries: 3, failure })
  const events = [...start, retry]
  const metrics = () => desktopMetrics(events, {}, [])
  assert.deepEqual(metrics().issue, { status: 429, retry: 2, limit: 3 })
  assert.equal(metrics().turnStart, 1100)
  events.push(event(4, 'llm/retry-started', 1500, { step: 0 }))
  assert.equal(metrics().issue.started, undefined)
  events.push(event(5, 'llm/retry-started', 1600))
  assert.equal(metrics().issue.started, true)
  events.push({ ...answer, seq: 6 })
  assert.equal(metrics().issue, undefined)
  events.push(event(7, 'turn/end', 3000, { reason: { kind: 'error', error: { ...failure, status: 503, code: 'SERVER' } } }))
  assert.equal(metrics().result, 'failed')
  assert.equal(metrics().turnEnd, 3000)
  assert.deepEqual(metrics().issue, { status: 503, code: 'SERVER' })
  events.push(event(8, 'turn/start', 4000, { turn: 2 }), { ...retry, seq: 9, time: 4100 })
  assert.equal(metrics().issue, undefined)
  assert.equal(metrics().result, undefined)
  assert.equal(metrics().turnEnd, undefined)
  assert.deepEqual(codexMetrics({ turns: [{ status: 'failed', error: failure }] }).issue, { status: 429 })
})

test('Codex input already includes hits and last request is not used for whole-turn totals', () => {
  const thread = { turns: [{ items: [{ type: 'userMessage' }, { type: 'webSearch' }] }] }
  assert.equal(codexMetrics(thread).usage, undefined)
  const info = codexMetrics(thread, { total: { inputTokens: 80, cachedInputTokens: 60, outputTokens: 30 },
    last: { inputTokens: 42 }, modelContextWindow: 5000 })
  assert.deepEqual([info.turns, info.tools, info.usage.uncached, info.usage.read, info.contextTokens], [1, 1, 20, 60, 42])
})

test('opt-in, old SDK fallback, pagination, real route metadata and revoked access', async () => {
  const id = 'test', modes = []
  let ok = true, fail = false, dispose = 0
  const ctx = { agents: new Map(), get: key => ({ sessionController: { list: () => ({ items: [{ sessionId: id, cwd: root }] }) },
    workspaceRegistry: { archivedSessionIds: [] }, llm: { listProviders: () => [{ id: 'p', name: 'Cloud' }],
      listModels: () => [{ id: 'v' }], resolveModelInfo: () => ({ name: 'V', context: { contextWindow: 8192 },
        reasoning: { efforts: ['low', 'high'], defaultEffort: 'high' } }) },
    sessionQuery: { observeSession: (_, opts) => {
      modes.push(opts.projectionMode)
      if (fail && opts.projectionMode === 'all') throw Error('unsupported')
      return { header: { id, cwd: root }, events: [...start, answer, event(4, 'turn/end', 2700),
        { ...answer, seq: 5, surfaceOp: { op: 'replace' } },
        { ...start[1], seq: 6, surfaceOp: { op: 'replace' } }],
        projections: { values }, [Symbol.dispose]() { dispose++ } }
    } } })[key] }
  const run = desktopChannel(ctx, root, () => ok, new AbortController().signal)
  const legacy = await run('read', { id })
  assert.equal(legacy.messages[1].stats, undefined)
  assert.equal(legacy.summary, undefined)
  const current = await run('read', { id, metrics: 1 })
  assert.deepEqual(current.messages.map(m => m.seq), [1, 3])
  assert.equal(current.summary.calls, 1)
  assert.equal(current.messages[1].stats.ms, 1000)
  assert.equal(current.summary.usage.read, 800)
  assert.doesNotMatch(JSON.stringify(current), /secret|hidden stream/)
  const earlier = await run('read', { id, metrics: 1, before: 4 })
  assert.equal(earlier.summary, undefined)
  assert.equal(earlier.messages[1].stats.usage.output, 20)
  fail = true
  assert.equal((await run('read', { id, metrics: 1 })).messages.length, 2)
  const [model] = (await run('models')).models
  assert.deepEqual([model.providerName, model.name, model.defaultEffort, model.window], ['Cloud', 'V', 'high', 8192])
  ok = false
  assert.deepEqual(await run('read', { id, metrics: 1 }), { error: 'locked' })
  assert.deepEqual(modes, ['none', 'all', 'none', 'all', 'none'])
  assert.equal(dispose, 4)
})
