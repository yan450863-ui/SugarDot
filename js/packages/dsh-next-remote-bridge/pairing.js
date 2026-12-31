import { spawn } from 'node:child_process'
import { createHash, randomBytes, timingSafeEqual } from 'node:crypto'
import { realpath, stat, readFile, lstat, unlink } from 'node:fs/promises'
import { existsSync, renameSync, writeFileSync } from 'node:fs'
import { createInterface } from 'node:readline'
import { fileURLToPath } from 'node:url'
import path from 'node:path'
import { createRequire } from 'node:module'

// Existing links and the collaboration service do not need a QR encoder.
const require = createRequire(import.meta.url)

const digest = value => createHash('sha256').update(value).digest('hex')
const randomSecret = () => randomBytes(24).toString('base64url')

// A rename claims a complete local tray message once, even if fs.watch reports it twice.
export async function consumeTrayRequest(file, manager) {
  const claimed = file + '.' + randomBytes(12).toString('hex')
  // On Windows two concurrent async renames can both open the same source handle.
  try { renameSync(file, claimed) }
  catch (error) { if (error.code === 'ENOENT') return; throw error }
  let text
  try {
    const info = await lstat(claimed)
    if (!info.isFile() || info.size > 32768) return
    text = await readFile(claimed, 'utf8')
  } finally { await unlink(claimed) }
  if (text === '') return manager.show()
  if (text === 'first') return manager.showIfNew()
  let message
  try { message = JSON.parse(text) } catch { return }
  if (message?.first === true && typeof message.folder === 'string' && message.folder &&
      Object.keys(message).length === 2) return manager.showIfNew(message.folder)
}

// Move only active grants bound to the previous default.
export function moveGrants(devices, from, to) {
  return devices.map(device => {
    const next = { ...device }
    for (const field of ['desktopRoot','previewRoot','uploadRoot','controlRoot','coopRoot']) {
      if (from && next[field] === from) next[field] = to
    }
    return next
  })
}

// The assistant switches can only restrict an existing device grant.
function sharingEnabled(feature) {
  const base = process.env.LOCALAPPDATA
  return process.platform !== 'win32' || !base || !existsSync(path.join(base, 'SugarDot', 'Bridge', feature + '.off'))
}

