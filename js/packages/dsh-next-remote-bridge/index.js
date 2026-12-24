import { createHash, generateKeyPairSync } from 'node:crypto'
import { pairingManager } from './pairing.js'
import { assistants, phoneModels } from './assistants.js'
import { promises as fs } from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { isIPv4 } from 'node:net'
import Schema from '@deepseek-ai/schemastery'
import { credentialKey } from '@deepseek-ai/dsh-credentials'
import { HarnessSdkJsonRpcServer } from '@deepseek-ai/dsh-sdk-jsonrpc-server'
import { JsonRpcLineTransport } from '@deepseek-ai/dsh-sdk-protocol'
import { Remote, TypertRemoteService } from '@deepseek-ai/dsh-typert-protocol'
import ssh2 from 'ssh2'

export const name = 'sugardot-remote-bridge'
export const inject = ['agents', 'workingDirectory', 'credentials']

export const Config = Schema.object({
  listenAddress: Schema.string().default(''),
  port: Schema.number().default(2222),
  username: Schema.string().default('sugardot'),
  allowedRoot: Schema.string().default(''),
})

const secretKey = credentialKey(name, 'ssh-access')

class PairingPanel extends TypertRemoteService {
  constructor(ctx, manager) {
    super(ctx, 'sugarDotPairing')
    this.manager = manager
  }

  async open() {
    if (this.ctx.invocation?.peer.principal.kind !== 'owner') throw new Error('仅限电脑端打开配对窗口')
    await this.manager.show()
    return true
  }
}

Remote(PairingPanel.prototype.open, {
  name: 'open',
  kind: 'method',
  addInitializer(initialize) { initialize.call(Object.create(PairingPanel.prototype)) },
})

function isPrivateIpv4(address) {
  if (!isIPv4(address)) return false
  const [first, second] = address.split('.').map(Number)
  return first === 10 || first === 192 && second === 168 || first === 172 && second >= 16 && second <= 31
}

function privateAddresses() {
  return Object.values(os.networkInterfaces()).flatMap(values => values ?? [])
    .filter(value => (value.family === 'IPv4' || value.family === 4) && !value.internal && isPrivateIpv4(value.address))
    .map(value => value.address)
}

function resolveListenAddress(config) {
  const address = config.listenAddress.trim()
  const selected = address || privateAddresses().find(value => value.startsWith('192.168.')) || privateAddresses()[0]
  if (!selected || !isPrivateIpv4(selected)) throw new Error('No private IPv4 address is available for the bridge')
  return selected
}

function createAccessRecord() {
  const { privateKey } = generateKeyPairSync('rsa', { modulusLength: 3072 })
  const privateKeyPem = privateKey.export({ type: 'pkcs1', format: 'pem' }).toString()
  const parsed = ssh2.utils.parseKey(privateKeyPem)
  if (parsed instanceof Error || Array.isArray(parsed)) throw new Error('Could not create the SSH host key')
  const publicKey = parsed.getPublicSSH()
  const fingerprint = `SHA256:${createHash('sha256').update(publicKey).digest('base64').replace(/=+$/, '')}`
  return { kind: 'grant', payload: { devices: [], privateKey: privateKeyPem, fingerprint } }
}

async function accessRecord(ctx) {
  const existing = await ctx.credentials.readRecord(secretKey)
  if (existing?.kind === 'grant'
      && typeof existing.payload?.privateKey === 'string' && typeof existing.payload?.fingerprint === 'string') return existing.payload
  const created = createAccessRecord()
  const stored = await ctx.credentials.modifyRecord(secretKey, current => current ?? created)
  if (stored?.kind !== 'grant'
      || typeof stored.payload?.privateKey !== 'string' || typeof stored.payload?.fingerprint !== 'string') {
    throw new Error('The DSH credentials store cannot save the bridge key')
  }
  return stored.payload
}

function withinAllowedRoot(rootPath, candidate) {
  const relative = path.relative(rootPath, candidate)
  return relative === '' || (!relative.startsWith(`..${path.sep}`) && relative !== '..' && !path.isAbsolute(relative))
}

