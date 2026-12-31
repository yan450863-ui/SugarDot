import { realpath, stat } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'

export async function localProject(value) {
  if (typeof value !== 'string' || !value || /[\r\n\0]/.test(value)) return
  const local = value.replace(/^\\\\\?\\(?=[a-z]:\\)/i,'')
  if (!path.isAbsolute(local) || local.startsWith('\\\\') || local.startsWith('//')) return
  const resolved = await realpath(local).catch(()=>null)
  if (!resolved || resolved.startsWith('\\\\') || !path.relative(path.parse(resolved).root,resolved) ||
      !path.relative(os.homedir(),resolved) || path.relative(path.resolve(local),resolved)) return
  return (await stat(resolved).catch(()=>null))?.isDirectory() ? resolved : undefined
}
