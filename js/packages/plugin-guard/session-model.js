// Per-conversation model (#53, ENGINE-CONTRACT §2): the app sends each conversation's model route with
// `android/session/model { sessionId, provider, model, reasoningEffort? }` before each `session/prompt`
// (patch 10 SDK extension, like `android/session/permission`) and again when the user switches the
// model of a running conversation. The route is validated by dsh's llm runtime (`resolveCallConfig`:
// a registered provider, a level the model accepts) and recorded on the conversation's root Agent
// with dsh's own model selection (`agent.model.select`, a durable `model/selection` log entry: what
// the Web host's `session/selectModel` does). It routes the Agent's next model request (the next
// step, also inside a running turn) and names the model in the system prompt; dsh's
// `installModelSelection` (installed once per Agent) tells the model about a provider/model switch.
// Subagents inherit their parent's route unless Android pins a Magpie model.
// `{ sessionId, model: null }` forgets it (the Agent goes back to its creation route, `initialize`'s).
// A resumed conversation starts on `initialize`'s route again (the SDK server selects it) until the
// app sends its route. Sessions the app never describes (plugins' background sessions) keep their own.

import { setDelegation } from './delegation.js'

export const METHOD = 'android/session/model'

function requireDirectModel(provider, model) {
  if (provider === 'magpie-core-group' || (provider?.startsWith('magpie-core-') && model?.startsWith('group/')))
    throw new TypeError('Select a direct Magpie model')
}

// Only an explicit, live phone selection can opt this exact session and route in.
const priorities = new Map()
const unsupported = new Map()
const routeKey = (profile, model) => JSON.stringify([profile.provider, profile.baseURL, profile.interfaceType, model])
export function priorityBody(body, profile, options) {
  const selected = priorities.get(options.sessionId)
  if (!selected || options.purpose || selected.provider !== profile.provider || selected.model !== options.model ||
      !['openai-responses', 'openai-chat-completions'].includes(profile.interfaceType)) return body
  if ((unsupported.get(routeKey(profile, options.model)) ?? 0) > Date.now()) return body
  const payload = JSON.parse(body)
  if (payload.model !== selected.model || (payload.service_tier && payload.service_tier !== 'auto')) return body
  payload.service_tier = 'priority'
  return JSON.stringify(payload)
}

// Only retry an explicit rejection of the optional field before any output.
export function rejectPriority(status, text, profile, options) {
  if (status !== 400 && status !== 422) return false
  const selected = priorities.get(options.sessionId)
  if (!selected || selected.provider !== profile.provider || selected.model !== options.model) return false
  let error
  try { error = JSON.parse(text)?.error } catch { return false }
  if (error?.param !== 'service_tier' || !['unsupported_parameter', 'unsupported_value', 'unknown_parameter'].includes(error.code)) return false
  remember(unsupported, routeKey(profile, options.model), Date.now() + 30 * 60_000)
  return true
}

/** Bounded Map: drops the oldest entries past `max`. */
function remember(map, key, value, max = 500) {
  map.delete(key)
  map.set(key, value)
  while (map.size > max) map.delete(map.keys().next().value)
}

/**
 * Validate the app's payload. Returns `{ sessionId, selection }` (selection undefined = forget).
 * Throws TypeError on bad input.
 */
export function normalizeSelection(params) {
  const sessionId = params?.sessionId
  if (typeof sessionId !== 'string' || sessionId === '') throw new TypeError(`${METHOD} requires a sessionId string`)
  if (params.model === null) return { sessionId, selection: undefined }
  const { provider, model, reasoningEffort } = params
  if (typeof provider !== 'string' || provider === '') throw new TypeError(`${METHOD}: provider must be a non-empty string`)
  if (typeof model !== 'string' || model === '') throw new TypeError(`${METHOD}: model must be a non-empty string or null`)
  if (reasoningEffort !== undefined && reasoningEffort !== null && (typeof reasoningEffort !== 'string' || reasoningEffort === ''))
    throw new TypeError(`${METHOD}: reasoningEffort must be a non-empty string when given`)
  requireDirectModel(provider, model)
  return {
    sessionId,
    selection: Object.freeze({ provider, model, ...typeof reasoningEffort === 'string' ? { reasoningEffort } : {} }),
  }
}

/** Whether [agent] is a conversation's root (subagents follow their parent's requests). */
const isRoot = agent => agent?.session?.header?.parentSession === undefined

/**
 * Serve `android/session/model` on [ctx].
 * @param ctx - plugin context (`llm`, `agents` services; `agent/created`, `sdk-extensions/resolve` events).
 * @param options.install - dsh's `installModelSelection` (tests inject a fake); loaded from
 *   `@deepseek-ai/dsh-agent` on first use otherwise.
 */
