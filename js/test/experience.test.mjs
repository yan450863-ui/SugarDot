// node --test js/test/experience.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { parseNotes, reflectionPrompt, setupExperience, traced } from '../packages/plugin-guard/experience.js'

const text = t => ({ isError: false, content: [{ type: 'text', text: t }] })

test('only phone interactions register a turn', () => {
  assert.ok(traced('screen_tap') && traced('app_launch') && traced('hand_to_user'))
  assert.ok(!traced('bash') && !traced('sms_read') && !traced('app_note') && !traced('app_guide') && !traced('screen_find'))
})

test('reflection answers are parsed defensively', () => {
  assert.deepEqual(parseNotes('```json\n{"notes":[{"kind":"trap","text":"首页「+」是发布，不是添加好友"},{"kind":"route","text":"设置在「我」页右上角"},{"text":"x"}]}\n```'),
    [{ kind: 'trap', text: '首页「+」是发布，不是添加好友' }])
  assert.deepEqual(parseNotes('{"notes":[]}'), [])
  assert.deepEqual(parseNotes('nothing to remember'), [])
  assert.deepEqual(parseNotes(JSON.stringify({ notes: [{ text: '步骤'.repeat(150) }] })), [{ kind: 'fact', text: '步骤'.repeat(150) }])
  assert.deepEqual(parseNotes('{"notes": [oops'), [])
  assert.equal(parseNotes(JSON.stringify({ notes: Array.from({ length: 5 }, (_, i) => ({ kind: 'fact', text: `第${i}条界面经验` })) })).length, 1)
  assert.deepEqual(parseNotes(JSON.stringify({ notes: [{ text: '字'.repeat(60) }] })), [{ kind: 'fact', text: '字'.repeat(60) }])
  const p = reflectionPrompt({ label: '淘宝', pkg: 'com.taobao.taobao', trace: 'app_launch(com.taobao.taobao) → Launched' })
  assert.ok(p.system.includes('淘宝 (com.taobao.taobao)') && p.system.includes('Never include personal data') && p.system.includes('"notes"'))
  assert.ok(p.text.endsWith('Launched'))
})

function harness({ reflect = true, trace = "Verified navigation with scrolling: 我的 → 设置", reflectionId = "attempt-1", answer = '{"notes":[{"kind":"entry","text":"退款在订单详情底部"}]}', finish = { kind: 'stop' } } = {}) {
  const handlers = new Map()
  const sent = []
  const metered = []
  const ctx = {
    on: (name, fn) => handlers.set(name, fn),
    get: name => name === 'llm' ? {
      prepareCall: async config => ({
        config,
        async * stream(options) {
          sent.push({ llm: options })
          yield { type: 'text-delta', index: 0, text: answer }
          yield { type: 'usage', usage: { inputTokens: 100, outputTokens: 20 } }
          yield { type: 'finish', reason: finish }
        },
      }),
    } : undefined,
  }
  const bridge = {
    request: async (method, params) => { sent.push({ method, params }); return { reflect, package: 'com.shop', label: '商城', trace, reflectionId } },
    notify: (method, params) => sent.push({ method, params }),
  }
  setupExperience(ctx, { bridge: () => bridge, rootOf: agent => agent.root, meter: (...a) => metered.push(a) })
  const session = { id: 's1', header: {}, requestHeader: () => ({ config: { provider: 'deepseek', model: 'deepseek-flash' } }) }
  const call = (name, args, result) => handlers.get('tools/result')({ name, arguments: args, agent: { root: 's1' } }, result)
  const end = async kind => { handlers.get('session/event')(session, { type: 'turn/end', data: { turn: 1, reason: { kind } } }); await new Promise(r => setTimeout(r, 10)) }
  return { call, end, sent, metered }
}

