import { projectDirectory, projectFolders } from './previews.js'
import { realpath } from 'node:fs/promises'
import path from 'node:path'
import { mobileInbox } from './mobile-inbox.js'
import { desktopMetrics } from './metrics.js'
import { projectFiles } from './lan-files.js'
import { messageFiles, insideRoot as inside } from './previews.js'

const commands = new Set(['compact', 'goal'])

class DesktopError extends Error {}

function requireDesktop(condition, code = 'unavailable') {
  if (!condition) throw new DesktopError(code)
}

function selection(route) {
  if (!route?.provider || !route.model) return null
  return { provider: route.provider, model: route.model, effort: route.reasoningEffort ?? '' }
}

function message(event) {
  const { type, data, seq } = event
  if (type === 'command/run' && commands.has(data.name)) return { seq, role: 'command', text: `/${data.name} ${data.args ?? ''}`.trim() }
  if (type === 'command/done' && data.text) return { seq, role: 'result', text: data.text }
  const user = type === 'user/message' && data.source?.kind === 'user'
  if (!user && type !== 'assistant/message') return
  const content = user ? data.content : data.message?.content
  const text = content?.map(block => {
    if (block.type === 'text') return block.text
    if (block.type === 'image' || block.type === 'file') return `[${block.type}]`
    return ''
  }).join('').trim()
  if (text) return { seq, role: user ? 'user' : 'assistant', text }
}

function toolStatus({message, error}, name) {
  if (/REJECT|DENIED|NOT_AUTHORIZED/i.test(error?.code)) return 'rejected'
  if (!error && !message.isError) return 'done'
  // Older approvals used a fixed refusal message instead of an error code.
  const refusal = 'The call to "' + name + '" did not run because approval was not granted.'
  const content = message.content
  const text = Array.isArray(content) ? content.find(part => part?.type === 'text')?.text : content
  return [error?.reason, text].some(value => typeof value === 'string' && value.replace(/^Error: /, '').startsWith(refusal))
    ? 'rejected' : 'failed'
}

function history(events, before, tools, running, folder, base, wide) {
  // DSH exposes tool names and lifecycle only. Keep raw arguments and output on the desktop.
  const results = new Map()
  let closed
  const messages = []
  let remaining = 100_000
  for (let index = events.length - 1; index >= 0; index--) {
    const event = events[index]
    // Context pruning rewrites model history without adding a new message for the user.
    if (event.surfaceOp != null && event.surfaceOp !== 'append') continue
    if (tools && ['turn/end','turn/start','app/stopped','app/error'].includes(event.type)) {
      running = false
      closed = event.type === 'turn/start' ? undefined : event
      results.clear()
    }
    if (tools && event.type === 'tool/result' && event.data?.message?.toolCallId) {
      results.set(event.data.message.toolCallId, event)
      continue
    }
    if (event.seq >= before) {
      // A call on a newer page may reuse an older call's ID.
      if (tools && event.type === 'tool/call') results.delete(event.data.callId)
      continue
    }
    let item = message(event)
    if (folder && item && (item.role === 'user' || item.role === 'assistant')) {
      const refs = messageFiles(folder,item.text,event.data?.content ?? event.data?.message?.content,base,wide)
      if (refs.length) item.attachments = refs
    }
    if (tools && event.type === 'tool/call') {
      const {name, callId} = event.data
      const result = results.get(callId)
      if (!result && !running && !closed) continue
      const title = String(name || 'tool').slice(0, 128)
      const kind = ['shell','bash','exec'].includes(title) ? 'command' : 'tool'
      const status = result ? toolStatus(result.data, name) : closed ? 'stopped' : 'running'
      const end = (result ?? closed)?.time
      const tool = {kind,title,status}
      if (Number.isSafeInteger(event.time) && Number.isSafeInteger(end) && end >= event.time) tool.ms = end - event.time
      item = {seq:event.seq, role:'tool', text:'', tool}
      results.delete(callId)
    }
    if (tools && item?.role === 'assistant' && messages[0]?.role === 'tool') item.phase = 'commentary'
    if (!item) continue
    if (messages.length === 40 || messages.length && item.text.length > remaining) return { messages, more: true }
    if (item.text.length > remaining) item.text = item.text.slice(0, remaining) + '…'
    remaining -= item.text.length
    messages.unshift(item)
  }
  return { messages, more: false }
}

