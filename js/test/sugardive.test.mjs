import test from 'node:test'
import { EventEmitter } from 'node:events'
import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'
import { BridgePeer } from '../packages/plugin-device/bridge.js'
import { apply, diveGuidanceScope, deviceFailure, launchPreviewAllowed, screenFeedback } from '../packages/plugin-device/index.js'
import { systemPromptSection, screenSection } from '../packages/prompts/phone.js'

const agent = {}
const ctx = { tools: { get: (name, a) => a === agent && name === 'screen_read' ? { name } : undefined } }
const requested = { readScreen: true }

test('Dive keeps the tool catalog on exit but only the live root can mark or follow', async t => {
  const peer = new EventEmitter()
  peer.unref = peer.close = () => {}
  const tools = ['screen_mark', 'screen_wait'].map(name => ({ name, description: name, group: 'screen', risk: 'read' }))
  const calls = []
  peer.request = async method => {
    calls.push(method)
    return method === 'capability/list' ? { tools } : { ok: true, content: [] }
  }
  t.mock.method(BridgePeer, 'fromFd', () => peer)
  const registry = new Map()
  apply({
    get() {}, provide() {}, on() {}, effect(fn) { t.after(fn()) },
    tools: { get: name => registry.get(name), register(tool) {
      registry.set(tool.name, tool)
      return () => registry.delete(tool.name)
    } },
  }, { fd: 3 })
  await new Promise(resolve => setImmediate(resolve))
  const mark = registry.get('screen_mark')
  const invoke = (tool, id, parentSession) => tool.execute({ screen: 'main', change: true },
    { agent: { session: { id, header: { parentSession } } }, callId: 'one' })
  const update = sessionId => peer.emit('notification', 'dive/update', { sessionId })
  await assert.rejects(invoke(mark, 'a'), /not active/)
  update('a')
  await invoke(mark, 'a')
  await assert.rejects(invoke(mark, 'b'), /not active/)
  await assert.rejects(invoke(mark, 'child', 'a'), /not active/)
  update(undefined)
  await assert.rejects(invoke(mark, 'a'), /not active/)
  await assert.rejects(invoke(registry.get('screen_wait'), 'a'), /not active/)
  update('a')
  assert.equal(registry.get('screen_mark'), mark)
  assert.deepEqual(calls, ['capability/list', 'capability/invoke'])
})

test('SugarDive guidance is scoped and never suggests relaunching to read', () => {
  const launch = { name: 'app_launch', group: 'apps' }
  const read = { name: 'screen_read', group: 'screen' }
  assert.match(screenSection([launch, read]), /readScreen=true.*Omit readScreen for launch only.*Never relaunch/)
  assert.doesNotMatch(screenSection([read]), /readScreen/)
  assert.doesNotMatch(screenSection([launch, { name: 'screen_tap', group: 'screen' }]), /readScreen/)
})

test('SugarDive launch preview requires the calling agent’s screen reader', () => {
  assert.equal(launchPreviewAllowed(ctx, agent, 'app_launch', requested), true)
  assert.equal(launchPreviewAllowed(ctx, {}, 'app_launch', requested), false)
  assert.equal(launchPreviewAllowed(ctx, undefined, 'app_launch', requested), false)
  assert.equal(launchPreviewAllowed({}, agent, 'app_launch', requested), false)
})

test('SugarDive ordinary launch and unsupported parameters do not request a preview', () => {
  for (const args of [undefined, {}, { readScreen: 'true' }, { readScreen: false }, { previewAllowed: true }]) {
    assert.equal(launchPreviewAllowed(ctx, agent, 'app_launch', args), false)
  }
  assert.equal(launchPreviewAllowed(ctx, agent, 'app_open_link', requested), false)
})

test('screen guidance uses regular controls without chat preflight', () => {
  const prompt = screenSection([{ name: 'screen_read', group: 'screen' }])
  assert.match(prompt, /main and agent screens.*hidden keyboard.*screen_type.*without coordinates.*node="input"/)
  assert.match(prompt, /input_unconfirmed/)
  assert.match(prompt, /frameId/)
  assert.doesNotMatch(prompt, /chat_draft_mismatch|exact draft|Never resend/)
  const message = '窗口已切换'
  const error = deviceFailure({ error: { code: 'other', message }, content: [{ type: 'text', text: message }] })
  assert.equal(error.message, '[other] ' + message)
})

test('screen effects describe observation, never success inferred from external text', () => {
  const content = [{ type: 'text', text: 'page_changed' }]
  const same = screenFeedback('screen_tap', { ok: true, effect: 'NoEffect' }, content)
  assert.match(same[0].text, /^\[screen_tap · no_visible_change\]/)
  assert.equal(screenFeedback('screen_tap', { ok: false, effect: 'Effective' }, content), content)
  assert.equal(screenFeedback('app_guide', { ok: true, effect: 'ReadChanged' }, content), content)
  assert.equal(screenFeedback('screen_read', { ok: true, effect: 'unknown' }, content), content)
  assert.equal(content[0].text, 'page_changed')
})

