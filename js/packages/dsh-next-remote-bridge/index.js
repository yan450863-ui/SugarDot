import { createConnection } from 'node:net'
import { createHash } from 'node:crypto'
import { pairingManager } from './pairing.js'
import { assistants, phoneModels } from './assistants.js'
import { relayListener } from './relay.js'
import { channelRegistry, lanListener } from './connections.js'
import { promises as fs, watch } from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { connectClient, createAccessRecord, privateAddresses, isPrivateIpv4 } from './transport.js'
import Schema from '@deepseek-ai/schemastery'
import { credentialKey } from '@deepseek-ai/dsh-credentials'
import { HarnessSdkJsonRpcServer } from '@deepseek-ai/dsh-sdk-jsonrpc-server'
import { JsonRpcLineTransport } from '@deepseek-ai/dsh-sdk-protocol'
import ssh2 from 'ssh2'

export const name = 'sugardot-remote-bridge'
export const inject = ['agents', 'workingDirectory', 'credentials']
const FIXED_PORT = 2222

export const Config = Schema.object({
  listenAddress: Schema.string().default(''),
  username: Schema.string().default('sugardot'),
  allowedRoot: Schema.string().default(''),
})

const secretKey = credentialKey(name, 'ssh-access')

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

async function installSdkChannel(ctx, channel, variables, bufferedData, registry, manager, username, valid) {
  const allowedRoot = manager.root
  const remoteId = variables.DSH_REMOTE_ID
  if (!remoteId || remoteId.length > 80 || /[\r\n]/.test(remoteId)) throw new Error('Invalid SugarDot host id')
  const requested = variables.DSH_REMOTE_WORKDIR?.trim() || allowedRoot
  const requestedPath = path.resolve(allowedRoot, requested)
  const cwd = await fs.realpath(requestedPath)
  if (!(await fs.stat(cwd)).isDirectory()) throw new Error('The requested work directory is not a directory')
  if (!withinAllowedRoot(allowedRoot, cwd)) throw new Error('The requested work directory is outside the allowed DSH workspace')
  if (!valid() || allowedRoot !== manager.root) return channel.close()
  await registry.open(username, remoteId, channel, signal => {
    if (!valid() || allowedRoot !== manager.root) throw new Error('Device or directory changed')
    const namespace = `sugardot_${createHash('sha256').update(remoteId).digest('hex').slice(0, 12)}_`
    const transport = new JsonRpcLineTransport(channel, channel)
    const sdk = new HarnessSdkJsonRpcServer(ctx, sessionPeer(transport, namespace))
    const desktop = assistants(ctx, cwd, manager, username, signal)
    const phone = phoneModels(ctx, desktop, signal)
    let initialized = false
    transport.onRequest(async (method, params) => {
      signal.throwIfAborted()
      if (method === 'initialize') {
        await ctx.get('loader')?.await()
        signal.throwIfAborted()
        params = { ...params, ...ctx.get('agentDefaultModel')?.currentSelection(), cwd, approvalRequests: true }
        const result = await sdk.handleRequest(method, params)
        initialized = true
        return { ...result, sugarDotRelay: manager.registration(username) ?? '', sugarDotDesktop: 1, sugarDotAssistants: 2, sugarDotPhoneModels: 1, sugarDotMetrics: 1 }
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
    signal.addEventListener('abort', () => transport.close(), { once: true })
    channel.write(`DSH-REMOTE-OK ${cwd}\n`)
    if (bufferedData.length) channel.unshift(bufferedData)
    transport.start()
    channel.resume()
    return () => sdk.shutdown()
  })
}

export async function apply(ctx, config) {
  const { version } = JSON.parse(await fs.readFile(new URL('./package.json', import.meta.url), 'utf8'))
  if (config.username === 'sugardot-codex' || !/^[A-Za-z0-9._-]{1,32}$/.test(config.username)) throw new Error('Username contains unsupported characters')

  const preferred = config.listenAddress.trim()
  if (preferred && !isPrivateIpv4(preferred)) throw new Error('Use a private IPv4 address for the bridge')
  if (process.platform !== 'win32') throw new Error('请在 Windows 上使用糖点连接助手和 DSH NEXT 插件')
  const clients = new Map()

  await ctx.effect(async () => {
    let stopRelay, trayWatcher, controls=Promise.resolve()
    let listener
    let manager
    const registry = channelRegistry((username, active) => manager.connected(username, active))
    const disconnect = username => {
      manager?.stopTerminal(username)
      void registry.disconnect(username)
      for (const [client, owner] of clients) if (!username || owner === username) {
        clients.delete(client)
        client.end()
      }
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
      manager = pairingManager({ record, host: null, port: FIXED_PORT, user: config.username,
        key, root: canonicalRoot, save, disconnect })
      listener = lanListener({
        preferred, addresses: privateAddresses,
        changed: manager.endpoint,
        detach(server) {
          disconnect()
          server.close()
        },
        async listen(address) {
          const server = new ssh2.Server({
            hostKeys: [record.privateKey], keepaliveInterval: 15000, keepaliveCountMax: 3,
          }, (client, info) => {
            clients.set(client, undefined)
            connectClient(client, installSdkChannel.bind(null, ctx), manager, clients, registry, isPrivateIpv4(info.ip))
            client.once('close', () => clients.delete(client))
          })
          await new Promise((resolve, reject) => {
            server.once('error', reject)
            server.listen(FIXED_PORT, address, () => {
              server.off('error', reject)
              server.on('error', error => console.warn(`[${name}] SSH listener error`, error.message))
              resolve()
            })
          })
          console.info(`[${name}] SSH bridge listening on ${address}:${FIXED_PORT}`)
          return server
        },
      })
      const home = process.env.LOCALAPPDATA && path.join(process.env.LOCALAPPDATA,'SugarDot','Bridge')
      const paused = home && path.join(home,'dsh-paused.flag')
      const startRelay = () => { stopRelay ??= relayListener(manager, record.privateKey, installSdkChannel.bind(null, ctx), clients, registry) }
      const disabled = Boolean(paused && await fs.stat(paused).catch(()=>false))
      await listener.start(disabled)
      if (!disabled) startRelay()
      if (process.env.LOCALAPPDATA && !process.env.NODE_TEST_CONTEXT) {
        try {
          const tray = path.join(process.env.LOCALAPPDATA, 'SugarDot', 'Bridge')
          await fs.mkdir(tray, { recursive: true })
          trayWatcher = watch(tray, { persistent: false }, async (_, file) => {
            // The request file contains no pairing data. Return a ticket only over the user's private pipe.
            if (/^ctl-[0-9a-f]{32}$/.test(file)) {
              controls=controls.then(async()=>{
                const token=file.slice(4), message=path.join(tray,file)
                const info=await fs.lstat(message).catch(()=>null)
                if (!info?.isFile() || info.size>8192 || Date.now()-info.mtimeMs>5000) return
                const payload=JSON.parse(await fs.readFile(message,'utf8'))
                await fs.unlink(message)
                const pipe=createConnection('\\\\.\\pipe\\SugarDot-'+token)
                pipe.on('error',()=>pipe.destroy())
                pipe.setTimeout(4500,()=>pipe.destroy())
                await new Promise((resolve,reject)=>pipe.once('connect',resolve).once('error',reject))
                try {
                  if (payload.action==='stop') {
                    await fs.writeFile(paused,'1'); stopRelay?.(); stopRelay = null; await listener.pause()
                  } else if (payload.action==='start') {
                    await fs.rm(paused,{force:true}); await listener.resume(); startRelay()
                  }
                  if (payload.action === 'version') return pipe.end(version + '\n')
                  if (payload.action === 'reload') {
                    const hmr = ctx.get('hmr')
                    pipe.end(hmr ? 'reloading\n' : 'unsupported\n')
                    // The old instance's stop() drains controls. Let this request finish first.
                    if (hmr) setImmediate(async () => {
                      try { await hmr.runExclusive(() => hmr.reconcileProfile()) }
                      catch { console.warn('SugarDot plugin reload failed') }
                    })
                    return
                  }
                  if (payload.action === 'directory') return pipe.end(import.meta.dirname + '\n')
                  if (payload.action === 'permissions') {
                    const rows = payload.permission ? await manager.change(payload) : manager.permissions()
                    return pipe.end(JSON.stringify(rows) + '\n')
                  }
                  const code = listener.active && (payload.action === 'chat' || payload.action === 'invite') ? manager.refresh(payload.action, payload.group, payload.remote) : ''
                  pipe.end((code || (listener.active?'active':'inactive'))+'\n')
                } catch { pipe.end('failed\n') }
              }).catch(()=>{})
              return
            }
          })
          trayWatcher.on('error', () => trayWatcher.close())
        } catch { console.warn('SugarDot tray integration unavailable') }
      }
    }
    const stop = async () => {
      trayWatcher?.close()
      await controls
      stopRelay?.()
      await listener?.stop()
      await registry.stop()
      await manager?.close()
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
