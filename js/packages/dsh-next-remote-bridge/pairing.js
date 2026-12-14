import { spawn } from 'node:child_process'
import { createHash, randomBytes, timingSafeEqual } from 'node:crypto'
import { realpath, stat } from 'node:fs/promises'
import { createInterface } from 'node:readline'
import { fileURLToPath } from 'node:url'
import path from 'node:path'
import qrcode from 'qrcode-generator'

const digest = value => createHash('sha256').update(value).digest('hex')
const randomSecret = () => randomBytes(24).toString('base64url')

export function pairingManager({ record, host, port, user, key, root, save, disconnect }) {
  let devices = record.devices ?? []
  let invite
  let window
  let pending = Promise.resolve()
  function enqueue(action) {
    pending = pending.then(action).catch(() => render('操作失败，请重试'))
    return pending
  }
  function render(status = '') {
    if (!window?.stdin.writable) return
    window.stdin.write(JSON.stringify({ host, port, root, devices: devices.map(device => device.username),
      qr: invite?.image ?? '', expires: invite?.expires ?? 0, status }) + '\n')
  }
  function refresh() {
    const token = randomSecret()
    const code = 'SugarDot/1 ' + JSON.stringify({ host, port, user, fingerprint: record.fingerprint, token })
    const qr = qrcode(0, 'M')
    qr.addData(code)
    qr.make()
    invite = { hash: digest(token), expires: Date.now() + 300_000, image: qr.createDataURL(4, 16).split(',')[1] }
    render()
    return code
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
      if (ticket.used || Date.now() >= ticket.expires || devices.length >= 32) throw new Error('Invalid pairing request')
      ticket.used = true
      const username = 'sd-' + randomBytes(8).toString('hex')
      const password = randomSecret()
      const updated = [...devices, { username, hash: digest(password) }]
      await save(updated, root)
      devices = updated
      channel.end(JSON.stringify({ username, password, key }) + '\n')
      render('配对成功 · ' + username)
    })
    if (!channel.writableEnded) channel.end()
  }
  function handle(action) {
    if (action === 'refresh') return refresh()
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
    if (action.startsWith('folder:')) return enqueue(async () => {
      const target = await realpath(action.slice(7))
      if (!path.isAbsolute(target) || !(await stat(target)).isDirectory()) throw new Error('Invalid directory')
      await save(devices, target)
      root = target
      disconnect()
      refresh()
    })
  }
  function show() {
    const shell = path.join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
    window = spawn(shell, ['-NoProfile', '-NonInteractive', '-STA', '-File', fileURLToPath(new URL('./pairing.ps1', import.meta.url))],
      { windowsHide: true, stdio: ['pipe', 'pipe', 'ignore'] })
    window.stdin.on('error', () => { invite = undefined })
    window.on('error', () => console.error('SugarDot 配对窗口无法启动'))
    window.once('exit', code => {
      if (code) console.error('SugarDot 配对窗口已异常退出', code)
      invite = undefined
      window = undefined
    })
    createInterface({ input: window.stdout }).on('line', handle)
    refresh()
  }
  return { show, refresh, authenticate, issue, handle, get root() { return root }, async close() {
    invite = undefined
    window?.stdin.end()
    await pending
  } }
}
