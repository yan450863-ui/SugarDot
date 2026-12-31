import { projectDirectory, projectFolders } from './previews.js'
import { randomUUID } from 'node:crypto'
import { execFile, spawn } from 'node:child_process'
import { realpath } from 'node:fs/promises'
import path from 'node:path'
import { createInterface } from 'node:readline'
import { promisify } from 'node:util'
import { codexMetrics } from './metrics.js'
import { mobileTool } from './mobile-tools.js'
import { messageFiles } from './previews.js'
import { projectFiles } from './lan-files.js'
import { mobileInbox } from './mobile-inbox.js'

class CodexError extends Error {
  constructor(code, message = code) {
    super(message)
    this.code = code
  }
}

export async function executable() {
  const shell = path.join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
  const script = '[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)\n' +
    '    $package = Get-AppxPackage -Name OpenAI.Codex | Select-Object -First 1\n' +
    "    if ($package) { Join-Path $package.InstallLocation 'app\\resources\\codex.exe' }\n" +
    "    else { (Get-Command codex.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source }"
  const { stdout } = await promisify(execFile)(shell, ['-NoProfile', '-NonInteractive', '-Command', script],
    { windowsHide: true, timeout: 8000, cwd: process.env.SystemRoot })
  const binary = stdout.trim()
  if (!path.isAbsolute(binary)) throw new CodexError('unavailable', 'Codex unavailable')
  return binary
}

export async function appServer(signal, onEvent, binary = undefined) {
  const command = binary ?? await executable()
  signal.throwIfAborted()
  const child = spawn(command, ['app-server', '--stdio'], {
    cwd: process.env.USERPROFILE, windowsHide: true, stdio: ['pipe', 'pipe', 'ignore']
  })
  return rpcClient(signal, onEvent, {
    send: line => child.stdin.write(line + '\n'),
    listen(receive, close) {
      for (const stream of [child, child.stdin, child.stdout]) stream.once('error', close)
      child.once('close', close)
      createInterface({ input: child.stdout }).on('line', receive).once('close', close)
    },
    end() {
      child.stdin.end()
      if (child.exitCode === null) setTimeout(() => child.kill(), 2000).unref()
    },
  })
}

// The launcher supplies a private, authenticated loopback server. Never accept
// an endpoint from mobile RPC or fall back to a second writer on failure.
export function sharedAppServer(port, token) {
  if (!Number.isInteger(port) || port < 1 || port > 65535 || typeof token !== 'string' ||
      !/^[A-Za-z0-9_-]{43,128}$/.test(token)) throw new CodexError('unavailable')
  return async (signal, onEvent) => {
    signal.throwIfAborted()
    const ws = new WebSocket('ws://127.0.0.1:' + port, { headers: { Authorization: 'Bearer ' + token } })
    const opening = AbortSignal.any([signal, AbortSignal.timeout(5000)])
    await new Promise((resolve, reject) => {
      const fail = () => { ws.close(); reject(new CodexError('offline')) }
      opening.addEventListener('abort', fail, {once:true})
      ws.addEventListener('error', fail, {once:true})
      ws.addEventListener('open', () => {
        opening.removeEventListener('abort', fail)
        ws.removeEventListener('error', fail)
        resolve()
      }, {once:true})
    })
    if (signal.aborted) { ws.close(); signal.throwIfAborted() }
    return rpcClient(signal, onEvent, {
      shared: true,
      send: line => ws.send(line),
      listen(receive, close) {
        ws.addEventListener('message', e => receive(e.data))
        ws.addEventListener('close', close, {once:true})
        ws.addEventListener('error', close, {once:true})
      },
      end: () => ws.close(),
    })
  }
}

async function rpcClient(signal, onEvent, transport) {
  const pending = new Map()
  let serial = 0
  let closed = false

  function close(reason = 'offline') {
    if (closed) return
    closed = true
    signal.removeEventListener('abort', close)
    for (const entry of pending.values()) entry.reject(new CodexError('offline', 'Codex offline'))
    pending.clear()
    transport.end()
    onEvent(reason === 'released' ? 'released' : 'offline', {})
  }

  signal.addEventListener('abort', close, { once: true })

  const write = data => {
    if (!closed) transport.send(JSON.stringify({ jsonrpc: '2.0', ...data }))
  }
  transport.listen(line => {
    let data
    try { data = JSON.parse(line) } catch { return }
    if (!data || closed) return
    if (data.method) {
      if (data.id != null) {
        const respond = decision => write({ id: data.id, result: { decision } })
        if (onEvent(data.method, data.params ?? {}, { id: data.id, respond, shared: transport.shared }) === true) return
        if (transport.shared) return // another client can own this request
        write({ id: data.id, error: { code: -32601, message: 'Unsupported Codex bridge request' } })
      } else onEvent(data.method, data.params ?? {})
      return
    }
    const entry = pending.get(data.id)
    if (!entry) return
    pending.delete(data.id)
    if (data.error) {
      const message = typeof data.error.message === 'string' ? data.error.message : 'Codex request failed'
      const code = data.error.code === -32601 ? 'unsupported' : /already has an active writer/i.test(message) ? 'writer' : 'unavailable'
      entry.reject(new CodexError(code, message))
    } else entry.resolve(data.result)
  }, close)

  function request(method, params, timeoutMs = 30_000) {
    if (closed) throw new CodexError('offline', 'Codex offline')
    const id = ++serial
    let timer
    const promise = new Promise((resolve, reject) => {
      pending.set(id, { resolve, reject })
      timer = setTimeout(() => {
        pending.delete(id)
        close()
        reject(new CodexError('unavailable', 'Codex request timed out'))
      }, timeoutMs)
      write({ id, method, params })
    })
    return promise.finally(() => clearTimeout(timer))
  }

  try {
    await request('initialize', {
      clientInfo: { name: 'sugardot_lan', title: 'SugarDot LAN', version: '1.6.0' },
      capabilities: { experimentalApi: true },
    })
    write({ method: 'initialized' })
    request.shared = !!transport.shared
    request.releaseIdle = () => {
      if (closed || pending.size) return false
      close('released')
      return true
    }
    return request
  } catch (error) {
    close()
    throw error
  }
}

