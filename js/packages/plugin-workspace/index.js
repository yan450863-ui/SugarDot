import { createHash } from 'node:crypto'
import { mkdirSync, readFileSync, realpathSync, renameSync, statSync, writeFileSync } from 'node:fs'
import { isAbsolute, join, relative, resolve } from 'node:path'
import { homedir } from 'node:os'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { preset, temporaryRequests, visualReceipt } from './session-policy.js'
import { registerDataCharts } from './data-chart.js'
import { registerProjectProgress } from './project-progress.js'
import { registerCanvas } from './canvas.js'
import { defaults } from '../prompts/defaults.js'

export const name = 'android-workspace'
export const inject = ['agents', 'workingDirectory', 'systemPrompt', 'tools', 'sessionQuery']
const HISTORY_LIMIT = 8
const TEXT_LIMIT = 96 * 1024
const SOURCE_LIMIT = 64 * 1024
const CONVERSATION_INSTRUCTION_LIMIT = 64 * 1024
const FILE_LIMIT = 2 * 1024 * 1024
const EMPTY = Object.freeze({ capturedAt: null, stepId: null, promptSections: [], instructionSources: [], history: [] })

const digest = (value, algorithm = 'sha256') => createHash(algorithm).update(value).digest('hex')
const contentOf = message => (message?.content ?? []).filter(block => block.type === 'text').map(block => block.text ?? '').join('\n')

export function boundedText(value, limit = TEXT_LIMIT) {
  const bytes = Buffer.from(String(value ?? ''), 'utf8')
  if (bytes.length <= limit) return { text: bytes.toString('utf8'), truncated: false }
  let end = limit
  while (end > 0 && (bytes[end] & 0xc0) === 0x80) end--
  return { text: bytes.subarray(0, end).toString('utf8'), truncated: true }
}

export function pathWithin(root, path) {
  const child = relative(root, path)
  return child === '' || (!child.startsWith('..' + (process.platform === 'win32' ? '\\' : '/')) && child !== '..' && !isAbsolute(child))
}

function sessionIdOf(value) {
  if (typeof value !== 'string' || value.length === 0 || value.length > 512 || value.includes('\0')) throw new TypeError('A valid sessionId is required')
  return value
}

function conversationInstructions(directory, sessionId) {
  const file = join(directory, digest(sessionIdOf(sessionId)) + '.md')
  try {
    if (statSync(file).size > CONVERSATION_INSTRUCTION_LIMIT) return ''
    const text = readFileSync(file, 'utf8')
    if (!text.trim() || Buffer.byteLength(text, 'utf8') > CONVERSATION_INSTRUCTION_LIMIT) return ''
    return defaults.conversationInstructionLabel + '\n\n' + text
  } catch (error) {
    if (error.code === 'ENOENT') return ''
    throw error
  }
}

function safeSources(sources) {
  let remaining = SOURCE_LIMIT
  return sources.slice(0, 128).map(source => {
    const value = boundedText(source.text, remaining)
    remaining -= Buffer.byteLength(value.text)
    return {
      path: String(source.path ?? '').slice(0, 4096),
      ...(source.displayPath ? { displayPath: String(source.displayPath).slice(0, 4096) } : {}),
      text: value.text,
      revision: String(source.revision ?? ''),
      status: value.truncated ? 'truncated' : String(source.status ?? 'unrecorded'),
      ...(value.truncated ? { snapshotTruncated: true } : {}),
    }
  })
}

export class WorkspaceDetails {
  constructor(directory, { now = Date.now, rootOf = session => String(session.id), notify = () => {} } = {}) {
    this.directory = directory
    this.now = now
    this.rootOf = rootOf
    this.notify = notify
    this.states = new Map()
    this.pendingInstructions = new WeakMap()
    this.writePending = new Set()
  }

  file(sessionId) { return join(this.directory, digest(sessionId) + '.json') }

