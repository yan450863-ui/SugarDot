import { createHash } from 'node:crypto'
import { spawn, spawnSync } from 'node:child_process'
import { mkdir, readFile, realpath, rename, writeFile, unlink } from 'node:fs/promises'
import path from 'node:path'
import { pathToFileURL } from 'node:url'
import ssh2 from 'ssh2'
import { createInterface } from 'node:readline'
import { connectClient, createAccessRecord, privateAddresses, isPrivateIpv4 } from './transport.js'
import { lanFiles, lanInfo } from './lan-files.js'
import { lanJobs } from './lan-jobs.js'
import { pairingManager, moveGrants } from './pairing.js'
import { assistants } from './assistants.js'
import { executable, sharedAppServer } from './codex.js'
import { relayListener } from './relay.js'
import { channelRegistry, lanListener } from './connections.js'

// Keep outstanding requests only for the same paired phone and installation.
// No prompt or decision is replayed after a transport change.
export function sessionPool(manager) {
  const sessions = new Map()
  function drop(user) {
    for (const [key, entry] of sessions) if (!user || entry.user === user) {
      sessions.delete(key)
      clearTimeout(entry.timer)
      entry.life.abort()
    }
  }
  function attach(user, instance, signal) {
    const key = JSON.stringify([user, instance])
    let entry = sessions.get(key)
    if (!entry) {
      if (sessions.size >= 32) throw new Error('Too many connections')
      const life = new AbortController()
      entry = { user, life, desktop: assistants(null, manager.root, manager, user, life.signal) }
      sessions.set(key, entry)
    }
    clearTimeout(entry.timer)
    signal.addEventListener('abort', () => {
      if (sessions.get(key) !== entry) return
      const expire = () => {
        if (sessions.get(key) !== entry) return
        if (entry.desktop.busy()) {
          entry.timer = setTimeout(expire, 60000)
          entry.timer.unref()
          return
        }
        sessions.delete(key)
        entry.life.abort()
      }
      entry.timer = setTimeout(expire, 300000)
      entry.timer.unref()
    }, {once:true})
    return entry.desktop
  }
  return { attach, drop }
}

// The Codex entry never loads the DSH SDK or accepts shell/session requests.
export async function installCodex(channel, variables, extra, registry, manager, username, valid) {
  const id = variables.DSH_REMOTE_ID
  if (!id || id.length > 80 || !valid()) throw new Error('Invalid device')
  await registry.open(username, id, channel, signal => {
    const files = manager.filesOnly ? lanFiles(manager.root, signal, () => valid() && manager.lanEnabled()) : null
    const desktop = files ? null : manager.pool?.attach(username, id, signal) ?? assistants(null, manager.root, manager, username, signal)
    let initialized = false
    async function request({ method, params }) {
      if (!valid() || signal.aborted) throw new Error('Disconnected')
      if (method === 'initialize') {
        initialized = true
        const sugarDotRelay = manager.registration?.(username) ?? ''
        if (files) return {sugarDotFiles:1, ...(sugarDotRelay && {sugarDotRelay})}
        return { ...(sugarDotRelay && {sugarDotRelay}), sugarDotDesktop: 1, sugarDotAssistants: 2, sugarDotMetrics: 1 }
      }
      if (files) {
        if (!initialized || typeof method !== 'string' || !method.startsWith('lan/')) return {error:'unsupported'}
        const tools = manager.jobs && manager.toolsEnabled()
        if (tools && method.startsWith('lan/job/'))
          return manager.jobs.dispatch(username,method.slice(8),params,() => valid() && manager.toolsEnabled())
        if (method === 'lan/info') return { ...lanInfo(manager.root), files: manager.lanEnabled(), toolsEnabled: !!tools,
          ...(tools ? {tools:manager.jobs.info()} : {}) }
        if (!manager.lanEnabled()) return {error:'files-locked'}
        return files(method.slice(4), params ?? {})
      }
      if (!initialized || !method.startsWith('desktop/') || method === 'desktop/phoneModels') throw new Error('Unsupported method')
      if (manager.coopOnly && (method !== 'desktop/coop' || params?.mode !== 'mcp')) return {error:'unsupported'}
      if (method === 'desktop/read' && params?.stream === 1 && typeof params.id === 'string') {
        const notify = frame => {
          if (!signal.aborted && valid() && !channel.destroyed && channel.writableLength < 512000) {
            channel.write(JSON.stringify({ jsonrpc: '2.0', method: 'desktop/live', params: { ...frame, id: params.id } }) + '\n')
          }
        }
        return desktop('read', { ...params, notify })
      }
      const result = await desktop(method.slice(8), params ?? {})
      if (valid() && !signal.aborted && (method === 'desktop/attach' || method === 'desktop/send')) {
        if (result?.error === 'writer') manager.writerStatus?.(true)
        else if (result?.accepted) manager.writerStatus?.(false)
      }
      return result
    }
    let buffer = ''
    channel.setEncoding('utf8')
    channel.on('data', chunk => {
      buffer += chunk
      if (buffer.length > 2_000_000) return channel.close()
      let end
      while ((end = buffer.indexOf('\n')) >= 0) {
        const line = buffer.slice(0, end)
        buffer = buffer.slice(end + 1)
        let message
        try { message = JSON.parse(line) } catch { return channel.close() }
        if (message?.id == null) continue
        const reply = value => {
          if (!signal.aborted && valid()) channel.write(JSON.stringify({ jsonrpc: '2.0', id: message.id, ...value }) + '\n')
        }
        request(message).then(result => reply({ result }), () => reply({ error: { code: -32601, message: 'Unsupported Codex request' } }))
      }
    })
    channel.write('DSH-REMOTE-OK ' + (files ? 'lan-files' : manager.root) + '\n')
    if (extra.length) channel.unshift(extra)
    channel.resume()
  })
}