const active = thread => ['active', 'running', 'inProgress'].includes(thread?.status?.type)
const label = thread => (thread.name || thread.preview || '未命名对话').replace(/\s+/g, ' ').slice(0, 120)
const validRequestId = value => typeof value === 'string' && /^[a-f0-9-]{36}$/.test(value)
const validBefore = value => value == null || Number.isSafeInteger(value) && value >= 0

function inside(root, directory) {
  if (!directory || !path.isAbsolute(directory)) return false
  const relative = path.relative(root, directory)
  return relative === '' || !path.isAbsolute(relative) &&
    relative !== '..' && !relative.startsWith('..' + path.sep)
}

function history(thread, before, rich = false, files = false, root, wide, offset) {
  const messages = []
  let seq = offset ?? 0
  let size = 0
  let more = false
  for (const turn of thread.turns ?? []) {
    for (const item of turn.items ?? []) {
      const user = item.type === 'userMessage'
      const tool = rich ? mobileTool(item) : null
      // Only the public summary belongs on the phone. Never emit reasoning content.
      const summary = rich && item.type === 'reasoning' && Array.isArray(item.summary)
        ? item.summary.filter(s => typeof s === 'string').join('\n\n') : ''
      const text = user
        ? (item.content ?? []).filter(block => block.type === 'text').map(block => block.text).join('')
        : item.type === 'agentMessage' ? item.text : summary || tool?.title || tool?.kind || ''
      const refs = files && !summary ? messageFiles(thread.cwd,text || '',user ? item.content : [item],root,wide) : []
      if (!text && !refs.length) {
        if (offset != null) seq++ // Paged positions count raw items, including hidden ones.
        continue
      }
      if (++seq >= before) continue
      const body = !text ? refs[0].name : text.length > 96_000 ? text.slice(0, 96_000) + '…' : text
      messages.push({ seq, role: user ? 'user' : tool ? 'tool' : 'assistant', text: body, itemId: item.id, ...(refs.length ? {attachments:refs} : {}),
        ...(rich ? {turnId:turn.id, phase:summary ? 'reasoning_summary' : item.phase, tool:tool ?? undefined} : {}) })
      size += body.length
      while (messages.length > 40 || size > 100_000) {
        size -= messages.shift().text.length
        more = true
      }
    }
  }
  return { messages, more }
}