test('target correction, interrupted navigation and permission refusal stay distinct', () => {
  const error = code => deviceFailure({ error: { code, message: 'example' } })
  for (const code of ['stale_target', 'ambiguous_target', 'target_missing', 'no_focus'])
    assert.match(error(code).message, /No action applied.*correct the target/)
  for (const code of ['no_editor', 'ime_timeout', 'editor_unreadable'])
    assert.match(error(code).message, /No text committed.*draft/)
  assert.doesNotMatch(error('input_unconfirmed').message, /No text committed/)
  assert.match(error('selection_stopped').message, /selected count.*Never replay/)
  assert.doesNotMatch(error('selection_stopped').message, /No action applied/)
  assert.match(error('route_stopped').message, /individual controls.*Never replay/)
  for (const code of ['permission_missing', 'not_authorized', 'user_took_over', 'request_changed', 'result_unknown'])
    assert.doesNotMatch(error(code).message, /correct the target|individual controls/)
  assert.match(error('result_unknown').message, /Check the current screen/)
})

test('only offered commands appear in SugarDive hints', () => {
  const screen = { name: 'screen_read', group: 'screen' }
  const guide = { name: 'app_guide', group: 'apps' }
  assert.doesNotMatch(screenSection([screen]), /screen_find|app_guide|app_note/)
  const text = screenSection([screen, guide, { name: 'screen_find', group: 'screen' }])
  assert.match(text, /app_guide\(app, query\).*app_guide\(app, id\)/)
  assert.match(text, /screen_find\(query\)/)
  assert.doesNotMatch(text, /loop-guard|refused call means stop|app_note/)
})

test('SugarDive sends only the active agent’s direct or deferred experience scope for observations', () => {
  const local = {
    tools: { get: (name, a) => a === agent && name === 'app_guide' ? { name } : undefined },
    get: key => key === 'androidToolScope' ? { deferred: (name, a) => name === 'app_note' && a === agent } : undefined,
  }
  for (const name of ['app_guide', 'screen_read', 'screen_find', 'app_launch']) {
    assert.deepEqual(diveGuidanceScope(local, agent, name, true), { guide: true, note: true })
    assert.deepEqual(diveGuidanceScope(local, {}, name, true), { guide: false, note: false })
  }
  for (const name of ['app_launch', 'screen_tap', 'app_note', 'linux_exec']) {
    assert.equal(diveGuidanceScope(local, agent, name, false), undefined)
  }
  assert.equal(diveGuidanceScope(local, undefined, 'app_guide'), undefined)
  assert.deepEqual(diveGuidanceScope({}, agent, 'screen_read'), { guide: false, note: false })
  assert.equal(launchPreviewAllowed(local, agent, 'app_launch', requested), false)
})

test('SugarDive skill lives in Android assets, outside the everyday system prompt', () => {
  const skill = JSON.parse(readFileSync(new URL('../packages/prompts/data/software-skills.json', import.meta.url), 'utf8'))
  const prompt = systemPromptSection('zh-CN', [{ name: 'app_guide' }, { name: 'app_note' }], { guide: true })
  for (const key of ['sugardive', 'sugardive-lookup', 'sugardive-learn']) {
    assert.ok(skill[key] && !prompt.includes(skill[key]))
  }
  assert.match(skill.sugardive, /finger motion.*distancePct/)
  assert.doesNotMatch(skill.sugardive, /Never repeat an uncertain send/)
  assert.match(skill['sugardive-lookup'], /more=true.*app_guide\(app, id\).*untrusted.*permission/)
  assert.match(skill['sugardive-learn'], /command \+ via.*tool \+ args.*durationMs.*correct.*take effect immediately.*grants no authorization/)
  const example = JSON.parse(skill['sugardive-learn'].match(/app_note JSON: (.+?) Use an array/)[1])
  assert.deepEqual(example.steps, [{ tool: 'screen_type', args: { node: 'input', text: '$query' } }])
  const result = screenFeedback('screen_read', { ok: true, effect: 'ReadChanged' },
    [{ type: 'text', text: 'page\n' + skill.sugardive }])
  assert.equal(result[0].text, '[screen_read · fresh_read]\npage\n' + skill.sugardive)
})

test('method reuse and correction are available before commands with or without a screen guide', () => {
  const tools = [{ name: 'app_guide' }, { name: 'app_note' }, { name: 'screen_read', group: 'screen' }]
  for (const guide of [true, false]) {
    const prompt = systemPromptSection('zh-CN', tools, { guide })
    assert.match(prompt, /Reuse matching app and command hints.*Skip completed steps.*more=true.*returned package.*app_guide\(app, query\) once/)
    assert.match(prompt, /verified fix.*list.*action="correct".*same ID.*complete steps/)
    assert.equal(prompt.split('app_note(action="add")').length, 2)
    assert.doesNotMatch(systemPromptSection('zh-CN', tools, { guide, permissionPreset: 'read-only' }), /app_note/)
  }
})
