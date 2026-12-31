// Android profile on an assembled stage with a loopback model. Set DSH_STAGE_NM to its node_modules.
import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { createServer } from 'node:http'
import { tmpdir } from 'node:os'
import { CONTINUE_LIMIT } from '../packages/prompts/tasks.js'
import { existsSync, rmSync, mkdirSync, mkdtempSync, writeFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const AGENT = resolve(fileURLToPath(new URL('../..', import.meta.url)))
const NM = resolve(process.env.DSH_STAGE_NM ?? join(AGENT, 'toolchains/out/engine-build/stage/node_modules'))
const NATIVE = resolve(process.env.DSH_NATIVE_DIR ?? resolve(NM, '../../host-native'))
const TMP = process.env.TMPDIR ?? tmpdir()
const OUTCOME = 'plugin:android-guard/turn-outcome'

// ── scripted fake model ──────────────────────────────────────────────────────
/** Per session: a queue of replies; a reply is { text } or { tools: [[name, args], …], text? }. */
const scripts = new Map()
const requests = []
let callSeq = 0
function sse(res, reply) {
  res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-cache' })
  const chunk = o => res.write(`data: ${JSON.stringify({ id: 'c', object: 'chat.completion.chunk', created: 1, model: 'fake-chat', ...o })}\n\n`)
  if (reply.text) chunk({ choices: [{ index: 0, delta: { role: 'assistant', content: reply.text }, finish_reason: null }] })
  const tools = reply.tools ?? []
  tools.forEach(([name, args], index) => chunk({ choices: [{ index: 0, delta: { tool_calls: [{ index, id: `call_${++callSeq}`, type: 'function', function: { name, arguments: JSON.stringify(args) } }] }, finish_reason: null }] }))
  chunk({ choices: [{ index: 0, delta: {}, finish_reason: tools.length > 0 ? 'tool_calls' : 'stop' }] })
  chunk({ choices: [], usage: { prompt_tokens: reply.promptTokens ?? 1000, completion_tokens: 10, total_tokens: (reply.promptTokens ?? 1000) + 10 } })
  res.end('data: [DONE]\n\n')
}
const server = createServer((req, res) => {
  let body = ''
  req.on('data', d => { body += d })
  req.on('end', () => {
    if (req.method === 'GET' && req.url === '/v1/models') { res.writeHead(200, { 'content-type': 'application/json' }); res.end('{"object":"list","data":[{"id":"fake-chat"}]}'); return }
    const json = JSON.parse(body)
    const text = JSON.stringify(json.messages ?? [])
    // Session = the marker in the first user message ("[case:<id>]").
    const id = /\[case:([a-z0-9-]+)\]/.exec(text)?.[1]
    // Side requests (titles, compaction, experience): plain text, no tools.
    if (id === undefined || !Array.isArray(json.tools) || json.tools.length === 0) { sse(res, { text: 'ok' }); return }
    requests.push({ id, body: json })
    const queue = scripts.get(id) ?? []
    sse(res, queue.shift() ?? { text: 'Done.' })
  })
})

// ── engine + fake bridge ─────────────────────────────────────────────────────
function rpcPeer(readable, writable, onRequest, onNotify) {
  let buf = ''
  let id = 0
  const pending = new Map()
  readable.once('close', () => {
    for (const request of pending.values()) request.reject(new Error('Engine closed: ' + stderr.slice(-1000)))
    pending.clear()
  })
  readable.setEncoding('utf8')
  readable.on('data', d => {
    buf += d
    let n
    while ((n = buf.indexOf('\n')) >= 0) {
      const line = buf.slice(0, n); buf = buf.slice(n + 1)
      if (!line.trim()) continue
      let m
      try { m = JSON.parse(line) } catch { continue }
      if (m.method !== undefined && m.id !== undefined) {
        Promise.resolve(onRequest(m.method, m.params)).then(
          result => writable.write(JSON.stringify({ jsonrpc: '2.0', id: m.id, result }) + '\n'),
          error => writable.write(JSON.stringify({ jsonrpc: '2.0', id: m.id, error: { code: -32000, message: String(error?.message ?? error) } }) + '\n'))
      } else if (m.method !== undefined) onNotify?.(m.method, m.params)
      else {
        const p = pending.get(m.id); pending.delete(m.id)
        if (p) m.error ? p.reject(Object.assign(new Error(m.error.message), m.error)) : p.resolve(m.result)
      }
    }
  })
  return {
    request: (method, params) => new Promise((resolve, reject) => { const i = ++id; pending.set(i, { resolve, reject }); writable.write(JSON.stringify({ jsonrpc: '2.0', id: i, method, params }) + '\n') }),
    notify: (method, params) => writable.write(JSON.stringify({ jsonrpc: '2.0', method, params }) + '\n'),
  }
}

let root, home
const events = []
const statuses = []
let engine, sdk, bridge, stderr = ''

before(async () => {
  await new Promise(r => server.listen(0, '127.0.0.1', r))
  assert.ok(existsSync(join(NM, '@dsh-android/bundle-android/main.mjs')), 'Set DSH_STAGE_NM to the assembled engine node_modules')
  root = mkdtempSync(join(TMP, 'long-task-'))
  home = join(root, 'home')
  const dshHome = join(root, 'dsh-home'), tmp = join(root, 'tmp')
  for (const d of [join(dshHome, 'android'), home, tmp]) mkdirSync(d, { recursive: true })
  for (let i = 0; i <= CONTINUE_LIMIT; i++) writeFileSync(join(home, 'report-' + i + '.txt'), 'verified ' + i)
  const base = `http://127.0.0.1:${server.address().port}/v1`
  writeFileSync(join(dshHome, 'android/app-layer.patch.yml'), [
    `- id: llm-service-lite\n  config: ${JSON.stringify({ providers: { fake: { displayName: 'Fake', interfaceType: 'openai-chat-completions', baseURL: base, apiKeyEnv: 'DSH_ANDROID_KEY_FAKE', includeUsage: true, models: [{ id: 'fake-chat', contextWindow: 131072, defaults: { maxTokens: 8192 } }] } } })}`,
    '- id: tool-web\n  config: {"search":false,"fetch":false,"searchTimeoutMs":60000}',
    '',
  ].join('\n'))
  const env = {
    PATH: process.env.PATH, LANG: 'C.UTF-8', DSH_HOME: dshHome, HOME: home, TMPDIR: tmp, SHELL: '/bin/sh',
    DSH_NATIVE_DIR: NATIVE, DSH_ANDROID_LOCALE: 'zh-CN', DSH_TELEMETRY_DISABLED: '1', DSH_ANDROID_KEY_FAKE: 'sk-fake', DSH_BRIDGE_FD: '3',
  }
  const preload = join(NM, '@dsh-android/bundle-android/android-env.cjs')
  engine = spawn(process.execPath, ['--expose-internals', '--require', preload, join(NM, '@dsh-android/bundle-android/main.mjs')], { cwd: home, env, stdio: ['pipe', 'pipe', 'pipe', 'pipe'] })
  engine.stderr.setEncoding('utf8')
  engine.stderr.on('data', d => { stderr += d })
  bridge = rpcPeer(engine.stdio[3], engine.stdio[3], async (method, params) => {
    if (method === 'capability/list') return { tools: [] }
    if (method === 'experience/turn') return { reflect: false }
    throw new Error(`unexpected ${method}`)
  })
  sdk = rpcPeer(engine.stdout, engine.stdin, () => ({ outcome: 'allowed-once' }), (method, params) => {
    if (method === 'session.event') events.push(params)
    if (method === 'session.status') statuses.push(params)
  })
  await sdk.request('initialize', { cwd: home, provider: 'fake', model: 'fake-chat', approvalRequests: true, capabilities: { userQuestions: true } })
})

after(async () => {
  if (engine?.exitCode === null) await Promise.race([sdk.request('shutdown', {}).catch(() => {}), new Promise(r => setTimeout(r, 2000).unref())])
  engine?.kill('SIGKILL')
  server.close()
  if (root) rmSync(root, { recursive: true, force: true, maxRetries: 3 })
})

/** Runs one scripted case to idle; returns its events and helpers. */
async function run(id, replies, { budget, command = '/goal ' } = {}) {
  scripts.set(id, [...replies])
  const sessionId = `lt-${id}-${Date.now()}`
  await sdk.request('android/session/permission', { sessionId, preset: 'danger-full-access' })
  if (budget) bridge.notify('budget/update', budget)
  await sdk.request('session/prompt', { sessionId, contentBlocks: [{ type: 'text', text: `${command}[case:${id}] 核验两份报告。` }] })
  await Promise.race([sdk.request('session/wait', { sessionId }), new Promise((_, rej) => setTimeout(() => rej(new Error(`timeout ${id}\n${stderr.slice(-2000)}`)), 15_000).unref())])
  if (budget) bridge.notify('budget/update', {})
  const evs = events.filter(e => e.sessionId === sessionId).map(e => e.event)
  const failure = evs.find(e => e.type === 'turn/end' && e.data.reason.kind === 'error')
  if (failure) throw new Error(JSON.stringify(failure.data.reason) + '\n' + stderr.slice(-1200))
  return {
    evs,
    left: scripts.get(id).length,
    types: evs.map(e => e.type),
    ends: evs.filter(e => e.type === 'turn/end').map(e => e.data.reason),
    outcomes: evs.filter(e => e.type === OUTCOME).map(e => e.data),
    nudges: evs.filter(e => e.type === 'user/message' && e.data.source?.kind === 'android-continue'),
    status: statuses.filter(s => s.sessionId === sessionId).map(s => s.status),
    reqs: requests.filter(r => r.id === id),
  }
}

const read = i => ['read', { file_path: join(home, 'report-' + i + '.txt') }]
const more = { text: '已检查一份，接下来核验另一份。' }

test('goal uses evidence and stays in one turn until verification', async () => {
  const r = await run('goal', [
    { tools: [read(0)] }, more, { tools: [read(1)] }, { text: '两份报告都已核验。' },
  ])
  assert.equal(r.left, 0, JSON.stringify(r.evs.filter(e => e.type === 'tool/result')).slice(0, 600))
  assert.equal(r.types.filter(t => t === 'turn/start').length, 1)
  assert.deepEqual(r.ends.map(e => e.kind), ['completed'])
  assert.equal(r.nudges.length, 1)
  assert.match(JSON.stringify(r.reqs[0].body.messages), /acceptance criteria/)
  assert.match(JSON.stringify(r.reqs[0].body.messages), /\/goal \[case:goal\]/)
  assert.match(JSON.stringify(r.reqs[2].body.messages.at(-1)), /Goal continuation/)
  assert.deepEqual(r.status, ['running', 'idle'])
  assert.equal(r.outcomes.at(-1)?.reason, 'done')
})

test('ordinary chat never continues on a promise', async () => {
  const r = await run('chat', [{ tools: [read(0)] }, more], { command: '' })
  assert.equal(r.nudges.length, 0)
  assert.equal(r.reqs.length, 2)
})

test('the next request in the same chat shows only the live permission preset', async () => {
  const sessionId = 'lt-switch-' + Date.now()
  for (const [preset, label] of [['read-only', 'Read-only'], ['workspace-write', 'Ask'], ['danger-full-access', 'Full']]) {
    await sdk.request('android/session/permission', { sessionId, preset })
    await sdk.request('session/prompt', { sessionId, contentBlocks: [{ type: 'text', text: '[case:switch] 检查权限。' }] })
    await sdk.request('session/wait', { sessionId })
    const request = requests.at(-1)
    assert.equal(request.id, 'switch')
    const modes = JSON.stringify(request.body.messages).match(/Current permission mode: [\w-]+/g)
    assert.deepEqual(modes, ['Current permission mode: ' + label])
    const prompt = JSON.stringify(request.body.messages)
    assert.equal(prompt.includes('provide a proposed edit without applying it'), preset === 'read-only')
    assert.match(prompt, /without asking to try another way/)
  }
})

test('plan retains command, refuses write even with full access and ends after proposal', async () => {
  const target = join(home, 'forbidden.txt')
  const r = await run('plan', [{ tools: [['write', { file_path: target, content: 'forbidden' }]] }, more], { command: '/plan ' })
  assert.match(JSON.stringify(r.reqs[0].body.messages), /\/plan \[case:plan\]/)
  assert.match(JSON.stringify(r.reqs[0].body.messages), /Planning turn/)
  assert.match(JSON.stringify(r.evs.filter(e => e.type === 'tool/result')), /Plan mode is read-only/)
  assert.equal(existsSync(target), false)
  assert.equal(r.nudges.length, 0)
})

test('goal stops without fresh evidence or when waiting for the user', async () => {
  const r = await run('stall', [{ tools: [read(0)] }, more, more])
  assert.equal(r.nudges.length, 1)
  assert.equal(r.outcomes.at(-1)?.reason, 'pending_work')
  const q = await run('ask', [{ tools: [read(0)] }, { text: '请确认要使用哪一份？' }])
  assert.equal(q.nudges.length, 0)
  assert.equal(q.outcomes.at(-1)?.reason, 'needs_user')
})

test('goal continuation remains bounded while evidence changes', async () => {
  const replies = Array.from({ length: CONTINUE_LIMIT + 1 }, (_, i) => [{ tools: [read(i)] }, more]).flat()
  const r = await run('cap', replies)
  assert.equal(r.nudges.length, CONTINUE_LIMIT)
  assert.equal(r.outcomes.at(-1)?.reason, 'continue_limit')
})

test('the token budget blocks the next goal step', async () => {
  const r = await run('budget', [{ tools: [read(0)], promptTokens: 50_000 }, more], { budget: { sessionTokenLimit: 1000 } })
  assert.deepEqual(r.ends.map(e => e.kind), ['blocked'])
  assert.equal(r.outcomes.at(-1)?.reason, 'budget')
  assert.equal(r.nudges.length, 0)
})

test('phone requests expose neither the retired tool nor idle goal and execution drivers', () => {
  assert.ok(requests.length)
  for (const { body } of requests) {
    assert.ok(body.tools.some(t => t.function?.name === 'read'))
    assert.doesNotMatch(JSON.stringify(body.tools), /todo_write|create_goal|update_goal|get_goal|exit_plan_mode/)
    assert.doesNotMatch(JSON.stringify(body.messages), /todo_write|todo list/i)
  }
})