function protect(mode, data) {
  const ps = path.join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
  const result = spawnSync(ps, ['-NoProfile','-NonInteractive','-File',path.join(import.meta.dirname,'protect.ps1'),mode],
    { input: Buffer.from(data).toString('base64'), windowsHide: true, timeout: 10000, encoding: 'utf8' })
  if (result.status !== 0 || !result.stdout.trim()) throw new Error('无法访问 Windows 当前用户的配对存储')
  return Buffer.from(result.stdout.trim(), 'base64')
}

export async function startShared(token, onExit, args = ['app-server'], binary) {
  const digest = createHash('sha256').update(token).digest('hex')
  const child = spawn(binary ?? await executable(), [...args,'--listen','ws://127.0.0.1:0',
    '--ws-auth','capability-token','--ws-token-sha256',digest],
    { windowsHide:true, stdio:['ignore','ignore','pipe'] })
  let stopping = false
  const close = () => { stopping = true; child.kill() }
  const lines = createInterface({input:child.stderr})
  try {
    const port = await new Promise((resolve,reject) => {
      const timer = setTimeout(() => reject(new Error('Server timeout')),10000)
      const fail = () => { clearTimeout(timer); reject(new Error('Server unavailable')) }
      child.once('error',fail)
      child.once('exit',fail)
      lines.on('line',line => {
        const match = line.trim().match(/^listening on: ws:\/\/127\.0\.0\.1:(\d+)$/)
        if (match) { clearTimeout(timer); resolve(Number(match[1])) }
      })
    })
    const start = sharedAppServer(port,token)
    const check = new AbortController()
    try { await start(check.signal,()=>{}) } finally { check.abort() }
    child.once('exit',()=>{ if (!stopping) onExit() })
    return { port, start, close }
  } catch (error) { close(); throw error }
}

// One launch, one DPAPI-protected rendezvous. Only the local tray supplies the name.
export function desktopTicket(name) {
  if (!/^[a-f0-9]{32}$/.test(name)) throw new Error('Invalid desktop launch')
  return path.join(process.env.LOCALAPPDATA,'SugarDot','Bridge',name+'.desktop')
}

export async function publishDesktop(name,port,token) {
  const file = desktopTicket(name)
  await writeFile(file+'.tmp',protect('write',JSON.stringify({port,token,created:Date.now()})),{flag:'wx'})
  await rename(file+'.tmp',file)
}