  state(sessionId) {
    sessionIdOf(sessionId)
    if (this.states.has(sessionId)) return this.states.get(sessionId)
    let saved
    try {
      const file = this.file(sessionId)
      if (statSync(file).size <= FILE_LIMIT) saved = JSON.parse(readFileSync(file, 'utf8'))
    } catch {}
    const state = saved?.sessionId === sessionId && saved.schemaVersion === 1
      ? { ...saved, snapshots: Array.isArray(saved.snapshots) ? saved.snapshots.slice(-HISTORY_LIMIT) : [] }
      : { schemaVersion: 1, sessionId, rootPath: null, snapshots: [] }
    this.states.set(sessionId, state)
    return state
  }

  save(sessionId) {
    const state = this.state(sessionId)
    mkdirSync(this.directory, { recursive: true, mode: 0o700 })
    const file = this.file(sessionId)
    const temporary = file + '.tmp'
    let serialized = JSON.stringify(state)
    while (Buffer.byteLength(serialized) > FILE_LIMIT && state.snapshots.length > 1) {
      state.snapshots.shift()
      state.historyLimited = true
      serialized = JSON.stringify(state)
    }
    if (Buffer.byteLength(serialized) > FILE_LIMIT) throw new Error('Workspace snapshot exceeds storage limit')
    writeFileSync(temporary, serialized, { mode: 0o600 })
    renameSync(temporary, file)
  }

  scheduleSave(sessionId) {
    if (this.writePending.has(sessionId)) return
    this.writePending.add(sessionId)
    setImmediate(() => {
      if (!this.writePending.delete(sessionId)) return
      try { this.save(sessionId) } catch (error) { this.state(sessionId).error = String(error.message) }
    })
  }

  bind(sessionId, rootPath) {
    sessionIdOf(sessionId)
    if (typeof rootPath !== 'string' || !isAbsolute(rootPath) || rootPath.includes('\0')) throw new TypeError('An absolute project rootPath is required')
    const root = realpathSync(rootPath)
    if (!statSync(root).isDirectory()) throw new Error('Project directory is unavailable')
    const state = this.state(sessionId)
    const previous = state.rootPath
    state.rootPath = root
    try { this.save(sessionId) } catch (error) { state.rootPath = previous; throw error }
    return { rootPath: root }
  }

  projectRoot(agent, cwd) {
    const session = agent?.session
    if (session === undefined) return undefined
    const root = this.state(this.rootOf(session)).rootPath
    if (root === null) return undefined
    const actualCwd = realpathSync(cwd)
    return pathWithin(root, actualCwd) ? root : undefined
  }

  observeInstructions(agent, message, sources) {
    if (!agent?.session || !Array.isArray(sources)) return
    let pending = this.pendingInstructions.get(agent.session)
    if (pending === undefined) { pending = new Map(); this.pendingInstructions.set(agent.session, pending) }
    pending.set(digest(contentOf(message)), safeSources(sources))
    while (pending.size > 4) pending.delete(pending.keys().next().value)
  }

  capturePrompt(agent, input) {
    const session = agent?.session
    if (session === undefined) return
    const rootId = this.rootOf(session)
    if (String(session.id) !== rootId || this.state(rootId).rootPath === null) return
    const state = this.state(rootId)
    const stepId = `${input.turn}:${input.step}:${Number(session.seq)}`
    const prior = state.snapshots.at(-1)
    let remaining = TEXT_LIMIT
    const promptSections = (input.sections ?? []).slice(0, 128).map(section => {
      const value = boundedText(section.text, remaining)
      remaining -= Buffer.byteLength(value.text)
      return { name: String(section.name ?? 'system'), text: value.text, ...(value.truncated ? { status: 'truncated' } : {}) }
    })
    const snapshot = {
      capturedAt: this.now(), stepId, turn: input.turn, step: input.step,
      rootPath: state.rootPath,
      promptSections,
      instructionSources: prior?.rootPath === state.rootPath ? structuredClone(prior.instructionSources) : [],
      state: 'prepared',
    }
    state.snapshots.push(snapshot)
    if (state.snapshots.length > HISTORY_LIMIT) state.historyLimited = true
    state.snapshots = state.snapshots.slice(-HISTORY_LIMIT)
    this.scheduleSave(rootId)
  }

