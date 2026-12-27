import { execFile, spawn } from 'node:child_process'
import { realpath } from 'node:fs/promises'
import path from 'node:path'
import { createInterface } from 'node:readline'
import { promisify } from 'node:util'
import { codexMetrics } from './metrics.js'

async function executable() {
  const shell = path.join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
  const script = `[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
    $package = Get-AppxPackage -Name OpenAI.Codex | Select-Object -First 1
    if ($package) { Join-Path $package.InstallLocation 'app\\resources\\codex.exe' }
    else { (Get-Command codex.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source }`
  const { stdout } = await promisify(execFile)(shell, ['-NoProfile', '-NonInteractive', '-Command', script],
    { windowsHide: true, timeout: 8000, cwd: process.env.SystemRoot })
  const binary = stdout.trim()
  if (!path.isAbsolute(binary)) throw new Error('Codex unavailable')
  return binary
}

export async function appServer(signal, onEvent, binary = undefined) {
  const command = binary ?? await executable()
  signal.throwIfAborted()
  const child = spawn(command, ['app-server', '--stdio'], {
    cwd: process.env.USERPROFILE, windowsHide: true, stdio: ['pipe', 'pipe', 'ignore']
  })
  const pending = new Map()
  let serial = 0
  let closed = false
  function close() {
    if (closed) return
    closed = true
    signal.removeEventListener('abort', close)
    for (const entry of pending.values()) entry.reject(new Error('Codex offline'))
    pending.clear()
    child.stdin.end()
    if (child.exitCode === null) setTimeout(() => child.kill(), 2000).unref()
    onEvent('offline', {})
  }
  signal.addEventListener('abort', close, { once: true })
  child.once('error', close)
  child.once('close', close)
  child.stdin.once('error', close)
  child.stdout.once('error', close)
  const write = data => child.stdin.write(JSON.stringify({ jsonrpc: '2.0', ...data }) + '\n')
  createInterface({ input: child.stdout }).on('line', line => {
    let data
    try { data = JSON.parse(line) } catch { return }
    if (!data || closed) return
    if (data.method) {
      if (data.id != null) {
        write({ id: data.id, error: { code: -32601, message: 'Remote approval unavailable' } })
      } else onEvent(data.method, data.params ?? {})
      return
    }
    const entry = pending.get(data.id)
    if (!entry) return
    pending.delete(data.id)
    if (data.error) entry.reject(new Error('Codex request failed'))
    else entry.resolve(data.result)
  }).once('close', close)
  function request(method, params) {
    if (closed) throw new Error('Codex offline')
    const id = ++serial
    const timer = setTimeout(close, 15000)
    return new Promise((resolve, reject) => {
      pending.set(id, { resolve, reject })
      write({ id, method, params })
    }).finally(() => clearTimeout(timer))
  }
  try {
    await request('initialize', { clientInfo: { name: 'sugardot_lan', title: 'SugarDot LAN', version: '1.4.0' },
      capabilities: { experimentalApi: true } })
    write({ method: 'initialized' })
    return request
  } catch (error) { close(); throw error }
}

const writing = new Set()
const active = thread => thread.status?.type === 'active'
const label = thread => (thread.name || thread.preview || '未命名对话').replace(/\s+/g, ' ').slice(0, 120)

function history(thread, before) {
  const messages = []
  let seq = 0
  let size = 0
  let more = false
  for (const turn of thread.turns ?? []) {
    for (const item of turn.items ?? []) {
      const user = item.type === 'userMessage'
      const text = user ? item.content.filter(block => block.type === 'text').map(block => block.text).join('')
        : item.type === 'agentMessage' ? item.text : ''
      if (!text || ++seq >= before) continue
      const body = text.length > 96000 ? text.slice(0, 96000) + '…' : text
      messages.push({ seq, role: user ? 'user' : 'assistant', text: body })
      size += body.length
      while (messages.length > 40 || size > 100000) {
        size -= messages.shift().text.length
        more = true
      }
    }
  }
  return { messages, more }
}