export async function joinDesktop(name) {
  const file = desktopTicket(name)
  const data = await readFile(file)
  await unlink(file)
  const {port,token,created} = JSON.parse(protect('read',data))
  if (!Number.isSafeInteger(created) || Math.abs(Date.now()-created)>60000) throw new Error('Expired desktop launch')
  const start = sharedAppServer(port,token)
  const check = new AbortController()
  try { await start(check.signal,()=>{}) } finally { check.abort() }
  return start
}

// Keep the existing per-folder key file. A change in ordering alone must not create
// a second identity. Store only a permutation, never a path or a credential.
export async function pairingScope(dir, folders) {
  const names = folders.map(p => p.toLowerCase())
  const hash = items => createHash('sha256').update(items.join('\0')).digest('hex')
  const fileFor = items => path.join(dir,hash(items)+'.bin')
  if (names.length === 1) return {file:fileFor(names),primary:folders[0]}
  const sorted = [...names].sort()
  const index = path.join(dir,hash(sorted)+'.order')
  let order
  try { order = JSON.parse(await readFile(index,'utf8')) }
  catch (error) { if (error.code !== 'ENOENT') throw error }
  if (order == null) {
    const remaining = [...sorted]
    order = names.map(name => { const n = remaining.indexOf(name); remaining[n] = null; return n })
    try { await writeFile(index,JSON.stringify(order),{flag:'wx'}) }
    catch (error) { if (error.code === 'EEXIST') return pairingScope(dir,folders); throw error }
  }
  if (!Array.isArray(order) || order.length !== names.length || new Set(order).size !== names.length ||
      !order.every(i => Number.isInteger(i) && i >= 0 && i < names.length)) throw Error('Invalid folder order')
  const original = order.map(i => sorted[i])
  return {file:fileFor(original),primary:folders[names.indexOf(original[0])]}
}

// The tray owns one identity. Only import its exact pre-upgrade folder set.
export async function loadPairing(dir, folders, tray = false, origin = '') {
  const prior = origin.split(/\r?\n/).filter(Boolean)
  const legacy = await pairingScope(dir, tray && prior.length ? prior : folders)
  const file = tray ? path.join(dir, 'assistant.bin') : legacy.file
  const load = async source => JSON.parse(protect('read', await readFile(source)))
  let record
  try { record = await load(file) }
  catch (error) {
    if (error.code !== 'ENOENT') throw error
    if (tray) {
      try { record = await load(legacy.file) }
      catch (error) { if (error.code !== 'ENOENT') throw error }
    }
    record ??= createAccessRecord().payload
    record.primary ??= legacy.primary
    await writeFile(file, protect('write', JSON.stringify(record)), { flag: 'wx' })
  }
  const from = record.primary ?? legacy.primary
  if (from !== folders[0]) record.devices = moveGrants(record.devices ?? [], from, folders[0])
  return { file, record }
}

