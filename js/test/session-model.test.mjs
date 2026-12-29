// plugin-guard session-model.js (#53): the app's per-conversation model route on a fake context.
//   node --test js/test/session-model.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { METHOD, normalizeSelection, setupSessionModel, priorityBody } from '../packages/plugin-guard/session-model.js'

test('priority follows the confirmed GPT session and route only', async () => {
  const set = harness({ efforts: { 'magpie-core-p/p/gpt-6.3-astra': ['high'], 'magpie-core-p/p/other': [] } }).method(METHOD)
  const route = { provider: 'magpie-core-p', model: 'p/gpt-6.3-astra', sessionId: 'flash-test' }
  const body = JSON.stringify({model:route.model, reasoning:{effort:'high'}})
  const profile = {provider:route.provider,interfaceType:'openai-responses'}
  assert.equal(priorityBody(body,profile,route),body)
  await set({...route,priority:true})
  for (const interfaceType of ['openai-responses','openai-chat-completions']) {
    assert.deepEqual(JSON.parse(priorityBody(body,{...profile,interfaceType},route)),{...JSON.parse(body),service_tier:'priority'})
  }
  for (const change of [{sessionId:'other'},{purpose:'compaction'},{purpose:'session-title'},{model:'p/other'}])
    assert.equal(priorityBody(body,profile,{...route,...change}),body)
  assert.equal(priorityBody(body,{...profile,provider:'backup'},route),body)
  await set({...route,priority:false})
  assert.equal(priorityBody(body,profile,route),body)
  await set({...route,model:'p/other',priority:true})
  const other = JSON.stringify({model:'p/other'})
  assert.equal(priorityBody(other,profile,{...route,model:'p/other'}),other)
})

function harness({ efforts = { 'deepseek-official/deepseek-flash': ['off', 'low', 'high', 'max'], 'kimi/kimi-k3': ['low', 'high', 'max'] } } = {}) {
  const handlers = new Map()
  const live = new Map()
  const installs = []
  const resolved = []
  const ctx = {
    on: (event, fn) => { handlers.set(event, [...handlers.get(event) ?? [], fn]); return () => {} },
    get(name) {
      if (name === 'agents') return { get: id => live.get(id), list: () => [...live.values()] }
      if (name === 'llm') return {
        async resolveCallConfig(config) {
          resolved.push(config)
          const levels = efforts[`${config.provider}/${config.model}`]
          if (levels === undefined) throw new Error(`no adapter registered for provider "${config.provider}"`)
          if (config.reasoningEffort !== undefined && !levels.includes(config.reasoningEffort))
            throw Object.assign(new Error(`does not support reasoning effort "${config.reasoningEffort}"`), { code: 'UNSUPPORTED_REASONING_EFFORT' })
          return config
        },
      }
      return undefined
    },
  }
  const install = agentCtx => { installs.push({ agentCtx }) }
  setupSessionModel(ctx, { install })
  const method = name => handlers.get('sdk-extensions/resolve').map(h => h(name)).find(Boolean)
  const created = async agent => { live.set(String(agent.session.id), agent); for (const h of handlers.get('agent/created') ?? []) await h({ agent }) }
  // dsh's AgentModel: `options` = the creation route, `select` records a `model/selection` (deduplicated).
  const agent = (id, parent) => {
    const selected = []
    return {
      id, ctx: { id: `ctx-${id}` }, session: { id, header: parent === undefined ? {} : { parentSession: parent } },
      model: {
        options: { provider: 'deepseek-official', model: 'deepseek-flash' },
        select(selection) { if (JSON.stringify(selected.at(-1)) !== JSON.stringify(selection)) selected.push(selection) },
      },
      selected,
    }
  }
  return { method, created, agent, installs, resolved, live }
}

