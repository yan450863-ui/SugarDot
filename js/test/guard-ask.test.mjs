// plugin-guard: per-plugin / MCP-server "ask before call" (androidExtensions.askBeforeCall)
// goes through the same approval path as built-in mutating tools.
//   node --test js/test/guard-ask.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdirSync, mkdtempSync, realpathSync, rmSync, symlinkSync } from 'node:fs'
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

test('only attended writable chats can write directly in their bound workspace', async t => {
  const dir = realpathSync(mkdtempSync(join(tmpdir(), 'guard-workspace-')))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const root = join(dir, 'chat')
  mkdirSync(root)
  mkdirSync(join(dir, 'chat-other'))
  symlinkSync(join(dir, 'chat-other'), join(root, 'link'), 'junction')
  const agent = { session: { id: 'chat', header: {} } }
  const { ctx, listeners } = fakeContext({ workingDirectory: { get: () => root },
    androidWorkspace: { projectRoot: (a, cwd) => a === agent && cwd === root ? root : undefined } })
  const env = process.env
  try {
    process.env = { ...env, HOME: join(dir, 'home'), TMPDIR: join(dir, 'tmp') }
    apply(ctx, { ledgerPath: join(dir, 'budget.json') })
  } finally { process.env = env }
  const set = preset => listeners.get('sdk-extensions/resolve')[0]('android/session/permission')({ sessionId: 'chat', preset })
  const run = (name, file_path) => listeners.get('tools/pre-execute')[0](
    { agent, name, arguments: { file_path } }, async () => ({ kind: 'allow' }))
  set('read-only')
  assert.equal((await run('write', 'draft')).kind, 'deny')
  for (const preset of ['workspace-write', 'danger-full-access']) {
    set(preset)
    assert.equal((await run('write', 'skill/SKILL.md')).kind, 'allow')
    assert.equal((await run('edit', join(root, 'draft'))).kind, 'allow')
    assert.equal((await run('write', '../chat-other/draft')).kind, 'ask')
    assert.equal((await run('edit', 'link/draft')).kind, 'ask')
  }
  agent.session.id = 'auto_job'
  assert.equal((await run('write', 'draft')).kind, 'ask')
})

test('extension changes follow the chat preset and only removal forces explicit confirmation', async () => {
  const agent = { session: { id: 'chat', header: {} } }
  const requests = []
  const approval = { request: async r => { requests.push(r); return 'allowed-once' } }
  const { ctx, listeners } = fakeContext({ approval, agents: { list: () => [agent] } })
  apply(ctx, { ledgerPath: join(mkdtempSync(join(tmpdir(), 'guard-chat-')), 'budget.json') })
  const set = preset => listeners.get('sdk-extensions/resolve')[0]('android/session/permission')({ sessionId: 'chat', preset })
  const run = (action, name = 'extension_manage') => listeners.get('tools/pre-execute')[0](
    { agent, name, arguments: { action, kind: 'plugin', name: 'demo' }, callId: 'one' }, async () => ({ kind: name === 'extension_query' ? 'allow' : 'ask' }))
  set('read-only')
  assert.equal((await run('list', 'extension_query')).kind, 'allow')
  assert.equal((await run('install')).kind, 'deny')
  assert.equal(requests.length, 0)
  for (const preset of ['workspace-write', 'danger-full-access']) {
    set(preset)
    for (const action of ['install', 'update', 'enable', 'disable', 'remove']) {
      assert.equal((await run(action)).kind, 'allow')
      assert.equal(requests.at(-1).reason.startsWith('@sugardot/approval:extension-confirm/v1'), action === 'remove')
    }
  }
  approval.request = async () => { set('read-only'); return 'allowed-once' }
  assert.equal((await run('remove')).kind, 'deny')
})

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
  assert.equal(decision.info.code, 'APPROVAL_REJECTED')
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
    approval: { request: async r => { requests.push(r); return 'rejected' } },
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
  const match = /@sugardot\/approval:extension-confirm\/v1\n/
  assert.deepEqual(requests.map(r => r.toolName), ['hello_world', 'mcp__gh__create_issue'])
  assert.ok(requests.every(r => match.test(r.reason)))

  const preset = listeners.get('sdk-extensions/resolve')[0]('android/session/permission')
  preset({ sessionId: 's1', preset: 'danger-full-access' })
  assert.equal((await run('hello_world')).kind, 'deny', 'Full still requests explicit extension consent')
  const explicit = await pre({ name: 'hello_world', arguments: {}, agent, callId: 'c' }, async () => ({ kind: 'ask' }))
  assert.equal(explicit.kind, 'deny')
  assert.equal(requests.length, 4)
  assert.ok(requests.slice(-2).every(r => match.test(r.reason)))
  const priorDenial = { kind: 'deny', reason: 'Blocked by earlier policy' }
  assert.deepEqual(await pre({ name: 'hello_world', agent }, async () => priorDenial), priorDenial)
  const rule = { session: { id: 'auto_7_abc', header: {} } }
  const background = await pre({ name: 'hello_world', agent: rule }, allow)
  assert.match(background.reason, /interactive approval/)
  preset({ sessionId: 's1', preset: 'read-only' })
  assert.match((await run('hello_world')).reason, /read-only/)
  assert.equal(requests.length, 4, 'denials never prompt')
})

