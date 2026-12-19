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

// Only rewrite the outbound copy. Keep tool call IDs, error flags and the latest two turns.
export function reduceHistory(messages, pressure = false) {
  let boundary = -1, turns = 0
  for (let i = messages.length - 1; i >= 0; i--) {
    if (messages[i].role === 'user' && ++turns === 2) { boundary = i; break }
  }
  if (boundary < 1) return messages
  const seen = new Map()
  let result = messages
  for (let i = boundary - 1; i >= 0; i--) {
    const message = messages[i]
    if (message.role !== 'tool' || !Array.isArray(message.content)) continue
    const content = message.content.map(block => {
      if (block.type !== 'text' || typeof block.text !== 'string' || block.text.length < 1024) return block
      const text = block.text
      if (seen.has(text)) return { ...block, text: '[重复工具输出，内容与后续工具结果 ' + seen.get(text) + ' 相同]' }
      seen.set(text, message.toolCallId)
      if (!pressure || text.length <= 4096) return block
      return { ...block, text: text.slice(0, 3000) + '\n[旧工具输出已节选，完整内容保留在历史记录]\n' + text.slice(-900) }
    })
    if (content.some((b, j) => b !== message.content[j])) {
      if (result === messages) result = messages.slice()
      result[i] = { ...message, content }
    }
  }
  return result
}

export function smallerHistory(messages, body, rejected) {
  if (!rejected && Buffer.byteLength(body, 'utf8') < 3 * 1024 * 1024) return messages
  return reduceHistory(messages, true)
}
