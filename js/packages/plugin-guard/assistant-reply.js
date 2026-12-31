const UPDATE_MS = 50

// Preview frames go over the SDK without entering history or model context.
export function forwardAssistantReplies(ctx) {
  const active = new Map()
  const send = (sessionId, attempt, phase, text) => ctx.emit('sdk-extensions/notify', 'android.assistant.reply', {
    sessionId, attemptId: attempt.id, turn: attempt.turn, step: attempt.step, phase,
    ...(text === undefined ? {} : { text }),
  })
  const remove = sessionId => {
    clearTimeout(active.get(sessionId)?.timer)
    active.delete(sessionId)
  }
  ctx.on('agent/assistant-stream', ({ agent, frame }) => {
    const sessionId = String(agent.session.id)
    if (frame.type === 'start') {
      remove(sessionId)
      const attempt = { id: frame.attemptId, turn: frame.turn, step: frame.step, pending: [], sent: false }
      active.set(sessionId, attempt)
      send(sessionId, attempt, 'start')
      return
    }
    const attempt = active.get(sessionId)
    if (attempt?.id !== frame.attemptId) return
    if (frame.type === 'end') {
      remove(sessionId)
      if (attempt.pending.length) send(sessionId, attempt, 'append', attempt.pending.join(''))
      send(sessionId, attempt, 'end')
      return
    }
    const chunk = frame.chunk
    // Only explicitly marked public summary deltas may enter the preview.
    if (chunk?.type === 'reasoning-delta') {
      const summary = chunk.publicSummary === true && typeof chunk.text === 'string' && chunk.text
      if (summary || (!attempt.thinking && !attempt.sent)) send(sessionId, attempt, 'thinking', summary || undefined)
      attempt.thinking = true
      return
    }
    if (chunk?.type !== 'text-delta' || !chunk.text) return
    const text = attempt.sent && attempt.block !== chunk.index ? '\n' + chunk.text : chunk.text
    attempt.block = chunk.index
    if (!attempt.sent) {
      attempt.sent = true
      send(sessionId, attempt, 'append', text)
      return
    }
    attempt.pending.push(text)
    if (attempt.timer !== undefined) return
    attempt.timer = setTimeout(() => {
      attempt.timer = undefined
      send(sessionId, attempt, 'append', attempt.pending.join(''))
      attempt.pending.length = 0
    }, UPDATE_MS)
    attempt.timer.unref?.()
  })
  ctx.effect(() => () => { for (const id of active.keys()) remove(id) }, 'android-assistant-reply')
}