  record(session, event) {
    const rootId = this.rootOf(session)
    if (String(session.id) !== rootId) return
    const state = this.state(rootId)
    const snapshot = state.snapshots.at(-1)
    if (snapshot === undefined) return
    const data = event.data ?? {}
    if (event.type === 'user/message' && data.source?.kind === 'agent-instructions') {
      const sources = this.pendingInstructions.get(session)?.get(digest(contentOf(data)))
      if (sources !== undefined) {
        const current = new Map((data.source.baseline ? [] : snapshot.instructionSources).map(source => [source.path, source]))
        for (const source of sources) {
          const previous = source.status === 'removed'
            ? [...current.values()].find(entry => entry.path === source.path || entry.displayPath === source.displayPath)
            : undefined
          current.set(previous?.path ?? source.path, { ...source, path: previous?.path ?? source.path })
        }
        snapshot.instructionSources = safeSources([...current.values()])
      }
    } else if (event.type === 'assistant/message') {
      snapshot.state = data.interrupted ? 'interrupted' : 'completed'
      if (data.usage && typeof data.usage === 'object') snapshot.usage = structuredClone(data.usage)
    } else if (event.type !== 'step/end' && event.type !== 'turn/end') return
    this.scheduleSave(rootId)
    this.notify(rootId)
  }

  details(sessionId, stepId) {
    const state = this.state(sessionId)
    const snapshot = stepId === undefined ? state.snapshots.at(-1) : state.snapshots.find(entry => entry.stepId === stepId)
    if (snapshot === undefined) return { ...EMPTY, rootPath: state.rootPath, ...(state.error ? { error: state.error } : {}) }
    const response = structuredClone(snapshot)
    if (stepId === undefined) response.instructionSources = response.instructionSources.map(source => {
      if (!isAbsolute(source.path) || source.status === 'omitted' || source.status === 'failed') return source
      try {
        const info = statSync(source.path)
        if (!info.isFile() || info.size > 1024 * 1024) return { ...source, status: 'pending' }
        const currentRevision = digest(readFileSync(source.path, 'utf8'), 'sha1')
        return currentRevision === source.revision ? source : { ...source, status: 'pending', currentRevision }
      } catch { return source.status === 'removed' ? source : { ...source, status: 'pending', currentRevision: null } }
    })
    if (stepId === undefined && state.rootPath) {
      const file = join(state.rootPath, 'AGENTS.md')
      if (!response.instructionSources.some(source => source.path === file)) {
        try {
          if (statSync(file).isFile()) response.instructionSources.push({ path: file, text: '', revision: '', status: 'pending' })
        } catch {}
      }
    }
    return {
      ...response,
      history: state.snapshots.map(entry => ({ stepId: entry.stepId, capturedAt: entry.capturedAt })),
      historyLimited: state.historyLimited === true,
      ...(state.error ? { error: state.error } : {}),
    }
  }

  flush() {
    for (const sessionId of this.writePending) {
      try { this.save(sessionId) } catch {}
    }
    this.writePending.clear()
  }
}