export function pairingManager({ record, host, port, user, key, root, save, disconnect, onExit, onReady, background = false, fixedRoot = false, extraRoots = [], configuredRoot = false }) {
  const workspaceTools = user === 'sugardot-work'
  const filesOnly = user === 'sugardot-files' || workspaceTools
  const coopOnly = user === 'sugardot-coop'
  let devices = record.devices ?? []
  let remoteChanged
  const remoteGrant = username => !closed && devices.find(d => d.username === username)?.remoteGrant || undefined
  function syncRemote() {
    remoteChanged?.(new Map(devices.filter(d => remoteGrant(d.username)).map(d => [d.username,d.remoteGrant])))
  }
  function onRemoteChange(callback) {
    remoteChanged?.(new Map())
    remoteChanged = callback
    syncRemote()
  }
  let initialized = fixedRoot || configuredRoot || !!record.root || devices.length > 0
  let closed = false
  const connections = new Map()
  const terminals = new Map()
  const canTerminal = username => !closed && !filesOnly && !coopOnly && process.platform === 'win32' &&
    devices.some(d => d.username === username && d.terminal === true)
  function stopTerminal(username) {
    if (username) terminals.get(username)?.()
    else for (const stop of terminals.values()) stop()
  }
  function openTerminal(username, channel) {
    stopTerminal(username)
    const shell = path.join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
    const ps = spawn(shell, ['-NoLogo', '-NoProfile', '-NonInteractive', '-Command', '-'],
      { cwd: root, windowsHide: true, stdio: 'pipe' })
    function stop() {
      if (terminals.get(username) !== stop) return
      terminals.delete(username)
      channel.unpipe(ps.stdin)
      ps.kill()
      channel.close()
      connected(username, false)
    }
    terminals.set(username, stop)
    connected(username, true)
    for (const stream of [ps, ps.stdin, ps.stdout, ps.stderr, channel]) stream.on('error', stop)
    channel.once('close', stop).once('end', stop)
    ps.once('close', stop)
    ps.once('spawn', () => {
      if (terminals.get(username) !== stop) return
      ps.stdout.pipe(channel, { end: false })
      ps.stderr.pipe(channel, { end: false })
      channel.pipe(ps.stdin)
    })
  }
  const paired = username => devices.some(device => device.username === username)
  let networkStatus = ''
  const canUseDesktop = username => !fixedRoot && devices.some(device => device.username === username && device.desktopRoot === root)
  const canUseDesktopAll = username => !fixedRoot && devices.some(device => device.username === username && device.desktopScope === 'all')
  const canUseCodex = username => !filesOnly && fixedRoot && paired(username)
  const canUseCodexAll = username => canUseCodex(username) && devices.some(d => d.username === username && d.desktopScope === 'all')
  const shared = username => canUseDesktop(username) || canUseDesktopAll(username)
  const fileAccess = username => !coopOnly && (fixedRoot ? canUseCodex(username) : shared(username))
  const canPreview = username => fileAccess(username) && devices.some(d => d.username === username && d.fileSharing !== false) && sharingEnabled('files')
  const canUpload = username => canPreview(username) && (fixedRoot || devices.some(d => d.username === username && d.uploadRoot === root))
  const lanEnabled = () => filesOnly && sharingEnabled('files')
  const toolsEnabled = () => workspaceTools && sharingEnabled('tools')
  const allFolders = username => canPreview(username) && devices.some(d => d.username === username && d.allFolders === true)
  // An explicit device restriction always wins, including after a restart.
  const canControl = username => !filesOnly && devices.some(d => d.username === username && (fixedRoot
    ? d.controlRoot === undefined || d.controlRoot === root
    : shared(username) && d.controlRoot === root))
  const canCooperate = username => !filesOnly && devices.some(d => d.username === username && (coopOnly || d.coopRoot === root))
  const canFull = username => !coopOnly && fixedRoot && canControl(username) && devices.some(d => d.username === username && d.allowFull !== false)
  const workAccess = scope => ({ desktopScope: scope, desktopRoot: scope === 'root' ? root : null,
    uploadRoot: root, previewRoot: root, controlRoot: root })
  let invite
  let window
  let opening
  let pending = Promise.resolve()
  function enqueue(action) {
    pending = pending.then(action).catch(() => render('操作失败，请重试'))
    return pending
  }
  let lastRequest = 0
  async function requestAccess(username, preset) {
    if (!background || !canUseCodex(username) || !["workspace-write", "danger-full-access"].includes(preset) || Date.now() - lastRequest < 5000) return false
    lastRequest = Date.now()
    await show()
    if (!window?.stdin.writable || !canUseCodex(username)) return false
    render(preset === "workspace-write" ? "手机申请项目写入和审批" : "手机申请完全访问，请核对设备", true, username)
    return true
  }
  function rememberName(username, name) {
    if (!name || !devices.some(d => d.username === username && d.name !== name)) return
    return enqueue(async () => {
      if (closed || !paired(username)) return
      const updated = devices.map(d => d.username === username ? { ...d, name } : d)
      await save(updated, root)
      devices = updated
      render()
    })
  }
  function render(status = '', activate = false, requestedDevice) {
    if (!window?.stdin.writable) return
    window.stdin.write(JSON.stringify({ host, port, root, extraRoots, fixedRoot, coopOnly, filesOnly, workspaceTools, background, activate, requestedDevice, devices: devices.map(device => device.username),
      names: Object.fromEntries(devices.map(d => [d.username, d.name || '手机'])),
      online: [...connections.keys()].filter(paired), networkStatus,
      shared: devices.map(device => device.username).filter(canUseDesktop),
      sharedAll: devices.map(device => device.username).filter(fixedRoot ? canUseCodexAll : canUseDesktopAll),
      filesEnabled: sharingEnabled('files'), toolsEnabled: toolsEnabled(),
      previews: devices.map(device => device.username).filter(canPreview),
      uploads: devices.map(device => device.username).filter(canUpload),
      allFolders: devices.map(device => device.username).filter(allFolders),
      cooperation: devices.map(device => device.username).filter(canCooperate),
      controls: devices.map(device => device.username).filter(canControl),
      remote: devices.filter(d => remoteGrant(d.username)).map(d => d.username),
      terminals: devices.map(device => device.username).filter(canTerminal),
      full: devices.map(device => device.username).filter(canFull),

      qr: invite?.image ?? '', expires: invite?.expires ?? 0, status }) + '\n')
  }
  function refresh(mode) {
    if (closed) return
    if (!host) { invite = undefined; render(networkStatus); return }
    const token = randomSecret()
    const code = 'SugarDot/1 ' + JSON.stringify({ host, port, user, fingerprint: record.fingerprint, token })
    const qr = require('qrcode-generator')(0, 'M')
    qr.addData(code)
    qr.make()
    invite = { root, chat: mode === 'chat', hash: digest(token), expires: Date.now() + 300_000, image: qr.createDataURL(4, 16).split(',')[1] }
    render()
    return code
  }
  function endpoint(address, status = '') {
    if (address === host && networkStatus === status) return
    host = address
    networkStatus = status
    invite = undefined
    if (window) refresh()
  }
  function connected(username, active) {
    const count = (connections.get(username) ?? 0) + (active ? 1 : -1)
    if (count > 0) connections.set(username, count)
    else connections.delete(username)
    render(active ? '手机已连接' : '已断开，保留配对')
  }
  function consumeInvite() {
    invite = undefined
    if (process.platform !== 'win32' || !process.env.LOCALAPPDATA) return
    try {
      writeFileSync(path.join(process.env.LOCALAPPDATA, 'SugarDot', 'Bridge', 'qr-used-' + port), String(Date.now()))
    } catch {} // The tray is optional.
  }
  function authenticate(username, password) {
    const hash = digest(password)
    if (username === user && invite && Date.now() < invite.expires && timingSafeEqual(Buffer.from(hash), Buffer.from(invite.hash))) {
      const ticket = invite
      consumeInvite()
      render('正在配对…')
      return { ticket }
    }
    const device = devices.find(item => item.username === username)
    if (device && timingSafeEqual(Buffer.from(hash), Buffer.from(device.hash))) return { username }
  }
  // A device that still has its original SSH credential can confirm a fresh
  // one-time QR ticket without being added to the device list again.
  function resume(username, codeHash) {
    if (!paired(username) || !invite || invite.root !== root || Date.now() >= invite.expires ||
        !/^[0-9a-f]{64}$/.test(codeHash) || !timingSafeEqual(Buffer.from(codeHash), Buffer.from(invite.hash))) return false
    consumeInvite()
    render('已连接原设备，保留原有权限', false, username)
    return true
  }
  async function issue(ticket, channel, name) {
    await enqueue(async () => {
      if (ticket.root !== root || ticket.used || Date.now() >= ticket.expires || devices.length >= 32) throw new Error('Invalid pairing request')
      ticket.used = true
      const username = 'sd-' + randomBytes(8).toString('hex')
      const password = randomSecret()
      const access = ticket.chat
        ? { desktopScope: 'all', fileSharing: true, allFolders: true, uploadRoot: root, controlRoot: null, allowFull: false }
        : { ...(!filesOnly && !coopOnly ? { allFolders: true, fileSharing: true } : {}),
            ...(filesOnly ? {} : fixedRoot ? {controlRoot:root,allowFull:!coopOnly} : workAccess('root')) }
      const updated = [...devices, { username, hash: digest(password), name, ...access }]
      await save(updated, root)
      devices = updated
      initialized = true
      channel.end(JSON.stringify({ username, password, key }) + '\n')
      render('配对成功', false, username)
    })
    if (!channel.writableEnded) channel.end()
  }
  function handle(action) {
    if (action === 'ready') return onReady?.()
    if (action === 'refresh') return refresh()
    if (action.startsWith('remote:')) return enqueue(async () => {
      const {username, enable, directory} = JSON.parse(action.slice(7))
      if (closed || !paired(username) || directory !== root || typeof enable !== 'boolean') throw Error('Invalid remote grant')
      const grant = enable ? remoteGrant(username) || randomBytes(32).toString('base64url') : undefined
      const updated = devices.map(d => d.username === username ? {...d, remoteGrant:grant} : d)
      await save(updated, root)
      devices = updated
      syncRemote()
      render(enable ? '已允许远程协作，请让手机在局域网连接一次' : '已关闭远程协作，保留局域网连接')
    })
    if ((coopOnly || filesOnly) && !action.startsWith('remove:')) return
    if (action.startsWith('files:')) return enqueue(async () => {
      const { username, enable, directory } = JSON.parse(action.slice(6))
      if (!fileAccess(username) || directory !== root || typeof enable !== 'boolean') throw Error('Invalid file grant')
      const updated = devices.map(d => d.username === username ? { ...d, fileSharing: enable,
        ...(!fixedRoot ? { previewRoot: enable ? root : null, uploadRoot: enable ? root : null } : {}) } : d)
      await save(updated, root)
      devices = updated
      if (!enable) disconnect(username)
      render(enable ? '已开启文件共享' : '已关闭文件共享')
    })
    if (!fixedRoot && action.startsWith('attachment:')) return enqueue(async () => {
      const { username, enable, directory } = JSON.parse(action.slice(11))
      if (!shared(username) || directory !== root || typeof enable !== 'boolean') throw Error('Invalid attachment grant')
      const updated = devices.map(d => d.username === username ? {...d,uploadRoot:enable ? root : null} : d)
      await save(updated,root)
      devices=updated
      if (!enable) disconnect(username)
      render(enable?'已允许发送附件':'已关闭发送附件')
    })
    if (action.startsWith('folders:')) return enqueue(async () => {
      const { username, enable, directory } = JSON.parse(action.slice(8))
      if (!canPreview(username) || directory !== root || typeof enable !== 'boolean') throw Error('Invalid file scope')
      const updated = devices.map(d => d.username === username ? { ...d, allFolders: enable } : d)
      await save(updated, root)
      devices = updated
      render(enable ? '可浏览本机所有文件夹' : '仅限默认文件夹及子目录')
    })
    if (action.startsWith('terminal:')) return enqueue(async () => {
      const { username, enable, directory } = JSON.parse(action.slice(9))
      if (closed || !paired(username) || directory !== root || typeof enable !== 'boolean') throw Error('Invalid terminal grant')
      const updated = devices.map(d => d.username === username ? { ...d, terminal: enable } : d)
      if (!enable) {
        devices = updated
        stopTerminal(username)
      }
      await save(updated, root)
      devices = updated
      render(enable ? 'SSH 已开启，可在手机远程主机中打开 PowerShell' : 'SSH 已关闭')
    })
    if (action.startsWith('coop:')) return enqueue(async () => {
      const {username,enable,directory}=JSON.parse(action.slice(5))
      if (!paired(username)||directory!==root||typeof enable!=='boolean') throw Error('Invalid collaboration grant')
      const updated=devices.map(d=>d.username===username?{...d,coopRoot:enable?root:null}:d)
      await save(updated,root)
      devices=updated
      render(enable?'已允许该设备协作':'已停用协作，不中止已受理的任务')
    })
    if (fixedRoot && action.startsWith('sessions:')) return enqueue(async () => {
      const { username, enable, directory } = JSON.parse(action.slice(9))
      if (!canUseCodex(username) || typeof enable !== 'boolean' || directory !== root) throw new Error('Invalid grant')
      const updated = devices.map(d => d.username === username ? { ...d, desktopScope: enable ? 'all' : 'root' } : d)
      await save(updated, root)
      devices = updated
      disconnect(username)
      render(enable ? '已共享全部 Codex 对话' : '仅共享项目对话')
    })
    if (fixedRoot && action.startsWith('full:')) return enqueue(async () => {
      const { username, enable, directory } = JSON.parse(action.slice(5))
      if (!canControl(username) || typeof enable !== 'boolean' || directory !== root) throw new Error('Invalid grant')
      const updated = devices.map(d => d.username === username ? {...d,allowFull:enable} : d)
      await save(updated, root)
      devices = updated
      if (!enable) disconnect(username)
      render(enable ? '已允许切换完全访问' : '已撤销完全访问')
    })
    if (fixedRoot && action.startsWith('control:')) return enqueue(async () => {
      const { username, enable, directory } = JSON.parse(action.slice(8))
      if (!paired(username) || typeof enable !== 'boolean' || directory !== root) throw new Error('Invalid grant')
      const updated = devices.map(d => d.username === username ? { ...d, controlRoot: enable ? root : null, terminal: enable && d.terminal } : d)
      await save(updated, root)
      devices = updated
      if (!enable) disconnect(username)
      render(enable ? '已允许手机切换权限' : '已恢复只读')
    })
    if (!fixedRoot && action.startsWith('disconnect:')) {
      const username = action.slice(11)
      if (paired(username)) disconnect(username)
      return
    }
    if (!fixedRoot && action.startsWith('desktop:')) return enqueue(async () => {
      const { username, enable, directory, scope = 'root' } = JSON.parse(action.slice(action.indexOf(':') + 1))
      if (directory !== root || typeof enable !== 'boolean' || !['root', 'all'].includes(scope) ||
          !devices.some(device => device.username === username)) throw new Error('Device or directory changed')
      const narrowed = scope === 'root' && canUseDesktopAll(username)
      const change = enable ? workAccess(scope) : { desktopRoot: null, desktopScope: null, terminal: false, uploadRoot: null, previewRoot: null, controlRoot: null }
      // Switching conversation scope must not add file grants.
      if (enable && shared(username)) {
        delete change.uploadRoot
        delete change.previewRoot
      }
      const updated = devices.map(device => device.username === username ? { ...device, ...change } : device)
      await save(updated, root)
      devices = updated
      if (!enable || narrowed) disconnect(username)
      render(`${enable ? '已共享' : '已停止共享'} ${scope === 'all' ? '全部 DSH' : 'DSH'} 对话`)
    })
    if (action.startsWith('remove:')) {
      const username = action.slice(7)
      return enqueue(async () => {
        const updated = devices.filter(item => item.username !== username)
        await save(updated, root)
        devices = updated
        syncRemote()
        disconnect(username)
        render('已解除配对')
      })
    }
    if (!fixedRoot && action.startsWith('folder:')) return enqueue(async () => {
      const target = await realpath(action.slice(7))
      if (!path.isAbsolute(target) || !(await stat(target)).isDirectory()) throw new Error('Invalid directory')
      const updated = moveGrants(devices, root, target)
      await save(updated, target)
      devices = updated
      root = target
      initialized = true
      disconnect()
      refresh()
    })
  }
  function showIfNew(folder, quiet = false) {
    // Serialize with issue/remove/folder. An offline phone still counts as paired.
    const task = pending.then(async () => {
      if (closed || devices.length || window || invite) return
      if (folder && !initialized) {
        const { localProject } = await import('./projects.js')
        const target = await localProject(folder)
        if (!target) throw new Error('Invalid initial workspace')
        if (closed || window || invite) return
        await save(devices, target, true)
        root = target
        initialized = true
      }
      if (!quiet && !closed && !window && !invite) return show()
    })
    pending = task.catch(() => {})
    return task
  }
  function show() {
    if (closed) return
    if (window) {
      if (!invite || invite.expires <= Date.now()) refresh()
      render('', true)
      return opening
    }
    const shell = path.join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
    window = spawn(shell, ['-NoProfile', '-NonInteractive', '-STA', '-File', fileURLToPath(new URL('./pairing.ps1', import.meta.url))],
      { windowsHide: true, stdio: ['pipe', 'pipe', 'ignore'] })
    window.stdin.on('error', () => { invite = undefined })
    window.on('error', () => console.error('SugarDot 配对窗口无法启动'))
    window.once('close', code => {
      if (code) console.error('SugarDot 配对窗口已异常退出', code)
      invite = undefined
      window = undefined
      onExit?.()
    })
    createInterface({ input: window.stdout }).on('line', handle)
    refresh()
    if (!onReady) {
      opening = new Promise((resolve, reject) => {
        const timeout = setTimeout(() => {
          window?.stdin.end()
          reject(new Error('配对窗口启动超时'))
        }, 15000)
        window.stdout.once('data', () => {
          clearTimeout(timeout)
          resolve()
        })
        window.once('close', () => {
          clearTimeout(timeout)
          reject(new Error('配对窗口已退出'))
        })
      })
      return opening
    }
  }
  return { remoteGrant, onRemoteChange, rememberName, allFolders, canTerminal, openTerminal, stopTerminal, requestAccess: background && fixedRoot && !filesOnly ? requestAccess : undefined, show, refresh, authenticate, issue, resume, handle, canCooperate, canUseDesktop, canUseDesktopAll, canUseCodexAll, canUseCodex, canPreview, canControl, canFull, canUpload,
    filesOnly, lanEnabled, toolsEnabled, paired, endpoint, connected, showIfNew, get online() { return connections.size }, get root() { return root }, async close() {
    closed = true
    onRemoteChange(null)
    stopTerminal()
    invite = undefined
    window?.stdin.end()
    await pending
  } }
}
