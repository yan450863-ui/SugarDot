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
