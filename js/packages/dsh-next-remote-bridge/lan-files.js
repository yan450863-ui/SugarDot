// File-only transport. No desktop client, shell, conversation or arbitrary absolute paths.
import { createHash } from 'node:crypto'
import { open, opendir } from 'node:fs/promises'
import path from 'node:path'
import { checkNode, permitted, desktopPreview, linkedFile, localDrives } from './previews.js'
import { mobileInbox } from './mobile-inbox.js'

const chunk = 384 * 1024
const limit = 512 * 1024 * 1024
const supported = name => permitted(name) &&
  /\.(?:txt|md|csv|json|pdf|docx?|xlsx?|pptx?|rtf|odt|zip|7z|tar|gz|apk|hap|aab|jar|png|webp|gif|jpe?g|heic|bmp|avif|mp[34]|m4[av]|wav|flac|mkv|mov|webm|avi|srt|vtt|kt|java|js|ts|py|go|rs|c|cpp|h|xml|css|html|log)$/i.test(name)
const requireOk = ok => { if (!ok) throw Error('Unavailable') }
const same = (a,b) => a.dev === b.dev && a.ino === b.ino && a.size === b.size &&
  a.mtimeMs === b.mtimeMs && a.ctimeMs === b.ctimeMs
export async function resolveFile(root, relative, project = false) {
  requireOk(typeof relative === 'string' && relative.length <= 2048)
  const parts = relative.split('/')
  requireOk(parts.length <= (project ? 48 : 24) && parts.every(permitted) && (project || supported(parts.at(-1))))
  let target = root
  await checkNode(root, root, true)
  let info
  for (const [idx, name] of parts.entries()) {
    target = path.join(target, name)
    info = await checkNode(root, target, idx < parts.length - 1)
  }
  return { target, info }
}

async function findFiles(root, query, permit) {
  requireOk(typeof query === 'string' && query.length <= 120)
  const words = query.toLowerCase().trim().split(/\s+/)
  const pending = [''], files = []
  let count = 0, visited = 0
  const until = Date.now()+8000
  while (pending.length) {
    permit()
    if (++visited > 512 || Date.now() > until) return { files, limited:true }
    const relative = pending.shift()
    const folder = path.join(root, relative)
    let before, dir
    try {
      before = await checkNode(root, folder, true)
      dir = await opendir(folder)
    } catch { if (!relative) throw Error('Unavailable'); continue }
    for await (const item of dir) {
      permit()
      if (++count > 12000 || Date.now() > until) return { files, limited:true }
      if (!permitted(item.name) || item.isSymbolicLink()) continue
      const name = relative ? relative + '/' + item.name : item.name
      if (name.length > 2048) continue
      if (item.isDirectory() && name.split('/').length < 24) pending.push(name)
      if (!item.isFile() || !supported(item.name) || !words.every(word => name.toLowerCase().includes(word))) continue
      try {
        const {info} = await resolveFile(root, name)
        files.push({path:name, size:info.size, modified:Math.trunc(info.mtimeMs)})
      } catch { continue }
      if (files.length >= 40) return {files, limited:true}
    }
    const after = await checkNode(root, folder, true)
    requireOk(before.dev === after.dev && before.ino === after.ino)
  }
  return { files, limited:false }
}

export function lanInfo(root) {
  return {version:1, folder:path.basename(root), limit}
}

