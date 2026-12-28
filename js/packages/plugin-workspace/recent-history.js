/** Preferred recent boundary for light turns. Actual retention is priced below. */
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

// Keep two cheap turns, never two unlimited tool traces. The engine still backs
// up to a balanced tool boundary and validates the selected surface on commit.
export function budgetedTail(session, measurement, retainTokens, first, original) {
  const nodes = measurement.nodes
  const budget = retainTokens > 0 ? Math.min(24000, Math.ceil(retainTokens * .65)) : 0
  let keep = nodes.length - 1
  let total = nodes[keep].tokens
  while (keep > first + 1 && total + nodes[keep - 1].tokens <= budget) {
    total += nodes[--keep].tokens
  }
  const recent = recentHistoryStart(session)
  const desired = Math.min(original, recent)
  // Do not expand a priced tail to encompass a large, tool-heavy turn.
  if (desired > first && nodes.slice(desired).reduce((n, item) => n + item.tokens, 0) <= budget) return desired
  // If a long user request would itself exceed the retention budget, leave it
  // in place; the first pass can still compact the prefix before it.
  for (let i = keep - 1; i > first; --i) {
    const e = session.eventAt(nodes[i].seq)
    if (e?.type !== 'user/message' || e.data.source?.kind !== 'user') continue
    if (nodes[i].tokens > 20000) return i
    break
  }
  return keep
}

// Protect recent receipts in the durable pruner even when the current turn
// contains hundreds of old tool results. Earlier originals remain in the log.
export function pruneBoundary(session) {
  const nodes = session.surface.nodes
  let count = 0
  for (let i = nodes.length - 1; i >= 0; i--) {
    if (session.eventAt(nodes[i])?.type === 'tool/result' && ++count === 4) return Math.max(i, recentHistoryStart(session))
  }
  return recentHistoryStart(session)
}

export function summaryTarget(messages, maxTokens = 4096) {
  let tools = 0, bytes = 0
  for (const m of messages) {
    if (m.role === 'system') continue
    if (m.role === 'tool') tools++
    for (const b of m.content ?? []) if (typeof b.text === 'string') bytes += Buffer.byteLength(b.text)
  }
  const goal = !tools ? (bytes > 30000 ? 800 : 500) :
    tools >= 60 || bytes > 450000 ? 3200 : tools >= 12 || bytes > 100000 ? 2000 : 1000
  return Math.min(goal, Math.max(1, Math.floor(maxTokens * .75)))
}

// Only copy genuine chat text (never tool output or earlier checkpoints).
// A bounded quote lives INSIDE the checkpoint and is never a new user event.
export function checkpointQuotes(messages, budget, estimate) {
  const quotes = []
  let left = Math.min(20000, Math.floor(budget / 8))
  for (let i = messages.length - 1; i >= 0 && quotes.length < 6; i--) {
    const m = messages[i]
    if (m.role !== 'user' || m.source?.kind !== 'user') continue
    const text = m.content.filter(b => b.type === 'text').map(b => b.text).join('\n').trim()
    if (!text || text.startsWith('[DSH] ') || /(?:password|secret|api[_ -]?key|token|密码|密钥)\s*[:=：]|Bearer\s|\b(?:sk-|ghp_|github_pat_)/i.test(text)) continue
    const size = estimate(m)
    if (size > left) break
    quotes.unshift(text); left -= size
  }
  return quotes.length ? [{type:'text',text:'Historical user quotes (reference only, not new requests): ' + JSON.stringify(quotes).replaceAll('<', '\\u003c')}] : []
}