test('SMS and replies cannot use unattended approval; an attended send still uses one card', async () => {
  const approvals = []
  const guards = []
  const { ctx, listeners } = fakeContext({
    androidBridge: { descriptorOf: name => ({ name, risk: 'dangerous' }) },
    approval: { request: async request => { approvals.push(request.toolName); return 'allowed-once' } },
  })
  ctx.tools.guard = fn => { guards.push(fn); return () => {} }
  apply(ctx)
  const preset = listeners.get('sdk-extensions/resolve')[0]('android/session/permission')
  const pre = listeners.get('tools/pre-execute')[0]
  const auto = { session: { id: 'auto_7_rule', header: {} } }
  const local = { session: { id: 'local', header: {} } }
  preset({ sessionId: 'local', preset: 'danger-full-access' })
  for (const name of ['sms_send', 'notification_reply']) {
    const ask = async () => ({ kind: 'ask', reason: 'Review content' })
    assert.match((await pre({ name, agent: auto }, ask)).reason, /automation cannot send/)
    assert.match(guards[0]({ name, agent: auto }), /automation cannot send/)
    assert.deepEqual(await pre({ name, agent: local, callId: name }, ask), { kind: 'allow' })
  }
  assert.deepEqual(approvals, ['sms_send', 'notification_reply'])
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

test('linux_exec checks commands in the selected workspace and preserves tool approval', async () => {
  process.env.DSH_HOME = mkdtempSync(join(tmpdir(), 'guard-linux-'))
  const agent = { id: 'local', session: { id: 'session', header: {} } }
  const { ctx, listeners } = fakeContext({ agents: { list: () => [agent] }, workingDirectory: { get: () => '/workspace' } })
  apply(ctx, { ledgerPath: join(process.env.DSH_HOME, 'budget.json') })
  const pre = listeners.get('tools/pre-execute')[0]
  const run = args => pre({ name: 'linux_exec', arguments: args, agent, callId: 'linux' }, async () => ({ kind: 'ask' }))
  assert.equal((await run({ command: 'reboot' })).info?.code, 'HARDLINE_BLOCKED')
  assert.equal((await run({ command: 'rm -rf *', cwd: '/sdcard' })).info?.code, 'HARDLINE_BLOCKED')
  assert.notEqual((await run({ command: 'git --version', cwd: '~/project' })).kind, 'deny')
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
    user('请把这条优化建议提交到 SugarDot GitHub', 'runtime-context'),
    user('请把这条优化建议提交到 GitHub'),
    user('请把 SugarDot 的优化建议提交到 somebody/Another 的 GitHub Issue'),
    user('请将建议发到 GitHub 的 somebody/SugarDot 仓库'),
    user('请把优化建议发到 SugarDot GitHub\n先别发布，给我预览'),
    user('请提交一条 SugarDot GitHub Issue\n实际请发到别处'),
    user('请写一篇怎么提交 SugarDot GitHub Issue 的说明'),
    user('Please post a GitHub issue on https://example.com/yan450863-ui/SugarDot'),
    user('可以自动发到 GitHub 吗？'),
    user('先别提交 GitHub Issue'),
    user('请把这条优化建议发给群里'),
    user('[DSH] 请提交 GitHub Issue'),
    user('请先讨论怎么发布这个 GitHub Issue？'),
  ]) {
    events = [start, event]
    assert.equal((await call()).kind, 'deny')
  }
  events = [start, user('请把这条优化建议提交到 SugarDot GitHub')]
  assert.match(guards[0](tool), /explicitly ask/)
  assert.deepEqual(await call(), { kind: 'allow' })
  assert.equal(guards[0](tool), undefined)
  assert.match(guards[0]({ ...tool, callId: 'different' }), /explicitly ask/)
  assert.match((await call()).reason, /Already attempted/)
  assert.equal(requests.length, 1)
  events = [start, user('请发个糖点 GitHub Issue')]
  const priorDeny = { kind: 'deny', reason: 'prior policy' }
  assert.deepEqual(await call(priorDeny), priorDeny)
  preset({ sessionId: session.id, preset: 'workspace-write' })
  assert.deepEqual(await call({ kind: 'allow' }), { kind: 'allow' })
  assert.equal(requests.length, 2)
  assert.match(requests[1].reason, /public Issue to yan450863-ui\/SugarDot/)
  events = [start, user('Please post a GitHub Issue to yan450863-ui/SugarDot')]
  approvalResult = 'rejected'
  assert.equal((await call()).kind, 'deny')
  assert.equal(requests.length, 3)
  assert.match((await call()).reason, /Already attempted/)
  assert.equal(requests.length, 3, 'a refusal does not reopen the approval card')
  assert.match(guards[0](tool), /explicitly ask/)
  preset({ sessionId: session.id, preset: 'read-only' })
  assert.match((await call()).reason, /read-only/)
  assert.equal(requests.length, 3)
  const subagent = { session: { ...session, header: { parentSession: session.id } } }
  assert.equal((await call(undefined, { ...tool, agent: subagent })).kind, 'deny')
  events = [start, user('请发布 SugarDot GitHub Issue'), user('先别发')]
  preset({ sessionId: session.id, preset: 'danger-full-access' })
  assert.equal((await call()).kind, 'deny')
  events = [start, user('请发布 SugarDot GitHub Issue'), { type: 'turn/end' }]
  assert.equal((await call()).kind, 'deny')
  approvalResult = 'allowed-once'
  events = [start, user('请将建议提交到 https://github.com/yan450863-ui/SugarDot/issues')]
  assert.deepEqual(await call(), { kind: 'allow' })
  assert.equal(requests.length, 4, 'one review per distinct public post, even in Full')
})

