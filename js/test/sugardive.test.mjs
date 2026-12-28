import test from 'node:test'
import assert from 'node:assert/strict'
import { launchPreviewAllowed } from '../packages/plugin-device/index.js'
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
