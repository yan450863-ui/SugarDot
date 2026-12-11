import { activeTaskMode, selectedTaskMode } from './task-mode.js'
import { nudgeText, CONTINUE_LIMIT } from '../prompts/tasks.js'
export { nudgeText, CONTINUE_LIMIT } from '../prompts/tasks.js'

// Long tasks (#37): how a turn ends, and harness-level continuation.
//
// dsh's loop has no step limit: a turn ends when the model answers without a tool call
// (`completed`), on the output cap (`max-tokens`), when a pre-step hook refuses (`blocked`, e.g. a
// budget), on an error, or when the run is stopped (`aborted`). A model working through a long list
// often answers with plain text in the middle ("not stopped, the next round continues
// automatically") — that is a `completed` turn, and nothing continues.
//
// So, at dsh's `agent/turn-stopping` boundary of a root session (the turn would end and nothing is
// queued for the next step):
//   - the current turn's todo list (`todo_write`, turn-scoped like dsh's `todos` projection) is the
//     source of truth: with open items, or with a reply that claims it will go on by itself, and no
//     question to the user, the turn continues with a short nudge injected as the next step (the
//     session stays `running`; the app sees one turn);
//   - capped: no second nudge when the model answered the previous one without calling a tool, and at
//     most CONTINUE_LIMIT nudges per turn;
//   - when the turn does end, an ignorable session record `plugin:android-guard/turn-outcome
//     { turn, reason, todos, nudges }` says why: done | needs_user | pending_work (stopped with open
//     todos despite a nudge) | continue_limit; plugin-guard's budget refusal records `budget`.
//     `turn/end`'s own reason covers the rest (error, aborted, max-tokens).
import { randomUUID } from 'node:crypto'

export const OUTCOME_TYPE = 'plugin:android-guard/turn-outcome'
/** `source.kind` of the injected continuation message (the app shows it as a notice, not as the user's). */
export const CONTINUE_SOURCE = 'android-continue'
/** Maximum automatic nudges per turn. */


/** A reply that says the work goes on by itself (it cannot: a reply without a tool call ends the turn). */
const CLAIMS_CONTINUATION = /自动继续|下一轮|下轮|稍后继续|继续处理中|仍在(处理|进行|执行)|还在(处理|进行|执行)|未停止|没有停止|并未停止|(will|going to) (continue|keep going|resume)|continu\w* automatically|next round|still (working|processing|running)/i
/** A reply that waits for the user: ends with a question, or asks for a decision or input. */
const ASKS_USER = /[?？][\s)）」』"'*_~`]*$|请(你|您)?(确认|选择|决定|告诉|提供|回复)|需要(你|您)(确认|选择|决定|提供|登录|操作)|是否(继续|需要|要)|要不要|please (confirm|choose|tell|let me know)|do you want|should i\b/i

const textOf = content => Array.isArray(content) ? content.filter(b => b?.type === 'text').map(b => b.text ?? '').join('\n').trim() : ''

/** Todo counts of a `todo/write` list (null without one). */
export function todoCounts(todos) {
  if (!Array.isArray(todos)) return null
  const n = status => todos.filter(t => t?.status === status).length
  return { pending: n('pending'), inProgress: n('in_progress'), completed: n('completed') }
}

/** Prompts the app sends for the user (继续 on an end card, crash / network recovery) start with this. */
const APP_PROMPT_PREFIX = '[DSH] '

/**
 * What the events of one open turn say about stopping now. `events` = the turn's events from its
 * `turn/start` (the stopping boundary: the last step ended and nothing is queued). `earlier` = the
 * todo list written before this turn: it counts only when the turn continues a task the app
 * resumed (an app prompt), so 继续 keeps the progress even before the model rewrites the list.
 * @returns `{ continue: true, todos, open, nudges, claims }` or `{ continue: false, reason, todos, nudges }`.
 */