export async function run(root, background = false, token, desktop, extraRoots = [], coopOnly = false, filesOnly = false, workspaceTools = false) {
  if (workspaceTools && !filesOnly) throw new Error('Invalid transport')
  if (filesOnly) {
    const { localProject } = await import('./projects.js')
    if (!background || token || desktop || coopOnly || extraRoots.length || !await localProject(root))
      throw new Error('Invalid shared folder')
  }
  if (background && !coopOnly && !filesOnly) {
    try { await realpath(await executable()) }
    catch { process.stdout.write('missing:0\n'); return }
  }
  if (extraRoots.length) {
    const { localProject } = await import('./projects.js')
    if (!await localProject(root)) throw new Error('Invalid primary project')
    extraRoots = await Promise.all(extraRoots.map(localProject))
    if (extraRoots.some(p=>!p)) throw new Error('Invalid additional project')
  }
  root = await realpath(root)
  const dir = path.join(process.env.LOCALAPPDATA,'SugarDot',workspaceTools?'LanWork':filesOnly?'LanFiles':coopOnly?'Collaboration':'Codex')
  await mkdir(dir, { recursive: true })
  const tray = background && !filesOnly && !coopOnly
  const { file, record } = await loadPairing(dir, [root,...extraRoots], tray, process.env.SUGARDOT_PAIRING_ORIGIN)
  delete process.env.SUGARDOT_PAIRING_ORIGIN
  const save = async devices => {
    const tmp = file + '.' + process.pid
    await writeFile(tmp,protect('write',JSON.stringify({ ...record, devices, primary: root })))
    await rename(tmp,file)
  }
  const port = filesOnly ? 2224 : 2223
  const clients = new Map()
  let state = 'starting'
  function report() {
    if (background) process.stdout.write(state + ':' + manager.online + '\n')
  }
  const registry = channelRegistry((user, active) => { manager.connected(user, active); report() })
  function disconnect(user) {
    manager.stopTerminal(user)
    if (user) manager.jobs?.revoke(user)
    if (user) manager.pool.drop(user)
    void registry.disconnect(user)
    for (const [client, owner] of clients) if (!user || user === owner) {
      clients.delete(client)
      client.end()
    }
  }
  const key = 'ssh-rsa ' + ssh2.utils.parseKey(record.privateKey).getPublicSSH().toString('base64')
  let lastRequest = 0
  const manager = pairingManager({ record, port, user:workspaceTools?'sugardot-work':filesOnly?'sugardot-files':coopOnly?'sugardot-coop':'sugardot-codex', key, root, save, disconnect, fixedRoot:true,
    requestAccess: filesOnly || coopOnly ? undefined : (username, preset) => {
      if (Date.now()-lastRequest < 5000 || !manager.canUseCodex(username) || !['workspace-write','danger-full-access'].includes(preset)) return false
      lastRequest = Date.now()
      process.stdout.write('access:' + username.slice(-6) + '\n')
      return true
    } })
  if (manager.toolsEnabled()) manager.jobs = await lanJobs(root, user => manager.paired(user) && manager.toolsEnabled())
  let shared
  const desktopLife = new AbortController()
  manager.coopOnly = coopOnly
  manager.extraRoots = extraRoots
  manager.pool = sessionPool(manager)
  if (background) manager.writerStatus = conflict => process.stdout.write('writer:' + (conflict ? '1' : '0') + '\n')
  const stopRelay = relayListener(manager, record.privateKey, installCodex, clients, registry)
  const listener = lanListener({ addresses: privateAddresses, changed(address, status) {
      manager.endpoint(address, status)
      state = address ? 'ready' : status?.includes('端口') ? 'busy' : 'offline'
      report()
    },
    detach(server) { disconnect(); server.close() },
    listen(address) {
      return new Promise((resolve,reject) => {
        const server = new ssh2.Server({hostKeys:[record.privateKey],keepaliveInterval:15000,keepaliveCountMax:3},(client,info) => {
          if (filesOnly && !isPrivateIpv4(info.ip)) {
            client.on('error',()=>{})
            client.end()
            return
          }
          clients.set(client,undefined)
          connectClient(client, installCodex, manager, clients, registry, isPrivateIpv4(info.ip))
          client.once('close',() => clients.delete(client))
        })
        server.once('error',reject)
        server.listen(port,address,() => {
          server.off('error',reject)
          server.on('error',() => server.close())
          resolve(server)
        })
      })
    } })
  let stopping = false
  let input
  async function stop() {
    if (stopping) return
    stopping = true
    stopRelay()
    desktopLife.abort()
    input?.close()
    if (background) process.stdin.pause()
    await manager.jobs?.stop()
    await listener.stop()
    manager.pool.drop()
    shared?.close()
    await registry.stop()
    await manager.close()
  }
  process.once('SIGINT',stop)
  process.once('SIGTERM',stop)
  let joining = false
  async function connectDesktop(name) {
    if (joining || stopping || shared || manager.codexStart) throw new Error('Desktop unavailable')
    joining = true
    try {
      const start = await joinDesktop(name)
      await start(desktopLife.signal, method => {
        if (method === 'offline' && !stopping) void stop()
      })
      if (stopping) return
      // Keep the listener and pairing intact until the desktop handshake succeeds.
      manager.codexStart = start
      manager.pool.drop()
      disconnect()
      if (background) process.stdout.write('linked:1\n')
    } finally { joining = false }
  }
  try {
    if (desktop) {
      await connectDesktop(desktop)
      if (stopping) return
    } else if (token) {
      shared = await startShared(token,stop)
      manager.codexStart = shared.start
      process.stdout.write('terminal:' + shared.port + '\n')
    }
    await listener.start()
    {
      input = createInterface({input: process.stdin})
      input.on('line', async command => {
        if (command === 'stop') return stop()
        if (!filesOnly && !coopOnly && command.startsWith('link:') && !stopping) {
          try { await connectDesktop(command.slice(5)) }
          catch { process.stdout.write('link-error:0\n') }
          return
        }
        if (stopping) return
        if (/^invite:[a-f0-9]{32}(?::[a-f0-9]{32}:[01])?$/.test(command)) {
          const [, id, group, remote] = command.split(':')
          const code = manager.refresh(filesOnly || coopOnly ? undefined : 'chat', group, remote === '1') || ''
          process.stdout.write('invite:' + id + ':' + Buffer.from(code).toString('base64') + '\n')
          return
        }
        if (command.startsWith('permissions:')) {
          const [, id, raw] = command.split(':')
          try {
            const data = JSON.parse(Buffer.from(raw, 'base64').toString())
            const rows = data.permission ? await manager.change(data) : manager.permissions()
            process.stdout.write('invite:' + id + ':' + Buffer.from(JSON.stringify(rows)).toString('base64') + '\n')
          } catch { process.stdout.write('invite:' + id + ':\n') }
        }
      })
      input.once('close', stop)
    }
  } catch (error) { await stop(); throw error }
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const token = process.env.SUGARDOT_LOCAL_SESSION
  delete process.env.SUGARDOT_LOCAL_SESSION
  if (['--lan-files','--lan-work'].includes(process.argv[2])) {
    const folder = process.env.SUGARDOT_FILE_ROOT
    delete process.env.SUGARDOT_FILE_ROOT
    await run(folder,true,undefined,undefined,[],false,true,process.argv[2] === '--lan-work')
  } else if (process.argv[2] === '--coop') {
    await run(process.cwd(),true,undefined,undefined,[],true)
  } else if (process.argv[2] === '--open-desktop') {
    const name = process.argv[3]
    desktopTicket(name)
    const binary = await executable()
    const gui = path.resolve(path.dirname(binary),'..','ChatGPT.exe')
    const transport = path.resolve(import.meta.dirname,'..','SugarDotDesktopTransport.exe')
    await Promise.all([realpath(gui),realpath(transport)])
    const profile = process.env.CODEX_ELECTRON_USER_DATA_PATH
    const app = spawn(gui,profile ? ['--user-data-dir='+profile] : [],{cwd:path.dirname(gui),stdio:'ignore',detached:true,
      env:{...process.env,CODEX_CLI_PATH:transport,SUGARDOT_DESKTOP_CLI:binary,SUGARDOT_DESKTOP_ID:name}})
    app.unref()
  } else if (process.argv[2] === '--terminal') {
    const port = Number(process.argv[3])
    sharedAppServer(port,token) // validate before launching the local Codex client
    const client = spawnSync(await executable(), ['resume','--all','--remote','ws://127.0.0.1:'+port,
      '--remote-auth-token-env','SUGARDOT_LOCAL_SESSION'], {
      stdio:'inherit', env:{...process.env,SUGARDOT_LOCAL_SESSION:token},
    })
    process.exitCode = client.status ?? 1
  } else {
    if (process.argv[2] !== '--tray') throw Error('Use SugarDot Bridge')
    const projects = process.env.SUGARDOT_EXTRA_PROJECTS
    delete process.env.SUGARDOT_EXTRA_PROJECTS
    await run(process.cwd(), process.argv[2] === '--tray', token, process.argv[3], projects ? projects.split('\n') : [])
  }
}
