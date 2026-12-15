import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync, rmSync, unlinkSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { WorkspaceDetails, boundedText, pathWithin, apply } from '../packages/plugin-workspace/index.js'

const sha1 = text => createHash('sha1').update(text).digest('hex')

test('Git changes stay within the bound directory and separate index, working tree and new files', async t => {
  const {root, project, other} = fixture(t)
  const git = (...args) => execFileSync('git', ['-C', root, ...args])
  git('init', '-q')
  writeFileSync(join(project, 'tracked'), 'staged\n')
  git('add', 'project/tracked')
  writeFileSync(join(project, 'tracked'), 'unstaged\n')
  writeFileSync(join(project, '项目 记录.md'), '旧值\n')
  git('add', 'project/项目 记录.md')
  writeFileSync(join(project, '项目 记录.md'), '新值\n')
  writeFileSync(join(project, 'new-file'), 'new\n')
  writeFileSync(join(other, 'outside'), 'outside')
  const hooks = new Map()
  apply({inject(){}, agents:{list:()=>[]}, tools:{register(){}}, systemPrompt:{context(){}}, provide(){}, emit(){}, effect(){}, on:(n,f)=>hooks.set(n,f)}, {directory:join(root,'state')})
  const method = hooks.get('sdk-extensions/resolve')
  method('android/workspace/bind')({sessionId:'test',rootPath:project})
  const result = await method('android/workspace/git-diff')({sessionId:'test'})
  assert.match(result.staged, /\+staged/)
  assert.equal(result.stagedFull, true)
  assert.equal(result.workingFull, true)
  assert.match(result.working, /\+unstaged/)
  assert.match(result.working, /\+\+\+ b\/项目 记录\.md/)
  assert.doesNotMatch(result.working, /outside/)
  assert.equal(result.untracked.trim(), 'new-file')
})

function fixture(t) {
  const root = mkdtempSync(join(tmpdir(), 'dsh-workspace-'))
  const project = join(root, 'project')
  const other = join(root, 'other')
  mkdirSync(project)
  mkdirSync(other)
  const agent = { session: { id: 'session-one', seq: 1 } }
  const details = new WorkspaceDetails(join(root, 'private'), { now: () => 1700000000000 })
  details.bind(agent.session.id, project)
  t.after(() => { details.flush(); rmSync(root, { recursive: true, force: true }) })
  return { root, project, other, agent, details }
}

test('project binding survives reload and respects the selected root for nested directories', t => {
  const { root, project, other, agent, details } = fixture(t)
  const source = join(project, 'src')
  mkdirSync(source)
  assert.equal(details.projectRoot(agent, source), project)
  assert.equal(details.projectRoot(agent, other), undefined)
  assert.equal(pathWithin(project, project + '-neighbor'), false)
  assert.equal(new WorkspaceDetails(join(root, 'private')).state(agent.session.id).rootPath, project)
  assert.throws(() => details.bind('bad', 'relative'), /absolute/)
  assert.throws(() => details.bind('', project), /sessionId/)
})

test('instructions become loaded only after their exact message was admitted', t => {
  const { project, agent, details } = fixture(t)
  const rule = join(project, 'AGENTS.md')
  const original = 'Build a private ledger application.'
  writeFileSync(rule, original)
  const message = { content: [{ type: 'text', text: `Instructions from AGENTS.md\n${original}` }], source: { kind: 'agent-instructions', baseline: true } }
  details.observeInstructions(agent, message, [{ path: rule, displayPath: 'AGENTS.md', text: original, revision: sha1(original), status: 'loaded' }])
  details.capturePrompt(agent, { turn: 1, step: 1, sections: [{ name: 'identity', text: 'Actual built-in prompt' }] })
  assert.equal(details.details(agent.session.id).instructionSources[0].status, 'pending')
  details.record(agent.session, { type: 'user/message', data: message })
  const first = details.details(agent.session.id)
  assert.equal(first.instructionSources[0].text, original)
  assert.equal(first.instructionSources[0].status, 'loaded')
  assert.equal(first.promptSections[0].text, 'Actual built-in prompt')
  writeFileSync(rule, 'Updated project scope')
  assert.equal(details.details(agent.session.id).instructionSources[0].status, 'pending')
  assert.equal(details.details(agent.session.id, first.stepId).instructionSources[0].status, 'loaded')
  assert.equal(details.details(agent.session.id, first.stepId).instructionSources[0].text, original)
})