export function assessStop(events, { limit = CONTINUE_LIMIT, earlier = null, mode = selectedTaskMode(events) } = {}) {
  const resumed = events.some(e => e?.type === 'user/message' && e.data?.source?.kind === 'user' && textOf(e.data?.content).startsWith(APP_PROMPT_PREFIX.trim()))
  let todos = resumed ? earlier : null
  let lastAssistant
  let nudges = 0
  let callsSinceNudge = 0
  const attempted = new Set()
  const failed = new Set()
  for (const e of events) {
    if (e?.type === 'todo/write') todos = e.data?.todos ?? null
    else if (e?.type === 'assistant/message') lastAssistant = e
    else if (e?.type === 'tool/call') {
      callsSinceNudge++
      if (typeof e.data?.callId === 'string') attempted.add(e.data.callId)
    } else if (e?.type === 'tool/result' && (e.surfaceOp == null || e.surfaceOp === 'append')) {
      const id = e.data?.message?.toolCallId
      if (attempted.has(id) && (e.data?.message?.isError === true || e.data?.error != null)) failed.add(id)
    } else if (e?.type === 'user/message' && e.data?.source?.kind === CONTINUE_SOURCE) {
      nudges++
      callsSinceNudge = 0
      attempted.clear()
      failed.clear()
    }
  }
  const counts = todoCounts(todos)
  const open = counts === null ? 0 : counts.pending + counts.inProgress
  const content = lastAssistant?.data?.message?.content
  const endedByTool = Array.isArray(content) && content.some(b => b?.type === 'tool-call')
  const text = textOf(content)
  const claims = CLAIMS_CONTINUATION.test(text)
  const stop = reason => ({ continue: false, reason, todos: counts, nudges })
  // A plan ends with a proposal and never nudges the model into execution.
  if (mode === 'plan') return stop(open || ASKS_USER.test(text) ? 'needs_user' : 'done')
  // A tool concluded the turn (or no answer at all): nothing to judge.
  if (lastAssistant === undefined || endedByTool) return stop(mode === 'goal' && (!counts || open) ? 'pending_work' : 'done')
  if (mode === 'goal' && ASKS_USER.test(text)) return stop('needs_user')
  // A goal is only tracked to completion when it has an actual checklist.
  if (mode === 'goal' && (!counts || counts.completed + open === 0)) return stop('pending_work')
  if (open === 0 && !claims) return stop('done')
  if (ASKS_USER.test(text)) return stop('needs_user')
  // The assistant already stopped again after a nudge. Repeating that nudge cannot fix a failed path.
  if (nudges > 0 && (callsSinceNudge === 0 || failed.size === callsSinceNudge)) return stop('pending_work')
  if (nudges >= limit) return stop('continue_limit')
  const next = Array.isArray(todos) ? todos.find(t => t?.status === 'in_progress') ?? todos.find(t => t?.status === 'pending') : undefined
  return { continue: true, todos: counts, open, next: next?.content, nudges, claims }
}

let defaultRecord
let defaultMessage
/** Appends an ignorable plugin record through dsh-session's appendPluginRecord. */
async function appendRecord(session, type, data) {
  defaultRecord ??= import('@deepseek-ai/dsh-session').then(m => m.appendPluginRecord).catch(() => null)
  const append = await defaultRecord
  if (typeof append === 'function') append(session, type, data)
}
async function userMessage(input) {
  defaultMessage ??= import('@deepseek-ai/dsh-llm').then(m => m.createUserMessage).catch(() => null)
  const create = await defaultMessage
  return typeof create === 'function' ? create(input) : Object.freeze({ ...input, role: 'user', id: randomUUID() })
}

/** The open turn's events (from its `turn/start`) and the last todo list written before it. */
function openTurnEvents(session, turn) {
  const events = session.snapshotEvents?.() ?? []
  for (let i = events.length - 1; i >= 0; i--) {
    const e = events[i]
    if (e?.type !== 'turn/start' || (turn !== undefined && e.data?.turn !== turn)) continue
    let earlier = null
    for (let j = i - 1; j >= 0; j--) if (events[j]?.type === 'todo/write') { earlier = events[j].data?.todos ?? null; break }
    return { events: events.slice(i), earlier }
  }
  return { events: [], earlier: null }
}

/**
 * Installs the continuation at `agent/turn-stopping` and returns `record(session, data)` for other
 * turn-ending decisions (the budget refusal). Options: `limit`, `log(ctx, level, text)`,
 * `appendRecord`, `createMessage` (tests).
 */
export function setupContinuation(ctx, { limit = CONTINUE_LIMIT, log = () => {}, appendRecord: append = appendRecord, createMessage = userMessage } = {}) {
  const record = (session, data) => Promise.resolve(append(session, OUTCOME_TYPE, data)).catch(error => log(ctx, 'warn', `turn outcome not recorded: ${error?.message ?? error}`))
  ctx.on('agent/turn-stopping', async ({ agent, turn, signal }) => {
    const session = agent?.session
    if (session === undefined || signal?.aborted) return
    // Subagents report to their parent through their result; only the conversation is continued.
    if (session.header?.parentSession !== undefined) return
    let verdict
    try {
      const { events, earlier } = openTurnEvents(session, turn)
      verdict = assessStop(events, { limit, earlier, mode: activeTaskMode(session) })
    } catch (error) {
      log(ctx, 'warn', `continuation check failed: ${error?.message ?? error}`)
      return
    }
    if (!verdict.continue) {
      await record(session, { turn, reason: verdict.reason, todos: verdict.todos, nudges: verdict.nudges })
      return
    }
    const text = nudgeText(verdict, limit)
    const message = await createMessage({
      content: [{ type: 'text', text }],
      source: { kind: CONTINUE_SOURCE, form: 'notice', summary: `continue ${verdict.nudges + 1}/${limit}: ${verdict.open} open` },
    })
    if (signal?.aborted) return
    log(ctx, 'info', `turn ${turn} of ${session.id}: model stopped with ${verdict.open} open todo(s)${verdict.claims ? ' claiming it continues' : ''}; continuing (${verdict.nudges + 1}/${limit})`)
    agent.inject(message)
  })
  return { record }
}
