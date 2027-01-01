import { reflectionPrompt, MAX_NOTES } from '../prompts/tasks.js'
export { reflectionPrompt, MAX_NOTES } from '../prompts/tasks.js'

// Android verifies the active app and navigation steps. Keep only which conversations used the
// phone, never raw tool arguments, page text, errors or labels in a second reflection transcript.
const KINDS = new Set(['entry', 'trap', 'fact'])
const REFLECT_TIMEOUT_MS = 60_000
const MAX_OUTPUT_TOKENS = 1500

/** Whether a tool call belongs in the trace: the app and screen tools that operate other apps. */
// Record management must not teach a previously disabled/deleted hint back to this or another app.
export const traced = name => typeof name === 'string' && !['app_note', 'app_guide', 'screen_find'].includes(name) && (name.startsWith('screen_') || name.startsWith('app_') || name === 'hand_to_user')

/** The notes in a reflection answer (JSON, possibly fenced or with text around it); invalid entries are dropped. */
export function parseNotes(answer) {
  if (typeof answer !== 'string') return []
  const start = answer.indexOf('{')
  const end = answer.lastIndexOf('}')
  if (start < 0 || end <= start) return []
  let parsed
  try { parsed = JSON.parse(answer.slice(start, end + 1)) } catch { return [] }
  const list = Array.isArray(parsed?.notes) ? parsed.notes : []
  const out = []
  for (const n of list) {
    const text = typeof n?.text === 'string' ? n.text.replace(/\s+/g, ' ').trim() : ''
    if (!text) continue
    out.push({ kind: KINDS.has(n.kind) ? n.kind : 'fact', text })
    if (out.length >= MAX_NOTES) break
  }
  return out
}

/** One tool-free completion with the session's own route; resolves to the text, or undefined on failure. */
async function complete(llm, config, sessionId, { system, text }, onUsage) {
  const signal = AbortSignal.timeout(REFLECT_TIMEOUT_MS)
  const call = await llm.prepareCall({ provider: config.provider, model: config.model, maxTokens: MAX_OUTPUT_TOKENS }, signal)
  let out = ''
  for await (const chunk of call.stream({ ...call.config, messages: [{ role: 'user', content: [{ type: 'text', text }] }], system, sessionId, signal })) {
    if (chunk?.type === 'text-delta') out += chunk.text ?? ''
    else if (chunk?.type === 'usage' && chunk.usage) onUsage(chunk.usage)
    else if (chunk?.type === 'finish' && (chunk.reason?.kind === 'error' || chunk.reason?.kind === 'aborted')) return undefined
  }
  return out
}

/**
 * Wires the trace and the turn-end hook. [rootOf](agent) gives the app's session id of an agent;
 * [meter](root, usage, model) counts the reflection's tokens against the session's budget, which
 * [withinBudget](root) must allow.
 */
export function setupExperience(ctx, { bridge, rootOf, meter = () => {}, withinBudget = () => true, log = () => {} }) {
  const active = new Set()
  const shells = new Set(['bash', 'linux_exec', 'termux_run', 'adb_shell'])
  ctx.on('tools/post-execute', async (exec, result, next) => {
    const decision = await next()
    if (decision.kind !== 'accept' || 'value' in decision || result.isError || exec.signal?.aborted ||
        !shells.has(exec.name) || !exec.agent || exec.agent.session?.header?.parentSession !== undefined) return decision
    // Only the command head crosses the bridge. Leave stdout and the canonical tool value untouched.
    if (typeof exec.arguments?.command !== 'string') return decision
    const head = /^\s*([a-zA-Z0-9_.+-]+)(?=\s|$)(?:[ \t]+([a-zA-Z][a-zA-Z0-9_-]*)(?=\s|$))?/.exec(exec.arguments?.command)
    if (!head) return decision
    const grouped = /^(git|gh|sugarapp|npm|pnpm|yarn|pip|cargo|docker|kubectl|adb|pm|am|cmd|settings)$/.test(head[1])
    if (grouped && !head[2]) return decision
    try {
      const offered = name => ctx.tools.get(name, exec.agent)?.name === name ||
        ctx.get('androidToolScope')?.deferred?.(name, exec.agent) === true
      const guide = offered('app_guide'), note = offered('app_note')
      const root = rootOf(exec.agent)
      if ((!guide && !note) || root === undefined) return decision
      const reply = await bridge()?.request('experience/command', {
        sessionId: String(root), via: exec.name, program: head[1], subcommand: grouped ? head[2] : '', guide, note,
      }, { signal: exec.signal, timeoutMs: 1500 })
      if (typeof reply?.hint === 'string' && reply.hint && !exec.signal?.aborted) return { ...decision,
        content: [...(decision.content ?? result.content), { type: 'text', text: reply.hint }] }
    } catch { /* optional hints must not alter command success */ }
    return decision
  })
  ctx.on('tools/result', exec => {
    if (!traced(exec?.name)) return
    const root = rootOf(exec.agent)
    if (root !== undefined) active.add(String(root))
  })

  const onTurnEnd = async (session, sessionId, ok) => {
    const b = bridge()
    if (typeof b?.request !== 'function') return
    const reply = await b.request('experience/turn', { sessionId, ok }, { timeoutMs: 10_000 })
    if (!ok || reply?.reflect !== true || typeof reply.package !== 'string' || !withinBudget(sessionId)) return
    if (typeof reply.trace !== 'string' || !reply.trace.trim() || reply.trace.length > 300 ||
        typeof reply.reflectionId !== 'string' || !reply.reflectionId) return
    const llm = ctx.get('llm')
    const config = session.requestHeader?.()?.config
    if (typeof llm?.prepareCall !== 'function' || !config?.provider || !config?.model) return
    const prompt = reflectionPrompt({ label: reply.label ?? reply.package, pkg: reply.package, trace: reply.trace })
    const answer = await complete(llm, config, session.id, prompt, usage => meter(sessionId, usage, config.model))
    const notes = parseNotes(answer)
    log(ctx, 'info', `experience: ${notes.length} note(s) for ${reply.package}`)
    if (notes.length > 0) b.notify?.('experience/notes', { sessionId, package: reply.package, reflectionId: reply.reflectionId, notes })
  }

  ctx.on('session/event', (session, event) => {
    if (event?.type !== 'turn/end' || session?.header?.parentSession !== undefined) return
    const sessionId = String(session.id)
    if (!active.delete(sessionId)) return
    onTurnEnd(session, sessionId, event.data?.reason?.kind === 'completed')
      .catch(error => log(ctx, 'info', `experience: skipped (${error?.message ?? error})`))
  })
}