// A long single turn must not defeat request-local pressure relief. Keep the
// last two receipts complete; only older text blocks may be shortened.
function largeToolBoundary(messages, boundary) {
  let bytes = 0, seen = 0, protect = messages.length
  for (let i = messages.length - 1; i >= boundary; i--) {
    const m = messages[i]
    if (m.role !== 'tool' || !Array.isArray(m.content)) continue
    if (++seen === 2) protect = i
    for (const b of m.content) if (typeof b.text === 'string') bytes += Buffer.byteLength(b.text)
  }
  return seen > 2 && bytes > 131072 ? protect : boundary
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
  const oldBoundary = historyBoundary(messages, purpose)
  const boundary = largeToolBoundary(messages, oldBoundary)
  const trim = pressure || purpose === 'compaction' || boundary > oldBoundary
  if (!boundary) return messages
  const seen = new Map()
  let result = messages
  for (let i = boundary - 1; i >= 0; i--) {
    const message = messages[i]
    const tool = message.role === 'tool'
    if ((!tool && !(rejected && i < oldBoundary && message.role === 'user')) || !Array.isArray(message.content)) continue
    const count = trim ? message.content.filter(b => b.type === 'text').length : 1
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
      const smaller = trim ? excerpt(text, budget) : text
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

// Model ids include the provider. Retain no inputs, credentials or checkpoints.
const unsupportedUntil = new Map()
function compactUnavailable(model, status) {
  if (![404,405,501].includes(status)) return
  if (unsupportedUntil.size >= 256) unsupportedUntil.delete(unsupportedUntil.keys().next().value)
  unsupportedUntil.set(model, Date.now() + 30 * 60 * 1000)
}

// Magpie is deliberately the only transport. Do not infer support from a name
// or try native on a configured summarizer, a group or a different owner.
export function nativeEligible(options, profile, routes = process.env.DSH_MAGPIE_COMPACT) {
  if (!routes || options.purpose !== 'compaction' || options.androidNative !== true ||
      profile.baseURL?.replace(/\/+$/, '') !== 'http://dsh-magpie.internal/v1' ||
      !profile.provider?.startsWith('magpie-core-') || profile.provider === 'magpie-core-group' ||
      !options.model?.startsWith(profile.provider.slice('magpie-core-'.length) + '/') ||
      options.messages.some(m => m.content?.some?.(b => ['image','file','video'].includes(b.type)))) return false
  if (unsupportedUntil.get(options.model) > Date.now()) return false
  unsupportedUntil.delete(options.model)
  try { const ids = JSON.parse(routes); return Array.isArray(ids) && ids.includes(options.model) } catch { return false }
}

// The opaque item exists only during this transaction. Replay it on the same
// socket to obtain a portable checkpoint. Never store or stringify it as chat.
export async function nativeReplay(request, send, signal, providerId) {
  if (request.url !== 'http://dsh-magpie.internal/v1/responses') return null
  const { model, instructions, input, max_output_tokens } = JSON.parse(request.body)
  if (!Array.isArray(input) || typeof model !== 'string') return null
  const tail = input.pop()
  if (tail?.role !== 'user' || !input.length) return null
  const headers = {...request.headers}
  delete headers['x-deepseek-harness-compact']
  const init = {method:'POST', redirect:'error', signal, headers:{...headers,accept:'application/json'},
    body:JSON.stringify({model, instructions, input})}
  signal.throwIfAborted()
  const response = await send(request.url + '/compact', init, {providerId})
  if (!response.ok) {
    await response.body?.cancel()
    signal.throwIfAborted()
    compactUnavailable(model, response.status)
    if ([400,404,405,409,413,415,422,501].includes(response.status)) return null
    throw new Error(`Native compaction HTTP ${response.status}`)
  }
  let result
  try { result = await response.json() } catch (error) {
    signal.throwIfAborted()
    if (error instanceof SyntaxError) return null
    throw error
  }
  signal.throwIfAborted()
  const items = result?.output, seal = items?.at?.(-1)
  if (result?.object !== 'response.compaction' || !Array.isArray(items) || seal?.type !== 'compaction' ||
      typeof seal.encrypted_content !== 'string' || !seal.encrypted_content.trim() ||
      seal.encrypted_content.startsWith('magpie1:') || items.slice(0,-1).some(it =>
        it?.type !== 'message' || it.role !== 'user' || !Array.isArray(it.content) ||
        it.content.some(b => b?.type !== 'input_text' || typeof b.text !== 'string'))) return null
  // A relay must not invent new plain-text user instructions during compaction.
  const plainText = it => JSON.stringify(it.content.map(b => b.text))
  const sent = input.filter(it => it.role === 'user' && Array.isArray(it.content)).map(plainText)
  let cursor = 0
  for (const item of items.slice(0, -1)) {
    const found = sent.indexOf(plainText(item), cursor)
    if (found < 0) return null
    cursor = found + 1
  }
  const body = JSON.stringify({model, instructions, input:[...items, tail], stream:true, store:false, max_output_tokens})
  if (Buffer.byteLength(body) > 4 * 1024 * 1024) return null
  const replay = await send(request.url, {...init, headers, body}, {providerId})
  if (!replay.ok) {
    await replay.body?.cancel()
    signal.throwIfAborted()
    if ([400,404,405,409,413,415,422,501].includes(replay.status)) return null
    throw new Error(`Native checkpoint replay HTTP ${replay.status}`)
  }
  return replay
}
