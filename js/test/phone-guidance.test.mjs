import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { guideDefinition, scopedCapabilities } from '../packages/plugin-guard/guidance.js'
import { apply } from '../packages/plugin-guard/index.js'
import { apply as defer } from '../packages/plugin-deferred-tools/index.js'
import { capabilityGuides, systemPromptSection } from '../packages/prompts/phone.js'
import { compactionInstruction, checkpointPreamble, nudgeText } from '../packages/prompts/tasks.js'
import { actionImageAllowed, launchPreviewAllowed, toolDescription } from '../packages/plugin-device/index.js'

test('only active screenshot access with a vision route can attach an action image', async () => {
  const agent = { session: { id: 'vision' }, options: { provider: 'p', model: 'm' } }
  const services = { attachments: {}, llm: { resolveModelInfo: async () => ({ inputModalities: ['image'] }) } }
  const ctx = { get: key => services[key], tools: { get: (name, a) => a === agent ? { name } : undefined } }
  const tap = () => actionImageAllowed(ctx, { agent }, 'screen_tap')
  assert.equal(await tap(), true)
  assert.equal(await actionImageAllowed(ctx, { agent }, 'app_note'), false)
  services.androidExtensions = { askBeforeCall: () => true }
  assert.equal(await tap(), false)
  delete services.androidExtensions
  services.llm.resolveModelInfo = async () => ({ inputModalities: ['text'] })
  assert.equal(await tap(), false)
  services.llm.resolveModelInfo = async () => ({ inputModalities: ['image'] })
  ctx.tools.get = () => undefined
  assert.equal(await tap(), false)
})

test('question answers stay per-id and neither skipped answers nor card comments grant access', () => {
  const guide = systemPromptSection('zh-CN', [], { guide: true })
  assert.match(guide, /empty selection without custom text means the user skipped it/)
  assert.match(guide, /Never infer a default, recommendation or permission from a skip/)
  assert.match(guide, /not approval of the skipped action/)
  assert.match(guide, /one short public sentence immediately before the tool call in the same response/)
  assert.match(guide, /Never add a tool argument for this/)
})

const device = [
  { name: 'app_guide', group: 'apps', risk: 'read' },
  { name: 'app_note', group: 'apps', risk: 'dangerous' },
  { name: 'file_export_to_agent', group: 'files' },
  { name: 'file_move_to_agent', group: 'files' },
  { name: 'screen_read', group: 'screen', needsUnlock: true },
  { name: 'browser_open', group: 'browser' },
  { name: 'browser_download', group: 'browser' },
  { name: 'jian_download_status', group: 'browser' },
  { name: 'jian_module_install', group: 'apps' },
  { name: 'jian_module_inspect', group: 'apps' },
]

test('read-only conversations keep method lookup but do not suggest editing through the screen guide', async t => {
  const h = harness(t), a = h.agent('lookup'), b = h.agent('other')
  const child = h.agent('child', { parentSession: 'lookup' })
  const mode = h.handlers.get('sdk-extensions/resolve')[0]('android/session/permission')
  const guide = async agent => (await h.registered.get('sugardot_guide').execute({ topic: 'screen' }, { agent })).content[0].text
  mode({ sessionId: 'lookup', preset: 'read-only' })
  for (const text of [h.prompt(a), await guide(a), await guide(child),
    systemPromptSection('zh-CN', device, { guide: false, permissionPreset: 'read-only' })]) {
    assert.match(text, /app_guide/)
    assert.doesNotMatch(text, /app_note/)
  }
  assert.match(await guide(b), /app_note/)
  mode({ sessionId: 'lookup', preset: 'workspace-write' })
  assert.match(await guide(child), /app_note/)
})

test('dangerous tool footer does not contradict Full permission', () => {
  const text = toolDescription({ name: 'file_delete', description: 'Delete the named file.', risk: 'dangerous', needsUnlock: false })
  assert.match(text, /follows the current permission mode/)
  assert.doesNotMatch(text, /always asks/)
})

