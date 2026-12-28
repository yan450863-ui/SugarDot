import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { delegationCapacity, delegationPrompt, setDelegation } from '../packages/plugin-guard/delegation.js'
import { setupSessionModel, METHOD } from '../packages/plugin-guard/session-model.js'

const defaults = { subagentMode: 'off', subagentLimit: 3 }
test('initial policy is on request, not a tool ban; keep stricter upstream capacity', () => {
  assert.match(delegationPrompt(), /user explicitly requests/)
  assert.equal(delegationCapacity(8), 3)
  assert.equal(delegationCapacity(2), 2)
  assert.match(delegationPrompt(), /At most 3/)
})

test('prompt setup, live edits and model overrides share policy without resetting it', async t => {
  t.after(() => setDelegation(defaults))
  let resolve
  setupSessionModel({ on(event, listener) { if (event === 'sdk-extensions/resolve') resolve = listener },
    get(key) { if (key === 'llm') return { resolveCallConfig: async () => {} } } })
  await resolve(METHOD)({ sessionId:'one', provider:'vendor', model:'demo', subagentMode:'smart', subagentLimit:5 })
  assert.equal(delegationCapacity(8), 5)
  assert.match(delegationPrompt(), /proactively delegate/)
  assert.match(delegationPrompt({ unattended:true }), /Automatic delegation OFF/)
  assert.match(delegationPrompt({ child:true }), /Do not delegate further/)
  assert.doesNotMatch(delegationPrompt({ plan:true }), /proactively/)
  resolve('android/session/subagent')({sessionId:'one',subagentModel:'@follow'})
  assert.equal(delegationCapacity(8), 5)
  assert.deepEqual(resolve('android/subagent/policy')(defaults), defaults)
  assert.equal(delegationCapacity(8), 3)
  assert.match(delegationPrompt(), /user explicitly requests/)
})

test('invalid updates are rejected atomically', () => {
  for (const subagentLimit of [0,9,1.5,'3',undefined]) assert.throws(() => setDelegation({subagentMode:'smart',subagentLimit}),TypeError)
  assert.throws(() => setDelegation({subagentMode:'auto',subagentLimit:1}),TypeError)
  assert.equal(delegationCapacity(8), 3)
  assert.match(delegationPrompt(), /delegation OFF/)
})

test('engine package exports the exact same limiter used at dsh reservation', () => {
  const read = path => readFileSync(new URL(path,import.meta.url),'utf8')
  const manifest = JSON.parse(read('../packages/plugin-guard/package.json'))
  assert.ok(manifest.files.includes('delegation.js'))
  assert.equal(manifest.exports['./delegation'],'./delegation.js')
  const patch = read('../patches/44-subagent-capacity.patch')
  assert.match(patch, /@dsh-android\/plugin-guard\/delegation/)
  assert.match(patch, /rootPool\(inputs.root\).reserve\(delegationCapacity\(this.maxActiveSubagents\(\)\)\)/)
})
