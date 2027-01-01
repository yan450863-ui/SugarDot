import { spawn } from 'node:child_process'
import { createHash, randomBytes, timingSafeEqual } from 'node:crypto'
import { existsSync, writeFileSync } from 'node:fs'
import path from 'node:path'
const digest = value => createHash('sha256').update(value).digest('hex')
const randomSecret = () => randomBytes(24).toString('base64url')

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

export function pairingManager({ record, host, port, user, key, root, save, disconnect, fixedRoot = false, requestAccess }) {
  const workspaceTools = user === 'sugardot-work'
  const filesOnly = user === 'sugardot-files' || workspaceTools
  const coopOnly = user === 'sugardot-coop'
  let devices = record.devices ?? []
  let closed = false
  let remoteChanged
  const registration = username => !closed && devices.find(d => d.username === username)?.remoteGrant || undefined
  const remoteGrant = username => !closed && devices.find(d => d.username === username && !d.remotePaused)?.remoteGrant || undefined
  function syncRemote() {
    remoteChanged?.(new Map(devices.filter(d => remoteGrant(d.username)).map(d => [d.username,d.remoteGrant])))
  }
  function onRemoteChange(callback) {
    remoteChanged?.(new Map())
    remoteChanged = callback
    syncRemote()
  }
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
  // Old DSH project grants now cover chats across projects. Never restore a stopped grant.
  const canUseDesktopAll = username => !fixedRoot && devices.some(d => d.username === username &&
    (d.desktopScope === 'all' || (d.desktopRoot === root && (d.desktopScope === 'root' || d.desktopScope === undefined))))
  const canUseCodex = username => !filesOnly && fixedRoot && paired(username)
  const canUseCodexAll = username => canUseCodex(username) && devices.some(d => d.username === username && d.desktopScope === 'all')
  const fileAccess = username => !coopOnly && (fixedRoot ? canUseCodex(username) : canUseDesktopAll(username))
  const canPreview = username => fileAccess(username) && devices.some(d => d.username === username && d.fileSharing !== false) && sharingEnabled('files')
  const canUpload = username => canPreview(username) && (fixedRoot || devices.some(d => d.username === username && d.uploadRoot === root))
  const lanEnabled = () => filesOnly && sharingEnabled('files')
  const toolsEnabled = () => workspaceTools && sharingEnabled('tools')
  const allFolders = username => canPreview(username) && devices.some(d => d.username === username && d.allFolders === true)
  // An explicit device restriction always wins, including after a restart.
  const canControl = username => !filesOnly && devices.some(d => d.username === username && (fixedRoot
    ? d.controlRoot === undefined || d.controlRoot === root
    : canUseDesktopAll(username) && d.controlRoot === root))
  const canCooperate = username => !filesOnly && devices.some(d => d.username === username && (coopOnly || d.coopRoot === root))
  const canFull = username => !coopOnly && fixedRoot && canControl(username) && devices.some(d => d.username === username && d.allowFull !== false)
  let invite
  let pending = Promise.resolve()
  function enqueue(action) {
    const task = pending.then(action)
    pending = task.catch(() => {})
    return task
  }
  function rememberName(username, name) {
    if (!name || !devices.some(d => d.username === username && d.name !== name)) return
    return enqueue(async () => {
      if (closed || !paired(username)) return
      const updated = devices.map(d => d.username === username ? { ...d, name } : d)
      await save(updated, root)
      devices = updated
    }).catch(() => {})
  }
  function refresh(mode, group, remote = true) {
    if (closed) return
    if (!host) return
    const token = randomSecret()
    const code = 'SugarDot/1 ' + JSON.stringify({ host, port, user, fingerprint: record.fingerprint, token })
    invite = { root, chat: mode === 'chat', hash: digest(token), expires: Date.now() + 300_000 }
    if (/^[a-f0-9]{32}$/.test(group)) Object.assign(invite, { group, remote: remote === true })
    return code
  }
  function endpoint(address) {
    if (address !== host) invite = undefined
    host = address
  }
  function connected(username, active) {
    const count = (connections.get(username) ?? 0) + (active ? 1 : -1)
    if (count > 0) connections.set(username, count)
    else connections.delete(username)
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
      return { ticket }
    }
    const device = devices.find(item => item.username === username)
    if (device && timingSafeEqual(Buffer.from(hash), Buffer.from(device.hash))) return { username }
  }
  function registrationFor(ticket, scan, previous) {
    if (!ticket.group || !scan) return
    return {
      group: digest(ticket.group + scan).slice(0, 32),
      remoteGrant: previous?.remoteGrant || randomBytes(32).toString('base64url'),
      // First registration follows the computer's QR choice. Later scans keep the saved switch.
      remotePaused: previous?.remotePaused ?? !(previous?.remoteGrant || ticket.remote)
    }
  }
  // A device that still has its original SSH credential can confirm a fresh
  // one-time QR ticket without being added to the device list again.
  function resume(username, codeHash, scan) {
    if (!paired(username) || !invite || invite.root !== root || Date.now() >= invite.expires ||
        !/^[0-9a-f]{64}$/.test(codeHash) || !timingSafeEqual(Buffer.from(codeHash), Buffer.from(invite.hash))) return false
    const ticket = invite
    consumeInvite()
    if (!ticket.group || !scan) return true
    return enqueue(async () => {
      const previous = devices.find(d => d.username === username)
      if (closed || !previous) return false
      const fields = registrationFor(ticket, scan, previous)
      const updated = devices.map(d => d === previous ? { ...d, ...fields } : d)
      await save(updated, root)
      devices = updated
      syncRemote()
      return { group: fields.group, relay: fields.remoteGrant }
    })
  }
  async function issue(ticket, channel, name, scan) {
    await enqueue(async () => {
      if (ticket.root !== root || ticket.used || Date.now() >= ticket.expires || devices.length >= 32) throw new Error('Invalid pairing request')
      ticket.used = true
      const username = 'sd-' + randomBytes(8).toString('hex')
      const password = randomSecret()
      const access = ticket.chat
        ? { desktopScope: 'all', fileSharing: true, allFolders: true, uploadRoot: root, controlRoot: null, allowFull: false }
        : { ...(!filesOnly && !coopOnly ? { allFolders: true, fileSharing: true } : {}),
            ...(filesOnly ? {} : fixedRoot ? {controlRoot:root,allowFull:!coopOnly} : { desktopScope: 'all', uploadRoot: root, controlRoot: root }) }
      const fields = registrationFor(ticket, scan)
      const updated = [...devices, { username, hash: digest(password), name, ...access, ...fields }]
      await save(updated, root)
      devices = updated
      syncRemote()
      channel.end(JSON.stringify({ username, password, key, group: fields?.group, relay: fields?.remoteGrant }) + '\n')
    }).catch(() => {})
    if (!channel.writableEnded) channel.end()
  }
  // Local control channel only. Never expose the stored credential or QR ticket.
  function permissions() {
    return devices.map(({ username, name, fileSharing, group }) => ({
      ...(group && { group }),
      username, name: name || '手机', online: connections.has(username),
      remote: !!remoteGrant(username),
      ...(!filesOnly && !coopOnly ? {
        terminal: canTerminal(username), control: canControl(username), coop: canCooperate(username),
        files: fileSharing !== false, ...(fixedRoot ? { full: canFull(username) } : {})
      } : {})
    }))
  }
  function change({ username, permission, enable }) {
    return enqueue(async () => {
      if (closed || !paired(username)) throw Error('Unknown pairing')
      let updated
      if (permission === 'remove') updated = devices.filter(d => d.username !== username)
      else if (permission === 'remote' && typeof enable === 'boolean') {
        updated = devices.map(d => {
          if (d.username !== username) return d
          if (d.group) return { ...d, remotePaused: !enable }
          return { ...d, remotePaused: !enable, remoteGrant: enable ? d.remoteGrant || randomBytes(32).toString('base64url') : undefined }
        })
      }
      else {
        if (filesOnly || coopOnly || typeof enable !== 'boolean') throw Error('Invalid permission')
        let patch
        switch (permission) {
          case 'terminal': patch = { terminal: enable }; break
          case 'control': patch = { controlRoot: enable ? root : null, ...(!enable && fixedRoot ? { allowFull: false } : {}) }; break
          case 'coop': patch = { coopRoot: enable ? root : null }; break
          case 'files':
            if (!fileAccess(username)) throw Error('Not shared')
            patch = { fileSharing: enable, ...(!fixedRoot ? { uploadRoot: enable ? root : null } : {}) }; break
          case 'full':
            if (!fixedRoot || !canControl(username)) throw Error('Not allowed')
            patch = { allowFull: enable }; break
          default: throw Error('Unknown permission')
        }
        updated = devices.map(d => d.username === username ? { ...d, ...patch } : d)
      }
      await save(updated, root)
      devices = updated
      if (permission === 'remote' || permission === 'remove') syncRemote()
      if (permission === 'remove' || (permission !== 'remote' && !enable)) disconnect?.(username)
      return permissions()
    })
  }
  return { registration, remoteGrant, onRemoteChange, rememberName, allFolders, canTerminal, openTerminal, stopTerminal, requestAccess, permissions, change, refresh, authenticate, issue, resume, canCooperate, canUseDesktopAll, canUseCodexAll, canUseCodex, canPreview, canControl, canFull, canUpload,
    filesOnly, lanEnabled, toolsEnabled, paired, endpoint, connected, get online() { return connections.size }, get root() { return root }, async close() {
    closed = true
    onRemoteChange(null)
    stopTerminal()
    invite = undefined
    await pending
  } }
}