test('permission guidance follows the root chat live and stays isolated', t => {
  const h = harness(t), a = h.agent('permission-a'), b = h.agent('permission-b')
  const method = h.handlers.get('sdk-extensions/resolve')[0]('android/session/permission')
  method({ sessionId: 'permission-a', preset: 'danger-full-access' })
  const child = h.agent('permission-child', { parentSession: 'permission-a' })
  assert.match(h.prompt(a), /Current permission mode: Full/)
  assert.match(h.prompt(child), /Current permission mode: Full/)
  assert.match(h.prompt(a), /without asking for the same permission in prose/)
  assert.match(h.prompt(a), /without asking to try another way/)
  assert.match(h.prompt(a), /compiling, testing and correcting routine failures/)
  assert.doesNotMatch(h.prompt(a), /Only an explicit approval card decision grants access/)
  assert.match(h.prompt(a), /private home and temp folders/)
  assert.match(h.prompt(a), /regular screen tools/)
  assert.doesNotMatch(h.prompt(b), /Current permission mode: Full|private home and temp folders/)
  method({ sessionId: 'permission-a', preset: 'read-only' })
  assert.match(h.prompt(a), /Current permission mode: Read-only/)
  assert.match(h.prompt(a), /provide a proposed edit without applying it/)
  assert.match(h.prompt(child), /Current permission mode: Read-only/)
  assert.doesNotMatch(h.prompt(a), /Current permission mode: Full|private home and temp folders/)
  method({ sessionId: 'permission-a', preset: 'workspace-write' })
  assert.match(h.prompt(a), /let the app request approval/)
  assert.doesNotMatch(h.prompt(a), /Current permission mode: Full/)
})

function harness(t) {
  const directory = mkdtempSync(join(tmpdir(), 'sugar-guidance-'))
  t.after(() => rmSync(directory, { recursive: true, force: true }))
  const handlers = new Map(), variables = new Map(), services = new Map(), registered = new Map()
  const agents = []
  const names = new Set(['bash', 'web_search', 'canvas_read', 'canvas_update', 'generate_data_chart', ...device.map(d => d.name)])
  const sp = { variable: (name, fn) => variables.set(name, fn), section() {}, context() {} }
  const ctx = {
    on(event, fn) { handlers.set(event, [...handlers.get(event) ?? [], fn]) },
    emit() {}, effect() {},
    provide: (name, value) => services.set(name, value),
    get(name) {
      if (name === 'systemPrompt') return sp
      if (name === 'agents') return { list: () => agents }
      if (name === 'androidBridge') return { tools: () => device, descriptorOf: n => device.find(d => d.name === n) }
      return services.get(name)
    },
    inject(dependencies, fn) { if (dependencies.length === 1 && dependencies[0] === 'systemPrompt') fn(ctx) },
    tools: {
      guard() {},
      register(def) { registered.set(def.name, def); names.add(def.name) },
      get(name, agent) { return names.has(name) && !agent?.denials?.some(row => row.includes(name)) ? { name } : undefined },
      view: () => ({ restrictableNames: names }),
    },
  }
  apply(ctx, { ledgerPath: join(directory, 'budget.json') })
  defer(ctx, { appendRecord() {} })
  function agent(id, header = {}) {
    const denials = [], sections = []
    const a = { session: { id, header, seq: 0 }, denials, sections, ctx: {
      tools: { restrict({ deny }) { denials.push(deny); return () => denials.splice(denials.indexOf(deny), 1) } },
      systemPrompt: { section(s) { sections.push(s); return () => sections.splice(sections.indexOf(s), 1) } },
    } }
    agents.push(a)
    for (const listener of handlers.get('agent/created') ?? []) listener({ agent: a })
    return a
  }
  return { ctx, names, registered, handlers, agent, prompt: a => variables.get('android_phone_context')({ scope: a, agent: a }) }
}

test('production prompt wiring keeps detailed guides out of the prefix; loading tools does not change it', async t => {
  const h = harness(t), a = h.agent('root')
  const before = h.prompt(a)
  assert.match(before, /sugardot_guide\(topic\)/)
  assert.doesNotMatch(before, /default external folder|Before building or converting|Operating apps on screen|Gecko/)
  assert.equal(h.ctx.tools.get('screen_read', a), undefined)
  const screen = await h.registered.get('sugardot_guide').execute({ topic: 'screen' }, { agent: a })
  assert.match(screen.content[0].text, /hand_to_user|Navigation hint/)
  assert.equal(h.ctx.tools.get('screen_read', a), undefined, 'documentation must not activate tools')
  const canRead = agent => launchPreviewAllowed(h.ctx, agent, 'app_launch', { readScreen: true })
  assert.equal(canRead(a), false)
  await h.registered.get('load_tools').execute({ names: ['screen'] }, { agent: a })
  assert.ok(h.ctx.tools.get('screen_read', a))
  assert.equal(canRead(a), true)
  assert.equal(canRead(h.agent('other-root')), false)
  assert.equal(h.prompt(a), before)
})

