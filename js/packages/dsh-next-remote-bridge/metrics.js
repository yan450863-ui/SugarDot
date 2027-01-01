// Only aggregate counters leave the authorized observation. Never forward prompts, tools,
// raw streams, provider configuration or a projection object to the phone.
const count = n => Number.isSafeInteger(n) && n >= 0 ? n : undefined
const positive = n => count(n) || undefined
const fields = ['uncached', 'output', 'read', 'write', 'reasoning', 'reportedInput', 'missing', 'writtenReports']
const empty = () => Object.fromEntries(fields.map(key => [key, 0]))
const input = u => u.uncached + u.read + u.write
const counters = ['inputTokens', 'outputTokens', 'cacheReadTokens', 'cacheWriteTokens', 'reasoningTokens',
  'input', 'output', 'cacheRead', 'cacheWrite']
const hasUsage = u => u != null && typeof u === 'object' && counters.some(key => count(u[key]) != null)
function add(total, u) {
  for (const key of fields) total[key] += u[key]
}
function sample(data, at, start, previous) {
  const stream = Array.isArray(data.stream) ? data.stream : []
  const raw = hasUsage(data.usage) ? data.usage :
    stream.findLast(r => r?.type === 'chunk' && r.chunk?.type === 'usage' && hasUsage(r.chunk.usage))?.chunk.usage
  const read = count(raw?.cacheReadTokens) ?? count(raw?.cacheRead)
  const write = count(raw?.cacheWriteTokens) ?? count(raw?.cacheWrite)
  const u = { uncached: count(raw?.inputTokens) ?? count(raw?.input) ?? 0, output: count(raw?.outputTokens) ?? count(raw?.output) ?? 0,
    reasoning: count(raw?.reasoningTokens) ?? 0, read: read ?? 0, write: write ?? 0,
    missing: read == null ? 1 : 0, writtenReports: write == null ? 0 : 1 }
  u.reportedInput = read == null ? 0 : input(u)
  let first, last, reasoning = false, invalid = false
  for (const frame of stream) {
    if (!['text-chunks', 'reasoning-chunks', 'tool-call-chunks'].includes(frame?.type)) continue
    if (!positive(frame.time0) || !Array.isArray(frame.dt)) { invalid = true; continue }
    if (frame.type === 'reasoning-chunks') reasoning = true
    let end = frame.time0
    for (const d of frame.dt) {
      if (count(d) == null || !positive(end + d)) { invalid = true; break }
      end += d
    }
    first = Math.min(first ?? frame.time0, frame.time0)
    last = Math.max(last ?? end, end)
  }
  const measured = positive(data.outputDurationMs) ?? (!invalid && (!u.reasoning || reasoning) ? positive(last - first) : undefined)
  const firstAt = positive(data.firstTokenTime) ?? first
  const requestStart = start ?? (previous?.u.output === u.output ? previous.requestStart : undefined)
  // Same short-burst rule as Magpie and the Android reply footer.
  const burst = measured < 1000 && firstAt <= at && firstAt - requestStart > 4 * measured
  const exact = measured >= 250 && !burst
  const duration = exact ? measured : positive(at - start)
  return { u, at: positive(at), first: firstAt <= at ? firstAt : undefined, duration: duration >= 250 ? duration : undefined,
    requestStart, estimate: !exact, reported: raw != null }
}

// Never forward provider messages, custom codes or request identifiers.
const routeCodes = new Set(['TRANSPORT', 'STREAM_CLOSED', 'TIMEOUT', 'RATE_LIMIT', 'RATE_LIMIT_EXCEEDED',
  'SERVER', 'QUOTA', 'ACCOUNT_QUOTA', 'INSUFFICIENT_QUOTA', 'EMPTY_RESPONSE', 'MALFORMED_RESPONSE', 'INVALID_RESPONSE'])
function routeIssue(error) {
  const issue = {}
  const status = count(error?.status ?? error?.statusCode ?? error?.httpStatus)
  if (status >= 400 && status <= 599) issue.status = status
  if (routeCodes.has(error?.code)) issue.code = error.code
  return issue
}

