import {fileURLToPath} from 'node:url'
import { spawnSync } from 'node:child_process'
import { lstat, open, opendir, realpath } from 'node:fs/promises'
import path from 'node:path'

const text = new Set(('txt md markdown mdown rst log csv tsv json jsonl xml toml yaml yml html htm css scss less js jsx mjs cjs ts tsx vue svelte kt kts java rs go py rb swift m mm h hpp c cpp cs dart ets sql sh bat cmd ps1 gradle properties ini diff patch').split(' '))
const images = new Set(['png', 'jpg', 'jpeg', 'webp', 'gif', 'bmp'])
const blocked = /(?:^|[. _-])(?:secrets?|credentials?|tokens?|passwords?|private[-_]?key|id_rsa|id_ed25519|keystore|signing|auth|env)(?:[. _-]|$)/i
const windowsDevice = /^(?:con|nul|prn|aux|com[0-9¹²³]|lpt[0-9¹²³])(?:[. ]|$)/i
const limit = { text: 192 * 1024, image: 1536 * 1024, pdf: 1536 * 1024 }
export const insideRoot = (root, candidate) => {
  if (!candidate || !path.isAbsolute(candidate)) return false
  const relative = path.relative(root, candidate)
  return !path.isAbsolute(relative) && relative !== '..' && !relative.startsWith('..' + path.sep)
}
export function permitted(name) {
  return name.length > 0 && name.length <= 240 && !name.startsWith('.') && !/[. ]$/.test(name) &&
    !/[\x00-\x1f\x7f<>:"/\\|?*\u202a-\u202e\u2066-\u2069]/.test(name) && !windowsDevice.test(name) &&
    !blocked.test(name) && !/^(?:local\.properties|node_modules|__pycache__|desktop\.ini)$/i.test(name)
}
function format(name) {
  const ext = path.extname(name).slice(1).toLowerCase()
  if (text.has(ext) || /^(?:readme|license|makefile|dockerfile)$/i.test(name)) return 'text'
  if (images.has(ext)) return 'image'
  if (ext === 'pdf') return 'pdf'
}
const bad = () => { throw new Error('preview unavailable') }
const same = (left, right) => left.ino === right.ino && left.dev === right.dev && left.nlink === right.nlink
export async function checkNode(root, candidate, directory) {
  const stat = await lstat(candidate)
  if (stat.isSymbolicLink() || !(directory ? stat.isDirectory() : stat.isFile() && stat.nlink === 1)) bad()
  const canonical = await realpath(candidate)
  if (!insideRoot(root, canonical) || path.relative(candidate, canonical) !== '') bad()
  return stat
}

// The caller supplies a trusted, revalidated session folder. Never accept an absolute phone path.
export async function desktopPreview(root, action, params, allowed) {
  try {
    if (!allowed()) return { error: 'files-locked' }
    const link = action === 'files' && params.link != null
    const file = link && linkedFile(root, params.link)
    if (link && !file) bad()
    const relative = link ? file.path : params.path ?? ''
    if (typeof relative !== 'string' || relative.length > 2048) bad()
    const parts = relative === '' ? [] : relative.split('/')
    if (parts.length > 48 || !parts.every(permitted)) bad()
    const listing = action === 'files' && !link
    if (!listing && ((!link && action !== 'preview') || !parts.length)) bad()
    let target = root
    let stat = await checkNode(root, root, true)
    for (const [i, name] of parts.entries()) {
      target = path.join(target, name)
      stat = await checkNode(root, target, listing || i < parts.length - 1)
    }
    if (!allowed()) return { error: 'files-locked' }
    if (link) return { files: [{ ...file, size: stat.size }] }
    if (listing) {
      const offset = params.offset ?? 0
      if (!Number.isSafeInteger(offset) || offset < 0 || offset > 5000) bad()
      const entries = []
      let scanned = 0
      const directory = await opendir(target)
      for await (const item of directory) {
        if (++scanned > 5000) break
        if (!permitted(item.name) || item.isSymbolicLink()) continue
        const kind = item.isDirectory() ? 'folder' : !params.foldersOnly && item.isFile() && (format(item.name) || (params.downloads === 1 && 'file'))
        if (kind) entries.push({ name: item.name, kind })
      }
      entries.sort((a, b) => Number(b.kind === 'folder') - Number(a.kind === 'folder') || a.name.localeCompare(b.name, 'zh-CN', { numeric: true }))
      const files = []
      for (const item of entries.slice(offset, offset + 80)) {
        try {
          const info = await checkNode(root, path.join(target, item.name), item.kind === 'folder')
          files.push({ ...item, size: item.kind === 'folder' ? 0 : info.size })
        } catch { /* a directory can change while it is being listed */ }
      }
      if (!same(stat, await checkNode(root, target, true)) || !allowed()) bad()
      return { files, next: entries.length > offset + 80 ? offset + 80 : null, limited: scanned > 5000 }
    }
    const kind = format(parts.at(-1))
    if (!kind) bad()
    if (kind !== 'text' && stat.size > limit[kind]) return { error: 'files-size' }
    const handle = await open(target, 'r')
    try {
      const info = await handle.stat()
      if (!same(stat, info) || !info.isFile() || !same(info, await checkNode(root, target, false))) bad()
      const buffer = Buffer.alloc(Math.min(limit[kind], info.size))
      let used = 0
      while (used < buffer.length) {
        const { bytesRead } = await handle.read(buffer, used, buffer.length - used, used)
        if (!bytesRead) bad()
        used += bytesRead
      }
      const current = await checkNode(root, target, false)
      if (!allowed() || !same(info, current) || info.size !== current.size || info.mtimeMs !== current.mtimeMs) bad()
      const truncated = used < info.size
      if (kind === 'text') {
        if (buffer.includes(0)) bad()
        let content = new TextDecoder('utf-8', { fatal: true }).decode(buffer, { stream: truncated })
        if (params.render === 1 && !truncated && /\.html?$/i.test(target)) {
          content = await inlineAssets(root, target, content, allowed)
          if (!allowed()) bad()
        }
        return { document: { kind, content, truncated } }
      }
      if (truncated || !used) bad()
      return { document: { kind, content: buffer.toString('base64') } }
    } finally { await handle.close() }
  } catch { return { error: allowed() ? 'files-unavailable' : 'files-locked' } }
}

// File references are relative to the conversation's shared folder. Revalidate at every read.
// Drive letters come from local fixed/removable volumes, never from a phone-supplied host path.
let disks
export function localDrives() {
  if (process.platform !== 'win32') return []
  if (!disks || disks.until < Date.now()) {
    const ps = path.join(process.env.SystemRoot, 'System32/WindowsPowerShell/v1.0/powershell.exe')
    const result = spawnSync(ps, ['-NoProfile','-NonInteractive','-Command',
      '[IO.DriveInfo]::GetDrives() | Where-Object { $_.DriveType -in 2,3 -and $_.IsReady } | ForEach-Object { $_.Name.Substring(0,1) }'],
      {encoding:'utf8', windowsHide:true, timeout:4000})
    disks = { until:Date.now()+30000, letters:(result.stdout || '').split(/\s+/).filter(s=>/^[A-Z]$/.test(s)) }
  }
  return disks.letters
}

export function linkedFile(root, value, base = root, wide = false) {
  if (typeof value !== 'string' || value.length > 2048) return
  let file = value.trim().replace(/[?#].*$/, '').replace(/:\d+(?::\d+)?$/, '')
  if (!file || /^[\\/]{2}/.test(file)) return
  if (/^[a-z][a-z\d+.-]*:/i.test(file) && !/^(?:file:|sandbox:\/|[a-z]:[\\/])/i.test(file)) return
  try {
    if (/^file:/i.test(file)) {
      const url = new URL(file)
      if (url.hostname && url.hostname !== 'localhost') return
      file = fileURLToPath(url)
    } else file = decodeURIComponent(file.replace(/^sandbox:/i, ''))
  } catch { return }
  if (process.platform === 'win32' && /^\/[a-z]:\//i.test(file)) file = file.slice(1)
  const absolute = path.resolve(root, file)
  const outside = !insideRoot(base, absolute)
  const drive = path.parse(absolute).root
  if (outside && (!wide || !/^[A-Z]:\\$/i.test(drive) || !localDrives().includes(drive[0].toUpperCase()))) return
  const rel = path.relative(outside ? drive : base, absolute).split(path.sep).join('/')
  const name = path.basename(absolute)
  if (!rel.split('/').every(permitted) || !path.extname(name) && !format(name)) return
  return { path: outside ? '@drives/' + drive[0].toUpperCase() + '/' + rel : rel, name, kind: format(name) || 'file' }
}

export function messageFiles(root, text, blocks = [], base = root, wide = false) {
  if (!root) return []
  const refs = new Map()
  function add(value) {
    if (refs.size >= 12) return
    const file = linkedFile(root, value, base, wide)
    if (file) refs.set(file.path, file)
  }
  for (const block of blocks) {
    if (['image','file','localImage','imageView','imageGeneration'].includes(block?.type)) {
      add(block.path ?? block.filePath ?? block.savedPath ?? block.url)
    }
  }
  for (const m of text.matchAll(/\]\((?:<([^>\n]+)>|([^\n)]{1,2048}))\)/g)) add(m[1] || m[2])
  for (const m of text.matchAll(/(?:^|\n)[ \t]*- [^\n]{1,240}?: ((?:[a-zA-Z]:[\\/]|\/)[^\n]+)/g)) add(m[1])
  return [...refs.values()]
}

// Static previews only. Inline local styles and images through the same scoped reader.
async function inlineAssets(root, target, html, allowed) {
  const tags = /<(link|img)\b[^>]{1,2048}>/gi
  let result='', cursor=0, remaining=1024*1024, count=0
  for (const match of html.matchAll(tags)) {
    if (remaining <= 0 || count >= 24) break
    const tag = match[0], style = match[1].toLowerCase()==='link'
    const source = (style ? /\shref\s*=\s*(["'])([^"']+)\1/i : /\ssrc\s*=\s*(["'])([^"']+)\1/i).exec(tag)?.[2]
    if (!source || /^(?:[a-z]+:|[\\/])/i.test(source)) continue
    let local
    try { local = path.resolve(path.dirname(target),decodeURIComponent(source.split(/[?#]/)[0])) } catch {continue}
    if (!insideRoot(root,local)) continue
    const ext = path.extname(local).slice(1).toLowerCase()
    if (style ? ext !== 'css' : !images.has(ext)) continue
    count++
    const relative = path.relative(root,local).split(path.sep).join('/')
    const {document} = await desktopPreview(root,'preview',{path:relative},allowed)
    if (!document || document.truncated || Buffer.byteLength(document.content)>remaining) continue
    remaining -= Buffer.byteLength(document.content)
    const replacement = style ? '<style>'+document.content.replace(/<\/style/ig,'<\\/style')+'</style>' :
      tag.replace(source,'data:image/'+(ext==='jpg'?'jpeg':ext)+';base64,'+document.content)
    result+=html.slice(cursor,match.index)+replacement
    cursor=match.index+tag.length
  }
  return result+html.slice(cursor)
}

// The phone sends a root index and a relative directory, never a host path.
export async function projectDirectory(roots, { project, path: relative = '' }, allowed) {
  if (!allowed() || !Number.isSafeInteger(project) || !roots[project] || typeof relative !== 'string' || relative.length > 2048) bad()
  const parts = relative ? relative.split('/') : []
  if (parts.length > 48 || !parts.every(permitted)) bad()
  const base = roots[project]
  let dir = base
  await checkNode(base, dir, true)
  for (const name of parts) {
    dir = path.join(dir, name)
    await checkNode(base, dir, true)
  }
  if (!allowed()) bad()
  return dir
}

export async function projectFolders(roots, params, allowed) {
  if (!allowed()) return {error:'files-locked'}
  if (params.project == null) return {files:roots.map((dir,i)=>({kind:'folder',name:path.basename(dir)||dir,path:String(i)}))}
  const dir = await projectDirectory(roots, params, allowed)
  return desktopPreview(dir,'files',{ foldersOnly:true, offset:params.offset },allowed)
}
