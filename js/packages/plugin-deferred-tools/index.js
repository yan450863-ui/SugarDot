import {
  CATALOG_ORDER, CATALOG_SECTION, LOADED_RECORD, LOADER, catalogGroups, catalogSection, isDeferredBuiltin,
  loadedInLog, loaderDefinition, resolveLoad,
} from './deferred.js'

export const name = 'android-deferred-tools'
export const inject = ['tools']

function warn(text) {
  process.stderr.write(`[android-deferred-tools] warn: ${text}\n`)
}

/** A few guidance sections, such as jobs, use a group name instead of a tool name. */
export function withoutDeferredToolSections(sections) {
  const kept = sections.filter(section => {
    const tool = /^tool:([^:]+)/.exec(String(section?.name ?? ''))?.[1]
    return tool === undefined || !isDeferredBuiltin(tool === 'jobs' ? 'job_list' : tool)
  })
  return kept.length === sections.length ? sections : kept
}

function rootSessionId(ctx, agent) {
  let session = agent?.session
  if (session === undefined) return undefined
  const seen = new Set()
  while (session.header?.parentSession !== undefined && !seen.has(String(session.id))) {
    seen.add(String(session.id))
    const parentId = String(session.header.parentSession)
    const parent = ctx.get('agents')?.list?.().find(a => String(a.session.id) === parentId)
    if (parent === undefined) return parentId
    session = parent.session
  }
  return String(session.id)
}

let defaultAppend
async function appendRecord(session, type, data) {
  defaultAppend ??= import('@deepseek-ai/dsh-session').then(m => m.appendPluginRecord).catch(() => null)
  const append = await defaultAppend
  if (typeof append === 'function') append(session, type, data)
}

export function apply(ctx, config = {}) {
  if (config.deferTools === false) return
  const append = typeof config.appendRecord === 'function' ? config.appendRecord : appendRecord
  const installed = new WeakMap()
  const loadedByRoot = new Map()

  const descriptorOf = toolName => { try { return ctx.get('androidBridge')?.descriptorOf?.(toolName) } catch { return undefined } }
  const isExtension = toolName => { try { return ctx.get('androidExtensions')?.isExtensionTool?.(toolName) === true } catch { return false } }
  const agents = () => { try { return ctx.get('agents')?.list?.() ?? [] } catch { return [] } }
  const describe = toolName => { try { return ctx.tools.get?.(toolName)?.description } catch { return undefined } }

  const loadedOf = root => {
    let set = loadedByRoot.get(root)
    if (set === undefined) {
      const rootAgent = agents().find(a => String(a.session?.id) === root)
      set = rootAgent === undefined ? new Set() : loadedInLog(rootAgent.session)
      loadedByRoot.set(root, set)
      if (loadedByRoot.size > 500) loadedByRoot.delete(loadedByRoot.keys().next().value)
    }
    return set
  }

  const restrictable = agent => {
    try {
      const names = ctx.tools.view?.(agent)?.restrictableNames
      if (names instanceof Set) return [...names]
    } catch {}
    try { return ctx.tools.schemas().map(s => s.name) } catch { return [] }
  }

  const applyTo = agent => {
    if (agent?.ctx === undefined) return
    const names = restrictable(agent)
    const groups = catalogGroups(names, descriptorOf, isExtension)
    const root = rootSessionId(ctx, agent)
    const loaded = groups.length > 0 && root !== undefined ? loadedOf(root) : new Set()
    const deny = groups.length === 0 ? names.filter(n => n === LOADER) : groups.flatMap(g => g.tools).filter(n => !loaded.has(n)).sort()
    const catalog = catalogSection(groups, describe)
    const key = JSON.stringify([catalog, deny])
    const previous = installed.get(agent)
    if (previous?.key === key) return
    if (previous !== undefined) {
      for (const dispose of previous.disposers.reverse()) { try { dispose() } catch {} }
    }
    const disposers = []
    try {
      if (deny.length > 0) disposers.push(agent.ctx.tools.restrict({ deny }))
      if (catalog !== '') disposers.push(agent.ctx.systemPrompt.section({ name: CATALOG_SECTION, order: CATALOG_ORDER, interpolate: false, text: catalog }))
    } catch (error) {
      warn(`cannot prepare deferred tools for ${agent.session?.id}: ${error?.message ?? error}`)
    }
    installed.set(agent, { key, disposers, groups })
  }

  const applyAll = root => {
    for (const agent of agents()) if (root === undefined || rootSessionId(ctx, agent) === root) applyTo(agent)
  }

  ctx.on('agent/created', ({ agent }) => { applyTo(agent) })
  let pending = false
  ctx.on('tools/change', () => {
    if (pending) return
    pending = true
    setImmediate(() => { pending = false; applyAll() })
  })

  // Suppress deferred tool guidance so the system prompt stays stable when tools load.
  ctx.on('system-prompt/assemble', async (_assembly, _context, next) => {
    const assembly = await next()
    if (!Array.isArray(assembly?.sections)) return assembly
    const sections = withoutDeferredToolSections(assembly.sections)
    return sections === assembly.sections ? assembly : { ...assembly, sections }
  })

  ctx.tools.register(loaderDefinition(async (args, exec) => {
    const agent = exec.agent
    const root = rootSessionId(ctx, agent)
    if (root === undefined) return { content: [{ type: 'text', text: 'No conversation to load tools into.' }] }
    const groups = installed.get(agent)?.groups ?? catalogGroups(restrictable(agent), descriptorOf, isExtension)
    const loaded = loadedOf(root)
    const requested = Array.isArray(args?.names) ? args.names : []
    const wantsSearch = requested.some(name => typeof name === 'string' && name.trim() === 'web_search')
    const route = agent.session.requestHeader?.()?.config?.provider ?? agent.options?.provider
    const searchStatus = wantsSearch ? await ctx.get('androidSearchStatus')?.(route) : undefined
    const searchReasons = {
      disabled: 'Web search is turned off in settings.',
      no_source: 'This model route has no native search and no fallback search source is configured.',
      local_unavailable: 'The built-in search service is unavailable. Check the model service or configure a search source in settings.',
      native_unavailable: 'Native search is unavailable for this conversation. Check its credentials or configure a fallback search source.',
      missing_key: 'The selected search source is missing its API key.',
      configuration: 'The selected search source is unavailable. Check its address and provider in search settings.',
    }
    const searchNote = searchReasons[searchStatus?.reason]
    const offered = name => { try { return ctx.tools.get(name, agent) !== undefined } catch { return false } }
    const names = searchNote ? requested.filter(name => typeof name !== 'string' || name.trim() !== 'web_search') : requested
    const { add, text } = resolveLoad(names, groups, loaded, offered)
    if (add.length > 0) {
      for (const n of add) loaded.add(n)
      const rootAgent = agents().find(a => String(a.session?.id) === root) ?? agent
      Promise.resolve(append(rootAgent.session, LOADED_RECORD, { names: add }))
        .catch(error => warn(`cannot record loaded tools for ${root}: ${error?.message ?? error}`))
      applyAll(root)
    }
    const reply = searchNote ? [names.length ? text : '', searchNote].filter(Boolean).join(' ') : text
    return { content: [{ type: 'text', text: reply }] }
  }))

  ctx.provide?.('androidToolScope', {
    deferred(toolName, scope) {
      const groups = installed.get(scope)?.groups
      return Array.isArray(groups) && groups.some(g => g.tools.includes(toolName))
    },
  })
}
