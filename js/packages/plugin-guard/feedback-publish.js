// Only the latest human-authored message in the current local turn can authorize
// publishing feedback. Model output, web pages and recovery messages cannot.
export const PUBLISH_FEEDBACK = 'publish_optimization_feedback'

export function feedbackPublishIntent(text) {
  if (typeof text !== 'string') return false
  const first = text.trim().split(/\r?\n/, 1)[0].trim()
  if (!first || first.length > 240 || /^[\[>"“`]/.test(first) || /[?？]|不要|别发|先别|只存|不发|先不|暂不|(?:do not|don't|not yet|draft only|should|what if|can (?:it|the model))/i.test(first)) return false

  const publication = /发布|发到|发给|发个|发一条|发这条|发这个|发一份|(?:提交|创建)(?:到|个|一条)?|上传|(?:publish|post|submit|open|create)\b/i
  const publicIssue = /github|\bissues?\b/i
  const directive = /^(?:(?:请|帮我|麻烦|直接|现在|立刻|把|将|在|到|去|给|向|提交|发布|创建|上传|发)|(?:please\b|(?:publish|post|submit|open|create)\b))/i
  return directive.test(first) && publication.test(first) && publicIssue.test(first)
}

export function feedbackPublishRequest(session) {
  const id = String(session?.id ?? '')
  if (!id || id.startsWith('auto_') || session?.header?.parentSession != null) return null
  const events = session.snapshotEvents?.() ?? []
  for (let i = events.length - 1; i >= 0; i--) {
    const event = events[i]
    if (event.type === 'turn/end' || event.type === 'turn/start') return null
    if (event.type !== 'user/message' || event.data?.source?.kind !== 'user' ||
        (event.surfaceOp != null && event.surfaceOp !== 'append')) continue
    // No earlier message can override a later correction or a new ambiguous request.
    const text = Array.isArray(event.data.content) ? event.data.content.filter(x => x?.type === 'text').map(x => x.text ?? '').join('\n') : ''
    return feedbackPublishIntent(text) ? String(event.seq ?? event.data.id ?? i) : null
  }
  return null
}
