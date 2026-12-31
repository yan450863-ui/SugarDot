import test from 'node:test'
import assert from 'node:assert/strict'
import { CONTINUE_LIMIT, CONTINUE_SOURCE, OUTCOME_TYPE, assessStop, nudgeText, setupContinuation } from '../packages/plugin-guard/continuation.js'

const start = { type: 'turn/start', data: { turn: 1 } }
const user = text => ({ type: 'user/message', data: { source: { kind: 'user' }, content: [{ type: 'text', text }] } })
const goal = user('/goal 验证两个报告均已生成')
const say = (text, kind = 'stop') => ({ type: 'assistant/message', data: {
  message: { content: [{ type: 'text', text }] }, stream: [{ type: 'finish', reason: { kind } }],
} })
const more = say('已验证第一份，接下来检查第二份。')
const call = (callId, name = 'read') => ({ type: 'tool/call', data: { callId, name, arguments: '{}' } })
const result = (callId, text, isError = false) => ({ type: 'tool/result', surfaceOp: 'append', data: {
  message: { source: { kind: 'tool', callId }, content: [{ type: 'text', text }], isError },
} })
const progress = [call('a'), result('a', 'report A')]
const nudge = { type: 'user/message', data: { source: { kind: CONTINUE_SOURCE } } }

test('ordinary turns, plans and historical items never trigger a nudge', () => {
  for (const text of ['查报告', '/plan 查报告', '[DSH] continue']) {
    assert.deepEqual(assessStop([start, user(text), { type: 'todo/write', data: { todos: [{ status: 'pending' }] } }, ...progress, more]),
      { continue: false, reason: 'done', nudges: 0 })
  }
})

test('a goal needs new successful evidence and an explicit unfinished step', () => {
  const assess = (...events) => assessStop([start, goal, ...events, more])
  assert.equal(assess(...progress).continue, true)
  assert.equal(assessStop([start, goal, ...progress, say('两份报告已核验。')]).reason, 'done')
  for (const events of [[], [call('a')], [result('a', 'orphan')], [call('a'), { ...result('a', 'summary'), surfaceOp: 'replace' }],
    [call('a', 'load_tools'), result('a', 'loaded')], [...progress, more, nudge],
    [...progress, more, nudge, call('b'), result('b', 'report A')]]) assert.equal(assess(...events).reason, 'pending_work')
  assert.equal(assess(...progress, more, nudge, call('b'), result('b', 'report B')).continue, true)
})

test('questions, approval, steering, errors and output truncation stop goal nudges', () => {
  const prefix = [start, goal, ...progress]
  for (const text of ['请确认要继续。', 'Should I proceed?', '等待审批，下一轮继续。'])
    assert.equal(assessStop([...prefix, say(text)]).reason, 'needs_user')
  for (const events of [[user('停止'), more], [call('b', 'ask_user_question'), result('b', 'answer'), more],
    [call('b'), result('b', 'denied', true), more], [say('I will continue.', 'max-tokens')],
    [say('预算耗尽，下一轮继续。')], [say('权限被拒绝，稍后继续。')]]) assert.equal(assessStop([...prefix, ...events]).continue, false)
})

test('incidental approval mentions do not stop a goal or override a real refusal', () => {
  for (const text of ['无需再次授权，继续测试。','已获得授权，继续测试。','permission.gradle 已修复，继续测试。','No further approval is needed. I will continue.']) {
    const assess = (...events) => assessStop([start,goal,...progress,...events,say(text)]).continue
    assert.equal(assess(),true)
    assert.equal(assess(user('取消授权')),false)
    assert.equal(assess(call('b'),result('b','denied',true)),false)
  }
  assert.equal(assessStop([start,goal,...progress,say('无需再次授权，但仍在等待审批，继续测试。')]).reason,'needs_user')
})

test('the cap applies even when every result is new', () => {
  const events = [start, goal, ...progress, more]
  for (let i = 0; i < CONTINUE_LIMIT; i++) {
    const verdict = assessStop(events)
    assert.equal(verdict.continue, true)
    assert.match(nudgeText(verdict), /acceptance criteria/)
    events.push(nudge, call(String(i)), result(String(i), 'new ' + i), more)
  }
  assert.deepEqual(assessStop(events), { continue: false, reason: 'continue_limit', nudges: CONTINUE_LIMIT })
})

test('turn-stopping injects the nudge into the root agent or records the outcome; subagents are left alone', async () => {
  const handlers = new Map()
  const ctx = { on: (name, fn) => handlers.set(name, fn) }
  const records = []
  setupContinuation(ctx, { appendRecord: (session, type, data) => records.push({ id: session.id, type, data }), createMessage: async m => m })
  const stopping = handlers.get('agent/turn-stopping')
  const agent = (id, events, header = {}) => {
    const injected = []
    return { injected, session: { id, header, snapshotEvents: () => [{ type: 'turn/end', data: { turn: 0 } }, { type: 'turn/start', data: { turn: 3 } }, ...events] }, inject: m => injected.push(m) }
  }
  const working = agent('s1', [goal, ...progress, more])
  await stopping({ agent: working, turn: 3, signal: new AbortController().signal })
  assert.equal(working.injected.length, 1)
  assert.equal(working.injected[0].source.kind, CONTINUE_SOURCE)
  assert.equal(working.injected[0].source.form, 'notice')
  assert.equal(records.length, 0)

  const done = agent('s2', [goal, ...progress, say('完成')])
  await stopping({ agent: done, turn: 3, signal: new AbortController().signal })
  assert.deepEqual(records, [{ id: 's2', type: OUTCOME_TYPE, data: { turn: 3, reason: 'done', nudges: 0 } }])

  const child = agent('s3', [goal, ...progress, more], { parentSession: 's1' })
  await stopping({ agent: child, turn: 3, signal: new AbortController().signal })
  await stopping({ agent: agent('auto_1', [goal, ...progress, more]), turn: 3 })
  assert.equal(records.pop().data.reason, 'done')
  const aborted = new AbortController(); aborted.abort()
  await stopping({ agent: working, turn: 3, signal: aborted.signal })
  assert.equal(child.injected.length + working.injected.length, 1)
  assert.equal(records.length, 1)
})