test('a replaced baseline cannot retain sources from the previous project', t => {
  const { project, other, agent, details } = fixture(t)
  const original = { content: [{ type: 'text', text: 'project one' }], source: { kind: 'agent-instructions', baseline: true } }
  details.observeInstructions(agent, original, [{ path: join(project, 'AGENTS.md'), text: 'one', revision: sha1('one'), status: 'loaded' }])
  details.capturePrompt(agent, { turn: 1, step: 1, sections: [] })
  details.record(agent.session, { type: 'user/message', data: original })
  details.bind(agent.session.id, other)
  agent.session.seq++
  details.capturePrompt(agent, { turn: 2, step: 1, sections: [] })
  assert.equal(details.details(agent.session.id).instructionSources.length, 0)
})

test('snapshots have bounded text and history, preserve UTF-8, and contain only selected metadata', t => {
  const { root, agent, details } = fixture(t)
  assert.equal(boundedText('汉字', 4).text, '汉')
  for (let step = 1; step <= 12; step++) {
    agent.session.seq = step
    details.capturePrompt(agent, { turn: 1, step, sections: [{ name: 'identity', text: 'a'.repeat(100_000) }], apiKey: 'must-not-be-collected' })
    details.record(agent.session, { type: 'assistant/message', data: { usage: { inputTokens: 10, outputTokens: 2 } } })
  }
  details.flush()
  const reloaded = new WorkspaceDetails(join(root, 'private')).details(agent.session.id)
  assert.equal(reloaded.history.length, 8)
  assert.equal(reloaded.historyLimited, true)
  assert.equal(reloaded.promptSections[0].status, 'truncated')
  assert.deepEqual(reloaded.usage, { inputTokens: 10, outputTokens: 2 })
  assert.equal(readFileSync(details.file(agent.session.id), 'utf8').includes('must-not-be-collected'), false)
})

test('plugin exposes SDK methods and descendants inherit only their root binding', t => {
  const { root, project } = fixture(t)
  const listeners = new Map()
  const agents = []
  const services = new Map()
  const contexts = new Map()
  const ctx = {
    inject() {},
    agents: { list: () => agents },
    tools: { register() {} },
    systemPrompt: { context: section => contexts.set(section.name, section) },
    provide: (key, value) => services.set(key, value),
    on: (event, handler) => listeners.set(event, handler),
    emit() {},
    effect() {},
  }
  apply(ctx, { directory: join(root, 'plugin-private') })
  const resolve = listeners.get('sdk-extensions/resolve')
  const bind = resolve('android/workspace/bind')
  bind({ sessionId: 'parent', rootPath: project, visualFeedback: '#7 relationship.items[1].title' })
  agents.push({ session: { id: 'parent', header: {} } })
  const child = { session: { id: 'child', header: { parentSession: 'parent' } } }
  const receipt = contexts.get('android:visual-feedback')
  assert.match(receipt.text({ agent: agents[0] }), /#7 relationship\.items\[1\]\.title/)
  assert.equal(receipt.text({ agent: child }), '')
  bind({ sessionId: 'parent', rootPath: project })
  assert.equal(receipt.text({ agent: agents[0] }), '')
  assert.equal(services.get('androidWorkspace').projectRoot(child, project), project)
  assert.equal(resolve('android/workspace/details')({ sessionId: 'parent' }).capturedAt, null)
  assert.equal(resolve('unrelated'), undefined)
})

test('conversation instructions apply to one exact session, refresh, and clear', t => {
  const { root } = fixture(t)
  const rules = join(root, 'conversation-instructions')
  mkdirSync(rules)
  const rulePath = id => join(rules, createHash('sha256').update(id).digest('hex') + '.md')
  const contexts = []
  const ctx = {
    inject() {},
    agents: { list: () => [] },
    tools: { register() {} },
    systemPrompt: { context: context => contexts.push(context) },
    provide() {}, on() {}, emit() {}, effect() {},
  }
  apply(ctx, { directory: join(root, 'workspace'), conversationInstructionsDirectory: rules })
  const [instructions] = contexts
  const forSession = (id, parentSession) => instructions.text({ agent: { session: { id, header: { parentSession } } } })
  assert.equal(instructions.name, 'android:conversation-instructions')
  assert.equal(instructions.interpolate, false)
  assert.equal(instructions.text({}), '')
  assert.equal(forSession('chat-1'), '')

  writeFileSync(rulePath('chat-1'), 'Only this chat. Keep literal {{references}}.')
  writeFileSync(rulePath('chat-2'), 'Second chat.')
  assert.match(forSession('chat-1'), /Only this chat\. Keep literal \{\{references\}\}\.$/)
  assert.match(forSession('chat-2'), /Second chat\.$/)
  assert.equal(forSession('no-rules'), '')
  assert.equal(forSession('subagent', 'chat-1'), '')

  writeFileSync(rulePath('chat-1'), 'Updated 中文')
  assert.match(forSession('chat-1'), /Updated 中文$/)
  unlinkSync(rulePath('chat-1'))
  assert.equal(forSession('chat-1'), '')
  assert.match(forSession('chat-2'), /Second chat\.$/)
})
