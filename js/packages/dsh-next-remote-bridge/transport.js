import { createHash, generateKeyPairSync } from 'node:crypto'
import os from 'node:os'
import { isIPv4 } from 'node:net'
import ssh2 from 'ssh2'

export function isPrivateIpv4(address) {
  if (!isIPv4(address)) return false
  const [first, second] = address.split('.').map(Number)
  return first === 10 || first === 192 && second === 168 || first === 172 && second >= 16 && second <= 31
}

export function privateAddresses() {
  return Object.values(os.networkInterfaces()).flatMap(values => values ?? [])
    .filter(value => (value.family === 'IPv4' || value.family === 4) && !value.internal && isPrivateIpv4(value.address))
    .map(value => value.address)
}

export function createAccessRecord() {
  const { privateKey } = generateKeyPairSync('rsa', { modulusLength: 3072 })
  const privateKeyPem = privateKey.export({ type: 'pkcs1', format: 'pem' }).toString()
  const parsed = ssh2.utils.parseKey(privateKeyPem)
  if (parsed instanceof Error || Array.isArray(parsed)) throw new Error('Could not create the SSH host key')
  const publicKey = parsed.getPublicSSH()
  const fingerprint = `SHA256:${createHash('sha256').update(publicKey).digest('base64').replace(/=+$/, '')}`
  return { kind: 'grant', payload: { devices: [], privateKey: privateKeyPem, fingerprint } }
}

function readPreamble(channel, onReady, onFailure) {
  let buffer = Buffer.alloc(0)
  let finished = false
  const timer = setTimeout(() => finish(new Error('SSH preamble timed out')), 20_000)
  const onData = chunk => {
    if (finished) return
    buffer = Buffer.concat([buffer, chunk])
    if (buffer.length > 65_536) return finish(new Error('SSH preamble exceeded its size limit'))
    const boundary = buffer.indexOf('\n\n')
    if (boundary < 0) return
    const variables = Object.create(null)
    for (const line of buffer.subarray(0, boundary).toString('utf8').split('\n')) {
      if (!line) continue
      const separator = line.indexOf('=')
      if (separator <= 0) return finish(new Error('Invalid SSH preamble'))
      const key = line.slice(0, separator)
      if (!/^[A-Z_][A-Z0-9_]*$/.test(key)) return finish(new Error('Invalid SSH environment name'))
      variables[key] = line.slice(separator + 1)
    }
    channel.pause()
    const extra = buffer.subarray(boundary + 2)
    finish(undefined, variables, extra)
  }
  function finish(error, variables, extra) {
    if (finished) return
    finished = true
    clearTimeout(timer)
    channel.off('data', onData)
    if (error) onFailure(error)
    else onReady(variables, extra)
  }
  channel.on('data', onData)
  channel.on('close', () => finish(new Error('SSH channel closed before its preamble completed')))
}

function rejectChannel(channel, kind, error) {
  if (channel.destroyed || channel.closed || channel.writableEnded) return
  const detail = String(error?.message ?? error).replace(/[\r\n]/g, ' ').slice(0, 240)
  channel.end(`DSH-REMOTE-ERR ${kind} ${detail}\n`)
}

export function connectClient(sshClient, install, manager, clients, registry, localPeer = false, relay = null) {
  let identity
  sshClient.on('authentication', auth => {
    if (!clients.has(sshClient) || relay && (!relay.valid() || auth.username !== relay.user)) return auth.reject()
    if (auth.method === 'password' && typeof auth.password === 'string') {
      identity = manager.authenticate(auth.username, auth.password)
    }
    if (!identity || relay && identity.ticket) return auth.reject(['password'])
    clients.set(sshClient, identity.username)
    auth.accept()
  })
  sshClient.on('ready', () => {
    sshClient.on('session', (accept, reject) => {
      if (!clients.has(sshClient)) return reject?.()
      const session = accept()
      let phoneName, scan
      session.on('env', (ack, decline, info) => {
        if (info.key === 'SUGARDOT_SCAN' && /^[a-f0-9]{32}$/.test(info.val)) {
          scan = info.val
          return ack?.()
        }
        if (info.key !== 'SUGARDOT_PHONE' || typeof info.val !== 'string') return decline?.()
        phoneName = info.val.replace(/[^\p{L}\p{N}\p{M} ._()+-]/gu, '').trim().slice(0, 48)
        ack?.()
      })
      session.on('shell', (_accept, decline) => decline?.())
      session.on('subsystem', (_accept, decline) => decline?.())
      session.on('exec', async (acceptExec, rejectExec, info) => {
        if (!clients.has(sshClient) || relay && !relay.valid()) return rejectExec?.()
        const command = typeof info.command === 'string' ? info.command : ''
        if (command === 'sugardot/check-v1' && !identity.ticket && !relay && localPeer) {
          const channel = acceptExec()
          channel.on('error', () => channel.destroy())
          channel.end('OK\n')
          return
        }
        if (identity.ticket) {
          if (command !== 'sugardot-pair-v1') return rejectExec?.()
          const channel = acceptExec()
          channel.on('error', () => channel.destroy())
          void manager.issue(identity.ticket, channel, phoneName, scan)
          return
        }
        if (phoneName) void manager.rememberName(identity.username, phoneName)
        if (command === 'sugardot-powershell-v1') {
          if ((!localPeer && !relay) || !manager.canTerminal(identity.username)) return rejectExec?.()
          manager.openTerminal(identity.username, acceptExec())
          return
        }
        if (command.startsWith('sugardot-resume-v1 ')) {
          const channel = acceptExec()
          channel.on('error', () => channel.destroy())
          if (relay) return channel.close()
          try {
            const reply = await manager.resume(identity.username, command.slice('sugardot-resume-v1 '.length), scan)
            channel.end(reply === true ? 'OK\n' : reply ? JSON.stringify(reply) + '\n' : 'EXPIRED\n')
          } catch { channel.end('EXPIRED\n') }
          return
        }
        if (command.length > 8192 || !command.startsWith("sh -c 'while IFS= read -r l") || !command.includes('--profile sdk')) {
          rejectExec?.()
          return
        }
        const channel = acceptExec()
        channel.on('error', () => channel.destroy())
        readPreamble(channel, (variables, extra) => {
          install(channel, variables, extra, registry, manager, identity.username,
            () => clients.get(sshClient) === identity.username && manager.paired(identity.username) && (!relay || relay.valid()))
            .catch(error => rejectChannel(channel, 'workdir', error))
        }, error => rejectChannel(channel, 'nodsh', error))
      })
    })
  })
  sshClient.on('error', error => console.warn(`[sugardot-remote-bridge] SSH client error`, error.message))
}
