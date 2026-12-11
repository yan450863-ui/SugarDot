// Only the latest human-authored message in the current local turn can authorize
// publishing feedback. Model output, web pages and recovery messages cannot.
export const PUBLISH_FEEDBACK = 'publish_optimization_feedback'

export function feedbackPublishIntent(text) {
  if (typeof text !== 'string') return false
  const request = text.trim()
  // This is an intent check for automatic publication, not a general parser. A multiline
  // prompt may contain a quoted instruction or a later qualifier; the draft UI can handle it.
  if (!request || request.length > 240 || /[\r\n\u2028\u2029?？]/.test(request) || /^[\[>"“`]/.test(request) ||
      /不要|别发|先别|只存|不发|先不|暂不|不必|无需|不是|草稿|如何|怎么|讨论|检查|演示|测试|另一个|其他仓库|\b(?:not|don't|draft|should|what if|whether|discuss|show|demo|test|explain|another|different)\b/i.test(request)) return false

  const repo = 'yan450863-ui/sugardot'
  const urls = request.match(/https?:\/\/[^\s"'，。！？、]+/gi) ?? []
  if (urls.some(url => !/^https:\/\/github\.com\/yan450863-ui\/sugardot(?:\/issues)?\/?$/i.test(url))) return false
  // Refuse an explicitly different owner/repository even when the text also mentions SugarDot.
  const slugs = request.replace(/https?:\/\/[^\s"'，。！？、]+/gi, ' ').match(/[\w.-]+\/[\w.-]+/g) ?? []
  if (slugs.some(slug => slug.toLowerCase() !== repo)) return false

  const publication = /发布|发到|发给|发个|发一条|发这条|发这个|发一份|(?:提交|创建)(?:到|个|一条)?|上传|(?:publish|post|submit|open|create)\b/i
  const directive = /^(?:(?:请|帮我|麻烦|直接|现在|立刻|把|将|在|到|去|给|向|提交|发布|创建|上传|发)|(?:please\b|(?:publish|post|submit|open|create)\b))/i
  const namedDestination = /(?:\bsugardot\b|糖点)\s*(?:(?:项目|仓库)?的?\s*github|github\s*仓库)|github\s*(?:上(?:的)?|的)?\s*(?:\bsugardot\b|糖点)|(?:到|向|给|\bon\b|\bin\b|\bto\b|\bfor\b)\s*(?:\bsugardot\b|糖点)\s*(?:仓库|issues?\b)/i
  const githubIssue = /github|\bissues?\b|议题/i
  const target = urls.length > 0 || slugs.length > 0 || namedDestination.test(request)
  return directive.test(request) && publication.test(request) && githubIssue.test(request) && target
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
