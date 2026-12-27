import { DatabaseSync } from 'node:sqlite'
import { readFile, realpath, stat, readdir } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { pathToFileURL } from 'node:url'

export async function localProject(value) {
  if (typeof value !== 'string' || !value || /[\r\n\0]/.test(value)) return
  const local = value.replace(/^\\\\\?\\(?=[a-z]:\\)/i,'')
  if (!path.isAbsolute(local) || local.startsWith('\\\\') || local.startsWith('//')) return
  const resolved = await realpath(local).catch(()=>null)
  if (!resolved || resolved.startsWith('\\\\') || !path.relative(path.parse(resolved).root,resolved) ||
      !path.relative(os.homedir(),resolved) || path.relative(path.resolve(local),resolved)) return
  return (await stat(resolved).catch(()=>null))?.isDirectory() ? resolved : undefined
}

export async function discover(home = process.env.CODEX_HOME || path.join(os.homedir(),'.codex')) {
  const rows = new Map()
  function add(dir, label = '') {
    if (typeof dir === 'string' && !rows.has(dir)) rows.set(dir, typeof label === 'string' ? label : '')
  }
  try {
    const state = JSON.parse(await readFile(path.join(home,'.codex-global-state.json'),'utf8'))
    for (const project of Object.values(state['local-projects'] ?? {})) {
      for (const dir of project?.rootPaths ?? []) add(dir, project.name)
    }
    for (const dir of state['electron-saved-workspace-roots'] ?? []) add(dir)
  } catch { /* The history index is independent of the desktop workspace list. */ }
  let db
  try {
    const file = (await readdir(home)).filter(f=>/^state_\d+\.sqlite$/.test(f)).sort((a,b)=>b.localeCompare(a,undefined,{numeric:true}))[0]
    if (file) {
      db = new DatabaseSync(path.join(home,file),{readOnly:true})
      for (const row of db.prepare('SELECT cwd FROM threads WHERE archived=0 GROUP BY cwd ORDER BY max(updated_at) DESC LIMIT 300').all()) add(row.cwd)
    }
  } catch { /* A missing or busy index must not disable manual selection. */ }
  finally { db?.close() }
  const valid = new Map()
  for (const [dir,name] of rows) {
    const resolved = await localProject(dir)
    if (!resolved || valid.has(resolved.toLowerCase())) continue
    valid.set(resolved.toLowerCase(), {dir:resolved, name:name.replace(/[\r\n\t]/g,' ').trim() || path.basename(resolved)})
  }
  return [...valid.values()]
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  for (const row of await discover()) console.log(row.dir+'\t'+row.name)
}
