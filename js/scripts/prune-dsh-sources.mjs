// Android loads compiled DSH libraries. Exclude their development TypeScript
// only from the npm staging tree. Leave runtime entry points and assets intact.
import { existsSync, lstatSync, readFileSync, readdirSync, unlinkSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

export function pruneSources(stage) {
  const scope = join(stage, 'node_modules', '@deepseek-ai')
  const packages = readdirSync(scope, { withFileTypes: true }).filter(d => d.isDirectory())
  const referenced = new Set()
  // Some packages resolve other packages' source workers explicitly, e.g. Windows ACL.
  for (const dir of packages) {
    const lib = join(scope, dir.name, 'lib')
    if (!existsSync(lib)) continue
    for (const file of readdirSync(lib, { recursive: true })) {
      if (!/\.[cm]?js$/.test(file)) continue
      const code = readFileSync(join(lib, file), 'utf8')
      for (const [, name] of code.matchAll(/@deepseek-ai\/([\w.-]+)\/src\//g)) referenced.add(name)
      if (/\.\.\/src\//.test(code)) referenced.add(dir.name)
    }
  }
  let files = 0, bytes = 0
  for (const dir of packages) {
    const root = join(scope, dir.name)
    const src = join(root, 'src')
    if (referenced.has(dir.name) || !existsSync(src) || !lstatSync(src).isDirectory()) continue
    const pkg = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8'))
    if (!/^(?:\.\/)?lib\/[\w.-]+\.[cm]?js$/.test(pkg.main) || !existsSync(join(root, pkg.main))) continue
    const { './src/*': wildcard, ...entryPoints } = pkg.exports ?? {}
    if (wildcard !== './src/*' || JSON.stringify([entryPoints, pkg.bin, pkg.imports, pkg.module]).includes('/src/')) continue
    for (const entry of readdirSync(src, { recursive: true, withFileTypes: true })) {
      if (!entry.isFile() || !/\.tsx?$/.test(entry.name)) continue
      const file = join(entry.parentPath, entry.name)
      bytes += lstatSync(file).size
      unlinkSync(file)
      files++
    }
  }
  return { files, bytes }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const stage = resolve(process.argv[2])
  if (!existsSync(join(stage, 'node_modules/@dsh-android/bundle-android/main.mjs')) || !existsSync(join(stage, 'package-lock.json'))) {
    throw new Error('Expected the staged Android engine')
  }
  console.log('[build-engine] development sources omitted:', pruneSources(stage))
}