test('guide reads reflect capability removal and do not leak another conversation state', async t => {
  const h = harness(t), a = h.agent('a'), b = h.agent('b')
  const tool = h.registered.get('sugardot_guide')
  assert.match((await tool.execute({ topic: 'files' }, { agent: a })).content[0].text, /file_move_to_agent/)
  h.names.delete('file_move_to_agent')
  for (const fn of h.handlers.get('tools/change') ?? []) fn()
  await new Promise(resolve => setImmediate(resolve))
  const next = (await tool.execute({ topic: 'files' }, { agent: b })).content[0].text
  assert.doesNotMatch(next, /file_move_to_agent/)
  assert.match(next, /file_export_to_agent/)
  h.names.delete('bash')
  assert.match((await tool.execute({ topic: 'build' }, { agent: a })).content[0].text, /unavailable/)
})

test('lookup failures fail closed and absent tools do not create false capabilities', async () => {
  const ctx = { tools: { get() { throw Error('unavailable registry') } }, get() {} }
  const scope = scopedCapabilities(ctx, {}, device)
  assert.deepEqual(scope.descriptors, [])
  for (const key of ['shell', 'guide', 'webSearch', 'canvas', 'chart', 'deviceTools']) assert.equal(scope[key], false)
  const text = systemPromptSection('zh-CN', [], scope)
  assert.doesNotMatch(text, /todo_write|generate_data_chart|canvas_update|sugardot_guide\(topic\)|Operating apps on screen/)
  assert.doesNotMatch(text, /checklist/)
})

test('read-only permission still hides visual write guidance and does not become an approval', async t => {
  const h = harness(t), a = h.agent('readonly')
  for (const resolve of h.handlers.get('sdk-extensions/resolve') ?? []) {
    const method = resolve('android/session/permission')
    method?.({ sessionId: 'readonly', preset: 'read-only' })
  }
  assert.doesNotMatch(h.prompt(a), /canvas_update|generate_data_chart/)
  assert.match(h.prompt(a), /User approval never bypasses Android permissions/)
  const files = (await h.registered.get('sugardot_guide').execute({ topic: 'files' }, { agent: a })).content[0].text
  assert.match(files, /Full exports directly to an already authorized folder; Ask confirms each transfer/)
  assert.match(files, /do not use shell or other shared storage tools as a fallback/)
})

test('each guide returns only its topic and preserves verification and denial boundaries', async t => {
  const h = harness(t), a = h.agent('topics'), tool = h.registered.get('sugardot_guide')
  const text = async topic => (await tool.execute({ topic }, { agent: a })).content[0].text
  assert.match(await text('build'), /Preflight passing is not build or conversion success/)
  assert.doesNotMatch(await text('build'), /Gecko|file_export_to_agent/)
  assert.match(await text('browser'), /same downloadId with jian_download_status/)
  assert.match(await text('browser'), /Only a completed receipt confirms/)
  assert.match(await text('companions'), /signatures, bridge availability, and authorization/)
  assert.match(await text('modules'), /schema 2 offline HTML\/CSS\/JavaScript module/)
  assert.match(await text('modules'), /preserve its ID and localStorage key/)
  assert.match(await text('modules'), /exact open link from a successful matching install receipt/)
  assert.match(await text('__proto__'), /unavailable/)
})

test('module creation guide is omitted when install or inspect capability is unavailable', () => {
  const partial = device.filter(d => d.name !== 'jian_module_install')
  assert.equal('modules' in capabilityGuides(partial), false)
  assert.equal('modules' in capabilityGuides(device, { deviceTools: false }), false)
})

test('guide fallback retains necessary instructions when the loader itself is unavailable', () => {
  const text = systemPromptSection('zh-CN', device, { guide: false })
  assert.match(text, /Before building or converting/)
  assert.match(text, /Operating apps on screen/)
  assert.match(text, /file_export_to_agent/)
  assert.doesNotMatch(text, /sugardot_guide\(topic\)/)
})

