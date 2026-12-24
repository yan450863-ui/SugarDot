import { realpath } from 'node:fs/promises'
import path from 'node:path'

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

function history(events, before) {
  const messages = []
  let remaining = 100_000
  for (let index = events.length - 1; index >= 0; index--) {
    const event = events[index]
    if (event.seq >= before) continue
    const item = message(event)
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

function inside(root, directory) {
  if (!directory || !path.isAbsolute(directory)) return false
  const relative = path.relative(root, directory)
  return !path.isAbsolute(relative) && relative !== '..' && !relative.startsWith(`..${path.sep}`)
}

export function desktopChannel(ctx, root, authorized, signal, options = {}) {
  const known = new Set()
  const writing = new Set()
  const cached = new Map()
  let catalogRequest
  const allSessions = options.allSessions ?? (() => false)

  function check() {
    requireDesktop(!signal.aborted && authorized(), 'locked')
  }

  function visible(id, origin) {
    const archived = ctx.get('workspaceRegistry')?.archivedSessionIds
    return Array.isArray(archived) && !archived.includes(id) && origin !== 'subagent' &&
      typeof id === 'string' && !id.startsWith('sugardot_')
  }

  function inScope(directory) {
    return allSessions() ? typeof directory === 'string' && path.isAbsolute(directory) : inside(root, directory)
  }

  async function checkPath(directory) {
    const resolved = await realpath(directory)
    requireDesktop(inScope(directory) && inScope(resolved), 'hidden')
  }

  async function list(controller, query, offset) {
    requireDesktop(Number.isSafeInteger(offset) && offset >= 0)
    const { items } = await controller.list({}, signal)
    const matching = items.filter(row => !row.blank && visible(row.sessionId, row.origin) && inScope(row.cwd))
    const page = matching.slice(offset, offset + 40)
    const titles = await query.readTitleSnapshots(page.map(row => row.sessionId), signal)
    const sessions = []
    for (const [index, row] of page.entries()) {
      const snapshot = titles[index]?.value
      if (!snapshot || snapshot.session.id !== row.sessionId || !visible(row.sessionId, snapshot.session.origin)) continue
      try {
        await checkPath(snapshot.session.cwd)
      } catch { continue }
      known.add(row.sessionId)
      sessions.push({ id: row.sessionId, title: snapshot.title?.title?.slice(0, 160) ?? '', running: Boolean(row.running),
        project: allSessions() ? path.basename(snapshot.session.cwd) || snapshot.session.cwd
          : path.relative(root, snapshot.session.cwd) || path.basename(root), updated: Number(new Date(row.updatedAt)) || 0 })
    }
    return { sessions, next: offset + page.length < matching.length ? offset + page.length : null }
  }

  async function read(query, id, before) {
    const observation = await query.observeSession(id, { projectionMode: 'none', signal })
    try {
      const { header, events } = observation
      requireDesktop(header.id === id && visible(id, header.origin), 'hidden')
      const paths = new Set([header.cwd])
      let route
      for (const event of events) {
        if (event.type === 'working-directory/change') paths.add(event.data.cwd)
        if (event.type === 'model/selection') route = event.data
        if (event.type === 'request/header') route = event.data.header?.config
      }
      for (const directory of paths) await checkPath(directory)
      const agent = ctx.agents.get(id)
      if (agent) await checkPath(ctx.workingDirectory.get(agent.session))
      requireDesktop(visible(id, header.origin), 'hidden')
      return { ...history(events, before), running: agent?.status === 'running', cursor: observation.cursor,
        selected: selection(agent?.model.current() ?? route ?? ctx.get('agentDefaultModel')?.currentSelection()) }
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
          let reasoning = model.reasoning
          if (direct && llm.resolveModelInfo) {
            try {
              const info = await Promise.race([llm.resolveModelInfo(provider.id, model.id), timeout])
              reasoning = info?.reasoning ?? reasoning
            } catch { failures.push({ provider: provider.id, model: model.id }) }
          }
          const efforts = Array.isArray(reasoning?.efforts) ? reasoning.efforts : []
          return { provider: provider.id, model: model.id, name: typeof model.name === 'string' && model.name || model.id,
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

  async function run(action, params) {
    check()
    const controller = ctx.get('sessionController')
    if (action === 'models') return catalog(controller)
    const query = ctx.get('sessionQuery')
    requireDesktop(controller && query && ctx.get('workspaceRegistry'), 'unsupported')
    if (action === 'list') return list(controller, query, params.offset ?? 0)
    if (action === 'create') {
      await checkPath(root)
      check()
      const { sessionId } = await controller.create({ cwd: root })
      known.add(sessionId)
      return { id: sessionId }
    }
    const { id } = params
    requireDesktop(known.has(id) && visible(id), 'hidden')
    if (action === 'status') {
      const agent = ctx.agents.get(id)
      return { running: agent?.status === 'running', cursor: agent ? agent.session.seq - 1 : null }
    }
    if (action === 'read') return read(query, id, params.before ?? Infinity)
    requireDesktop(['send', 'select', 'commands', 'execute'].includes(action), 'unsupported')
    requireDesktop(!writing.has(id), 'busy')
    writing.add(id)
    try {
      await read(query, id, 0)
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
      const { text, requestId } = params
      requireDesktop(typeof text === 'string' && text.trim() && text.length <= 32_000)
      if (action === 'execute') {
        const name = /^\/([a-z]+)(?:\s|$)/.exec(text)?.[1]
        requireDesktop(availableCommands(ctx, agent).includes(name), 'command')
        const reply = await ctx.get('commands').execute(agent, text, [], signal)
        requireDesktop(reply?.result.kind === 'success', 'command')
        return { accepted: true }
      }
      requireDesktop(!text.trimStart().startsWith('/'), 'command')
      requireDesktop(typeof requestId === 'string' && /^[a-f0-9-]{36}$/.test(requestId))
      const reply = await controller.prompt({ sessionId: id, requestId, mode: 'queue', content: [{ type: 'text', text }] }, signal)
      requireDesktop(reply?.accepted)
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
