// Install lockfile-pinned packages that `npm ci` skips on the build host
// (e.g. os-restricted optional packages) into a node_modules tree, verifying
// each tarball's sha512 against package-lock.json. Already-present packages
// at the locked version are left alone.
//   node fetch-locked.mjs <package-lock.json> <node_modules> <name>...
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'

const [lockPath, modulesDir, ...names] = process.argv.slice(2)
const lock = JSON.parse(readFileSync(lockPath, 'utf8')).packages
const tmp = join(process.env.TMPDIR ?? modulesDir, `fetch-locked-${process.pid}`)
const tar = process.platform === 'win32' ? join(process.env.SystemRoot, 'System32', 'tar.exe') : 'tar'
mkdirSync(tmp, { recursive: true })
try {
  for (const name of names) {
    const entry = lock[`node_modules/${name}`]
    if (entry === undefined) throw new Error(`${name} is not in ${lockPath}`)
    const dest = join(modulesDir, name)
    const manifest = join(dest, 'package.json')
    if (existsSync(manifest) && JSON.parse(readFileSync(manifest, 'utf8')).version === entry.version) {
      console.error(`[fetch-locked] ${name}@${entry.version} already installed`)
      continue
    }
    if (!entry.resolved?.startsWith('https://')) throw new Error(`${name}: missing HTTPS tarball URL in lockfile`)
    const [algo, expected] = entry.integrity.split('-')
    const hex = Buffer.from(expected, 'base64').toString('hex')
    const cache = process.env.npm_config_cache && join(process.env.npm_config_cache, '_cacache', 'content-v2', algo,
      hex.slice(0, 2), hex.slice(2, 4), hex.slice(4))
    let archive
    if (cache && existsSync(cache)) {
      archive = readFileSync(cache)
    } else {
      const response = await fetch(entry.resolved, { signal: AbortSignal.timeout(120_000) })
      if (!response.ok) throw new Error(`${name}: download returned HTTP ${response.status}`)
      archive = Buffer.from(await response.arrayBuffer())
    }
    const actual = createHash(algo).update(archive).digest('base64')
    if (actual !== expected) throw new Error(`${name}@${entry.version}: integrity mismatch (lock ${expected}, got ${actual})`)
    const file = join(tmp, 'package.tgz')
    writeFileSync(file, archive)
    rmSync(dest, { recursive: true, force: true })
    mkdirSync(dest, { recursive: true })
    execFileSync(tar, ['-xzf', file, '-C', dest, '--strip-components=1', '--no-same-owner'])
    console.error(`[fetch-locked] ${name}@${entry.version} installed (${algo} verified)`)
  }
} finally {
  rmSync(tmp, { recursive: true, force: true })
}
