// One SDK owner per paired device and phone installation. A replacement waits for
// the old SDK to release its journals, even if TCP hasn't reported the loss yet.
export function channelRegistry(onChange = () => {}) {
  const slots = new Map()
  let stopped = false

  async function open(username, instance, channel, start) {
    if (stopped || channel.closed || channel.destroyed || channel.readableEnded) return
    const key = JSON.stringify([username, instance])
    const previous = slots.get(key)
    const lifetime = new AbortController()
    let release
    let cleanup
    let ready = false
    const slot = { username, close }
    slots.set(key, slot)
    const preceding = previous?.close()

    function close() {
      if (cleanup) return cleanup
      cleanup = Promise.resolve(preceding).then(() => release?.())
        .catch(error => console.error('[sugardot-remote-bridge] SDK cleanup failed', error.message))
        .finally(() => { if (slots.get(key) === slot) slots.delete(key) })
      lifetime.abort()
      channel.off('end', close)
      channel.off('close', close)
      if (!channel.destroyed && !channel.closed) channel.close()
      if (ready) onChange(username, false)
      return cleanup
    }
    channel.once('end', close)
    channel.once('close', close)
    try {
      await preceding
      if (lifetime.signal.aborted) return
      release = start(lifetime.signal)
      if (!lifetime.signal.aborted) {
        ready = true
        onChange(username, true)
      }
    } catch (error) {
      close()
      throw error
    }
  }

  function disconnect(username) {
    return Promise.all([...slots.values()].filter(slot => !username || slot.username === username)
      .map(slot => slot.close()))
  }
  return { open, disconnect, stop() { stopped = true; return disconnect() } }
}

// Host startup may precede Wi-Fi. Retry without changing the port or falling
// back to a wildcard address. Keep a working interface when other NICs appear.
export function lanListener({ addresses, preferred, listen, detach, changed, interval = 10000 }) {
  let active
  let timer
  let pending
  let stopped = false
  let paused = false
  let lastFailure
  async function refresh() {
    if (stopped || paused) return
    const available = addresses()
    if (active && available.includes(active.host) && active.server.address()) return
    if (active) {
      const previous = active
      active = undefined
      changed(null)
      detach(previous.server)
    }
    const host = preferred ? available.find(ip => ip === preferred) :
      available.find(ip => ip.startsWith('192.168.')) ?? available[0]
    if (!host) { changed(null, '等待电脑连接局域网'); return }
    try {
      const server = await listen(host)
      if (stopped || paused) { detach(server); return }
      active = { server, host }
      lastFailure = undefined
      changed(host)
    } catch (error) {
      if (stopped) return
      if (lastFailure !== error.message) console.warn('[sugardot-remote-bridge] retrying LAN listener', error.message)
      lastFailure = error.message
      changed(null, error.code === 'EADDRINUSE' ? '端口被占用，正在重试' : '局域网暂不可用，正在重试')
    }
  }
  function check() {
    if (!stopped) pending ??= refresh().finally(() => { pending = undefined })
    return pending
  }
  return {
    check,
    get active() { return Boolean(active && !paused && !stopped) },
    async pause() {
      paused=true
      await pending
      if (active) detach(active.server)
      active=undefined
      changed(null, '连接已关闭')
    },
    async resume() { paused=false; await check() },
    start(disabled=false) {
      paused=disabled
      timer = setInterval(() => { check()?.catch(error => console.warn('LAN check failed', error.message)) }, interval)
      timer.unref?.()
      return check()
    },
    async stop() {
      stopped = true
      clearInterval(timer)
      await pending
      if (active) detach(active.server)
      active = undefined
    }
  }
}