function sessionPeer(transport, prefix) {
  const children = new Set()
  const owns = id => typeof id === 'string' && (id.startsWith(prefix) || children.has(id))
  function external(params) {
    const result = { ...params }
    for (const key of ['sessionId', 'parentSessionId', 'childSessionId']) {
      if (result[key]?.startsWith(prefix)) result[key] = result[key].slice(prefix.length)
    }
    return result
  }
  return {
    notify(method, params) {
      if (!owns(params?.sessionId ?? params?.parentSessionId)) return
      if (method === 'subagent.started') children.add(params.childSessionId)
      transport.notify(method, external(params))
      if (method === 'subagent.finished') children.delete(params.childSessionId)
    },
    request(method, params, signal) {
      if (!owns(params.sessionId)) throw new Error('Unexpected SDK session')
      return transport.request(method, external(params), signal)
    },
  }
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

function installSdkChannel(ctx, channel, variables, bufferedData, servers, manager, username) {
  const allowedRoot = manager.root
  const remoteId = variables.DSH_REMOTE_ID
  if (!remoteId || remoteId.length > 80 || /[\r\n]/.test(remoteId)) throw new Error('Invalid SugarDot host id')
  const requested = variables.DSH_REMOTE_WORKDIR?.trim() || allowedRoot
  const requestedPath = path.resolve(allowedRoot, requested)
  return fs.realpath(requestedPath).then(cwd => fs.stat(cwd).then(stat => {
    if (!stat.isDirectory()) throw new Error('The requested work directory is not a directory')
    if (!withinAllowedRoot(allowedRoot, cwd)) throw new Error('The requested work directory is outside the allowed DSH workspace')
    if (channel.destroyed || channel.closed) return
    const namespace = `sugardot_${createHash('sha256').update(remoteId).digest('hex').slice(0, 12)}_`
    const transport = new JsonRpcLineTransport(channel, channel)
    const sdk = new HarnessSdkJsonRpcServer(ctx, sessionPeer(transport, namespace))
    const lifetime = new AbortController()
    const desktop = assistants(ctx, cwd, manager, username, lifetime.signal)
    const phone = phoneModels(ctx, desktop, lifetime.signal)
    let initialized = false
    servers.add(sdk)
    transport.onRequest(async (method, params) => {
      if (method === 'initialize') {
        await ctx.get('loader')?.await()
        params = { ...params, ...ctx.get('agentDefaultModel')?.currentSelection(), cwd, approvalRequests: true }
        const result = await sdk.handleRequest(method, params)
        initialized = true
        return { ...result, sugarDotDesktop: 1, sugarDotAssistants: 2, sugarDotPhoneModels: 1 }
      }
      if (initialized && method === 'phone/models') return desktop('phoneModels')
      if (initialized && method === 'phone/select') {
        if (typeof params?.sessionId !== 'string' || !/^[\w.-]{1,128}$/.test(params.sessionId)) return { error: 'hidden' }
        return phone(namespace + params.sessionId, params)
      }
      if (initialized && method.startsWith('desktop/')) return desktop(method.slice(8), params)
      if (method.startsWith('session/')) {
        if (typeof params?.sessionId !== 'string' || !/^[\w.-]{1,128}$/.test(params.sessionId)) throw new Error('Invalid session ID')
        params = { ...params, sessionId: namespace + params.sessionId }
        if (method === 'session/working-directory/set') {
          const current = await sdk.getWorkingDirectory({ sessionId: params.sessionId })
          const target = await fs.realpath(path.resolve(current.cwd, params.path))
          if (!withinAllowedRoot(allowedRoot, target)) throw new Error('Directory outside workspace')
          params.path = target
        }
      }
      return sdk.handleRequest(method, params)
    })
    const close = () => {
      lifetime.abort()
      channel.off('end', close)
      channel.off('close', close)
      transport.close()
      void sdk.shutdown().catch(error => console.error(`[${name}] SDK session cleanup failed`, error))
        .finally(() => servers.delete(sdk))
    }
    channel.once('close', close)
    channel.once('end', close)
    channel.write(`DSH-REMOTE-OK ${cwd}\n`)
    if (bufferedData.length) channel.unshift(bufferedData)
    transport.start()
    channel.resume()
  }))
}

function rejectChannel(channel, kind, error) {
  const detail = String(error?.message ?? error).replace(/[\r\n]/g, ' ').slice(0, 240)
  channel.end(`DSH-REMOTE-ERR ${kind} ${detail}\n`)
}

function connectClient(sshClient, ctx, manager, clients, servers) {
  let identity
  sshClient.on('authentication', auth => {
    if (auth.method === 'password' && typeof auth.password === 'string') {
      identity = manager.authenticate(auth.username, auth.password)
    }
    if (!identity) return auth.reject(['password'])
    clients.set(sshClient, identity.username)
    auth.accept()
  })
  sshClient.on('ready', () => {
    sshClient.on('session', (accept, reject) => {
      const session = accept()
      session.on('shell', (_accept, decline) => decline?.())
      session.on('subsystem', (_accept, decline) => decline?.())
      session.on('exec', (acceptExec, rejectExec, info) => {
        const command = typeof info.command === 'string' ? info.command : ''
        if (identity.ticket) {
          if (command !== 'sugardot-pair-v1') return rejectExec?.()
          const channel = acceptExec()
          channel.on('error', () => channel.destroy())
          void manager.issue(identity.ticket, channel)
          return
        }
        if (command.length > 8192 || !command.startsWith("sh -c 'while IFS= read -r l") || !command.includes('--profile sdk')) {
          rejectExec?.()
          return
        }
        const channel = acceptExec()
        channel.on('error', () => channel.destroy())
        readPreamble(channel, (variables, extra) => {
          Promise.resolve().then(() => installSdkChannel(ctx, channel, variables, extra, servers, manager, identity.username))
            .catch(error => rejectChannel(channel, 'workdir', error))
        }, error => rejectChannel(channel, 'nodsh', error))
      })
    })
  })
  sshClient.on('error', error => console.warn(`[${name}] SSH client error`, error.message))
}

export async function apply(ctx, config) {
  if (!Number.isInteger(config.port) || config.port < 1024 || config.port > 65535) throw new Error('Port must be between 1024 and 65535')
  if (!/^[A-Za-z0-9._-]{1,32}$/.test(config.username)) throw new Error('Username contains unsupported characters')

  const listenAddress = resolveListenAddress(config)
  if (process.platform !== 'win32') throw new Error('此版本的扫码配对窗口需要 Windows')
  const servers = new Set()
  const clients = new Map()

  await ctx.effect(async () => {
    let sshServer
    let manager
    const disconnect = username => {
      for (const [client, owner] of clients) if (!username || owner === username) client.end()
    }
    const start = async () => {
      const record = await accessRecord(ctx)
      const allowedRoot = config.allowedRoot || record.root || path.join(os.homedir(), 'SugarDot')
      if (!path.isAbsolute(allowedRoot)) throw new Error('Set allowedRoot to an absolute workspace directory')
      if (!config.allowedRoot && !record.root) await fs.mkdir(allowedRoot, { recursive: true })
      const canonicalRoot = await fs.realpath(allowedRoot)
      const rootStat = await fs.stat(canonicalRoot)
      if (!rootStat.isDirectory()) throw new Error('The allowed workspace path is not a directory')
      const save = async (devices, root) => {
        await ctx.credentials.modifyRecord(secretKey, async current => {
          if (current?.payload?.fingerprint !== record.fingerprint) throw new Error('Host key changed')
          return { kind: 'grant', payload: { privateKey: record.privateKey, fingerprint: record.fingerprint, devices, root } }
        })
      }
      const key = 'ssh-rsa ' + ssh2.utils.parseKey(record.privateKey).getPublicSSH().toString('base64')
      manager = pairingManager({ record, host: listenAddress, port: config.port, user: config.username,
        key, root: canonicalRoot, save, disconnect })
      sshServer = new ssh2.Server({ hostKeys: [record.privateKey] }, client => {
        clients.set(client, undefined)
        connectClient(client, ctx, manager, clients, servers)
        client.once('close', () => clients.delete(client))
      })
      sshServer.on('error', error => console.error(`[${name}] SSH listener failed`, error.message))
      await new Promise((resolveListen, rejectListen) => {
        sshServer.once('error', rejectListen)
        sshServer.listen(config.port, listenAddress, () => {
          sshServer.off('error', rejectListen)
          resolveListen()
        })
      })
      new PairingPanel(ctx, manager)
      console.info(`[${name}] SSH bridge listening on ${listenAddress}:${config.port}`)
    }
    const stop = async () => {
      disconnect()
      await manager?.close()
      for (const server of servers) await server.shutdown().catch(error => console.error(`[${name}] SDK cleanup failed`, error.message))
      if (sshServer) await new Promise(resolveClose => sshServer.close(resolveClose))
    }
    try {
      await start()
    } catch (error) {
      await stop()
      throw error
    }
    return stop
  }, 'sugardot-remote-bridge.listen')
}