test('per-chat subagent override, live follow and reset are isolated', async context => {
  const previous = process.env.DSH_FUNCTION_ROUTES
  context.after(() => {
    if (previous === undefined) delete process.env.DSH_FUNCTION_ROUTES
    else process.env.DSH_FUNCTION_ROUTES = previous
  })
  const fixture = harness({ efforts: { 'magpie-core-demo/demo/model': [], 'magpie-core-group/group/team': [], 'deepseek-official/deepseek-flash': [] } })
  const route = { provider: 'magpie-core-demo', model: 'demo/model' }
  process.env.DSH_FUNCTION_ROUTES = JSON.stringify({ subagent: route })
  const createChild = async parent => {
    const child = fixture.agent(parent + '/child', parent)
    child.session.header.origin = 'subagent'
    await fixture.created(child)
    return child.selected
  }
  const legacy = { provider: 'magpie-core-group', model: 'group/team' }
  await assert.rejects(fixture.method(METHOD)({ sessionId: 'first', ...legacy }), /direct Magpie/)
  await assert.rejects(fixture.method(METHOD)({ sessionId: 'first', ...route, subagentModel: legacy.model }), /direct Magpie/)
  assert.throws(() => fixture.method('android/session/subagent')({ sessionId: 'first', subagentModel: legacy.model }), /direct Magpie/)
  process.env.DSH_FUNCTION_ROUTES = JSON.stringify({ subagent: legacy })
  await assert.rejects(createChild('old'), /direct Magpie/)
  assert.equal(fixture.resolved.length, 0)
  await fixture.method(METHOD)({ sessionId: 'first', ...route, subagentModel: route.model })
  assert.deepEqual(await createChild('first'), [route])
  process.env.DSH_FUNCTION_ROUTES = JSON.stringify({ subagent: route })
  assert.deepEqual(await createChild('second'), [route])
  const change = fixture.method('android/session/subagent')
  await change({ sessionId: 'first', subagentModel: '@follow' })
  assert.deepEqual(await createChild('first'), [route])
  const switched = { provider: 'deepseek-official', model: 'deepseek-flash' }
  await fixture.method(METHOD)({ sessionId: 'first', ...switched, subagentModel: '@follow' })
  assert.deepEqual(await createChild('first'), [switched])
  await change({ sessionId: 'first', subagentModel: '@decide' })
  assert.deepEqual(await createChild('first'), [])
  assert.deepEqual(await createChild('second'), [route])
  await change({ sessionId: 'first' })
  assert.deepEqual(await createChild('first'), [route])
  const update = fixture.method('android/subagent/default')
  update({ follow: true })
  assert.deepEqual(await createChild('first'), [switched])
  await assert.rejects(createChild('unknown'), /Conversation model unavailable/)
  update({})
  assert.deepEqual(await createChild('first'), [])
  assert.throws(() => update(legacy), /direct Magpie/)
})

test('Magpie override applies only to subagents and fails closed for missing models', async context => {
  const previous = process.env.DSH_FUNCTION_ROUTES
  context.after(() => {
    if (previous === undefined) delete process.env.DSH_FUNCTION_ROUTES
    else process.env.DSH_FUNCTION_ROUTES = previous
  })
  const fixture = harness({ efforts: { 'magpie-core-demo/demo/model': [] } })
  const child = fixture.agent('child', 'root')
  child.session.header.origin = 'subagent'
  process.env.DSH_FUNCTION_ROUTES = '{}'
  await fixture.created(child)
  assert.deepEqual(child.selected, [])
  const route = { provider: 'magpie-core-demo', model: 'demo/model' }
  process.env.DSH_FUNCTION_ROUTES = JSON.stringify({ subagent: route })
  const root = fixture.agent('root')
  await fixture.created(root)
  await fixture.created(child)
  assert.deepEqual(root.selected, [])
  assert.deepEqual(child.selected, [route])
  process.env.DSH_FUNCTION_ROUTES = JSON.stringify({ subagent: { ...route, model: 'gone' } })
  await assert.rejects(fixture.created(child), /no adapter/)
})

