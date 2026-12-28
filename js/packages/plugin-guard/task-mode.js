// Task modes are turn-scoped and selected only by an explicit command in the person's
// message, never by a model reply, subagent output, automation or continuation notice.
const QUICK_MODE = /^\/(plan|goal)(?:[ \t\n]+)(\S[\s\S]*)$/i
const READ_TOOLS = new Set(['read', 'glob', 'grep', 'ask_user_question'])

const isPerson = e => e?.type === 'user/message' && e.data?.source?.kind === 'user' &&
  (e.surfaceOp == null || e.surfaceOp === 'append')
const textOf = message => Array.isArray(message?.data?.content)
  ? message.data.content.filter(block => block?.type === 'text').map(block => block.text ?? '').join('\n').trim()
  : ''
const appResume = text => text.startsWith('[DSH] ')

export function selectedTaskMode(events, beforeTurn = []) {
  // Latch to the first person message of the turn. A steering message cannot
  // accidentally lift a read-only plan while earlier tool calls are still in flight.
  let text = textOf(events.find(isPerson))
  if (appResume(text)) {
    // Recovery/Continue doesn't grant new permissions or silently turn a plan into execution.
    let to = beforeTurn.length
    for (let i = beforeTurn.length - 1; i >= 0; i--) {
      if (beforeTurn[i]?.type !== 'turn/start') continue
      const candidate = textOf(beforeTurn.slice(i + 1, to).find(isPerson))
      to = i
      if (candidate && !appResume(candidate)) { text = candidate; break }
    }
  }
  const match = QUICK_MODE.exec(text)
  return match ? match[1].toLowerCase() : 'standard'
}

export function activeTaskMode(session) {
  const id = String(session?.id ?? '')
  if (!id || id.startsWith('auto_') || session?.header?.parentSession !== undefined) return 'standard'
  const events = session.snapshotEvents?.() ?? []
  for (let i = events.length - 1; i >= 0; i--) {
    if (events[i]?.type === 'turn/end') break
    if (events[i]?.type === 'turn/start') return selectedTaskMode(events.slice(i + 1), events.slice(0, i))
  }
  return 'standard'
}

export function taskModeRefusal(mode, tool) {
  if (mode === 'plan' && !READ_TOOLS.has(tool))
    return 'Plan mode is read-only. Research with read-only tools, present the plan and let the user start a separate turn to execute it.'
}

export function taskModePrompt(mode) {
  if (mode === 'plan') return 'Planning turn (/plan). Analyze using only read, glob and grep. Ask for clarification only if essential. Present a concise ordered plan with scope, assumptions, confirmation points and verification. Do not execute it, schedule it, or imply it is approved. A later request to execute is a separate turn and still needs all usual approvals.'
  if (mode === 'goal') return 'Goal turn (/goal). Derive explicit acceptance criteria from the request. If a necessary decision is missing, ask and stop. Work within the approved scope in this turn. Verify each criterion against observed results and report the evidence or remaining gap. Continue directly with tools while making progress. Stop for approval, user questions, cancellation, budget, errors or lack of progress. Do not change permissions or schedule work. A goal grants no extra authority.'
  return ''
}