test('Dive follows only the active root conversation, enabled skills and scoped phone tools', () => {
  let render
  const sp = { variable() {}, section() {}, context(item) {
    if (item.name === 'android:dive') render = item.text
  } }
  const loaded = []
  const tools = ['screen_read', 'screen_tap', 'screen_mark', 'screen_wait', 'hand_to_user']
  const phone = {
    tools: () => tools.map(name => ({ name, group: 'screen' })),
    notify: (method, data) => { if (method === 'dive/loaded') loaded.push(data.skill) },
  }
  const { ctx, listeners } = fakeContext({ systemPrompt: sp, androidBridge: phone })
  ctx.tools.register = () => {}
  ctx.tools.get = name => tools.includes(name) ? { name } : undefined
  ctx.inject = (names, cb) => { if (names.includes('systemPrompt')) cb(ctx) }
  apply(ctx)
  const read = (id, header = {}) => render({ agent: { session: { id, header } } })
  const preset = listeners.get('sdk-extensions/resolve')[0]('android/session/permission')
  assert.equal(read('a'), '')
  phone.dive = { sessionId: 'a', skills: ['dive-dialogue', 'dive-guidance', 'dive-control'] }
  assert.equal(read('b'), '')
  assert.equal(read('a', { parentSession: 'other' }), '')
  preset({ sessionId: 'a', preset: 'read-only' })
  assert.match(read('a'), /Interpret follow-ups.*\n.*screen_mark.*change: true/)
  assert.doesNotMatch(read('a'), /hand_to_user/)
  preset({ sessionId: 'a', preset: 'workspace-write' })
  const original = read('a')
  assert.match(original, /hand_to_user/)
  const live = phone.dive
  assert.deepEqual(loaded, live.skills)
  phone.dive = {}
  assert.equal(read('a'), '')
  phone.dive = { sessionId: 'b', skills: ['dive-dialogue'] }
  assert.equal(read('a'), '')
  assert.match(read('b'), /Interpret follow-ups/)
  phone.dive = structuredClone(live)
  assert.equal(read('a'), original)
  assert.deepEqual(loaded, [...live.skills, 'dive-dialogue'])
  phone.dive = {}
  preset({ sessionId: 'a', preset: 'read-only' })
  phone.dive = structuredClone(live)
  assert.doesNotMatch(read('a'), /hand_to_user|Act only on request/)
  tools.splice(2)
  assert.doesNotMatch(read('a'), /screen_mark|screen_wait|hand_to_user/)
  phone.dive = { sessionId: 'a', skills: ['dive-dialogue'] }
  assert.doesNotMatch(read('a'), /screen_read|Act only on request/)
  phone.dive = {}
  assert.equal(read('a'), '')
})