export function codexChannel(root, allowed, signal, start = appServer) {
  let server
  let models
  const known = new Map()
  const cursors = new Map([[0, undefined]])
  const requests = new Set()
  const project = `Codex · ${path.basename(root) || root}`
  const options = { cwd: root, sandbox: 'read-only', approvalPolicy: 'never' }
  const authorized = () => !signal.aborted && allowed()
  function event(method, params) {
    if (method === 'offline') {
      server = undefined
      for (const state of known.values()) {
        state.loaded = false
        state.usage = undefined
        state.running = false
        state.revision++
      }
    }
    const state = known.get(params.threadId)
    if (!state) return
    if (method === 'thread/tokenUsage/updated' && authorized()) {
      state.usage = params.tokenUsage
      state.revision++
    }
    if (method === 'turn/started') state.running = true
    if (method === 'turn/completed') state.running = false
    if (['turn/started', 'turn/completed', 'item/completed'].includes(method)) state.revision++
  }
  async function call(method, params) {
    if (!authorized()) throw new Error('locked')
    server ??= start(signal, event).catch(error => { server = undefined; throw error })
    const request = await server
    if (!authorized()) throw new Error('locked')
    return request(method, params)
  }
  const matches = thread => thread?.id && typeof thread.cwd === 'string' && path.relative(root, thread.cwd) === ''
  function remember(thread) {
    if (!matches(thread)) throw new Error('hidden')
    if (!known.has(thread.id)) known.set(thread.id, { revision: 0, running: false, loaded: false })
    return known.get(thread.id)
  }
  async function catalog() {
    const entries = []
    let cursor
    do {
      const page = await call('model/list', { limit: 100, cursor })
      for (const item of page.data) {
        if (!item.model || item.hidden) continue
        entries.push({ provider: 'codex', providerName: 'Codex', model: item.model, name: item.displayName || item.model,
          efforts: (item.supportedReasoningEfforts ?? []).map(option => ({ id: option.reasoningEffort, name: option.reasoningEffort })),
          effort: item.defaultReasoningEffort ?? '', defaultEffort: item.defaultReasoningEffort ?? '', isDefault: item.isDefault })
      }
      cursor = page.nextCursor
    } while (cursor && entries.length < 500)
    models = entries
    return entries
  }
  async function run(action, params) {
    if (!authorized()) return { error: 'locked' }
    if (path.relative(root, await realpath(root))) return { error: 'hidden' }
    if (action === 'models') return { models: await catalog() }
    if (action === 'list') {
      const offset = params.offset ?? 0
      if (!cursors.has(offset)) return { error: 'hidden' }
      const page = await call('thread/list', { cwd: root, archived: false, modelProviders: [],
        sourceKinds: ['cli', 'vscode', 'appServer'], limit: 40, cursor: cursors.get(offset) })
      const sessions = page.data.filter(matches).map(thread => ({
        id: thread.id, project, title: label(thread), updated: thread.updatedAt * 1000,
        running: remember(thread).running || active(thread)
      }))
      if (page.nextCursor) cursors.set(offset + 1, page.nextCursor)
      return { sessions, next: page.nextCursor ? offset + 1 : null }
    }
    if (action === 'create') {
      const projects = await call('project/list', { limit: 100 }).catch(() => ({ data: [] }))
      const matching = projects.data.filter(item => item.roots.some(entry => path.relative(root, entry.path) === ''))
      const result = await call('thread/start', { ...options, projectId: matching.length === 1 ? matching[0].id : undefined })
      const state = remember(result.thread)
      state.loaded = true
      state.fresh = true
      state.selected = { provider: 'codex', model: result.model, effort: result.reasoningEffort ?? '' }
      return { id: result.thread.id }
    }
    const { id, text, requestId } = params
    const state = known.get(id)
    if (!state) return { error: 'hidden' }
    if (action === 'commands') return { commands: [] }
    const result = state.fresh ? { thread: { id, cwd: root, turns: [] } }
      : await call('thread/read', { threadId: id, includeTurns: action === 'read' })
    const thread = result.thread
    if (!matches(thread) || thread.id !== id) return { error: 'hidden' }
    const running = state.running || active(thread)
    const cursor = (thread.updatedAt ?? 0) * 1000 + state.revision
    if (action === 'status') return { running, cursor }
    if (action === 'read') {
      const last = thread.turns?.findLast(turn => turn.model)
      if (!state.selected) {
        const config = (await call('config/read', { cwd: root })).config
        const model = last?.model || config.model || (models ?? await catalog()).find(item => item.isDefault)?.model
        if (model) state.selected = { provider: 'codex', model, effort: last?.effort ?? config.model_reasoning_effort ?? '' }
      }
      const summary = params.metrics === 1 && params.before == null ? codexMetrics(thread, state.usage) : undefined
      const permissions = params.workspace === 1 ? { current: 'read-only', options: [], writable: false } : undefined
      return { ...history(thread, params.before ?? Infinity), running, cursor, selected: state.selected, summary, permissions }
    }
    if (running || writing.has(id)) return { error: 'busy' }
    if (action === 'select') {
      const entry = (models ?? await catalog()).find(item => item.model === params.model)
      if (params.provider !== 'codex' || !entry || params.effort && !entry.efforts.some(item => item.id === params.effort)) return { error: 'model' }
      state.selected = { provider: 'codex', model: entry.model, effort: params.effort || entry.effort }
      state.override = true
      return { selected: state.selected }
    }
    if (action !== 'send' || typeof text !== 'string' || !text.trim() || text.length > 32000 ||
        text.trimStart().startsWith('/') || typeof requestId !== 'string' || !/^[a-f0-9-]{36}$/.test(requestId)) return { error: 'unsupported' }
    if (requests.has(requestId)) return { error: 'busy' }
    writing.add(id)
    try {
      if (!state.loaded) {
        const resumed = await call('thread/resume', { ...options, threadId: id, excludeTurns: true })
        if (!matches(resumed.thread) || resumed.thread.id !== id || active(resumed.thread)) return { error: 'busy' }
        state.loaded = true
      }
      requests.add(requestId)
      state.running = true
      state.fresh = false
      const route = state.override ? { model: state.selected.model, effort: state.selected.effort || undefined } : {}
      await call('turn/start', { threadId: id, input: [{ type: 'text', text }], ...route })
      return { accepted: true }
    } catch (error) {
      state.running = false
      throw error
    } finally { writing.delete(id) }
  }
  return async (action, params = {}) => {
    try {
      const result = await run(action, params)
      return authorized() ? result : { error: 'locked' }
    } catch { return { error: authorized() ? 'unavailable' : 'locked' } }
  }
}
