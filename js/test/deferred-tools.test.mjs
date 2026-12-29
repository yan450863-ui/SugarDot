import test from 'node:test'
import assert from 'node:assert/strict'
import { apply, withoutDeferredToolSections } from '../packages/plugin-deferred-tools/index.js'
import { LOADED_RECORD, LOADER, catalogGroups, catalogSection, deferredGroup, loadedInLog, resolveLoad, shortHint } from '../packages/plugin-deferred-tools/deferred.js'

const deviceTools = {
  file_list: { group: 'files' },
  screen_tap: { group: 'screen' },
  alarm_set: { group: 'system' },
}
const tools = [
  'bash', 'job_list', 'job_output', 'read', 'write', 'web_search', 'web_fetch', 'skill',
  'subagent', 'subagent_fork', 'working_directory', 'create_goal', 'mcp__gh__issue',
]
const legacySelection = { type: 'plugin:android-mode/selected', ignorable: true, data: { id: 'chat', name: 'Legacy chat' } }
const legacyLoaded = { type: 'plugin:android-mode/tools-loaded', ignorable: true, data: { names: ['file_list'] } }

function harness({ device = deviceTools, builtin = tools, deferTools = true } = {}) {
  const listeners = new Map()
  const registered = new Map()
  const services = new Map()
  const agents = []
  const records = []
  const names = () => [...builtin, ...Object.keys(device), ...registered.keys()]
  const ctx = {
    on(event, fn) { listeners.set(event, [...listeners.get(event) ?? [], fn]) },
    provide(name, value) { services.set(name, value) },
    get(name) {
      if (name === 'agents') return { list: () => agents }
      if (name === 'androidBridge') return { descriptorOf: n => device[n] }
      return services.get(name)
    },
    tools: {
      register(definition) { registered.set(definition.name, definition) },
      view: () => ({ restrictableNames: new Set(names()) }),
      get(name, scope) {
        if (!names().includes(name) || scope?.denials.some(deny => deny.includes(name))) return undefined
        return { name, description: `${name} does things. More text.` }
      },
    },
  }
  const emit = (event, ...values) => {
    for (const listener of listeners.get(event) ?? []) listener(...values)
  }
  const makeAgent = (id, { parent, log = [], header } = {}) => {
    const denials = []
    const sections = []
    const install = (store, value) => {
      store.push(value)
      return () => store.splice(store.indexOf(value), 1)
    }
    const agent = {
      session: { id, header: { parentSession: parent }, requestHeader: () => header, get seq() { return log.length }, eventAt: index => log[index] },
      denials,
      sections,
      ctx: {
        tools: { restrict: ({ deny }) => install(denials, deny) },
        systemPrompt: { section: section => install(sections, section) },
      },
    }
    agents.push(agent)
    emit('agent/created', { agent })
    return agent
  }
  apply(ctx, { deferTools, appendRecord: (session, type, data) => records.push({ session: session.id, type, data }) })
  return { ctx, listeners, registered, services, records, makeAgent, emit }
}

test('on-demand catalog keeps core, search, workspace and skill tools immediately available', () => {
  assert.equal(deferredGroup('screen_tap', n => deviceTools[n]), 'screen')
  assert.equal(deferredGroup('job_output'), 'jobs')
  assert.equal(deferredGroup('subagent_fork'), 'subagents')
  assert.equal(deferredGroup('working_directory'), 'session')
  assert.equal(deferredGroup('mcp__gh__issue'), 'extensions')
  for (const name of ['bash', 'read', 'write', 'edit', 'web_search', 'web_fetch', 'skill', LOADER]) {
    assert.equal(deferredGroup(name), undefined, name)
  }
  const groups = catalogGroups(['screen_tap', 'job_output', 'mcp__gh__issue', 'alarm_set', 'file_list', 'bash', 'job_kill'], n => deviceTools[n])
  assert.deepEqual(groups.map(g => g.id), ['files', 'screen', 'system', 'jobs', 'extensions'])
  assert.deepEqual(groups.find(g => g.id === 'jobs').tools, ['job_kill', 'job_output'])
  const text = catalogSection(groups, n => n === 'mcp__gh__issue' ? 'Create a GitHub issue. Needs a token.' : undefined)
  assert.match(text, /- screen \(operate apps on screen; needs the phone unlocked\): screen_tap/)
  assert.match(text, /mcp__gh__issue \(Create a GitHub issue\.\)/)
  assert.deepEqual(catalogGroups(['job_output', 'job_kill']), [])
  assert.equal(shortHint('x'.repeat(200)).length, 80)
})

