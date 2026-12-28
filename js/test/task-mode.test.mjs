import test from 'node:test'
import assert from 'node:assert/strict'
import { apply } from '../packages/plugin-guard/index.js'
import { assessStop } from '../packages/plugin-guard/continuation.js'
import { activeTaskMode, selectedTaskMode, taskModePrompt } from '../packages/plugin-guard/task-mode.js'

const start = { type: 'turn/start', data: { turn: 1 } }
const end = { type: 'turn/end', data: { turn: 1 } }
const message = (text, kind = 'user') => ({ type: 'user/message', data: { source: { kind }, content: [{ type: 'text', text }] } })
const reply = text => ({ type: 'assistant/message', data: { message: { content: [{ type: 'text', text }] } } })
const pending = { type: 'todo/write', data: { todos: [{ content: 'verify', status: 'pending' }] } }

test('modes latch to the first explicit human command and expire on turn/end', () => {
  const session = (events, id = 's1') => ({ id, snapshotEvents: () => events })
  assert.equal(activeTaskMode(session([start, message('/plan\n审查这段逻辑'), message('直接改代码')])), 'plan')
  assert.equal(activeTaskMode(session([start, message('/goal 审查这段逻辑')])), 'goal')
  assert.equal(activeTaskMode(session([start, message('/plan inspect'), end, start, message('implement')])), 'standard')
  assert.equal(activeTaskMode(session([start, message('/plan inspect')], 'auto_1')), 'standard')
  assert.equal(activeTaskMode(session([start, message('/plan inspect'), end, start, message('[DSH] continue')])), 'plan')
  assert.equal(activeTaskMode(session([start, message('/goal inspect'), end, start, message('[DSH] continue')])), 'goal')
  assert.equal(selectedTaskMode([{ ...message('/plan inspect'), surfaceOp: 'replace' }]), 'standard')
  assert.equal(selectedTaskMode([message('/plan inspect', 'android-continue')]), 'standard')
  assert.equal(selectedTaskMode([message('tell me what /goal means')]), 'standard')
  assert.equal(selectedTaskMode([message('/plan')]), 'standard')
  assert.match(taskModePrompt('goal'), /usual approvals|Do not change permissions/)
})

test('plans never execute and legacy records cannot drive goal continuation', () => {
  assert.deepEqual(assessStop([start, message('/plan inspect'), pending, reply('I will continue in the next round.')]),
    { continue: false, reason: 'done', nudges: 0 })
  assert.equal(assessStop([start, message('/goal verify that'), reply('I will continue.')]).reason, 'pending_work')
  assert.equal(assessStop([start, message('/goal verify that'), reply('Should I proceed?')]).reason, 'needs_user')
  assert.equal(assessStop([start, message('/goal verify that'), pending, reply('One item remains.')]).continue, false)
  assert.match(taskModePrompt('goal'), /acceptance criteria/)
  assert.doesNotMatch(taskModePrompt('goal') + taskModePrompt('plan'), /todo|checklist/i)
})

test('planning restriction is enforced at pre-execute and hard backstop, independent of preset', async () => {
  let events = [start, message('/plan improve this')]
  const root = { session: { id: 'root', snapshotEvents: () => events } }
  const sub = { session: { id: 'sub', header: { parentSession: 'root' } } }
  const handlers = new Map(), guards = []
  const services = { agents: { list: () => [root, sub] } }
  const ctx = {
    on: (name, fn) => { handlers.set(name, [...handlers.get(name) ?? [], fn]) }, get: name => services[name], inject() {}, effect() {},
    tools: { guard: fn => guards.push(fn) },
  }
  apply(ctx)
  handlers.get('sdk-extensions/resolve')[0]('android/session/permission')({ sessionId: 'root', preset: 'danger-full-access' })
  const pre = handlers.get('tools/pre-execute')[0]
  const allow = async () => ({ kind: 'allow' })
  for (const name of ['todo_write', 'bash', 'rule_create', 'send_sms', 'screen_tap', 'spawn_agent', 'write', 'mcp__x__custom']) {
    assert.match((await pre({ name, agent: root }, allow)).reason, /Plan mode is read-only/)
    assert.match(guards[0]({ name, agent: sub }), /Plan mode is read-only/)
  }
  assert.equal((await pre({ name: 'read', agent: root }, allow)).kind, 'allow')
  assert.equal((await pre({ name: 'read', agent: root }, async () => ({ kind: 'deny' }))).kind, 'deny')
  events = [start, message('/goal improve this')]
  assert.equal(guards[0]({ name: 'bash', arguments: { command: 'reboot' }, agent: root }).includes('HARDLINE_BLOCKED'), true)
})