export function setupSessionModel(ctx, { install, rootSessionId = (_, agent) => String(agent.session.header.parentSession) } = {}) {
  const subagents = new Map()
  let defaultRule
  function updateDefault({ provider, model, follow } = {}) {
    if (follow === true) defaultRule = { follow: true }
    else if (provider === undefined && model === undefined) defaultRule = null
    else {
      if (!provider?.startsWith('magpie-core-') || !model) throw new TypeError('Magpie model required')
      requireDirectModel(provider, model)
      defaultRule = { provider, model }
    }
    return { ok: true }
  }
  const setSubagent = ({ sessionId, subagentModel }) => {
    if (!sessionId || typeof sessionId !== 'string') throw new TypeError('Session ID required')
    if (subagentModel === undefined) subagents.delete(sessionId)
    else if (subagentModel === '@decide') remember(subagents, sessionId, null)
    else if (subagentModel === '@follow') remember(subagents, sessionId, { follow: true })
    else {
      if (typeof subagentModel !== 'string' || !/^[^/]+\/.+/.test(subagentModel)) throw new TypeError('Magpie model required')
      const provider = 'magpie-core-' + subagentModel.split('/')[0]
      requireDirectModel(provider, subagentModel)
      remember(subagents, sessionId, { provider, model: subagentModel })
    }
    return {}
  }
  /** root session id → selection the app sent. */
  const selections = new Map()
  /** live root Agents the switch notice is installed on. */
  const noticed = new WeakSet()
  let installer = install
  const loadInstaller = async () => {
    installer ??= (await import('@deepseek-ai/dsh-agent')).installModelSelection
    return installer
  }
  /** The route [agent] was created with (`initialize`'s for the app's conversations). */
  const creationRoute = agent => {
    const { provider, model, reasoningEffort } = agent.model?.options ?? {}
    return provider && model ? { provider, model, ...reasoningEffort === undefined ? {} : { reasoningEffort } } : undefined
  }

  const rootAgent = sessionId => {
    try { return ctx.get('agents')?.get?.(sessionId) ?? ctx.get('agents')?.list?.().find(a => String(a.session?.id) === sessionId) } catch { return undefined }
  }

  const applyTo = async (agent, selection) => {
    if (selection === undefined && !noticed.has(agent)) return
    const route = selection ?? creationRoute(agent)
    if (route === undefined || typeof agent.model?.select !== 'function') return
    if (!noticed.has(agent)) {
      noticed.add(agent)
      ;(await loadInstaller())(agent.ctx)
    }
    agent.model.select(route)
  }

  const methods = new Map([
    ['android/subagent/policy', setDelegation],
    ['android/session/subagent', setSubagent],
    ['android/subagent/default', updateDefault],
    [METHOD, async params => {
      const { sessionId, selection } = normalizeSelection(params)
      if (typeof params.subagentModel === 'string') requireDirectModel('magpie-core-', params.subagentModel)
      // Update before async model resolution so a later settings tap wins even on a slow route.
      if (params.subagentMode !== undefined || params.subagentLimit !== undefined) setDelegation(params)
      if (selection === undefined) {
        selections.delete(sessionId)
      } else {
        const llm = ctx.get('llm')
        if (llm === undefined) throw new Error(`${METHOD}: the llm service is not available`)
        // Same check as `initialize` and the Web host's selectModel: a registered route, a level the model accepts.
        await llm.resolveCallConfig({
          provider: selection.provider,
          model: selection.model,
          ...selection.reasoningEffort === undefined ? {} : { reasoningEffort: selection.reasoningEffort },
        })
        remember(selections, sessionId, selection)
      }
      setSubagent(params)
      const agent = rootAgent(sessionId)
      if (agent !== undefined && isRoot(agent)) await applyTo(agent, selection)
      if (params.priority === true && selection && selection.provider !== 'magpie-core-group' &&
          /^gpt-[0-9]/i.test(selection.model.split('/').at(-1))) remember(priorities, sessionId, selection)
      else priorities.delete(sessionId)
      return selection === undefined ? {} : { selected: { ...selection } }
    }],
  ])
  ctx.on('sdk-extensions/resolve', method => methods.get(method))

  // A conversation the app described before its Agent existed (new, resumed, cleared): install on creation,
  // before the Agent's first request.
  ctx.on('agent/created', async ({ agent }) => {
    if (!isRoot(agent)) {
      if (agent.session.header.origin !== 'subagent') return
      const root = rootSessionId(ctx, agent)
      const route = subagents.has(root) ? subagents.get(root)
        : defaultRule !== undefined ? defaultRule : JSON.parse(process.env.DSH_FUNCTION_ROUTES || '{}').subagent
      if (!route) return
      // Resolve the root at creation, never the child's (possibly explicitly requested) model.
      if (route.follow === true) {
        const current = selections.get(root) ?? creationRoute(rootAgent(root) ?? {})
        if (!current?.provider || !current.model) throw new Error('Conversation model unavailable for forced follow')
        requireDirectModel(current.provider, current.model)
        await ctx.get('llm').resolveCallConfig({ provider: current.provider, model: current.model })
        await applyTo(agent, current)
        return
      }
      const { provider, model } = route
      if (!provider?.startsWith('magpie-core-') || !model) throw new Error('Selected Magpie subagent model unavailable')
      requireDirectModel(provider, model)
      await ctx.get('llm').resolveCallConfig({ provider, model })
      await applyTo(agent, { provider, model })
      return
    }
    const selection = selections.get(String(agent.session?.id))
    if (selection !== undefined) await applyTo(agent, selection)
  })

  return { selectionOf: sessionId => selections.get(sessionId) }
}