export function codexChannel(root, allowed, signal, start = appServer, controls = () => false, fullAllowed = () => false, uploads = () => false, extraRoots = [], preview = () => false, allFolders = () => false, allSessions = () => false) {
  const rootPath = path.resolve(root)
  const files = projectFiles(signal, rootPath, allFolders)
  const roots = [rootPath, ...extraRoots].map(p => path.resolve(p)).sort((a,b) => b.length-a.length)
  const projectRoot = dir => roots.find(base => inside(base,dir))
  let rootReal
  let server
  let models
  const known = new Map()
  const cursors = new Map([[0, undefined]])
  const requests = new Map()
  const writing = new Set()
  const project = 'Codex · ' + (path.basename(rootPath) || rootPath)
  // Only affects our own unsubscribed threads, never a desktop subscription.
  const unloadConfig = { thread_unload_delay_secs: 1 }
  const options = { cwd: rootPath, sandbox: 'read-only', approvalPolicy: 'never', config: unloadConfig }
  const authorized = () => !signal.aborted && allowed()
  const inbox = mobileInbox(signal, () => authorized() && uploads(), true)
  let watch
  function push(state, threadId) {
    const frame = state.frame
    if (!frame || watch?.id !== threadId || !authorized() || !state.turn) return
    watch.notify({ turn: state.turn, item: frame.item, text: frame.text, ...(frame.phase && {phase:frame.phase}) })
  }
  function clearFrame(state) {
    clearTimeout(state.frame?.timer)
    state.frame = undefined
  }

  const pending = new Map()
  const canEdit = () => authorized() && controls()
  function syncPolicy(state, policy) {
    state.applied = policy
    state.write = policy === 'workspace-write' && canEdit()
    state.full = policy === 'danger-full-access' && canEdit() && fullAllowed()
    if (!state.write) clearApprovals(entry => entry.state === state, 'decline')
  }
  function permissions(state) {
    const writable = canEdit()
    const full = writable && fullAllowed()
    return { codex: true, applied: state.applied, persistent: true,
      current: full && state.full ? 'danger-full-access' : writable && state.write ? 'workspace-write' : 'read-only',
      options: writable ? ['read-only', 'workspace-write', ...(full ? ['danger-full-access'] : [])] : [], writable }
  }
  function finish(entry, decision) {
    if (!pending.delete(entry.view.key)) return
    entry.state.revision++
    if (decision) entry.respond(decision)
  }
  function clearApprovals(match, decision) {
    for (const entry of pending.values()) if (match(entry)) finish(entry, decision)
  }
  signal.addEventListener('abort', () => clearApprovals(() => true, 'decline'), { once: true })
  function approval(method, params, request, state) {
    if (request.shared && (!state?.echo || state.echo.turn !== params.turnId)) return true
    const command = method === 'item/commandExecution/requestApproval'
    if (!command && method !== 'item/fileChange/requestApproval') return false
    const deny = () => { request.respond('decline'); return true }
    if (!canEdit() || !state?.write || !state.running || !state.turn || state.turn !== params.turnId ||
        !params.itemId || pending.size >= 16) return deny()
    const changes = state.files?.get(params.itemId)
    const detail = command ? params.command : changes?.map(file => file.path + '\n' + file.diff).join('\n\n')
    if (!detail || typeof detail !== 'string' || detail.length > 48000 ||
        (!command && !changes.every(file => typeof file.path === 'string' && typeof file.diff === 'string'))) return deny()
    const view = { key: randomUUID(), kind: command ? 'command' : 'file', detail,
      cwd: params.cwd || rootPath, reason: params.reason || '', grantRoot: params.grantRoot || '',
      network: params.networkApprovalContext ? JSON.stringify(params.networkApprovalContext) : '',
      session: !params.networkApprovalContext && !params.grantRoot && (!command || (params.kind ?? 'command') === 'command') }
    const entry = { state, view, turn: params.turnId, itemId: params.itemId, ...request }
    // Explicit decisions, turn completion and revocation resolve approvals, not link loss.
    pending.set(view.key, entry)
    state.revision++
    return true
  }

  async function canonicalRoot() {
    rootReal ??= await realpath(rootPath)
    return rootReal
  }

  async function visibleThread(thread) {
    if (!thread?.id || typeof thread.cwd !== 'string' || !path.isAbsolute(thread.cwd)) return false
    try {
      if (allSessions()) return true
      const selected = projectRoot(thread.cwd)
      return !!selected && inside(selected, await realpath(thread.cwd))
    } catch { return false }
  }

  function remember(thread) {
    let state = known.get(thread.id)
    if (!state) {
      state = {
        revision: 0,
        running: false,
        loaded: false,
        fresh: false,
        selected: undefined,
        usage: undefined,
      }
      known.set(thread.id, state)
    }
    return state
  }

  function check() {
    if (!authorized()) throw new CodexError('locked')
  }

  function finishTurn(id, state, turn) {
    const current = state.turn ?? state.echo?.turn
    if (!turn || (current && current !== turn)) return
    state.activeTools?.clear()
    clearFrame(state)
    state.echo = undefined
    if (state.loaded && state.running && authorized()) {
      if (!state.attached && !state.synced) releaseThread(id, state)
      releaseWhenIdle(server)
    }
    clearApprovals(e => e.state === state, 'decline')
    state.running = false
    state.turn = undefined
    state.files?.clear()
    state.revision++
  }

  const terminal = turn => ['completed','interrupted','failed'].includes(turn?.status)
  const stamp = turn => turn?.id && [turn.id, turn.status, turn.completedAt].join(':')

  // Timestamps are only precise to a second. Continuations may have no user item.
  async function tail(id, full = false) {
    try {
      const page = await call('thread/turns/list', { threadId: id, limit: 2,
        itemsView: full ? 'full' : 'notLoaded', deferImages: true }, 5000)
      return page?.data ?? []
    } catch { return [] } // Older services still support thread/read.
  }

  function reconcile(thread, state, latest, previous) {
    const id = thread.id
    const current = state.turn ?? state.echo?.turn
    const matching = [latest, previous].find(turn => turn?.id === current)
    if (!writing.has(id) && current && terminal(matching)) {
      finishTurn(id, state, current)
    }
    state.running = Boolean(state.turn || state.echo || writing.has(id) || active(thread))
  }

  async function completeHistory(thread, state) {
    const last = thread.turns?.at(-1)
    if (!active(thread) && (!state.lastRead || stamp(last) !== state.lastRead || state.lastRead !== state.observed || state.running || state.turn || state.echo)) {
      const [latest, previous] = await tail(thread.id, true)
      if (terminal(latest) && latest.id && Array.isArray(latest.items)) {
        // Never splice pages across a gap or replace a newer turn with a stale one.
        if (last?.id === latest.id && latest.items.length >= (last.items?.length ?? 0)) {
          thread = { ...thread, turns: [...thread.turns.slice(0,-1), latest] }
        } else if (last?.id && previous?.id === last.id && latest.id !== last.id) {
          thread = { ...thread, turns: [...thread.turns, latest] }
        }
      }
    }
    const latest = thread.turns?.at(-1)
    reconcile(thread, state, latest, thread.turns?.at(-2))
    state.lastRead = stamp(latest)
    return thread
  }

  function event(method, params, request) {
    if (method === 'released') {
      server = undefined
      for (const state of known.values()) {
        state.loaded = false
        state.revision++
      }
      return
    }
    if (request) return approval(method, params, request, known.get(params.threadId))
    if (method === 'offline') {
      server = undefined
      clearApprovals(() => true)
      for (const state of known.values()) {
        clearFrame(state)
        state.attached = false
        state.applied = undefined
        state.echo = undefined
        state.write = false
        state.full = false
        state.turn = undefined
        state.files?.clear()
        state.loaded = false
        state.usage = undefined
        state.running = false
        state.revision++
      }
      return
    }
    const threadId = params.threadId ?? params.thread?.id ?? params.turn?.threadId
    const state = known.get(threadId)
    if (!state) return
    if (method === 'thread/settings/updated' && state.loaded && authorized()) {
      const settings = params.threadSettings
      if (!settings?.sandboxPolicy) return
      syncPolicy(state, policyOf(settings))
      state.policyRevision = (state.policyRevision ?? 0) + 1
      state.revision++
      return
    }
    if (method === 'thread/closed') {
      clearFrame(state)
      clearApprovals(e => e.state === state, 'decline')
      state.turn = state.echo = undefined
      state.running = false
      state.files?.clear()
      detach(state)
      return
    }
    if (method === 'thread/tokenUsage/updated' && authorized()) {
      state.usage = params.tokenUsage
      state.revision++
    }
    if (method === 'serverRequest/resolved') clearApprovals(e => e.state === state && e.id === params.requestId)
    if (method === 'turn/started') {
      state.activeTools = new Map()
      clearFrame(state)
      state.running = true
      clearApprovals(e => e.state === state && e.turn !== params.turn?.id, 'decline')
      if (params.turn?.id && state.echo && state.echo.turn !== params.turn.id) state.echo = undefined
      state.turn = params.turn?.id ?? state.echo?.turn
      state.files = new Map()
    }
    const summaryDelta = method === 'item/reasoning/summaryTextDelta'
    if ((method === 'item/agentMessage/delta' || summaryDelta) && state.turn && params.turnId === state.turn &&
        params.itemId && typeof params.delta === 'string' && authorized()) {
      if (state.frame?.item !== params.itemId) {
        clearFrame(state)
        state.frame = { item: params.itemId, text: '', phase: summaryDelta ? 'reasoning_summary' : undefined }
      }
      const frame = state.frame
      if (frame.text.length >= 96000) return
      if (summaryDelta && frame.summaryIndex !== params.summaryIndex) {
        if (frame.text) frame.text += '\n\n'
        frame.summaryIndex = params.summaryIndex
      }
      frame.text += params.delta.slice(0, 96000 - frame.text.length)
      frame.timer ??= setTimeout(() => {
        frame.timer = undefined
        push(state, threadId)
      }, 70)
    }
    if (params.turnId === state.turn && params.item?.id && authorized()) {
      if (method === 'item/started') {
        const tool = mobileTool(params.item,true)
        if (tool) {
          state.activeTools ??= new Map()
          state.activeTools.set(params.item.id,tool)
        }
      } else if (method === 'item/completed') state.activeTools?.delete(params.item.id)
    }
    if (method === 'item/started' && params.item?.type === 'fileChange' && params.turnId === state.turn && Array.isArray(params.item.changes)) {
      state.files?.set(params.item.id, params.item.changes)
    }
    if (method === 'item/completed') {
      if (state.frame && state.frame.item === params.item?.id) {
        push(state, threadId)
        clearFrame(state)
      }
      state.files?.delete(params.item?.id)
      clearApprovals(e => e.state === state && e.itemId === params.item?.id, 'decline')
    }
    if (method === 'turn/completed') finishTurn(threadId, state, params.turn?.id)
    if (method === 'thread/status/changed') state.revision++
    if (['turn/started', 'item/completed', 'item/started'].includes(method)) state.revision++
  }

  async function releaseThread(id, state) {
    if (!state.loaded || !server) return
    state.loaded = false
    const owner = server
    try {
      const rpc = await owner
      if (server === owner && authorized()) await rpc('thread/unsubscribe', { threadId: id })
    } catch {
      // Older servers can still release the private process once all turns drain.
      releaseWhenIdle(owner)
    }
  }

  async function releaseWhenIdle(owner) {
    const rpc = await owner
    if (!rpc?.releaseIdle) return
    function attempt() {
      if (!authorized() || server !== owner || pending.size ||
          [...known.values()].some(s => s.turn || s.running || s.echo || s.attached || s.synced && s.loaded)) return
      if (writing.size || !rpc.releaseIdle()) setTimeout(attempt, 350).unref()
    }
    setTimeout(attempt, 250).unref()
  }

  async function call(method, params, timeoutMs = 30_000) {
    check()
    server ??= start(signal, event).catch(error => {
      server = undefined
      throw error
    })
    const request = await server
    check()
    return request(method, params, timeoutMs)
  }

  async function readThread(id, includeTurns) {
    const result = await call('thread/read', { threadId: id, includeTurns }, includeTurns ? 20_000 : 10_000)
    const thread = result?.thread
    if (!thread || thread.id !== id || !await visibleThread(thread)) throw new CodexError('hidden')
    return thread
  }

  // Keep Codex cursors on the desktop. The phone uses numeric message positions
  // both for paging and to keep already visible rows in place on refresh.
  async function recentHistory(thread, state, params) {
    const {before} = params
    const saved = state.pages?.get(before)
    if (before != null && !saved) {
      if (state.newest) throw new CodexError('expired')
      return
    }
    let slice
    try {
      slice = await call('thread/items/list', {threadId:thread.id, sortDirection:'desc',
        limit:36, cursor:saved?.cursor}, 12_000)
    } catch (error) {
      if (error.code === 'unsupported' || /unknown (?:variant|method)|method not found|unsupported method|unexpected method/i.test(error.message)) return
      throw error
    }
    if (!Array.isArray(slice?.data)) return
    const rows = slice.data
    let end = saved?.end
    if (!saved?.cursor) {
      const anchor = state.newest
      const overlap = anchor ? rows.findIndex(r => r.turnId === anchor.turn && r.item.id === anchor.id) : -1
      end = (anchor?.seq ?? 1_000_000_000) + (overlap < 0 ? rows.length : overlap)
      if (rows.length) state.newest = {seq:end, turn:rows[0].turnId, id:rows[0].item.id}
    }
    const turns = []
    for (const {turnId, item} of rows.reverse()) {
      if (turns.at(-1)?.id !== turnId) turns.push({id:turnId, items:[]})
      turns.at(-1).items.push(item)
    }
    thread.turns = turns
    const base = end - rows.length
    const page = history(thread, before ?? Infinity, params.tools === 1, !!preview(), rootPath, allFolders(), base)
    if (page.more || slice.nextCursor) {
      // A large message can fill the phone byte budget partway through a slice.
      const key = page.messages[0]?.seq ?? base + 1
      state.pages ??= new Map()
      state.pages.set(key, page.more ? {cursor:saved?.cursor, end} : {cursor:slice.nextCursor, end:base})
      page.webBefore = key
      page.more = true
    }
    if (before == null) {
      const [latest, previous] = await tail(thread.id)
      reconcile(thread, state, latest, previous)
      state.lastRead = stamp(latest)
      if (latest && latest.id === turns.at(-1)?.id) turns.at(-1).status = latest.status
    }
    return page
  }

  async function acquire(id, cwd, state, timeout = 60_000) {
    if (state.loaded) return
    const shared = (await server)?.shared
    const revision = state.policyRevision
    const resumed = await call('thread/resume', { threadId: id, excludeTurns: true,
      ...(shared ? {} : {cwd, config: unloadConfig}) }, timeout)
    if (!resumed?.thread || resumed.thread.id !== id || !await visibleThread(resumed.thread)) throw new CodexError('hidden')
    if (revision === state.policyRevision) {
      if (shared) syncPolicy(state, policyOf(resumed))
      else state.applied = policyOf(resumed)
    }
    state.loaded = true
    if (active(resumed.thread)) throw new CodexError('busy')
  }

  function policyOf(result) {
    const sandbox = result.sandboxPolicy?.type ?? result.sandbox?.type
    if (sandbox === 'readOnly') return 'read-only'
    if (sandbox === 'workspaceWrite') return 'workspace-write'
    if (sandbox === 'dangerFullAccess') return 'danger-full-access'
    return undefined
  }

  function scopedSandbox(write, cwd) {
    return write ? { type: 'workspaceWrite', writableRoots: [cwd], excludeSlashTmp: true,
      excludeTmpdirEnvVar: true, networkAccess: false } : { type: 'readOnly', networkAccess: false }
  }

  function detach(state) {
    state.full = false
    state.write = undefined
    state.applied = undefined
    state.attached = false
    state.synced = false
    state.loaded = false
    state.revision++
    if (server) releaseWhenIdle(server)
  }

  async function list(offset) {
    if (!Number.isSafeInteger(offset) || offset < 0) throw new CodexError('hidden')
    if (offset === 0) {
      cursors.clear()
      cursors.set(0, undefined)
    }
    if (!cursors.has(offset)) throw new CodexError('hidden')
    const page = await call('thread/list', {
      // Codex cwd filters are exact matches. Filter canonical paths here to include child projects.
      archived: false, modelProviders: [],
      sourceKinds: ['cli', 'vscode', 'appServer'], limit: 40, cursor: cursors.get(offset),
    })
    const sessions = []
    for (const thread of page?.data ?? []) {
      if (!await visibleThread(thread)) continue
      const state = remember(thread)
      const directory = allSessions() ? thread.cwd : await realpath(thread.cwd)
      const selected = projectRoot(directory)
      const relative = selected ? path.relative(selected, directory) : path.basename(directory)
      sessions.push({
        id: thread.id,
        project: !selected ? 'Codex · ' + relative : roots.length > 1 ? 'Codex · ' + path.join(path.basename(selected),relative) : relative ? 'Codex · ' + relative : project,
        title: label(thread),
        updated: Number(thread.updatedAt) * 1000 || 0,
        running: state.running || active(thread),
      })
    }
    if (page?.nextCursor) cursors.set(offset + 1, page.nextCursor)
    return { sessions, next: page?.nextCursor ? offset + 1 : null }
  }

  async function catalog() {
    const entries = []
    let cursor
    do {
      const page = await call('model/list', { limit: 100, cursor })
      for (const item of page?.data ?? []) {
        if (!item.model || item.hidden) continue
        entries.push({
          provider: 'codex',
          providerName: 'Codex',
          model: item.model,
          name: item.displayName || item.model,
          efforts: (item.supportedReasoningEfforts ?? []).map(option => ({
            id: option.reasoningEffort, name: option.reasoningEffort,
          })),
          effort: item.defaultReasoningEffort ?? '',
          defaultEffort: item.defaultReasoningEffort ?? '',
          isDefault: item.isDefault,
        })
      }
      cursor = page?.nextCursor
    } while (cursor && entries.length < 500)
    models = entries
    return entries
  }

  async function create(cwd) {
    check()
    const result = await call('thread/start', { ...options, cwd }, 60_000)
    const thread = result?.thread
    if (!thread?.id || !await visibleThread(thread)) throw new CodexError('hidden')
    const state = remember(thread)
    state.loaded = true
    state.applied = policyOf(result)
    state.fresh = false
    state.running = active(thread)
    return { id: thread.id }
  }

  async function selectedModel(state, thread) {
    if (state.selected) return state.selected
    const turns = thread.turns ?? []
    const last = [...turns].reverse().find(turn => turn.model || turn.effort || turn.reasoningEffort)
    const config = await call('config/read', { cwd: rootPath }).catch(() => ({ config: {} }))
    const model = last?.model || config.config?.model || (models ?? await catalog()).find(item => item.isDefault)?.model
    if (!model) return
    state.selected = {
      provider: 'codex',
      model,
      effort: last?.effort ?? last?.reasoningEffort ?? config.config?.model_reasoning_effort ?? '',
    }
    return state.selected
  }

  function rememberRequest(requestId, id, text, promise) {
    if (requests.size >= 1024) requests.delete(requests.keys().next().value)
    requests.set(requestId, { id, text, promise, accepted: false })
  }

  async function run(action, params) {
    check()
    const base = await canonicalRoot()
    if (!inside(base, await realpath(rootPath))) throw new CodexError('hidden')
    if (action === 'models') return { models: await catalog() }
    if (action === 'list') return list(params.offset ?? 0)
    if (action === 'projectFolders' || action === 'createInFolder') {
      const projects = [rootPath, ...extraRoots]
      const allowed = () => authorized() && preview()
      if (action === 'projectFolders') return projectFolders(projects, params, allowed)
      return create(await projectDirectory(projects, params, allowed))
    }
    if (action === 'create') return create(rootPath)
    const id = params.id
    if (typeof id !== 'string' || !id) throw new CodexError('hidden')
    let state = known.get(id)
    let loaded
    if (action === 'read' && !state) {
      loaded = await readThread(id, false)
      state = remember(loaded)
    }
    if (!state) throw new CodexError('hidden')
    if (action === 'commands') return { commands: [] }
    if (action === 'read' && !validBefore(params.before)) throw new CodexError('hidden')

    let thread
    if (action === 'read') {
      thread = loaded ?? (state.fresh
        ? { id, cwd: rootPath, turns: [] }
        : await readThread(id, false))
      const recent = !state.fresh && await recentHistory(thread, state, params)
      if (!recent) {
        if (!state.fresh) thread = await readThread(id, true)
        if (params.before == null) thread = await completeHistory(thread, state)
      }
      // Subscribe only on a common desktop server. Never claim an independent writer on open.
      if (params.syncPolicy === 1 && params.before == null && (await server)?.shared && !writing.has(id)) {
        state.synced = true
        if (!state.loaded) {
          writing.add(id)
          try { await acquire(id, await realpath(thread.cwd), state, 10_000) }
          catch (e) { if (e.code !== 'busy') throw e }
          finally { writing.delete(id) }
        }
      }
      const selected = await selectedModel(state, thread)
      const page = recent || history(thread, params.before ?? Infinity, params.tools === 1, !!preview(), rootPath, allFolders())
      const latest = thread.turns?.at(-1)
      if (params.before == null && params.stream === 1 && typeof params.notify === 'function') {
        watch = { id, notify: params.notify }
        push(state, id)
      }
      if (params.before == null && state.echo && (latest?.id !== state.echo.turn ||
          !latest.items?.some(item => item.type === 'userMessage'))) {
        page.messages.push({ seq: (page.messages.at(-1)?.seq ?? 0) + 1, role: 'user', text: state.echo.text })
      }
      const result = {
        ...page,
        uploadAllowed: !!uploads(),
        activeTools: params.tools === 1 && state.running && state.turn ? [...(state.activeTools?.values() ?? [])].slice(-6) : undefined,
        liveTurn: state.turn ?? state.echo?.turn,
        attached: Boolean(state.attached),

        interruptible: Boolean(state.echo?.turn && state.echo.turn === state.turn),
        failure: !state.running && latest?.status === 'failed' ? 'turn_failed' : undefined,
        running: state.running,
        cursor: Number(thread.updatedAt) * 1000 + state.revision,
        selected,
      }
      if (params.metrics === 1 && params.before == null) {
        result.summary = codexMetrics(thread, state.usage)
        if (recent?.more) {
          // A window of items cannot provide totals for the whole conversation.
          delete result.summary.turns
          delete result.summary.tools
          delete result.summary.compactions
        }
      }
      if (params.workspace === 1) {
        result.folder = path.basename(thread.cwd)
        result.preview = preview() ? 'available' : 'grant'
        result.downloads = !!preview()
        result.permissions = permissions(state)
        if (canEdit()) result.approval = [...pending.values()].find(e => e.state === state)?.view
      }
      return result
    }

    if (['files','preview','fileFetch','fileNext','fileCancel'].includes(action)) {
      if (!preview()) return {error:'files-locked'}
      const session = state.fresh ? { cwd:rootPath } : await readThread(id,false)
      const cwd = await realpath(session.cwd)
      if (!projectRoot(cwd) && !allFolders()) throw new CodexError('hidden')
      return files(cwd,action,params,()=>authorized() && preview() && known.get(id) === state)
    }
    if (['uploadStart','uploadChunk','uploadFinish','uploadCancel'].includes(action)) {
      if (!uploads()) return {error:'inbox_denied'}
      let cwd
      if (action==='uploadStart' || action==='uploadFinish') {
        thread = await readThread(id,false)
        if (active(thread) || state.turn || writing.has(id)) return {error:'busy'}
        cwd = await realpath(thread.cwd)
        if (!projectRoot(cwd) && !allFolders()) throw new CodexError('hidden')
      }
      try { return await inbox.transfer(action,params,cwd) }
      catch { return { error: uploads() ? 'upload_failed' : 'inbox_denied' } }
    }
    if (action === 'interrupt') {
      await readThread(id, false)
      if (!state.turn || state.turn !== params.turn || state.echo?.turn !== params.turn) throw new CodexError('expired')
      await call('turn/interrupt', { threadId: id, turnId: params.turn })
      // An acknowledgement alone is not proof of cancellation. Never repeat the interrupt.
      for (const wait of [0, 120, 300]) {
        if (state.turn !== params.turn) break
        if (wait) await new Promise(resolve => setTimeout(resolve, wait))
        const snapshot = await readThread(id, false)
        const [latest, previous] = await tail(id)
        if (state.turn !== params.turn) break
        // Idle after a targeted interrupt also covers servers that omit the aborted turn.
        if (snapshot.status?.type === 'idle' && (!latest || latest.status !== 'inProgress')) {
          finishTurn(id, state, params.turn)
        } else reconcile(snapshot, state, latest, previous)
      }
      return { accepted: true }
    }
    if (action === 'attach' || action === 'detach') {
      thread = await readThread(id, false)
      if (writing.has(id) || state.turn || state.echo || active(thread)) throw new CodexError('busy')
      if (action === 'detach') {
        if (state.attached) {
          writing.add(id)
          try {
            await releaseThread(id, state)
            detach(state)
          } finally { writing.delete(id) }
        }
        return { accepted: true }
      }
      writing.add(id)
      try {
        const cwd = await realpath(thread.cwd)
        if (!allSessions() && !projectRoot(cwd)) throw new CodexError('hidden')
        await acquire(id, cwd, state)
        if (state.write === undefined && !state.full && canEdit() && state.applied === 'workspace-write') state.write = true
        state.attached = true
        state.revision++
        return { accepted: true }
      } finally { writing.delete(id) }
    }
    if (action === 'permission' || action === 'approve') {
      thread = await readThread(id, false)
      if (!canEdit()) throw new CodexError('permission')
      if (action === 'permission') {
        if (state.running || active(thread) || writing.has(id)) throw new CodexError('busy')
        const policy = permissions(state)
        if (params.expected !== policy.current || !policy.options.includes(params.preset)) throw new CodexError('permission')
        if (params.preset === 'danger-full-access' && params.confirmFull !== true) throw new CodexError('permission')
        if ((await server)?.shared) {
          if (writing.has(id) || state.running) throw new CodexError('busy')
          writing.add(id)
          try {
            const cwd = await realpath(thread.cwd)
            if (!allSessions() && !projectRoot(cwd)) throw new CodexError('hidden')
            await acquire(id, cwd, state)
            if (!canEdit() || params.expected !== permissions(state).current) throw new CodexError('permission')
            if (state.running || state.turn) throw new CodexError('busy')
            const revision = state.policyRevision
            const write = params.preset === 'workspace-write'
            await call('thread/settings/update', { threadId: id, sandboxPolicy: params.preset === 'danger-full-access' ? {type:'dangerFullAccess'} : scopedSandbox(write, cwd),
              approvalPolicy: write ? 'on-request' : 'never', approvalsReviewer: 'user' })
            if (!canEdit() || !state.loaded || (state.policyRevision !== revision && state.applied !== params.preset)) {
              throw new CodexError('permission')
            }
            state.applied = params.preset
          } finally { writing.delete(id) }
        }
        syncPolicy(state, params.preset)
        state.revision++
        return { permissions: permissions(state) }
      }
      const entry = pending.get(params.key)
      if (!entry || entry.state !== state || !state.write || !state.running || state.turn !== entry.turn ||
          !['accept', 'decline', 'acceptForSession'].includes(params.decision) ||
          params.decision === 'acceptForSession' && !entry.view.session) throw new CodexError('expired')
      finish(entry, params.decision)
      return { accepted: true }
    }
    if (action === 'status') {
      thread = await readThread(id, false)
      let [latest, previous] = await tail(id)
      if (!latest && !active(thread) && (state.turn || state.echo)) {
        const snapshot = await readThread(id, true)
        latest = snapshot.turns?.at(-1)
        previous = snapshot.turns?.at(-2)
        thread = snapshot
      }
      if (latest?.id) {
        state.observed = stamp(latest)
        if (state.observed !== state.lastRead) state.revision++
      }
      reconcile(thread, state, latest, previous)
      return { approval: canEdit() ? [...pending.values()].find(e => e.state === state)?.view : undefined,
        filesAllowed: !!preview(), uploadAllowed: !!uploads(), controlsAllowed: canEdit(), fullAllowed: !!(canEdit() && fullAllowed()), running: state.running, cursor: Number(thread.updatedAt) * 1000 + state.revision }
    }
    if (!['send', 'select'].includes(action)) throw new CodexError('unsupported')

    if (action === 'select') {
      if (state.running || active(thread ?? await readThread(id, false))) throw new CodexError('busy')
      const entry = (models ?? await catalog()).find(item => item.model === params.model)
      if (params.provider !== 'codex' || !entry ||
        params.effort && !entry.efforts.some(item => item.id === params.effort)) throw new CodexError('model')
      state.selected = { provider: 'codex', model: entry.model, effort: params.effort || entry.effort }
      return { selected: state.selected }
    }

    // This endpoint only accepts text. Never silently send a caption without its file.
    if (['files','attachments','images','file','attachment'].some(key => {
      const value = params[key]
      return Array.isArray(value) ? value.length > 0 : value != null
    })) return { error: 'unsupported' }
    const { text, requestId, uploadId } = params
    if (uploadId != null && !validRequestId(uploadId)) return {error:'upload_failed'}
    if (typeof text !== 'string' || (!text.trim() && !uploadId) || text.length > 32_000 ||
      text.trimStart().startsWith('/') || !validRequestId(requestId)) throw new CodexError('unsupported')
    const previous = requests.get(requestId)
    if (previous) {
      if (previous.id !== id || previous.text !== text || previous.uploadId !== uploadId) throw new CodexError('unsupported')
      return previous.promise
    }
    thread = await readThread(id, false)
    state.running = Boolean(state.turn || state.echo || writing.has(id) || active(thread))
    if (state.running || writing.has(id)) throw new CodexError('busy')
    const cwd = await realpath(thread.cwd)
    if (!allSessions() && !projectRoot(cwd)) throw new CodexError('hidden')
    if (state.running || writing.has(id)) throw new CodexError('busy')
    writing.add(id)
    const operation = (async () => {
      try {
        await acquire(id, cwd, state)
        if (params.expectedPolicy && params.expectedPolicy !== permissions(state).current) throw new CodexError('permission')
        const revision = state.policyRevision
        state.running = true
        state.fresh = false
        const route = state.selected ? {
          model: state.selected.model,
          effort: state.selected.effort || undefined,
        } : {}
        const write = canEdit() && state.write
        if (state.full && (!canEdit() || !fullAllowed() || params.confirmFull !== true)) throw new CodexError('permission')
        const sandboxPolicy = state.full ? { type: 'dangerFullAccess' } : scopedSandbox(write, cwd)
        let prompt = text
        if (uploadId) {
          if (!uploads()) throw new CodexError('inbox_denied')
          try { prompt = await inbox.prompt(id,cwd,uploadId,text) }
          catch { throw new CodexError('upload_failed') }
        }
        if (revision !== state.policyRevision || (write && !canEdit()) || (state.full && !fullAllowed())) throw new CodexError('permission')
        const started = await call('turn/start', { threadId: id, cwd, input: [{ type: 'text', text:prompt }], ...route,
          sandboxPolicy, approvalPolicy: write ? 'on-request' : 'never', approvalsReviewer: 'user' }, 60_000)
        if (uploadId) inbox.consume(uploadId)
        if (state.running && started?.turn?.id && !terminal(started.turn) && (!state.turn || state.turn === started.turn.id)) {
          state.turn = started.turn.id
          state.echo = { turn: state.turn, text:prompt }
        }
        if (revision === state.policyRevision) state.applied = policyOf({sandbox: sandboxPolicy, approvalPolicy: write ? 'on-request' : 'never'})
        return { accepted: true }
      } catch (error) {
        if (!state.turn) {
          state.running = false
          if (state.loaded && server) releaseWhenIdle(server)
        }
        throw error
      } finally {
        writing.delete(id)
      }
    })()
    rememberRequest(requestId, id, text, operation)
    requests.get(requestId).uploadId = uploadId
    try {
      const result = await operation
      requests.get(requestId).accepted = true
      return result
    } catch (error) {
      if (requests.get(requestId)?.promise === operation) requests.delete(requestId)
      throw error
    }
  }

  const dispatch = async (action, params = {}) => {
    try {
      const response = await run(action, params)
      check()
      return response
    } catch (error) {
      if (error instanceof CodexError) return { error: error.code }
      return { error: authorized() ? 'unavailable' : 'locked' }
    }
  }
  dispatch.busy = () => writing.size > 0 || pending.size > 0 || [...known.values()].some(s => s.running && (s.turn || s.echo))
  return dispatch
}