// Same boundaries as DSH's durable token meter. A settlement can replace the last
// attempt for that step. A retry event makes the previous billable sample independent.
export function desktopMetrics(events, values, messages, zone) {
  const bySeq = new Map(messages.filter(m => m.role === 'assistant').map(m => [m.seq, m]))
  const usage = empty()
  const out = { usage, turns: 0, calls: 0, tools: 0, compactions: 0 }
  const days = new Map()
  let date
  if (typeof zone === 'string' && zone.length <= 64) {
    try { date = new Intl.DateTimeFormat('sv-SE', { timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit' }) }
    catch { /* a bad or unknown timezone must not lose the rest of the session */ }
  }
  let turn, step, context, window
  function finish(end) {
    if (!turn) return
    const total = empty()
    let timed = 0, ms = 0, estimated = false, partial = false
    for (const s of turn.samples) {
      add(total, s.u)
      if (date && s.at && s.at < 8640000000000000) {
        const key = date.format(s.at)
        const day = days.get(key) ?? { day: key, input: 0, output: 0, calls: 0, partial: false }
        day.input += input(s.u)
        day.output += s.u.output
        day.calls++
        day.partial ||= !s.reported
        days.set(key, day)
      }
      if (input(s.u)) context = input(s.u)
      if (s.u.output && s.duration) {
        timed += s.u.output
        ms += s.duration
        estimated ||= s.estimate
      } else if (s.u.output || !s.reported) partial = true
    }
    add(usage, total)
    out.calls += turn.samples.length
    out.turnStart = turn.start
    out.turnEnd = end >= turn.start ? end : undefined
    const record = bySeq.get(turn.reply)
    if (turn.route) out.route = turn.route
    else delete out.route
    if (record && (input(total) || total.output)) {
      const at = turn.start
      record.stats = { usage: total, start: at, end: end >= at ? end : undefined,
        latency: count(turn.firstToken - at), timed, ms, estimated, partial,
        calls: turn.samples.length, tools: turn.tools }
    }
    turn = undefined
    step = undefined
  }
  function begin(time, n) { turn = { start: count(time), n, samples: [], tools: 0 } }
  for (const event of events) {
    const { type, data: d, time, seq } = event
    if (!d || (event.surfaceOp != null && event.surfaceOp !== 'append')) continue
    if (type === 'turn/start') { finish(); begin(time, d.turn); delete out.result; delete out.issue }
    if (type === 'user/message' && d.source?.kind === 'user') {
      if (turn?.samples.length) finish(time)
      if (!turn) begin(time, d.turn)
      turn.start = count(time) ?? turn.start
      out.turns++
    }
    if (turn && turn.n === d.turn) {
      if (type === 'llm/retry' && positive(d.retry) && count(d.step) != null) {
        turn.retryStep = d.step
        out.issue = { ...routeIssue(d.failure), retry: d.retry }
        if (d.mode !== 'always' && count(d.maxRetries) >= d.retry) out.issue.limit = d.maxRetries
      }
      if (out.issue?.retry && turn.retryStep === d.step) {
        if (type === 'llm/retry-started') out.issue.started = true
        if (type === 'step/end' || type === 'assistant/message') delete out.issue
      }
      if (type === 'step/start') delete out.issue
    }
    if (type === 'request/context') window = positive(d.contextWindow)
    if (type === 'step/start') step = { time: count(time), turn: d.turn, step: d.step }
    if (type === 'step/end') step = undefined
    if (type === 'llm/retry-started' && count(d.turn) != null && count(d.step) != null &&
        (turn?.previous === d.turn + ':' + d.step || (step?.turn === d.turn && step.step === d.step))) {
      if (turn) turn.previous = undefined
      step = { time: count(time), turn: d.turn, step: d.step }
    }
    if (type === 'tool/call') { out.tools++; if (turn) turn.tools++ }
    if (type === 'compaction/summary') out.compactions++
    if (type === 'todo/write' && Array.isArray(d.todos)) {
      out.tasks = d.todos.length
      out.done = d.todos.filter(t => t?.status === 'completed').length
    }
    if (type === 'assistant/message' || type === 'assistant/attempt') {
      if (!turn) begin(step?.time, d.turn)
      const key = count(d.turn) != null && count(d.step) != null ? d.turn + ':' + d.step : undefined
      const start = key && step?.turn === d.turn && step?.step === d.step ? step.time : undefined
      const previous = key && key === turn.previous ? turn.samples.at(-1) : undefined
      const s = sample(d, time, start, previous)
      // Failed attempts can have a partial stream that never reached the transcript.
      // Only the first settled assistant message can report turn latency.
      if (type === 'assistant/message' && !Object.hasOwn(turn, 'firstToken')) turn.firstToken = s.first
      const source = d.message?.source
      if (typeof source?.provider === 'string' && typeof source.model === 'string' &&
        [source.provider, source.model].every(value => value && value.length <= 128 && !value.includes('://')))
        turn.route = { provider: source.provider, model: source.model }
      if (previous) {
        if (s.reported || !previous.reported) {
          if (s.duration == null && s.u.output === previous.u.output) {
            s.duration = previous.duration
            s.estimate = previous.estimate
          }
          turn.samples[turn.samples.length - 1] = s
        }
      } else turn.samples.push(s)
      turn.previous = key
      if (type === 'assistant/message' && Array.isArray(d.message?.content) &&
          d.message.content.some(item => item?.type === 'text' && typeof item.text === 'string' && item.text.trim())) turn.reply = seq
      step = undefined
    }
    if (type === 'turn/end' && (turn?.n == null || d.turn == null || d.turn === turn.n)) {
      finish(count(time))
      const result = d.reason?.kind === 'error' ? 'failed' : d.reason?.kind ?? d.status
      if (result === 'failed') out.issue = routeIssue(d.reason?.error)
      else delete out.issue
      if (['completed', 'failed', 'stopped', 'interrupted', 'cancelled'].includes(result)) out.result = result
    }
  }
  finish()
  if (days.size) out.days = [...days.values()].sort((a, b) => a.day.localeCompare(b.day)).slice(-730)
  // A wire projection may be the buckets themselves or a state with totals.
  // Do not add these to the events or infer a reported zero hit rate from a default zero.
  const native = values?.tokenUsage?.totals ?? values?.tokenUsage
  if (native && !input(usage) && !usage.output) {
    usage.uncached = count(native.uncachedInputTokens) ?? 0
    usage.output = count(native.outputTokens) ?? 0
    usage.read = count(native.cacheReadTokens) ?? 0
    usage.write = count(native.cacheWriteTokens) ?? 0
    usage.reportedInput = usage.read ? input(usage) : 0
    usage.writtenReports = usage.write ? 1 : 0
    usage.missing = 1
  }
  const pressure = values?.contextPressure
  const parts = values?.contextBreakdown
  const projected = count(pressure?.projectedTokens)
  const measured = count(pressure?.pressureTokens) ?? context
  out.contextTokens = projected ?? measured
  out.estimated = projected != null && projected !== measured
  out.window = positive(pressure?.contextWindow) ?? window
  if (parts && out.contextTokens !== 0) out.parts = { system: count(parts.systemTokens) ?? 0, tools: count(parts.toolsTokens) ?? 0, chat: count(parts.messageTokens) ?? 0 }
  return out
}

// Codex reports inclusive input. Its 'last' bucket is one model call, not an entire turn.
// Never present that bucket as turn usage or infer the speed from wall-clock duration.
export function codexMetrics(thread, update) {
  const summary = { turns: 0, tools: 0, compactions: 0 }
  for (const turn of thread.turns ?? []) {
    if (turn.items?.some(item => item.type === 'userMessage')) summary.turns++
    for (const item of turn.items ?? []) {
      if (['commandExecution', 'fileChange', 'mcpToolCall', 'dynamicToolCall', 'collabAgentToolCall', 'webSearch', 'imageView'].includes(item.type)) summary.tools++
      if (item.type === 'contextCompaction') summary.compactions++
    }
  }
  const latest = thread.turns?.at(-1)
  if (latest?.status === 'failed') {
    summary.result = 'failed'
    summary.issue = routeIssue(latest.error)
  }
  const info = thread.tokenUsage ?? update
  const total = info?.total
  const prompt = count(total?.inputTokens), output = count(total?.outputTokens)
  if (prompt != null && output != null) {
    const hits = count(total.cachedInputTokens)
    const read = hits <= prompt ? hits : undefined
    summary.usage = { ...empty(), uncached: prompt - (read ?? 0), output, read: read ?? 0,
      reportedInput: read == null ? 0 : prompt, reasoning: count(total.reasoningOutputTokens) ?? 0 }
  }
  summary.window = positive(info?.modelContextWindow)
  summary.contextTokens = positive(info?.last?.inputTokens)
  return summary
}
