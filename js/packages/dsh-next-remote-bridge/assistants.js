import { peerChannel } from './peer-channel.js'
import { codexChannel } from './codex.js'
import { desktopChannel } from './desktop.js'

const prefix = 'codex:'

export function phoneModels(ctx, desktop, signal) {
  const pending = new Map()
  const dispose = ctx.on('agent/created', async ({ agent }) => {
    const id = String(agent.session?.id)
    const route = pending.get(id)
    if (!route || signal.aborted) return
    await agent.model.select(route)
    pending.delete(id)
  })
  signal.addEventListener('abort', () => { pending.clear(); dispose() }, { once: true })
  return async (id, { provider, model, effort }) => {
    try {
      const catalog = await desktop('phoneModels')
      if (catalog.error) return catalog
      const entry = catalog.models.find(item => !item.stale && item.provider === provider && item.model === model)
      if (!entry || effort && !entry.efforts.some(item => item.id === effort)) return { error: 'model' }
      const route = { provider, model, ...(effort ? { reasoningEffort: effort } : {}) }
      await ctx.get('llm').resolveCallConfig(route)
      if (signal.aborted) return { error: 'locked' }
      const agent = ctx.agents.get(id)
      if (agent) {
        if (agent.status !== 'idle' || agent.inbox?.hasPending) return { error: 'busy' }
        await agent.model.select(route)
        pending.delete(id)
      } else {
        if (!pending.has(id) && pending.size >= 128) return { error: 'busy' }
        pending.set(id, route)
      }
      return { selected: { provider, model, effort: effort || '' } }
    } catch { return { error: 'unavailable' } }
  }
}

export function assistants(ctx, cwd, manager, username, signal) {
  const root = manager.root
  const dshAllAllowed = () => !signal.aborted && manager.root === root && manager.canUseDesktopAll(username)
  const dshAllowed = () => !signal.aborted && manager.root === root &&
    (manager.canUseDesktop(username) || manager.canUseDesktopAll(username))
  const codexAllowed = () => !signal.aborted && manager.root === root && manager.canUseCodex(username)
  const allFolders = () => manager.allFolders?.(username) === true
  const dsh = desktopChannel(ctx, cwd, dshAllowed, signal, {
    allFolders,
    allSessions: dshAllAllowed, uploads: () => dshAllowed() && manager.canUpload?.(username), files: () => dshAllowed() && manager.canPreview?.(username),
    controls: () => dshAllowed() && manager.canControl?.(username),
  })
  const phone = desktopChannel(ctx, cwd, () => manager.root === root, signal)
  const codex = codexChannel(cwd, codexAllowed, signal, manager.codexStart, () => manager.canControl?.(username), () => manager.canFull?.(username), () => manager.canUpload?.(username), manager.extraRoots, () => codexAllowed() && manager.canPreview?.(username), allFolders, () => manager.canUseCodexAll?.(username))
  let selected
  let generation = 0
  const pages = new Map()
  let sequence = 0
  async function list(offset) {
    if (!dshAllowed() && !codexAllowed()) return { error: 'locked' }
    if (offset === 0) {
      pages.clear()
      generation++
    }
    const current = generation
    const page = offset === 0 ? { dsh: 0, codex: 0 } : pages.get(offset)
    if (!page) return { error: 'hidden' }
    const [first, second] = await Promise.all([
      dshAllowed() && page.dsh != null ? dsh('list', { offset: page.dsh }) : null,
      codexAllowed() && page.codex != null ? codex('list', { offset: page.codex }) : null
    ])
    if (current !== generation) return { error: 'busy' }
    const sessions = []
    const failures = []
    for (const [name, result, allowed] of [['dsh', first, dshAllowed], ['codex', second, codexAllowed]]) {
      if (!result || !allowed()) continue
      if (result.error) {
        failures.push({ assistant: name, error: result.error })
        continue
      }
      const isCodex = name === 'codex'
      if (!offset && isCodex) sessions.push({ id: 'codex:new', title: '新建 Codex 对话',
        project: 'Codex', running: false, updated: Date.now(), assistant: name })
      for (const row of result.sessions) {
        sessions.push({ ...row, assistant: name, id: isCodex ? prefix + row.id : row.id,
          project: isCodex ? row.project : `DSH · ${row.project}` })
      }
    }
    if (!sessions.length && failures.length) return { error: failures[0].error, failures }
    let next = null
    if (first?.next != null || second?.next != null) {
      next = ++sequence
      pages.set(next, { dsh: first?.next, codex: second?.next })
    }
    return { sessions, next, failures }
  }
  let draft
  const target = ctx ? 'dsh' : 'codex'
  const cooperate = peerChannel({scope:[username,root,target],target,
    allowed:mode=> !signal.aborted && manager.root===root && manager.canCooperate?.(username)===true &&
      (mode==='mcp' || (!manager.coopOnly && (ctx ? dshAllowed() : codexAllowed()) && manager.canControl?.(username)===true)),
    dispatch:(action,params)=>route(action,params)})
  route.busy = () => codex.busy()
  return route
  async function route(action, params = {}) {
    if (action === 'coop') return cooperate(params)
    if (!params || typeof params !== 'object') return { error: 'unsupported' }
    if (action === 'capabilities') return {
      dsh: dshAllowed(), codex: codexAllowed(), version: 2, metrics: 1,
      dshScope: dshAllAllowed() ? 'all' : dshAllowed() ? 'root' : 'none',
    }
    if (action === 'phoneModels') return phone('models')
    if (params.id != null && typeof params.id !== 'string') return { error: 'hidden' }
    if (params.assistant != null && !['dsh', 'codex'].includes(params.assistant)) return { error: 'unsupported' }
    if (action === 'list' && !params.assistant) {
      if (!params.offset) draft = undefined
      return list(params.offset ?? 0)
    }
    const byId = typeof params.id === 'string' ? (params.id.startsWith(prefix) ? 'codex' : 'dsh') : null
    if (byId && params.assistant && params.assistant !== byId) return { error: 'hidden' }
    const target = byId ?? params.assistant ?? (action === 'models' ? selected : null) ?? (dshAllowed() ? 'dsh' : 'codex')
    if (target === 'dsh') {
      const result = await dsh(action, params)
      if (action === 'read' && !result.error) selected = 'dsh'
      return result
    }
    if (!codexAllowed()) return { error: 'locked' }
    let id = params.id?.slice(prefix.length)
    if (id === 'new') {
      if (!draft && action !== 'read') return { error: 'hidden' }
      draft ??= codex('create')
      const created = await draft
      if (created.error) { draft = undefined; return created }
      id = created.id
    }
    if (action === "requestAccess" && manager.requestAccess) {
      const state = await codex("status", { id })
      if (state.error || state.running || !codexAllowed()) return { error: state.error || "busy" }
      return await manager.requestAccess(username, params.preset) ? { accepted: true } : { error: "busy" }
    }
    const result = await codex(action, { ...params, id })
    if (result.error) return result
    if (action === 'read') selected = 'codex'
    if (action === 'create' || action === 'createInFolder') return { id: prefix + result.id }
    if (action === 'list') return { ...result, sessions: result.sessions.map(row => ({ ...row, assistant: 'codex', id: prefix + row.id })) }
    return result
  }
}