test('load_tools activates listed names for the root and its subagents without changing the prompt', async () => {
  const h = harness()
  const root = h.makeAgent('root')
  const child = h.makeAgent('child', { parent: 'root' })
  const catalog = root.sections[0]
  assert.equal(catalog.name, 'android:deferred-tools')
  assert.ok(catalog.text.includes('screen_tap'))
  assert.equal(h.ctx.tools.get('screen_tap', root), undefined)
  assert.ok(h.services.get('androidToolScope').deferred('screen_tap', root))
  assert.ok(!h.services.get('androidToolScope').deferred('bash', root))

  const result = await h.registered.get(LOADER).execute({ names: ['screen', 'job_output', 'bash'] }, { agent: child })
  assert.match(result.content[0].text, /Loaded: job_output, screen_tap\./)
  assert.match(result.content[0].text, /Already available: bash\./)
  for (const agent of [root, child]) {
    assert.ok(h.ctx.tools.get('screen_tap', agent))
    assert.ok(h.ctx.tools.get('job_output', agent))
    assert.equal(h.ctx.tools.get('file_list', agent), undefined)
    assert.equal(agent.sections[0].text, catalog.text)
  }
  assert.deepEqual(h.records, [{ session: 'root', type: LOADED_RECORD, data: { names: ['job_output', 'screen_tap'] } }])
})

test('resuming an old conversation restores loaded tools without activating its saved work mode', () => {
  const h = harness()
  const header = { tools: [{ name: 'bash' }, { name: 'screen_tap' }] }
  const root = h.makeAgent('legacy', { log: [legacySelection, legacyLoaded], header })
  for (const name of ['bash', 'read', 'write', 'skill', 'web_fetch', 'file_list', 'screen_tap']) {
    assert.ok(h.ctx.tools.get(name, root), name)
  }
  assert.equal(h.ctx.tools.get('alarm_set', root), undefined)
  assert.ok(root.sections.every(section => !section.text.includes('Legacy chat')))
  assert.equal(h.listeners.has('sdk-extensions/resolve'), false)
  assert.equal(h.records.length, 0)
  assert.deepEqual([...loadedInLog(root.session)].sort(), ['bash', 'file_list', 'screen_tap'])
})

test('the loader is hidden with too few deferrable tools and absent when disabled', () => {
  const h = harness({ device: {}, builtin: ['bash', 'job_list', 'job_output'] })
  const root = h.makeAgent('small')
  assert.equal(h.ctx.tools.get(LOADER, root), undefined)
  assert.ok(h.ctx.tools.get('job_list', root))
  assert.deepEqual(root.sections, [])
  const disabled = harness({ deferTools: false })
  assert.equal(disabled.registered.has(LOADER), false)
  assert.deepEqual(disabled.makeAgent('all').denials, [])
})

test('load_tools reports already offered and unknown names', () => {
  const groups = [{ id: 'screen', tools: ['screen_tap'] }, { id: 'files', tools: ['file_list'] }]
  const result = resolveLoad(['group:screen', 'file_list', 'bash', 'unavailable'], groups, new Set(['screen_tap']), n => n === 'bash')
  assert.deepEqual(result.add, ['file_list'])
  assert.match(result.text, /Already available: bash, screen_tap\./)
  assert.match(result.text, /Not available in this conversation: unavailable\./)
})

test('only deferred built-in tool guidance is dropped from prompt assembly', () => {
  const sections = ['tool:bash', 'tool:jobs', 'tool:subagent', 'tool:subagent:depth', 'tool:goal'].map(name => ({ name, text: name }))
  assert.deepEqual(withoutDeferredToolSections(sections).map(s => s.name), ['tool:bash', 'tool:goal'])
})

test('SugarDive resolves only offered screen and navigation commands; loading never executes a command', async () => {
  const device = {
    screen_read: { group: 'screen' }, screen_find: { group: 'screen' }, screen_tap: { group: 'screen' },
    app_list: { group: 'apps' }, app_launch: { group: 'apps' }, app_guide: { group: 'apps' },
    app_note: { group: 'apps' }, app_send_intent: { group: 'apps' }, sms_send: { group: 'comms' },
  }
  const h = harness({ device })
  const agent = h.makeAgent('phone')
  assert.match(agent.sections[0].text, /sugardive/)
  const load = () => h.registered.get(LOADER).execute({ names: ['sugardive'] }, { agent })
  await load()
  assert.deepEqual(h.records[0].data.names, ['app_guide', 'app_launch', 'app_list', 'screen_find', 'screen_read', 'screen_tap'])
  for (const name of ['app_note', 'app_send_intent', 'sms_send']) assert.equal(h.ctx.tools.get(name, agent), undefined)
  assert.match((await load()).content[0].text, /Already available/)
  assert.equal(h.records.length, 1)
  const off = harness({ device: { app_launch: { group: 'apps' } } })
  const other = off.makeAgent('other')
  assert.doesNotMatch(other.sections[0].text, /sugardive/)
  assert.match((await off.registered.get(LOADER).execute({ names: ['sugardive'] }, { agent: other })).content[0].text, /Not available/)
  assert.equal(off.records.length, 0)
})
