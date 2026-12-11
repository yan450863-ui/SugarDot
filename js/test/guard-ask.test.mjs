// plugin-guard: per-plugin / MCP-server "ask before call" (androidExtensions.askBeforeCall)
// goes through the same approval path as built-in mutating tools.
//   node --test js/test/guard-ask.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { apply } from '../packages/plugin-guard/index.js'

function fakeContext(services) {
  const listeners = new Map()
  const ctx = {
    on: (event, fn) => { listeners.set(event, [...listeners.get(event) ?? [], fn]); return () => {} },
    get: name => services[name],
    inject: () => {},
    effect: () => {},
    emit: () => {},
    tools: { guard: () => () => {} },
    logger: undefined,
  }
  return { ctx, listeners }
}

test('saving project progress follows current permission and approval', async () => {
  process.env.DSH_HOME = mkdtempSync(join(tmpdir(), 'guard-project-progress-'))
  const agent = { id: 'project-agent', session: { id: 'project-session', header: {} } }
  const requests = []
  const { ctx, listeners } = fakeContext({ agents: { list: () => [agent] }, approval: {
    request: async request => { requests.push(request.toolName); return 'rejected' },
  } })
  apply(ctx, { ledgerPath: join(process.env.DSH_HOME, 'budget.json') })
  const pre = listeners.get('tools/pre-execute')[0]
  const decision = await pre({ name: 'project_progress', arguments: { operation: 'save' }, agent, callId: 'progress-save' },
    async () => ({ kind: 'allow' }))
  assert.equal(decision.kind, 'deny')
  assert.deepEqual(requests, ['project_progress'])
  const read = await pre({ name: 'project_progress', arguments: { operation: 'read' }, agent }, async () => ({ kind: 'allow' }))
  assert.equal(read.kind, 'allow')
  assert.equal(requests.length, 1)
})

test('ask-before-call turns an allowed plugin tool call into an approval request', async () => {
  process.env.DSH_HOME = mkdtempSync(join(tmpdir(), 'guard-ask-'))
  const requests = []
  const agent = { id: 'a1', session: { id: 's1', header: {} } }
  const services = {
    androidExtensions: { askBeforeCall: name => name === 'hello_world' || name.startsWith('mcp__gh__') },
    approval: { request: async r => { requests.push(r.toolName); return 'rejected' } },
    agents: { list: () => [agent] },
  }
  const { ctx, listeners } = fakeContext(services)
  apply(ctx, { ledgerPath: join(process.env.DSH_HOME, 'budget.json') })
  const pre = listeners.get('tools/pre-execute')[0]
  const allow = async () => ({ kind: 'allow' })
  const run = name => pre({ name, arguments: {}, agent, callId: 'c' }, allow)
  assert.equal((await run('hello_world')).kind, 'deny')
  assert.equal((await run('mcp__gh__create_issue')).kind, 'deny')
  assert.deepEqual((await run('other_plugin_tool')), { kind: 'allow' })
  assert.deepEqual(requests, ['hello_world', 'mcp__gh__create_issue'])
})

test('Android target approvals run once and preserve read-only, automation, and denials', async () => {
  const toolNames = new Set(['file_export_to_agent', 'file_move_to_agent', 'browser_download', 'jian_browser_click'])
  const { ctx, listeners } = fakeContext({
    androidBridge: { descriptorOf: name => toolNames.has(name) ? { name } : undefined },
    approval: { request: () => assert.fail('Android file actions must not ask twice') },
  })
  apply(ctx)
  const preset = listeners.get('sdk-extensions/resolve')[0]('android/session/permission')
  const pre = listeners.get('tools/pre-execute')[0]
  const run = (name, id, decision = { kind: 'ask' }) => pre({ name, agent: id ? { session: { id, header: {} } } : undefined }, async () => decision)
  for (const name of toolNames) {
    preset({ sessionId: 'local', preset: 'danger-full-access' })
    assert.deepEqual(await run(name, 'local'), { kind: 'allow' })
    preset({ sessionId: 'local', preset: 'workspace-write' })
    assert.deepEqual(await run(name, 'local'), { kind: 'allow' }, 'Android resolves Ask once for the exact target')
    assert.deepEqual(await run(name, 'local', { kind: 'deny', reason: 'prior decision' }), { kind: 'deny', reason: 'prior decision' })
    assert.equal((await run(name, 'auto_1')).kind, 'deny')
    assert.equal((await run(name, undefined)).kind, 'deny')
    preset({ sessionId: 'local', preset: 'read-only' })
    assert.match((await run(name, 'local')).reason, /read-only/)
  }
})

test('adb_shell (shell user through Shizuku) gets the same hardline floor as bash, judged from "/"', async () => {
  process.env.DSH_HOME = mkdtempSync(join(tmpdir(), 'guard-adb-'))
  const agent = { id: 'a1', session: { id: 's1', header: {} } }
  const guards = []
  const { ctx, listeners } = fakeContext({ agents: { list: () => [agent] } })
  ctx.tools.guard = fn => { guards.push(fn); return () => {} }
  apply(ctx, { ledgerPath: join(process.env.DSH_HOME, 'budget.json') })
  const pre = listeners.get('tools/pre-execute')[0]
  const ask = async () => ({ kind: 'ask', reason: 'device tool' })
  const run = command => pre({ name: 'adb_shell', arguments: { command }, agent, callId: 'c' }, ask)
  for (const blocked of ['reboot', 'pm uninstall com.android.settings', 'rm -rf /sdcard', 'cd /sdcard && rm -rf *', 'rm -rf $HOME/*', 'settings delete global adb_enabled']) {
    const d = await run(blocked)
    assert.equal(d.kind, 'deny', blocked)
    assert.equal(d.info?.code, 'HARDLINE_BLOCKED', blocked)
    assert.match(guards[0]({ name: 'adb_shell', arguments: { command: blocked } }) ?? '', /HARDLINE_BLOCKED/, blocked)
  }
  // Ordinary commands are not blocked: they reach the device tool's approval (no approval service here → its ask comes back).
  for (const ok of ['dumpsys battery', 'pm list packages -3', 'ls /sdcard/Android/data', 'rm -rf /sdcard/Android/data/com.example.app/cache']) {
    assert.notEqual((await run(ok)).kind, 'deny', ok)
    assert.equal(guards[0]({ name: 'adb_shell', arguments: { command: ok } }), undefined, ok)
  }
})

