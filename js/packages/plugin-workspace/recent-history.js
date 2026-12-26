/** Index of the earliest surface node that must remain verbatim during automatic compaction. */
export function recentHistoryStart(session) {
  const nodes = session.surface.nodes
  let start = nodes.length
  let turns = 0, userInTurn = false, i = nodes.length - 1
  for (let seq = nodes[i]; i >= 0 && seq >= 0; seq--) {
    const event = session.eventAt(seq)
    if (event?.type === 'turn/start') {
      if (userInTurn && ++turns === 2) break
      userInTurn = false
    }
    if (seq !== nodes[i]) continue
    if (event?.type === 'user/message' && event.data.source?.kind === 'user' &&
        !event.data.content?.[0]?.text?.startsWith('[DSH] ')) {
      userInTurn = true
      start = i
    }
    i--
  }
  return start
}

// The summarizer already receives only the older span. Its final user message
// is the summarization instruction. Never count it as a new conversation turn.
function historyBoundary(messages, purpose) {
  if (purpose === 'compaction') return messages.length
  let turns = 0
  for (let i = messages.length - 1; i >= 0; i--) {
    const message = messages[i]
    if (message.role !== 'user' || (message.source?.kind && message.source.kind !== 'user')) continue
    if (message.content?.[0]?.text?.startsWith('[DSH] ')) continue
    if (++turns === 2) return i
  }
  return 0
}

// Cut on code point boundaries. Leave room for the marker and the end of
// the result, where command failures and final status often appear.
function excerpt(text, limit) {
  if (Buffer.byteLength(text) <= limit) return text
  const bytes = Buffer.from(text)
  let head = Math.floor((limit - 96) * 0.7)
  let tail = bytes.length - (limit - 96 - head)
  while ((bytes[head] & 0xc0) === 0x80) head--
  while ((bytes[tail] & 0xc0) === 0x80) tail++
  return bytes.toString('utf8', 0, head) + '\n[旧工具输出已节选，完整内容保留在历史记录]\n' + bytes.toString('utf8', tail)
}

// Request-local edits only. Never mutate the session, tool arguments, call IDs,
// system messages or user text. A rejected request gets one tighter budget.
export function reduceHistory(messages, pressure = false, purpose, rejected = false) {
  const boundary = historyBoundary(messages, purpose)
  if (!boundary) return messages
  const seen = new Map()
  let result = messages
  for (let i = boundary - 1; i >= 0; i--) {
    const message = messages[i]
    const tool = message.role === 'tool'
    if ((!tool && !(rejected && message.role === 'user')) || !Array.isArray(message.content)) continue
    const count = pressure ? message.content.filter(b => b.type === 'text').length : 1
    const budget = Math.max(256, Math.floor((rejected ? 1536 : 8192) / Math.max(1, count)))
    const content = message.content.map(block => {
      if (rejected && block.type === 'image' && !block.offloaded && block.attachment?.attachmentId) {
        return { ...block, offloaded: true }
      }
      if (!tool || block.type !== 'text' || typeof block.text !== 'string') return block
      const text = block.text
      if (text.length >= 1024 && message.toolCallId) {
        const later = seen.get(text)
        if (later && later !== message.toolCallId) return { ...block, text: '[重复工具输出，内容与后续工具结果 ' + later + ' 相同]' }
        seen.set(text, message.toolCallId)
      }
      const smaller = pressure ? excerpt(text, budget) : text
      return smaller === text ? block : { ...block, text: smaller }
    })
    if (content.some((b, j) => b !== message.content[j])) {
      if (result === messages) result = messages.slice()
      result[i] = { ...message, content }
    }
  }
  return result
}

export function smallerHistory(messages, body, rejected, purpose) {
  if (!rejected && Buffer.byteLength(body) < 3 * 1024 * 1024) return messages
  return reduceHistory(messages, true, purpose, rejected)
}

// A notebook result is only for the turn that explicitly requested it. Never
// send its payload to a compactor or replay it for subsequent user turns.
export function notebookMessages(messages, purpose) {
  const ids = new Set()
  let lastUser = -1
  for (const [i, message] of messages.entries()) {
    if (message.role === 'user') lastUser = i
    if (message.role !== 'assistant' || !Array.isArray(message.content)) continue
    for (const block of message.content) {
      if (block.type === 'tool-call' && ['notebook_read', 'notebook_add'].includes(block.name)) ids.add(block.id)
    }
  }
  if (!ids.size) return messages
  return messages.map((message, i) => {
    if (!purpose && i >= lastUser) return message
    if (message.role === 'tool' && ids.has(message.toolCallId)) {
      return { ...message, content: [{ type: 'text', text: '[notebook omitted]' }] }
    }
    if (message.role !== 'assistant' || !Array.isArray(message.content)) return message
    return { ...message, content: message.content.map(block =>
      block.type === 'tool-call' && ids.has(block.id) ? { ...block, arguments: '{}' } : block) }
  })
}
