import { createHash, randomUUID } from 'node:crypto'
import { activeTaskMode, selectedTaskMode } from './task-mode.js'
import { nudgeText, CONTINUE_LIMIT } from '../prompts/tasks.js'
export { nudgeText, CONTINUE_LIMIT } from '../prompts/tasks.js'

export const OUTCOME_TYPE = 'plugin:android-guard/turn-outcome'
export const CONTINUE_SOURCE = 'android-continue'

const ASKS_USER = /[?？][\s)）」』"'*_~`]*$|请(你|您)?(确认|选择|决定|告诉|提供|回复|授权|批准)|需要(你|您)(确认|选择|决定|提供|登录|操作)|等待(用户|审批|授权)|是否(继续|需要|要)|要不要|please (confirm|choose|tell|let me know)|do you want|should i\b|need your|awaiting (approval|input|confirmation)/i
const BLOCKED = /暂停|停止|取消|拒绝|审批|授权|无法|失败|受阻|异常|超限|预算|不要继续|不用继续|无需继续|不再继续|别继续|\b(stop|cancel|pause|abort|denied|refused|approval|permission|blocked|failed|error|budget|cannot|can't|do not continue)\b/i
const MORE_WORK = /(?:我将|我会|接下来|下一步|还需|仍需|继续)(?:继续)?(?:核验|验证|检查|处理|执行|完成|修复|测试|确认)|下一轮|自动继续|稍后继续|\b(?:I(?:'ll| will| am going to) (?:continue|resume|verify|check|test|finish)|next round|still need to|one item remains)\b/i
const textOf = content => Array.isArray(content) ? content.filter(b => b?.type === 'text').map(b => b.text ?? '').join('\n').trim() : ''

// Call IDs change on retries. Only a new successful observation since the last notice
// can justify another step. Keep fingerprints local to this turn and out of the log.
function goalProgress(events) {
  const pending = new Map(), seen = new Set()
  let progress = false, requested = false
  for (const e of events) {
    if (e?.surfaceOp != null && e.surfaceOp !== 'append') continue
    const d = e?.data
    if (e?.type === 'user/message') {
      if (d?.source?.kind === CONTINUE_SOURCE) progress = false
      if (d?.source?.kind === 'user') {
        if (requested && BLOCKED.test(textOf(d.content))) return false
        requested = true
      }
    } else if (e?.type === 'tool/call' && d?.callId) {
      if (d.name === 'ask_user_question') return false
      pending.set(d.callId, d)
    } else if (e?.type === 'tool/result') {
      const message = d?.message
      if (d?.error != null || message?.isError) return false
      const id = message?.source?.callId ?? message?.toolCallId
      const call = pending.get(id)
      if (!call) continue
      pending.delete(id)
      if (!call.name || call.name === 'load_tools' || !message.content?.length) continue
      const key = createHash('sha256').update(JSON.stringify([call.name, call.arguments, message.content])).digest('hex')
      if (!seen.has(key)) progress = true
      seen.add(key)
    }
  }
  return progress && !pending.size
}

/** Evaluate only a single open turn. Normal answers and proposals never trigger another step. */
export function assessStop(events, { limit = CONTINUE_LIMIT, mode = selectedTaskMode(events) } = {}) {
  const nudges = events.filter(e => e?.type === 'user/message' && e.data?.source?.kind === CONTINUE_SOURCE).length
  const stop = reason => ({ continue: false, reason, nudges })
  const last = events.findLast(e => e?.type === 'assistant/message' && (e.surfaceOp == null || e.surfaceOp === 'append'))?.data
  const content = last?.message?.content
  const text = textOf(content)
  if (!text || content.some(b => b?.type === 'tool-call')) return stop(mode === 'goal' ? 'pending_work' : 'done')
  if (mode === 'standard') return stop('done')
  if (ASKS_USER.test(text)) return stop('needs_user')
  if (mode !== 'goal') return stop('done')
  const chunks = Array.isArray(last.stream) ? last.stream : last.stream?.chunks
  const finish = chunks?.findLast(c => c?.type === 'finish')?.reason
  if ((finish && (finish.kind ?? finish) !== 'stop') || BLOCKED.test(text)) return stop('pending_work')
  if (!MORE_WORK.test(text)) return stop('done')
  if (!goalProgress(events)) return stop('pending_work')
  if (nudges >= limit) return stop('continue_limit')
  return { continue: true, nudges }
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
      const events = session.snapshotEvents?.() ?? []
      const start = events.findLastIndex(e => e?.type === 'turn/start' || e?.type === 'turn/end')
      if (events[start]?.type !== 'turn/start' || events[start].data?.turn !== turn) return
      verdict = assessStop(events.slice(start), { limit, mode: activeTaskMode(session) })
    } catch (error) {
      log(ctx, 'warn', `continuation check failed: ${error?.message ?? error}`)
      return
    }
    if (!verdict.continue) {
      await record(session, { turn, reason: verdict.reason, nudges: verdict.nudges })
      return
    }
    const text = nudgeText(verdict, limit)
    const message = await createMessage({
      content: [{ type: 'text', text }],
      source: { kind: CONTINUE_SOURCE, form: 'notice', summary: `continue ${verdict.nudges + 1}/${limit}` },
    })
    if (signal?.aborted) return
    log(ctx, 'info', `turn ${turn} of ${session.id}: goal made progress, continuing (${verdict.nudges + 1}/${limit})`)
    agent.inject(message)
  })
  return { record }
}