export function lanFiles(root, signal, allowed, project = false) {
  const valid = () => !signal.aborted && allowed()
  const permit = () => requireOk(valid())
  const inbox = mobileInbox(signal, valid)
  let busy = false, download
  async function release() {
    const state = download
    download = undefined
    if (state) {
      clearTimeout(state.timer)
      await state.handle.close().catch(()=>{})
    }
  }
  signal.addEventListener('abort', () => { void release() }, {once:true})
  async function dispatch(op, args) {
    permit()
    const dir = await checkNode(root, root, true)
    permit()
    if (op === 'info') return lanInfo(root)
    if (op === 'find') return findFiles(root, args.query, permit)
    if (['uploadStart','uploadChunk','uploadFinish','uploadCancel'].includes(op)) {
      if (op === 'uploadStart') requireOk(typeof args.name === 'string' && supported(args.name))
      const reply = await inbox.transfer(op, {...args,id:'lan'},root)
      if (reply.uploadPath) {
        const rel = path.relative(root, reply.uploadPath).split(path.sep).join('/')
        inbox.consume(reply.uploadId)
        return {accepted:true, path:rel, offset:reply.offset}
      }
      return reply
    }
    if (op === 'fetch') {
      await release()
      const {target,info} = await resolveFile(root,args.path,project)
      if (!project && info.size > limit) return {error:'size'}
      const handle = await open(target,'r')
      download = {handle, info, target, dir, offset:0, hash:createHash('sha256')}
    } else if (op !== 'next') return {error:'unsupported'}
    const e = download
    requireOk(e && args.offset === e.offset && dir.dev === e.dir.dev && dir.ino === e.dir.ino)
    clearTimeout(e.timer)
    requireOk(same(e.info, await e.handle.stat()) && same(e.info, await checkNode(root,e.target,false)))
    const buffer = Buffer.alloc(Math.min(chunk, e.info.size - e.offset))
    let used = 0
    while (used < buffer.length) {
      const r = await e.handle.read(buffer,used,buffer.length-used,e.offset+used)
      requireOk(r.bytesRead)
      used += r.bytesRead
    }
    requireOk(same(e.info, await e.handle.stat()) && same(e.info, await checkNode(root,e.target,false)))
    permit()
    e.hash.update(buffer)
    e.offset += used
    const reply = {size:e.info.size,offset:e.offset,data:buffer.toString('base64')}
    if (e.offset === e.info.size) {
      reply.sha256 = e.hash.digest('hex')
      await release()
    } else {
      e.timer = setTimeout(()=>{void release()},60000)
      e.timer.unref()
    }
    return reply
  }
  return async (op,args={}) => {
    if (!valid()) return {error:'disconnected'}
    if (busy) return {error:'busy'}
    busy = true
    try {
      const result = await dispatch(op,args)
      permit()
      return result
    } catch {
      await release()
      return {error:valid() ? 'unavailable' : 'disconnected'}
    } finally { busy = false }
  }
}

// Reuse the chunk reader without exposing LAN uploads, search or jobs to a chat.
export function projectFiles(signal, base, allFolders = () => false) {
  const transfers = new Map()
  return async (folder, action, params, allowed) => {
    if (signal.aborted || !allowed()) return {error:'files-locked'}
    const wide = !!allFolders()
    const link = action === 'files' && params.link != null
    const ref = link && linkedFile(folder, params.link, base, wide)
    if (link && !ref) return {error:'files-locked'}
    let relative = link ? ref.path : params.path ?? ''
    if (typeof relative !== 'string') return {error:'files-unavailable'}
    let directory = base
    let permit = allowed
    if (relative === '@drives' || relative.startsWith('@drives/')) {
      if (!wide) return {error:'files-locked'}
      permit = () => allowed() && allFolders()
      const letters = localDrives()
      if (relative === '@drives' && action === 'files') {
        return {files:letters.map(name => ({kind:'folder',name:name+':',path:'@drives/'+name}))}
      }
      const [,letter,...parts] = relative.split('/')
      if (!letters.includes(letter)) return {error:'files-locked'}
      directory = letter + ':\\'
      relative = parts.join('/')
    }
    if (link) {
      try {
        const {info} = await resolveFile(directory, relative, true)
        if (permit()) return {files:[{...ref,size:info.size}]}
      } catch { return {error:'files-unavailable'} }
      return {error:'files-locked'}
    }
    if (action === 'files' || action === 'preview') {
      const result = await desktopPreview(directory, action, {...params,path:relative}, permit)
      if (action === 'files' && !relative && directory === base && wide && result.files) result.drives = true
      return result
    }
    if (typeof params.transfer !== 'string' || !params.transfer) return {error:'files-unavailable'}
    const lane = params.previewOnly === 1 ? 'preview' : 'save'
    if (action === 'fileFetch') {
      transfers.get(lane)?.controller.abort()
      const controller = new AbortController()
      const scope = AbortSignal.any([signal, controller.signal])
      transfers.set(lane,{id:params.id, key:params.transfer, folder, controller, permit, read:lanFiles(directory,scope,permit,true)})
    }
    const task = transfers.get(lane)
    if (!task || task.id !== params.id || task.folder !== folder || task.key !== params.transfer)
      return {error:'files-locked'}
    if (action === 'fileCancel') {
      task.controller.abort()
      transfers.delete(lane)
      return {accepted:true}
    }
    if (!task.permit()) { task.controller.abort(); transfers.delete(lane); return {error:'files-locked'} }
    const block = await task.read(action === 'fileFetch' ? 'fetch' : 'next',{...params,path:relative})
    if (!task.permit() || transfers.get(lane) !== task) return {error:'files-locked'}
    if (block.sha256 || block.error) { task.controller.abort(); transfers.delete(lane) }
    return block
  }
}
