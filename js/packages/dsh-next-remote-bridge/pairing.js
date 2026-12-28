import { spawn } from 'node:child_process'
import { createHash, randomBytes, timingSafeEqual } from 'node:crypto'
import { realpath, stat } from 'node:fs/promises'
import { createInterface } from 'node:readline'
import { fileURLToPath } from 'node:url'
import path from 'node:path'
import { createRequire } from 'node:module'

// Existing links and the collaboration service do not need a QR encoder.
const require = createRequire(import.meta.url)

const digest = value => createHash('sha256').update(value).digest('hex')
const randomSecret = () => randomBytes(24).toString('base64url')

export function pairingManager({ record, host, port, user, key, root, save, disconnect, onExit, onReady, background = false, fixedRoot = false, extraRoots = [] }) {
  const coopOnly = user === 'sugardot-coop'
  let devices = record.devices ?? []
  const connections = new Map()
  const paired = username => devices.some(device => device.username === username)
  let networkStatus = ''
  const canUseDesktop = username => !fixedRoot && devices.some(device => device.username === username && device.desktopRoot === root)
  const canUseDesktopAll = username => !fixedRoot && devices.some(device => device.username === username && device.desktopScope === 'all')
  const canUseCodex = username => fixedRoot && paired(username)
  const canUpload = username => fixedRoot ? canUseCodex(username) : canPreview(username) && devices.some(d => d.username === username && d.uploadRoot === root)
  const shared = username => canUseDesktop(username) || canUseDesktopAll(username)
  const canPreview = username => shared(username) && devices.some(d => d.username === username && d.previewRoot === root)
  // An explicit device restriction always wins, including after a restart.
  const canControl = username => devices.some(d => d.username === username && (fixedRoot
    ? d.controlRoot === undefined || d.controlRoot === root
    : shared(username) && d.controlRoot === root))
  const canCooperate = username => devices.some(d => d.username === username && (coopOnly || d.coopRoot === root))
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
  function render(status = '', activate = false, requestedDevice) {
    if (!window?.stdin.writable) return
    window.stdin.write(JSON.stringify({ host, port, root, extraRoots, fixedRoot, coopOnly, background, activate, requestedDevice, devices: devices.map(device => device.username),
      online: [...connections.keys()].filter(paired), networkStatus,
      shared: devices.map(device => device.username).filter(canUseDesktop),
      sharedAll: devices.map(device => device.username).filter(canUseDesktopAll),
      uploads: devices.map(device => device.username).filter(canUpload),
      previews: devices.map(device => device.username).filter(canPreview),
      cooperation: devices.map(device => device.username).filter(canCooperate),
      controls: devices.map(device => device.username).filter(canControl),
      full: devices.map(device => device.username).filter(canFull),

      qr: invite?.image ?? '', expires: invite?.expires ?? 0, status }) + '\n')
  }
  function refresh() {
    if (!host) { invite = undefined; render(networkStatus); return }
    const token = randomSecret()
    const code = 'SugarDot/1 ' + JSON.stringify({ host, port, user, fingerprint: record.fingerprint, token })
    const qr = require('qrcode-generator')(0, 'M')
    qr.addData(code)
    qr.make()
    invite = { root, hash: digest(token), expires: Date.now() + 300_000, image: qr.createDataURL(4, 16).split(',')[1] }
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
  function authenticate(username, password) {
    const hash = digest(password)
    if (username === user && invite && Date.now() < invite.expires && timingSafeEqual(Buffer.from(hash), Buffer.from(invite.hash))) {
      const ticket = invite
      invite = undefined
      render('正在配对…')
      return { ticket }
    }
    const device = devices.find(item => item.username === username)
    if (device && timingSafeEqual(Buffer.from(hash), Buffer.from(device.hash))) return { username }
  }
  async function issue(ticket, channel) {
    await enqueue(async () => {
      if (ticket.root !== root || ticket.used || Date.now() >= ticket.expires || devices.length >= 32) throw new Error('Invalid pairing request')
      ticket.used = true
      const username = 'sd-' + randomBytes(8).toString('hex')
      const password = randomSecret()
      const updated = [...devices, { username, hash: digest(password), ...(fixedRoot ? {controlRoot:root,allowFull:!coopOnly} : workAccess('root')) }]
      await save(updated, root)
      devices = updated
      channel.end(JSON.stringify({ username, password, key }) + '\n')
      render('配对成功 · ' + username)
    })
    if (!channel.writableEnded) channel.end()
  }
  function handle(action) {
    if (action === 'ready') return onReady?.()
    if (action === 'refresh') return refresh()
    if (coopOnly && !action.startsWith('remove:')) return
    if (action.startsWith('coop:')) return enqueue(async () => {
      const {username,enable,directory}=JSON.parse(action.slice(5))
      if (!paired(username)||directory!==root||typeof enable!=='boolean') throw Error('Invalid collaboration grant')
      const updated=devices.map(d=>d.username===username?{...d,coopRoot:enable?root:null}:d)
      await save(updated,root)
      devices=updated
      render(enable?'已允许该设备协作':'已停用协作，不中止已受理的任务')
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
      const updated = devices.map(d => d.username === username ? { ...d, controlRoot: enable ? root : null } : d)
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
      const change = enable ? workAccess(scope) : { desktopRoot: null, desktopScope: null, uploadRoot: null, previewRoot: null, controlRoot: null }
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
        disconnect(username)
        render('已解除配对')
      })
    }
    if (!fixedRoot && action.startsWith('folder:')) return enqueue(async () => {
      const target = await realpath(action.slice(7))
      if (!path.isAbsolute(target) || !(await stat(target)).isDirectory()) throw new Error('Invalid directory')
      const updated = devices.map(device => ({ ...device, desktopRoot: null, desktopScope: null, codexRoot: null, coopRoot: null, uploadRoot: null, previewRoot: null, controlRoot: null }))
      await save(updated, target)
      devices = updated
      root = target
      disconnect()
      refresh()
    })
  }
  function show() {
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
  return { requestAccess: background && fixedRoot ? requestAccess : undefined, show, refresh, authenticate, issue, handle, canCooperate, canUseDesktop, canUseDesktopAll, canUseCodex, canPreview, canControl, canFull, canUpload,
    paired, endpoint, connected, get online() { return connections.size }, get root() { return root }, async close() {
    invite = undefined
    window?.stdin.end()
    await pending
  } }
}
