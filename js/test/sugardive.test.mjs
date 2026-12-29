import test from 'node:test'
import assert from 'node:assert/strict'
import { deviceFailure, launchPreviewAllowed } from '../packages/plugin-device/index.js'
import { screenSection } from '../packages/prompts/phone.js'

const agent = {}
const ctx = { tools: { get: (name, a) => a === agent && name === 'screen_read' ? { name } : undefined } }
const requested = { readScreen: true }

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

test('Android chat failures retain one message and distinct evidence', () => {
  const message = '标题不可读，请展开聊天窗口。尚未点击。'
  const content = [message, '  ' + message, '窗口已切换', '窗口已切换'].map(text => ({ type: 'text', text }))
  for (const code of ['chat_title_unreadable', 'chat_recipient_mismatch', 'chat_draft_mismatch', 'chat_app_mismatch', 'chat_button_unavailable', 'chat_input_unavailable']) {
    const error = deviceFailure({ error: { code, message }, content })
    assert.equal(error.code, code)
    assert.deepEqual(error.message.split('\n').slice(0, -1), ['[' + code + '] ' + message, '窗口已切换'])
    assert.match(error.message, /re-read the app, chat title, exact draft and native Send button/)
  }
})

test('external text cannot turn a refusal or unknown result into a correctable check', () => {
  for (const [code, expected] of [['chat_request_unclear', /ask the user/], ['chat_sensitive', /Do not retry/], ['chat_protected', /Do not retry/], ['permission_missing', /Android permission/], ['failed', /read-only verification and never resend/], ['chat_unknown', /chat_unknown/]]) {
    const error = deviceFailure({ error: { code, message: 'chat_draft_mismatch 尚未点击' } })
    assert.match(error.message, expected)
    assert.doesNotMatch(error.message, /Correct only/)
  }
})

test('screen guidance separates pre-click correction from uncertain delivery', () => {
  const prompt = screenSection([{ name: 'screen_read', group: 'screen' }])
  assert.match(prompt, /pre-click.*Re-read.*one authorized tap.*Never bypass/)
  assert.match(prompt, /timeout or uncertain result.*read-only verification.*Never resend/)
  assert.doesNotMatch(prompt, /uncertain submission before trying again/)
})