export function apply(ctx, config = {}) {
  const rootOf = session => {
    let current = session
    const seen = new Set()
    while (current?.header?.parentSession !== undefined && !seen.has(String(current.id))) {
      seen.add(String(current.id))
      const parent = String(current.header.parentSession)
      const owner = ctx.agents.list().find(agent => String(agent.session.id) === parent)?.session
      if (owner === undefined) return parent
      current = owner
    }
    return String(current.id)
  }
  const home = process.env.DSH_HOME || join(homedir(), '.dsh')
  const instructionDirectory = config.conversationInstructionsDirectory || join(home, 'android', 'conversation-instructions')
  const presetDirectory = config.presetDirectory || join(home, 'android', 'system-presets')
  const temporary = temporaryRequests(() => ctx.get('llm'), presetDirectory)
  ctx.systemPrompt.context({
    name: 'android:conversation-instructions',
    order: 140,
    interpolate: false,
    required: true,
    text: context => context.agent?.session ? conversationInstructions(instructionDirectory, String(context.agent.session.id)) : '',
  })
  ctx.systemPrompt.context({ name: 'android:system-preset', order: 10, interpolate: false, required: true,
    text: context => context.agent?.session ? preset(presetDirectory, 'project') : '' })
  const visualReceipts = new Map()
  ctx.systemPrompt.context({
    name: 'android:visual-feedback', order: 141, interpolate: false, required: true,
    text: context => visualReceipts.get(String(context.agent?.session?.id)) ?? '',
  })
  const details = new WorkspaceDetails(config.directory || join(home, 'android', 'workspace-details'), {
    rootOf,
    notify: sessionId => ctx.emit('sdk-extensions/notify', 'android.workspace.changed', { sessionId }),
  })
  ctx.provide('androidWorkspace', details)
  registerCanvas(ctx, agent => agent?.session && rootOf(agent.session) === String(agent.session.id) ? agent.session : undefined)
  details.progressSummary = registerProjectProgress(ctx, agent => {
    if (!agent?.session) return undefined
    const id = String(agent.session.id)
    if (rootOf(agent.session) !== id) return undefined
    return details.state(id).rootPath ?? undefined
  })
  registerDataCharts(ctx, agent => {
    if (!agent?.session) return undefined
    const id = String(agent.session.id)
    if (rootOf(agent.session) !== id) return undefined
    return details.state(id).rootPath ?? undefined
  })
  ctx.on('sdk-extensions/resolve', method => {
    if (method === 'android/workspace/git-diff') return async params => {
      const cwd = details.state(sessionIdOf(params?.sessionId)).rootPath
      if (!cwd) throw new Error('请先打开工作区')
      // Keep the diff within the selected project, including a project below the repository root.
      const git = async args => (await promisify(execFile)('git', ['--no-pager', '-c', 'core.fsmonitor=false', '-c', 'core.quotePath=false', ...args],
        { cwd, timeout: 10000, maxBuffer: 512 * 1024, windowsHide: true })).stdout
      const options = ['--no-ext-diff', '--no-textconv', '--no-color', '--no-renames', '--src-prefix=a/', '--dst-prefix=b/', '--relative', '--', '.']
      // Preserve enough context for before/after views on small projects. Fall back to hunks
      // without pretending a partial file is complete if the response would be too large.
      const diff = async args => {
        try { return [await git(['diff', ...args, '--unified=524288', ...options]), true] }
        catch (error) {
          if (error?.code !== 'ERR_CHILD_PROCESS_STDIO_MAXBUFFER') throw error
          return [await git(['diff', ...args, '--unified=3', ...options]), false]
        }
      }
      const [staged, stagedFull] = await diff(['--cached'])
      const [working, workingFull] = await diff([])
      const untracked = await git(['ls-files', '--others', '--exclude-standard', '--', '.'])
      return { staged, working, untracked, stagedFull, workingFull }
    }
    if (method === 'android/temporary/reply') return temporary.reply
    if (method === 'android/temporary/cancel') return temporary.cancel
    if (method === 'android/workspace/bind') return params => {
      const result = details.bind(params?.sessionId, params?.rootPath)
      const receipt = visualReceipt(params.visualFeedback)
      visualReceipts.delete(params.sessionId)
      if (receipt) visualReceipts.set(params.sessionId, receipt)
      if (visualReceipts.size > 100) visualReceipts.delete(visualReceipts.keys().next().value)
      return result
    }
    if (method === 'android/workspace/details') return params => details.details(sessionIdOf(params?.sessionId), params?.stepId)
    return undefined
  })
  ctx.on('session/event', (session, event) => details.record(session, event))
  ctx.effect(() => () => details.flush())
}