test('a completed turn in an app is reported, reflected on and its notes sent', async () => {
  const h = harness()
  h.call('app_launch', { package: 'com.shop' }, text('Launched 商城 on the agent screen: ok'))
  h.call('screen_tap', { text: '我的' }, text('Tapped [我的]\nEffect: page changed.'))
  h.call('bash', { command: 'ls' }, text('a b'))
  h.call('screen_tap', { text: '私人姓名' }, text('Tapped [私人姓名]'))
  h.call('screen_type', { text: '输入内容' }, text('草稿'))
  h.call('screen_read', {}, text('其他应用的正文'))
  await h.end('completed')
  assert.deepEqual(h.sent[0], { method: 'experience/turn', params: { sessionId: 's1', ok: true } })
  const prompt = h.sent[1].llm.messages[0].content[0].text
  assert.ok(prompt.includes('我的 → 设置') && !/bash|私人姓名|输入内容|草稿|其他应用的正文/.test(prompt))
  assert.equal(h.sent[1].llm.tools, undefined)
  assert.deepEqual(h.sent[2], { method: 'experience/notes', params: { sessionId: 's1', package: 'com.shop', reflectionId: 'attempt-1', notes: [{ kind: 'entry', text: '退款在订单详情底部' }] } })
  assert.deepEqual(h.metered, [['s1', { inputTokens: 100, outputTokens: 20 }, 'deepseek-flash']])
})

test('aborted turns, turns without app steps and declined reflection send no notes', async () => {
  const aborted = harness()
  aborted.call('screen_tap', { text: '我的' }, text('Tapped [我的]'))
  await aborted.end('aborted')
  assert.deepEqual(aborted.sent.map(s => s.method), ['experience/turn'])
  assert.equal(aborted.sent[0].params.ok, false)

  const idle = harness()
  idle.call('bash', { command: 'ls' }, text('a'))
  await idle.end('completed')
  assert.equal(idle.sent.length, 0)

  const off = harness({ reflect: false })
  off.call('screen_tap', { text: '我的' }, text('Tapped [我的]'))
  await off.end('completed')
  assert.deepEqual(off.sent.map(s => s.method), ['experience/turn'])

  const failed = harness({ finish: { kind: 'error' } })
  failed.call('screen_tap', { text: '我的' }, text('Tapped [我的]'))
  await failed.end('completed')
  assert.ok(!failed.sent.some(s => s.method === 'experience/notes'))
})

test('no second model request without verified steps and an attempt id', async () => {
  for (const data of [{ trace: '' }, { trace: 'x'.repeat(301) }, { reflectionId: '' }]) {
    const h = harness(data)
    h.call('screen_read', {}, text('private'))
    await h.end('completed')
    assert.deepEqual(h.sent.map(s => s.method), ['experience/turn'])
  }
})


test('command hints use the active tools and send only the command head', async () => {
  const handlers = new Map(), sent = []
  const agent = { session: { id: 's' } }
  const ctx = {
    on: (name, fn) => handlers.set(name, fn),
    tools: { get: (name, owner) => owner === agent && name === 'app_guide' ? { name } : undefined },
    get: key => key === 'androidToolScope' ? { deferred: (name, owner) => owner === agent && name === 'app_note' } : undefined,
  }
  const bridge = { request: async (method, params) => { sent.push({ method, params }); return { hint: 'remembered' } } }
  setupExperience(ctx, { bridge: () => bridge, rootOf: a => a.session.id })
  const post = handlers.get('tools/post-execute')
  const exec = { name: 'linux_exec', agent, arguments: { command: '  git log -- private.txt' } }
  const answer = text('original')
  const accept = async () => ({ kind: 'accept' })
  const decision = await post(exec, answer, accept)
  assert.deepEqual(sent, [{ method: 'experience/command', params: {
    sessionId: 's', via: 'linux_exec', program: 'git', subcommand: 'log', guide: true, note: true,
  } }])
  assert.deepEqual(decision.content.map(c => c.text), ['original', 'remembered'])
  assert.deepEqual(answer, text('original'))
  for (const change of [{ name: 'app_note' }, { agent: {} }, { arguments: {} }, { signal: { aborted: true } }]) {
    assert.deepEqual(await post({ ...exec, ...change }, answer, accept), await accept())
  }
  assert.deepEqual(await post(exec, { isError: true }, accept), await accept())
  assert.deepEqual(await post(exec, answer, async () => ({ kind: 'block' })), { kind: 'block' })
  assert.equal(sent.length, 1)
  await post({ ...exec, arguments: { command: 'echo private' } }, answer, accept)
  assert.equal(sent.at(-1).params.subcommand, '')
  bridge.request = async () => { throw Error('offline') }
  assert.deepEqual(await post(exec, answer, accept), await accept())
})