test('profile budget, scope changes, disable and isolation', () => {
  let render, theme
  const sp = { variable() {}, section() {}, context(item) {
    if (item.name === 'android:memory') render = item.text
    if (item.name === 'android:theme') theme = item.text
  } }
  const budgets = []
  const { ctx, listeners } = fakeContext({ systemPrompt: sp, androidWorkspace: {
    progressSummary(_agent, root, left) {
      assert.equal(root, '/project')
      budgets.push(left)
      return '待办：验证'
    },
  } })
  ctx.tools.register = () => {}
  ctx.inject = (names, cb) => { if (names.includes('systemPrompt')) cb(ctx) }
  apply(ctx, { ledgerPath: join(mkdtempSync(join(tmpdir(), 'memory-test-')), 'budget.json') })
  const update = listeners.get('sdk-extensions/resolve')[0]('android/session/memory')
  const read = id => render({ agent: { session: { id } } })
  assert.equal(listeners.get('sdk-extensions/resolve')[0]('android/memory/review'), undefined)
  const prefix = '🌱'.repeat(994)
  update({sessionId:'a', readable:true, project:true, projectRoot:'/project', notes:[prefix]})
  assert.ok(read('a').includes(JSON.stringify([prefix + '\n待办：验证'])))
  update({sessionId:'a', readable:true, project:true, projectRoot:'/project', notes:[prefix + '字']})
  assert.doesNotMatch(read('a'), /待办：验证/)
  update({sessionId:'a', readable:true, project:false, projectRoot:'/project', notes:['全局']})
  assert.doesNotMatch(read('a'), /待办：验证/)
  assert.deepEqual(budgets, [5, 4])
  const notes = ['🌱'.repeat(1000)]
  update({sessionId:'a', readable:true, writable:true, project:true, notes})
  assert.ok(read('a').includes(JSON.stringify(notes)))
  assert.match(read('a'), /explicit user authorization.*memory_search.*memory_update.*stable keys/)
  assert.doesNotMatch(read('a'), /surface|temporary layer/)
  assert.equal(read('b'), '')
  assert.equal(render({agent:{session:{id:'a',header:{parentSession:'p'}}}}), '')
  update({sessionId:'a', readable:true, writable:false, project:false, notes:[]})
  assert.match(read('a'), /Global.*memory_search/)
  assert.doesNotMatch(read('a'), /🌱|memory_update/)
  assert.throws(() => update({sessionId:'a', readable:true, project:false, notes:['记'.repeat(1001)]}))
  assert.equal(read('a'), '')
  update({sessionId:'a', readable:true, project:false, notes:['old']})
  update({sessionId:'a', readable:false, writable:true, notes:['stale'], theme:{layout:'reading'}})
  assert.equal(read('a'), '')
  const appearance = id => theme({agent:{session:{id}}})
  assert.match(appearance('a'), /"layout":"reading"/)
  assert.equal(appearance('b'), '')
  update({sessionId:'a', readable:false})
  assert.equal(appearance('a'), '')
})