function availableCommands(ctx, agent) {
  return (ctx.get('commands')?.list(agent) ?? []).filter(command =>
    commands.has(command.name) && command.definitionId === `@deepseek-ai/dsh-command-${command.name}`
  ).map(command => command.name)
}

// Only offer presets whose real sandbox and approval contract matches the phone label.
function sessionPermissions(service, agent, projection, canControl) {
  try {
    const current = (agent && service?.current?.(agent.session)) ?? projection?.currentValue
    if (typeof current !== 'string' || !current) return
    const options = []
    if (service?.setPreset && service?.resolve) {
      for (const { value } of service.catalog().options) {
        if (!['read-only', 'workspace-write', 'danger-full-access'].includes(value)) continue
        const spec = service.resolve(value)
        if (spec.sandbox === value && (value === 'read-only' ||
          spec.approval === (value === 'workspace-write' ? 'ask' : 'never'))) options.push(value)
      }
    }
    return { current: ['read-only', 'workspace-write', 'danger-full-access', 'auto'].includes(current) ? current : 'custom',
      options, writable: !!(canControl && options.length) }
  } catch { return undefined }
}

const safeName = name => typeof name === 'string' && !name.includes('://') && name.trim() ? name.trim().slice(0, 100) : undefined

export function desktopChannel(ctx, root, authorized, signal, options = {}) {
  const files = projectFiles(signal, root, options.allFolders)
  const known = new Set()
  const canUpload = () => authorized() && Boolean(options.uploads?.())
  const inbox = mobileInbox(signal, canUpload, true)
  const writing = new Set()
  const cached = new Map()
  const labels = new Map()
  let catalogRequest
  const allSessions = options.allSessions ?? (() => false)

  function check() {
    requireDesktop(!signal.aborted && authorized(), 'locked')
  }

  function visible(id, origin) {
    const archived = ctx.get('workspaceRegistry')?.archivedSessionIds
    return Array.isArray(archived) && !archived.includes(id) && origin !== 'subagent' && origin !== 'side' &&
      typeof id === 'string' && !id.startsWith('sugardot_')
  }

  function inScope(directory) {
    return allSessions() ? typeof directory === 'string' && path.isAbsolute(directory) : inside(root, directory)
  }

  async function checkPath(directory) {
    const resolved = await realpath(directory)
    requireDesktop(inScope(directory) && inScope(resolved), 'hidden')
  }

  function listable(row) {
    return !row.blank && visible(row.sessionId, row.origin) && inScope(row.cwd) &&
      (!row.parentSessionId || row.origin === 'rewind')
  }

  async function list(controller, query, offset) {
    requireDesktop(Number.isSafeInteger(offset) && offset >= 0)
    const { items } = await controller.list({}, signal)
    const matching = items.filter(listable)
    const page = matching.slice(offset, offset + 40)
    const titles = await query.readTitleSnapshots(page.map(row => row.sessionId), signal)
    const registry = ctx.get('workspaceRegistry')
    const spaces = allSessions() ? registry.list?.() ?? [] : []
    const defaultId = registry.defaultWorkspaceId ?? registry.state?.defaultWorkspaceId
    const owners = new Map()
    const label = space => space.title?.trim() || path.basename(space.path) || space.path
    for (const space of spaces) {
      if (space.id === defaultId || (!defaultId && label(space) === 'default-workspace')) continue
      const name = label(space)
      const same = spaces.filter(other => label(other) === name)
      let project = name
      if (same.length > 1) {
        const parent = path.basename(path.dirname(space.path))
        const unique = parent && !same.some(other => other !== space && path.basename(path.dirname(other.path)) === parent)
        project += ' · ' + (unique ? parent : same.indexOf(space) + 1)
      }
      for (const id of space.sessionIds) owners.set(id, { project, projectId: space.id })
    }
    const sessions = []
    for (const [index, row] of page.entries()) {
      const snapshot = titles[index]?.value
      if (!snapshot || snapshot.session.id !== row.sessionId || !visible(row.sessionId, snapshot.session.origin)) continue
      try {
        await checkPath(snapshot.session.cwd)
      } catch { continue }
      known.add(row.sessionId)
      const live = ctx.agents.get(row.sessionId)
      sessions.push({ id: row.sessionId, title: (snapshot.title?.title?.trim() || row.title?.trim() || '').slice(0, 160), running: live ? live.status === 'running' : Boolean(row.running),
        ...(owners.get(row.sessionId) ?? { project: allSessions() ? '' : path.relative(root, snapshot.session.cwd) || path.basename(root) }),
        updated: Number(new Date(row.updatedAt)) || 0 })
    }
    return { sessions, next: offset + page.length < matching.length ? offset + page.length : null }
  }

  async function describe(selected) {
    if (!selected) return
    const entry = cached.get(selected.provider)?.find(item => item.model === selected.model)
    if (entry) return Object.assign(selected, { name: entry.name, providerName: entry.providerName,
      window: entry.window, defaultEffort: entry.defaultEffort })
    const llm = ctx.get('llm')
    if (!llm?.resolveModelInfo) return
    const key = JSON.stringify([selected.provider, selected.model])
    const hit = labels.get(key)
    if (hit && Date.now() - hit.at < 30000) return Object.assign(selected, hit.label)
    let timer
    try {
      // Resolve only the active model. The full catalog is fetched when the picker opens.
      const [info, providers] = await Promise.race([
        Promise.all([llm.resolveModelInfo(selected.provider, selected.model), llm.listProviders?.()]),
        new Promise((_, reject) => { timer = setTimeout(() => reject(new Error('metadata timeout')), 700) }),
      ])
      const provider = Array.isArray(providers) && providers.find(p => p.id === selected.provider)
      const window = info?.contextWindow ?? info?.context?.contextWindow
      const label = { name: safeName(info?.name) ?? selected.model, providerName: safeName(provider?.name ?? provider?.displayName),
        window: Number.isSafeInteger(window) && window > 0 ? window : undefined,
        defaultEffort: safeName(info?.reasoning?.defaultEffort) }
      if (labels.size >= 64) labels.delete(labels.keys().next().value)
      labels.set(key, { label, at: Date.now() })
      Object.assign(selected, label)
    } catch { /* a missing display label must never block reading the original thread */ }
    finally { clearTimeout(timer) }
  }

  async function read(query, id, before, metrics = false, client = {}) {
    // Ask for native pressure and composition only for a new client's latest page.
    // Older SDKs may support events but not projections.
    let observation
    if (metrics && before === Infinity) {
      try { observation = await query.observeSession(id, { projectionMode: 'all', signal }) }
      catch { check() }
    }
    observation ??= await query.observeSession(id, { projectionMode: 'none', signal })
    try {
      const { header, events } = observation
      requireDesktop(header.id === id && visible(id, header.origin), 'hidden')
      const paths = new Set([header.cwd])
      let lastFolder = header.cwd
      let route
      for (const event of events) {
        if (event.type === 'working-directory/change') { lastFolder = event.data.cwd; paths.add(lastFolder) }
        if (event.type === 'model/selection') route = event.data
        if (event.type === 'request/header' && event.data.header?.config?.model) route = event.data.header.config
      }
      for (const directory of paths) await checkPath(directory)
      const agent = ctx.agents.get(id)
      const folder = agent ? ctx.workingDirectory.get(agent.session) : lastFolder
      if (agent) await checkPath(folder)
      requireDesktop(visible(id, header.origin), 'hidden')
      check()
      // Sharing all conversations never implies access to all folders, or control of their permissions.
      const withinProject = inside(root, header.cwd) && inside(root, folder) &&
        inside(root, await realpath(header.cwd)) && inside(root, await realpath(folder))
      if (before === scopeOnly) return { folder, withinProject, origin: header.origin }
      const page = history(events, before, client.tools === 1, agent?.status === 'running',
        options.files?.() ? folder : null, root, options.allFolders?.())
      if (before === Infinity && options.uploads && client.workspace === 1) page.uploadAllowed = canUpload()
      if (metrics) {
        const summary = desktopMetrics(events, observation.projections?.values, page.messages, before === Infinity ? client.zone : undefined)
        if (before === Infinity) page.summary = summary
      }
      const selected = selection(agent?.model.current() ?? route ?? ctx.get('agentDefaultModel')?.currentSelection())
      if (metrics && before === Infinity) await describe(selected)
      if (client.workspace === 1 && before === Infinity) {
        const grants = options.controls?.() && withinProject
        page.permissions = sessionPermissions(ctx.get('permissionPresets'), agent, observation.projections?.values?.permissions, grants)
        page.downloads = Boolean(options.files?.())
        page.preview = options.files?.() ? 'available' : withinProject ? 'grant' : 'outside'
        page.folder = path.basename(folder) || undefined
      }
      requireDesktop(visible(id, header.origin), 'hidden')
      return { ...page, running: agent?.status === 'running', cursor: observation.cursor, selected }
    } finally { observation[Symbol.dispose]() }
  }

  async function loadModels(controller) {
    const llm = ctx.get('llm')
    const failures = []
    let providers
    try { providers = await llm?.listProviders?.() } catch { failures.push({ provider: 'llm' }) }
    const direct = Array.isArray(providers) && providers.length && llm.listModels
    if (!direct) providers = (await controller.modelCatalog()).groups
    const groups = await Promise.all(providers.map(async provider => {
      let timer
      try {
        const timeout = new Promise((resolve, reject) => {
          timer = setTimeout(() => reject(new Error('timeout')), 10000)
        })
        const entries = direct ? await Promise.race([llm.listModels(provider.id), timeout]) : provider.models
        const group = await Promise.all(entries.filter(model => typeof model?.id === 'string' && model.id).map(async model => {
          let reasoning = model.reasoning, name = model.name
          let window = model.contextWindow ?? model.context?.contextWindow
          if (direct && llm.resolveModelInfo) {
            try {
              const info = await Promise.race([llm.resolveModelInfo(provider.id, model.id), timeout])
              reasoning = info?.reasoning ?? reasoning
              name = info?.name ?? name
              window = info?.contextWindow ?? info?.context?.contextWindow ?? window
            } catch { failures.push({ provider: provider.id, model: model.id }) }
          }
          const efforts = Array.isArray(reasoning?.efforts) ? reasoning.efforts : []
          const display = provider.name ?? provider.displayName
          return { provider: provider.id,
            ...(typeof display === 'string' && display.trim() && !display.includes('://') ? { providerName: display.trim().slice(0, 80) } : {}),
            ...(Number.isSafeInteger(window) && window > 0 ? { window } : {}),
            ...(typeof reasoning?.defaultEffort === 'string' ? { defaultEffort: reasoning.defaultEffort } : {}),
            model: model.id, name: typeof name === 'string' && name || model.id,
            efforts: efforts.map(item => typeof item === 'string' ? { id: item } : item)
              .filter(item => typeof item?.id === 'string').map(item => ({ id: item.id, name: typeof item.name === 'string' && item.name || item.id })) }
        }))
        cached.set(provider.id, group)
        return group
      } catch {
        failures.push({ provider: provider.id })
        return (cached.get(provider.id) ?? []).map(entry => ({ ...entry, stale: true }))
      } finally { clearTimeout(timer) }
    }))
    const models = groups.flat()
    requireDesktop(models.length, 'model')
    return { models, failures, selected: selection(ctx.get('agentDefaultModel')?.currentSelection()) }
  }

  function catalog(controller) {
    catalogRequest ??= loadModels(controller).finally(() => { catalogRequest = undefined })
    return catalogRequest
  }

  const scopeOnly = Symbol('validated project')
  async function run(action, params) {
    check()
    const controller = ctx.get('sessionController')
    if (action === 'models') return catalog(controller)
    const query = ctx.get('sessionQuery')
    requireDesktop(controller && query && ctx.get('workspaceRegistry'), 'unsupported')
    if (action === 'list') return list(controller, query, params.offset ?? 0)
    const browse = () => !signal.aborted && authorized() && options.files?.()
    if (action === 'projectFolders') return projectFolders([root], params, browse)
    if (action === 'create' || action === 'createInFolder') {
      const cwd = action === 'create' ? root : await projectDirectory([root], params, browse)
      await checkPath(cwd)
      check()
      if (action === 'createInFolder') requireDesktop(browse(), 'files-locked')
      const { sessionId } = await controller.create({ cwd })
      known.add(sessionId)
      return { id: sessionId }
    }
    const { id } = params
    if (action === 'read' && params.before != null) requireDesktop(Number.isSafeInteger(params.before) && params.before >= 0, 'hidden')
    // A new SSH channel has an empty page cache. Revalidate a restored conversation
    // against the host's current list before accepting its first read, never a write.
    if (action === 'read' && !known.has(id) && visible(id)) {
      const { items } = await controller.list({}, signal)
      const row = items.find(item => item.sessionId === id && listable(item))
      requireDesktop(row, 'hidden')
      await checkPath(row.cwd)
      check()
      const result = await read(query, id, params.before ?? Infinity, params.metrics === 1, params)
      check()
      known.add(id)
      return result
    }
    requireDesktop(known.has(id) && visible(id), 'hidden')
    if (action === 'status') {
      const agent = ctx.agents.get(id)
      return { running: agent?.status === 'running', cursor: agent ? agent.session.seq - 1 : null,
        ...(options.uploads ? { uploadAllowed: canUpload() } : {}), filesAllowed: Boolean(options.files?.()), controlsAllowed: Boolean(options.controls?.()) }
    }
    if (action === 'read') return read(query, id, params.before ?? Infinity, params.metrics === 1, params)
    if (['uploadStart','uploadChunk','uploadFinish','uploadCancel'].includes(action)) {
      requireDesktop(canUpload(), 'inbox_denied')
      let cwd
      if (action === 'uploadStart' || action === 'uploadFinish') {
        const scope = await read(query, id, scopeOnly)
        requireDesktop(!writing.has(id), 'files-locked')
        const agent = ctx.agents.get(id)
        requireDesktop(!agent || agent.status === 'idle' && !agent.inbox?.hasPending, 'busy')
        cwd = await realpath(scope.folder)
        requireDesktop(visible(id,scope.origin), 'hidden')
      }
      try { return await inbox.transfer(action, params, cwd) }
      catch { return {error:canUpload() ? 'upload_failed' : 'inbox_denied'} }
    }
    if (['files','preview','fileFetch','fileNext','fileCancel'].includes(action)) {
      requireDesktop(options.files?.(), 'files-locked')
      const scope = await read(query, id, scopeOnly)
      const allowed = () => !signal.aborted && authorized() && options.files?.() && visible(id, scope.origin) &&
        (!ctx.agents.get(id) || ctx.workingDirectory.get(ctx.agents.get(id).session) === scope.folder)
      return files(scope.folder, action, params, allowed)
    }
    requireDesktop(['send', 'select', 'commands', 'execute', 'permission'].includes(action), 'unsupported')
    if (action === 'permission') requireDesktop(options.controls?.(), 'permission')
    requireDesktop(!writing.has(id), 'busy')
    writing.add(id)
    try {
      const scope = await read(query, id, scopeOnly)
      if (action === 'permission') requireDesktop(scope.withinProject, 'permission')
      check()
      const { agent } = await controller.resolveAgent(id)
      requireDesktop(agent && agent.id === id)
      function ready() {
        check()
        requireDesktop(visible(id, agent.session.header.origin) && ctx.agents.get(id) === agent &&
          inScope(ctx.workingDirectory.get(agent.session)), 'hidden')
        requireDesktop(agent.status === 'idle' && !agent.inbox?.hasPending, 'busy')
      }
      await checkPath(ctx.workingDirectory.get(agent.session))
      ready()
      if (action === 'commands') return { commands: availableCommands(ctx, agent) }
      if (action === 'permission') {
        const service = ctx.get('permissionPresets')
        const gate = sessionPermissions(service, agent, null, options.controls?.())
        requireDesktop(gate?.writable && gate.options.includes(params.preset) && gate.current === params.expected &&
          scope.folder === ctx.workingDirectory.get(agent.session), 'permission')
        requireDesktop(params.preset !== 'danger-full-access' || params.confirmFull === true, 'permission')
        if (gate.current !== params.preset) {
          ready()
          await service.setPreset({ sessionId: id, preset: params.preset })
        }
        const permissions = sessionPermissions(service, agent, null, options.controls?.())
        requireDesktop(permissions?.current === params.preset, 'permission')
        return { permissions }
      }
      if (action === 'select') {
        const { provider, model, effort } = params
        const entry = (await catalog(controller)).models.find(item => !item.stale && item.provider === provider && item.model === model)
        requireDesktop(entry && (!effort || entry.efforts.some(item => item.id === effort)), 'model')
        const route = { provider, model, ...(effort ? { reasoningEffort: effort } : {}) }
        await ctx.get('llm').resolveCallConfig(route)
        ready()
        await agent.model.select(route)
        return { selected: selection(agent.model.current()) }
      }
      const { text, requestId, uploadId } = params
      requireDesktop(!uploadId || action === 'send', 'command')
      requireDesktop(typeof text === 'string' && (text.trim() || uploadId) && text.length <= 32_000)
      if (action === 'execute') {
        const name = /^\/([a-z]+)(?:\s|$)/.exec(text)?.[1]
        requireDesktop(availableCommands(ctx, agent).includes(name), 'command')
        const reply = await ctx.get('commands').execute(agent, text, [], signal)
        requireDesktop(reply?.result.kind === 'success', 'command')
        return { accepted: true }
      }
      requireDesktop(!text.trimStart().startsWith('/'), 'command')
      requireDesktop(typeof requestId === 'string' && /^[a-f0-9-]{36}$/.test(requestId))
      let prompt = text
      if (uploadId) {
        requireDesktop(canUpload(), 'inbox_denied')
        try { prompt = await inbox.prompt(id, await realpath(scope.folder), uploadId, text) }
        catch { return {error:'upload_failed'} }
        ready()
        requireDesktop(scope.folder === ctx.workingDirectory.get(agent.session) && canUpload(), 'hidden')
      }
      const reply = await controller.prompt({ sessionId: id, requestId, mode: 'queue', content: [{ type: 'text', text: prompt }] }, signal)
      requireDesktop(reply?.accepted)
      if (uploadId) inbox.consume(uploadId)
      return { accepted: true }
    } finally { writing.delete(id) }
  }

  return async (action, params = {}) => {
    try {
      const response = await run(action, params)
      check()
      return response
    } catch (error) {
      return { error: error instanceof DesktopError ? error.message : 'unavailable' }
    }
  }
}