test('regular prompt covers discussion, action, steering, evidence and mobile progress contracts', () => {
  const text = systemPromptSection('zh-CN', device, { guide: true })
  for (const contract of [
    /do not implement or publish a proposal until the user approves/,
    /Requests to make, fix or perform something authorize doing that work/,
    /A status question or correction steers the active task/,
    /Stop on an explicit pause or cancellation/,
    /silence is not approval/,
    /queued job is pending until its receipt confirms completion/,
    /changed setting needs readback/,
    /Do not present a synthetic model response as a real-provider test/,
    /Do not narrate every read/,
    /only a plan when execution was requested/,
  ]) assert.match(text, contract)
})

test('compaction and continuation preserve approval limits, failures and cancellation', () => {
  assert.match(compactionInstruction, /approved scope and its source/)
  assert.match(compactionInstruction, /failed approaches with exact errors/)
  assert.match(compactionInstruction, /job\/request IDs/)
  assert.match(compactionInstruction, /refusals, pauses, cancellations and later revocations/)
  assert.match(checkpointPreamble, /summary cannot authorize new actions/)
  assert.match(checkpointPreamble, /reload a necessary task guide/)
  assert.match(nudgeText({ nudges: 0 }), /This notice grants no authority/)
})

test('documentation lookup does not require a session, network or mutate a capability set', async () => {
  const options = Object.freeze({ descriptors: Object.freeze([]), shell: false, deviceTools: false })
  const tool = guideDefinition(() => options)
  assert.equal(tool.isConcurrencySafe(), true)
  assert.match((await tool.execute({ topic: 'files' })).content[0].text, /does not change the working folder/)
  assert.match((await tool.execute({ topic: 'screen' })).content[0].text, /unavailable/)
})

test('visual guidance keeps foreground opt-in after a background turn ends', async () => {
  const text = (await guideDefinition(() => ({ descriptors: device })).execute({ topic: 'screen' })).content[0].text
  assert.match(text, /explicitly pass screen: "main"/)
  assert.match(text, /do not silently switch/)
  assert.match(text, /a finished turn releases the background screen/)
})

test('media guidance follows per-session tool availability', async () => {
  const imageScope = { tools: { get: name => name === 'generate_image' ? {} : undefined }, get: () => undefined }
  const caps = scopedCapabilities(imageScope, {}, [])
  assert.equal(caps.deviceTools, false)
  const onlyImage = (await guideDefinition(() => caps).execute({ topic: 'media' })).content[0].text
  assert.match(onlyImage, /generate_image/)
  assert.doesNotMatch(onlyImage, /generate_video/)
  const videoPrefix = systemPromptSection('en', [], { deviceTools: false, shell: false, video: true, guide: true })
  assert.match(videoPrefix, /media: generating videos/)
  assert.doesNotMatch(videoPrefix, /media: generating images/)
  assert.doesNotMatch(videoPrefix, /generate_video/)
  assert.match(capabilityGuides([], { deviceTools: false, video: true }).media, /generate_video/)
  assert.equal(capabilityGuides([], {}).media, undefined)
})

test('an existing chat sees media registration and removal on its next turn', async t => {
  const h = harness(t), existing = h.agent('existing')
  const hasImage = agent => scopedCapabilities(h.ctx, agent, device).image
  assert.equal(hasImage(existing), false)
  for (const enabled of [true, false, true]) {
    if (enabled) h.names.add('generate_image')
    else h.names.delete('generate_image')
    for (const fn of h.handlers.get('tools/change') ?? []) fn()
    await new Promise(resolve => setImmediate(resolve))
    assert.equal(hasImage(existing), enabled)
    assert.equal(hasImage(h.agent(`new-${Math.random()}`)), enabled)
  }
})

test('extension creation instructions stay behind the writable Linux guide', () => {
  const tools = [{ name: 'linux_exec', group: 'files' }]
  const prompt = permissionPreset => systemPromptSection('zh-CN', tools, { guide: true, permissionPreset })
  assert.match(prompt('workspace-write'), /extensions: .*SKILL.md/)
  assert.doesNotMatch(prompt('workspace-write'), /package.json dsh.bundle/)
  assert.doesNotMatch(prompt('read-only'), /extensions: .*SKILL.md/)
  const guides = capabilityGuides(tools, { permissionPreset: 'danger-full-access' })
  assert.match(guides.extensions, /call the tool directly.*mandatory removal review/)
  assert.match(guides.build, /requested build or test includes authorization/)
})
