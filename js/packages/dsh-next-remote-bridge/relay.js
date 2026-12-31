import ssh2 from 'ssh2'
import { readFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { Duplex } from 'node:stream'
import { connectClient } from './transport.js'

// Each SSH stream has its own WebSocket. The SSH server never opens a public port.
export function relayListener(manager, privateKey, install, clients, registry, endpoint = 'wss://connect.sugardot.top/v1') {
  const active = new Map()
  function start(user, grant) {
    let registration = grant
    if (endpoint === 'wss://connect.sugardot.top/v1') {
      const file = join(process.env.LOCALAPPDATA || homedir(), 'SugarDot', 'Connect', 'host.key')
      try {
        registration += '.' + readFileSync(file, 'utf8').trim()
      } catch {
        console.warn('SugarDot Connect: private relay host key unavailable')
        return { grant, stop() {} }
      }
    }
    const sockets = new Set()
    const streams = new Set()
    let stopped = false, retry, failures = 0
    const valid = () => !stopped && manager.remoteGrant(user) === grant
    function open(path) {
      const auth = path === 'listen' ? registration : grant
      const ws = new WebSocket(endpoint + '/' + path, {headers:{Authorization:'Bearer ' + auth}})
      ws.binaryType = 'arraybuffer'
      sockets.add(ws)
      const deadline = setTimeout(() => ws.close(), 15000)
      ws.onopen = () => clearTimeout(deadline)
      ws.addEventListener('close', () => { clearTimeout(deadline); sockets.delete(ws) })
      ws.onerror = () => ws.close()
      return ws
    }
    function serve(id) {
      const ws = open('accept/' + id)
      ws.addEventListener('open', () => {
        if (!valid()) return ws.close()
        const stream = new Duplex({
          read() {},
          write(chunk, _, done) {
            if (ws.readyState !== 1) return done(new Error('Relay closed'))
            for (let i=0; i<chunk.length; i+=65536) ws.send(chunk.subarray(i, i+65536))
            function drain() {
              if (ws.readyState === 1 && ws.bufferedAmount > 512*1024) setTimeout(drain, 10)
              else done()
            }
            drain()
          },
          final(done) { ws.close(); done() },
          destroy(error, done) { ws.close(); done(error) }
        })
        streams.add(stream)
        stream.once('close', () => streams.delete(stream))
        ws.onmessage = ({data}) => {
          if (!valid() || typeof data === 'string' || stream.readableLength > 4194304) return stream.destroy()
          stream.push(Buffer.from(data))
        }
        ws.addEventListener('close', () => stream.destroy())
        stream.on('error', () => stream.destroy())
        const server = new ssh2.Server({hostKeys:[privateKey], keepaliveInterval:15000, keepaliveCountMax:3}, client => {
          clients.set(client, user)
          connectClient(client, install, manager, clients, registry, false, {user, valid})
          client.once('close', () => clients.delete(client))
        })
        server.injectSocket(stream)
      })
    }
    function listen() {
      if (!valid()) return
      const ws = open('listen')
      let alive = true
      const interval = setInterval(() => {
        if (!alive) return ws.close()
        if (ws.readyState === 1) { alive = false; ws.send('ping') }
      }, 25000)
      ws.addEventListener('open', () => { failures = 0 })
      ws.onmessage = ({data}) => {
        alive = true
        if (valid() && /^[0-9a-f-]{36}$/.test(data)) serve(data)
      }
      ws.onclose = () => {
        clearInterval(interval)
        if (valid()) retry = setTimeout(listen, Math.min(30000, 1000 * 2 ** failures++))
      }
    }
    listen()
    return { grant, stop() {
      stopped = true
      clearTimeout(retry)
      for (const stream of streams) stream.destroy()
      for (const ws of sockets) ws.close()
    } }
  }
  function sync(devices) {
    for (const [user, entry] of active) if (devices.get(user) !== entry.grant) {
      active.delete(user)
      entry.stop()
    }
    for (const [user, grant] of devices) if (!active.has(user)) active.set(user, start(user, grant))
  }
  manager.onRemoteChange(sync)
  return () => manager.onRemoteChange(null)
}