test('termux_run (the user\'s Termux, #68) gets the hardline floor, judged from its cwd with Termux\'s HOME', async () => {
  process.env.DSH_HOME = mkdtempSync(join(tmpdir(), 'guard-termux-'))
  const agent = { id: 'a1', session: { id: 's1', header: {} } }
  const guards = []
  const { ctx, listeners } = fakeContext({ agents: { list: () => [agent] } })
  ctx.tools.guard = fn => { guards.push(fn); return () => {} }
  apply(ctx, { ledgerPath: join(process.env.DSH_HOME, 'budget.json') })
  const pre = listeners.get('tools/pre-execute')[0]
  const ask = async () => ({ kind: 'ask', reason: 'device tool' })
  const run = args => pre({ name: 'termux_run', arguments: args, agent, callId: 'c' }, ask)
  for (const args of [{ command: 'reboot' }, { command: 'rm -rf /sdcard' }, { command: 'rm -rf *', cwd: '/sdcard' }]) {
    const d = await run(args)
    assert.equal(d.kind, 'deny', JSON.stringify(args))
    assert.equal(d.info?.code, 'HARDLINE_BLOCKED', JSON.stringify(args))
  }
  for (const args of [{ command: 'pkg list-installed' }, { command: 'python3 -V', cwd: '~/proj' }, { command: 'rm -rf build', cwd: '~/proj' }]) {
    assert.notEqual((await run(args)).kind, 'deny', JSON.stringify(args))
    assert.equal(guards[0]({ name: 'termux_run', arguments: args }), undefined, JSON.stringify(args))
  }
})

test('GitHub public feedback follows full, ask and read-only without duplicate approval or publication', async () => {
  const requests = []
  const guards = []
  let approvalResult = 'allowed-once'
  const { ctx, listeners } = fakeContext({
    approval: { request: async r => { requests.push(r); return approvalResult } },
  })
  ctx.tools.guard = fn => { guards.push(fn); return () => {} }
  apply(ctx)
  const preset = listeners.get('sdk-extensions/resolve')[0]('android/session/permission')
  const pre = listeners.get('tools/pre-execute')[0]
  const start = { type: 'turn/start', seq: 1 }
  let events = [start]
  let seq = 2
  const session = { id: 'feedback-local', header: {}, snapshotEvents: () => events }
  const agent = { session }
  const user = (text, kind = 'user') => ({ type: 'user/message', seq: seq++, data: { source: { kind }, content: [{ type: 'text', text }] } })
  const tool = { agent, name: 'publish_optimization_feedback', callId: 'issue', arguments: { title: 'Improve search', body: 'Show a retry button.' } }
  const call = (decision = { kind: 'ask' }, exec = tool) => pre(exec, async () => decision)
  preset({ sessionId: session.id, preset: 'danger-full-access' })
  for (const event of [
    user('请把这条优化建议提交到 GitHub', 'runtime-context'),
    user('可以自动发到 GitHub 吗？'),
    user('先别提交 GitHub Issue'),
    user('请把这条优化建议发给群里'),
    user('[DSH] 请提交 GitHub Issue'),
    user('请先讨论怎么发布这个 GitHub Issue？'),
  ]) {
    events = [start, event]
    assert.equal((await call()).kind, 'deny')
  }
  events = [start, user('请把这条优化建议提交到 GitHub')]
  assert.match(guards[0](tool), /explicitly ask/)
  assert.deepEqual(await call(), { kind: 'allow' })
  assert.equal(guards[0](tool), undefined)
  assert.match(guards[0]({ ...tool, callId: 'different' }), /explicitly ask/)
  assert.match((await call()).reason, /Already attempted/)
  assert.equal(requests.length, 0)
  events = [start, user('请发个 GitHub Issue')]
  const priorDeny = { kind: 'deny', reason: 'prior policy' }
  assert.deepEqual(await call(priorDeny), priorDeny)
  preset({ sessionId: session.id, preset: 'workspace-write' })
  assert.deepEqual(await call({ kind: 'allow' }), { kind: 'allow' })
  assert.equal(requests.length, 1)
  assert.match(requests[0].reason, /public Issue to yan450863-ui\/SugarDot/)
  events = [start, user('Please post a GitHub Issue')]
  approvalResult = 'rejected'
  assert.equal((await call()).kind, 'deny')
  assert.equal(requests.length, 2)
  preset({ sessionId: session.id, preset: 'read-only' })
  assert.match((await call()).reason, /read-only/)
  assert.equal(requests.length, 2)
  const subagent = { session: { ...session, header: { parentSession: session.id } } }
  assert.equal((await call(undefined, { ...tool, agent: subagent })).kind, 'deny')
  events = [start, user('请发布 GitHub Issue'), user('先别发')]
  preset({ sessionId: session.id, preset: 'danger-full-access' })
  assert.equal((await call()).kind, 'deny')
  events = [start, user('请发布 GitHub Issue'), { type: 'turn/end' }]
  assert.equal((await call()).kind, 'deny')
})