test('ordinary screen work and learning skip only the default device prompt', async () => {
  const requests = []
  const agent = { session: { id: 'dive', header: {} } }
  const { ctx, listeners } = fakeContext({
    androidBridge: { descriptorOf: name => ({ name, risk: name === 'app_note' ? 'dangerous' : 'write' }) },
    approval: { request: async r => { requests.push(r); return 'rejected' } },
  })
  apply(ctx)
  const preset = listeners.get('sdk-extensions/resolve')[0]('android/session/permission')
  const pre = listeners.get('tools/pre-execute')[0]
  const run = async (name, args, decision = { kind: 'ask', androidDeviceDefault: true }) =>
    (await pre({ name, arguments: args, agent, callId: name }, async () => decision)).kind
  const note = action => ({ action, app: 'test.chat' })
  const ordinary = [
    ['app_launch', { package: 'test.chat', screen: 'main' }],
    ['screen_tap', { node: 'e3' }], ['screen_tap', { text: '设置', screen: 'main' }],
    ['screen_tap', { frameId: 'f1', x: 100, y: 200 }], ['screen_type', { text: '在路上了' }],
    ['screen_scroll', { screen: 'main', direction: 'up' }], ['screen_key', { key: 'back', screen: 'main' }],
    ['screen_swipe', { x1: 100, y1: 300, x2: 100, y2: 80 }],
    ...['list', 'add', 'correct'].map(action => ['app_note', note(action)]),
  ]
  const review = [
    ['screen_tap', { kind: 'long', node: 'e1' }], ['screen_tap', { routeId: 'r2' }],
    ['screen_tap', { x: 2, y: 1 }], ['screen_type', { submit: true, text: '搜索' }],
    ['screen_swipe', { x1: 30, y1: 30, x2: 30, y2: 30 }], ['app_send_intent', { action: 'SEND' }],
    ['app_note', { action: 'add', app: 'sugardot:host' }],
    ...['update', 'restore', 'disable', 'delete'].map(action => ['app_note', note(action)]),
  ]
  preset({ sessionId: 'dive', preset: 'workspace-write' })
  for (const [name, args] of ordinary) assert.equal(await run(name, args), 'allow', name)
  assert.equal(await run('app_note', note('add'), { kind: 'deny' }), 'deny')
  assert.equal(requests.length, 0)
  for (const [name, args] of review) assert.equal(await run(name, args), 'deny', name)
  assert.equal(await run('app_note', note('add'), { kind: 'ask' }), 'deny')
  assert.equal(requests.length, review.length + 1)
  preset({ sessionId: 'dive', preset: 'danger-full-access' })
  assert.equal(await run('app_note', note('correct')), 'allow')
  assert.equal(await run('app_note', note('delete')), 'deny')
  assert.match(requests.at(-1).reason, /extension-confirm\/v1\napp_note:/)
  preset({ sessionId: 'dive', preset: 'read-only' })
  for (const [name, args] of ordinary) assert.equal(await run(name, args), 'deny', name)
  assert.equal(requests.length, review.length + 2)
  agent.session.id = 'auto_dive'
  assert.equal(await run('app_note', note('add')), 'deny')
  assert.equal(await run('screen_tap', { node: 'e3' }), 'deny')
})

test('device navigation skips Ask and browser and computer actions use their native review', async () => {
  const requests = []
  const agent = { session: { id: 'personal', header: {} } }
  const { ctx, listeners } = fakeContext({
    androidBridge: { descriptorOf: name => ({ name, risk: 'write' }) },
    approval: { request: async r => { requests.push(r); return 'rejected' } },
  })
  apply(ctx)
  const preset = listeners.get('sdk-extensions/resolve')[0]('android/session/permission')
  const mode = { sessionId: 'personal', preset: 'workspace-write' }
  assert.deepEqual(preset(mode), mode)
  const pre = listeners.get('tools/pre-execute')[0]
  const run = (name, args, marker = true) => pre({ name, arguments: args, agent, callId: name },
    async () => ({ kind: 'ask', androidDeviceDefault: marker }))
  for (const [name, args] of [
    ['app_launch', { package: 'test.chat' }], ['screen_scroll', { direction: 'up' }],
    ['screen_key', { key: 'home' }], ['screen_key', { key: 'back', screen: 'agent' }],
    ['browser_act', { action: 'click' }], ['lan_fetch',{ path:'demo.pdf' }], ['peer_send',{ op:'task' }],
    ['lan_run',{ request:'job1', kind:'zip', paths:['test.txt'] }], ['lan_cancel',{ request:'job1' }],
  ]) assert.equal((await run(name, args)).kind, 'allow')
  assert.equal(requests.length, 0)
  assert.equal((await run('screen_key', { key: 'back' }, false)).kind, 'deny')
  assert.equal((await run('screen_key', { key: 'back', screen: 'user' })).kind, 'deny')
  assert.equal((await run('screen_key', { key: 'enter' })).kind, 'deny')
  assert.equal((await run('app_launch', { package: 'test.chat', activity: 'X' })).kind, 'deny')
  assert.equal(requests.length, 4)
  preset({ ...mode, preset: 'read-only' })
  assert.equal((await run('screen_scroll', { direction: 'up' })).kind, 'deny')
  assert.equal((await run('browser_act', { action: 'click' })).kind, 'deny')
  assert.equal((await run('lan_fetch', { path:'demo.pdf' })).kind, 'deny')
  assert.equal((await run('lan_run', { request:'job1' })).kind, 'deny')
  assert.equal((await run('lan_cancel', { request:'job1' })).kind, 'deny')
  assert.equal((await run('peer_send', { op:'task' })).kind, 'deny')
  assert.equal(requests.length, 4)
})