test('payloads are validated', () => {
  assert.deepEqual(normalizeSelection({ sessionId: 's', provider: 'kimi', model: 'kimi-k3', reasoningEffort: 'max' }).selection,
    { provider: 'kimi', model: 'kimi-k3', reasoningEffort: 'max' })
  assert.deepEqual(normalizeSelection({ sessionId: 's', provider: 'kimi', model: 'kimi-k3' }).selection, { provider: 'kimi', model: 'kimi-k3' })
  assert.deepEqual(normalizeSelection({ sessionId: 's', provider: 'kimi', model: 'kimi-k3', reasoningEffort: null }).selection, { provider: 'kimi', model: 'kimi-k3' })
  assert.equal(normalizeSelection({ sessionId: 's', model: null }).selection, undefined)
  assert.throws(() => normalizeSelection({ provider: 'kimi', model: 'kimi-k3' }), TypeError)
  assert.throws(() => normalizeSelection({ sessionId: 's', provider: '', model: 'kimi-k3' }), TypeError)
  assert.throws(() => normalizeSelection({ sessionId: 's', provider: 'kimi' }), TypeError)
  assert.throws(() => normalizeSelection({ sessionId: 's', provider: 'kimi', model: 'kimi-k3', reasoningEffort: '' }), TypeError)
})

test('a route sent before the conversation exists is selected when its root agent is created', async () => {
  const h = harness()
  const result = await h.method(METHOD)({ sessionId: 's1', provider: 'deepseek-official', model: 'deepseek-flash', reasoningEffort: 'low' })
  assert.deepEqual(result, { selected: { provider: 'deepseek-official', model: 'deepseek-flash', reasoningEffort: 'low' } })
  assert.equal(h.installs.length, 0)
  const root = h.agent('s1')
  await h.created(root)
  assert.equal(h.installs.length, 1)
  assert.equal(h.installs[0].agentCtx, root.ctx)
  assert.deepEqual(root.selected, [{ provider: 'deepseek-official', model: 'deepseek-flash', reasoningEffort: 'low' }])
  // Subagents follow their parent's requests: nothing is selected on them.
  const child = h.agent('s1/child', 's1')
  await h.created(child)
  assert.deepEqual(child.selected, [])
  // Another conversation (a plugin's background session) is left alone.
  const bg = h.agent('bg')
  await h.created(bg)
  assert.deepEqual(bg.selected, [])
  assert.equal(h.installs.length, 1)
})

test('switching a live conversation selects the new route; null goes back to the creation route', async () => {
  const h = harness()
  const root = h.agent('s1')
  await h.created(root)
  // Forgetting a route never selected changes nothing.
  await h.method(METHOD)({ sessionId: 's1', model: null })
  assert.deepEqual(root.selected, [])
  await h.method(METHOD)({ sessionId: 's1', provider: 'deepseek-official', model: 'deepseek-flash', reasoningEffort: 'max' })
  await h.method(METHOD)({ sessionId: 's1', provider: 'kimi', model: 'kimi-k3' })
  assert.equal(h.installs.length, 1, 'switch notice installed once per agent')
  assert.deepEqual(root.selected.at(-1), { provider: 'kimi', model: 'kimi-k3' })
  await h.method(METHOD)({ sessionId: 's1', model: null })
  assert.deepEqual(root.selected.at(-1), { provider: 'deepseek-official', model: 'deepseek-flash' })
  // A resumed agent (new process generation) gets nothing once forgotten.
  const resumed = h.agent('s1')
  await h.created(resumed)
  assert.deepEqual(resumed.selected, [])
  assert.equal(h.installs.length, 1)
})

test('an unknown route or an unsupported level is refused and changes nothing', async () => {
  const h = harness()
  const root = h.agent('s1')
  await h.created(root)
  await h.method(METHOD)({ sessionId: 's1', provider: 'kimi', model: 'kimi-k3', reasoningEffort: 'high' })
  await assert.rejects(h.method(METHOD)({ sessionId: 's1', provider: 'gone', model: 'm' }), /no adapter/)
  await assert.rejects(h.method(METHOD)({ sessionId: 's1', provider: 'kimi', model: 'kimi-k3', reasoningEffort: 'xhigh' }), /does not support/)
  assert.deepEqual(root.selected, [{ provider: 'kimi', model: 'kimi-k3', reasoningEffort: 'high' }])
  assert.deepEqual(h.resolved.at(-1), { provider: 'kimi', model: 'kimi-k3', reasoningEffort: 'xhigh' })
})
