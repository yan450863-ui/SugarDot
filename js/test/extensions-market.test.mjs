import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { createRequire, registerHooks, syncBuiltinESMExports } from 'node:module'
import { tmpdir } from 'node:os'
import { dirname, join, relative, resolve } from 'node:path'
import { test } from 'node:test'
import { fileURLToPath, pathToFileURL } from 'node:url'
import threads from 'node:worker_threads'
import { readTar, writeTgz } from '../packages/plugin-extensions/archive.js'
import { DEFAULT_INDEX, paths, readJson, readManifest, readState, writeJson, writeState } from '../packages/plugin-extensions/boot.js'

const stage = process.env.DSH_STAGE_NM ?? ['../../toolchains/out/engine-build', '../../../toolchains/out/engine-build-arm64']
  .map(directory => fileURLToPath(new URL(`${directory}/stage/node_modules/`, import.meta.url))).find(existsSync)
assert.ok(stage, 'Set DSH_STAGE_NM to the engine stage node_modules directory')
const fromStage = createRequire(resolve(stage, 'resolver.cjs'))
const staged = new Map(['yaml', 'js-yaml', 'semver', '@deepseek-ai/dsh-app-boot', '@deepseek-ai/dsh-plugin-market']
  .map(specifier => [specifier, pathToFileURL(fromStage.resolve(specifier)).href]))
registerHooks({
  resolve(specifier, context, next) {
    if (staged.has(specifier) && context.parentURL?.includes('/plugin-extensions/')) return { shortCircuit: true, url: staged.get(specifier) }
    return next(specifier, context)
  },
})
const { snapshotJsonValue } = await import(pathToFileURL(fromStage.resolve('@deepseek-ai/dsh-util-values')).href)
const { apply, fetchIndexResponse } = await import('../packages/plugin-extensions/index.js')
const { registerConversationExtensions } = await import('../packages/plugin-extensions/conversation.js')
const { createSkills } = await import('../packages/plugin-extensions/skills.js')

const name = '@example/phone'
const repo = 'https://github.com/Example/Plugins'
const directory = 'packages/phone'
const pinned = (hash, origin = repo, path = directory) => `git+${origin}.git#${hash.repeat(40)}&path:/${path}`
const oldSpec = pinned('a')
const newSpec = pinned('b')
const oldIndexes = ['https://example.org/index.json', 'https://cdn.jsdelivr.net/gh/jackwener/DSH-Android@main/plugins/index.json']
const text = file => readFileSync(file, 'utf8')

function tarball(version, { manifest = {}, patch = '- id: web\n  disabled: true', extra = [], path = directory } = {}) {
  const pkg = { name, version, repository: { url: `git+${repo}.git`, directory: path }, dsh: { bundle: { patch: './plugin.yml' } }, ...manifest }
  return writeTgz([
    { path: 'package.json', data: JSON.stringify(pkg) },
    { path: 'plugin.yml', data: patch },
    ...extra,
  ], `plugins-commit/${path}/`)
}

function temporaryHome(context) {
  const root = mkdtempSync(join(process.env.TMPDIR || tmpdir(), 'dsh-market-'))
  context.after(() => rmSync(root, { recursive: true, force: true }))
  return paths({ DSH_HOME: join(root, 'home'), DSH_ANDROID_CACHE_DIR: join(root, 'cache') })
}

async function fixture(context, { setup, startedBundles } = {}) {
  const dirs = temporaryHome(context)
  const oldEnv = { DSH_HOME: process.env.DSH_HOME, DSH_ANDROID_CACHE_DIR: process.env.DSH_ANDROID_CACHE_DIR }
  Object.assign(process.env, { DSH_HOME: dirs.home, DSH_ANDROID_CACHE_DIR: dirs.cache })
  context.after(() => {
    for (const [key, value] of Object.entries(oldEnv)) {
      if (value === undefined) delete process.env[key]
      else process.env[key] = value
    }
  })
  const anchor = join(dirs.home, 'engine', 'package.json')
  const profileFile = join(dirs.profile, 'package.json')
  const packageDir = join(dirs.profile, 'node_modules', name)
  const installed = () => readJson(join(packageDir, 'package.json'))
  writeJson(anchor, { version: '0.2.2-rc.5', dependencies: {} })
  writeJson(profileFile, { dependencies: {}, dsh: { profile: { bundles: [] } } })
  writeState({ ...readState(dirs), marketIndexes: oldIndexes, askBeforeCall: [name] }, dirs)
  setup?.({ dirs, packageDir, profileFile })

  const calls = []
  const requests = []
  const downloads = new Map([['a', tarball('1.0.0')], ['b', tarball('2.0.0')]])
  context.mock.method(globalThis, 'fetch', async (url, init) => {
    requests.push(url)
    if (url === DEFAULT_INDEX) {
      assert.equal(init.redirect, 'error')
      return new Response('{}')
    }
    const commit = /\/tar.gz\/([a-f0-9]{40})$/.exec(url)?.[1]
    if (!commit || !downloads.has(commit[0])) return new Response('', { status: 404 })
    return new Response(downloads.get(commit[0]))
  })
  const manager = {
    inspect: async () => installed() ? { status: 'refused', problem: 'already-installed' } : { status: 'accepted', kind: 'tarball', bundle: null },
    listBundles: async () => installed() ? [{ name, version: installed().version }] : [],
    bundleRows: () => [],
    async installBundle(spec, options) {
      calls.push({ spec, options })
      assert.ok(spec.startsWith('file:'))
      rmSync(packageDir, { recursive: true, force: true })
      for (const entry of readTar(readFileSync(spec.slice(5)))) {
        const target = join(packageDir, entry.path.slice('package/'.length))
        mkdirSync(dirname(target), { recursive: true })
        writeFileSync(target, entry.data)
      }
      const manifest = readManifest(dirs)
      manifest.dependencies[name] = `file:${relative(dirs.profile, spec.slice(5)).replaceAll('\\', '/')}`
      writeJson(profileFile, manifest)
      if (manager.failNext) {
        const failure = manager.failNext
        delete manager.failNext
        if (failure instanceof Error) throw failure
        return failure
      }
      return { application: 'restart-required', bundle: name, version: installed().version }
    },
    async setBundleEnabled(bundle, enabled) {
      assert.equal(bundle, name)
      const manifest = readManifest(dirs)
      manifest.dsh.profile.bundles = enabled ? [name] : []
      writeJson(profileFile, manifest)
      return { application: 'restart-required' }
    },
    async removeBundle(bundle) {
      assert.equal(bundle, name)
      const manifest = readManifest(dirs)
      delete manifest.dependencies[name]
      manifest.dsh.profile.bundles = []
      writeJson(profileFile, manifest)
      rmSync(packageDir, { recursive: true, force: true })
      return { application: 'restart-required' }
    },
  }
  const tools = new Map(), skills = new Map()
  let rpc
  let market
  const ready = Promise.withResolvers()
  apply({
    profileContext: { dir: dirs.profile, installAnchor: anchor, startedBundles },
    loader: { entries: () => [] },
    get: key => ({ pluginManager: manager, pluginMarket: market, workingDirectory: { get: session => session.cwd },
      skills: { list: () => [...skills.values()] } })[key],
    provide() {},
    inject([service], callback) {
      const registry = service === 'skills' ? skills : tools
      const api = { register: item => registry.set(item.name, item) }
      callback({ [service]: api, get: () => api })
    },
    plugin(plugin, config) {
      assert.deepEqual(config.indexes, [DEFAULT_INDEX])
      market = {
        listIndexes: () => config.indexes.map(url => ({ url })),
        search: async url => { await plugin.fetchResponse(url); return { entries: [] } },
        entry: async url => { await plugin.fetchResponse(url); return null },
      }
    },
    on(event, handler) { if (event === 'sdk-extensions/resolve') rpc = handler },
    emit(event) { if (event === 'tools/change') ready.resolve() },
  })
  await ready.promise
  const call = (method, params = {}) => rpc(`android/ext/${method}`)(params)
  const inspect = input => call('inspect', { input })
  const install = async (preview, previousVersion, overrides = {}) => (await call('install', {
    input: preview.spec, marketSpec: preview.marketSpec, expectedName: name, expectedVersion: preview.version,
    previousVersion, requestId: 'market-install', ...overrides,
  })).result
  return { tools, skills, call, inspect, install, dirs, manager, calls, requests, installed, downloads, packageDir, profileFile }
}

test('chat dispatches Magpie lifecycle to Android and uses compatible market pins', async () => {
  const tools = new Map()
  const calls = []
  const item = { name: 'demo', version: '1.0.1', enabled: true, hooks: true, middleware: true }
  const bridge = { request(method, params) {
    assert.equal(method, 'extensions/magpie')
    calls.push(params)
    return params.action === 'list' ? { plugins: [item] } : item
  } }
  registerConversationExtensions({
    get: key => key === 'androidBridge' ? bridge : { get: () => '/work' },
    inject([key], register) { if (key === 'tools') register({ tools: { register: t => tools.set(t.name, t) } }) },
  }, async (method, params) => {
    assert.equal(method, 'market/search')
    assert.equal(params.url, DEFAULT_INDEX)
    return { entries: [{ name, defaultVersion: '1.0.0', versions: [
      { version: '2.0.0', compatibility: { compatible: false }, install: { spec: newSpec } },
      { version: '1.0.0', compatibility: { compatible: true }, install: { spec: oldSpec } },
    ] }] }
  })
  const run = async (tool, params) => JSON.parse(await tools.get(tool).execute(params, { agent: { session: {} } }))
  const update = { action: 'update', kind: 'magpie', name: item.name, version: item.version, input: 'demo.zip' }
  assert.ok((await run('extension_manage', update)).error)
  assert.equal(calls.length, 0)
  await run('extension_manage', { ...update, previousVersion: '1.0.0' })
  assert.equal(calls[0].input, '/work/demo.zip')
  assert.deepEqual((await run('extension_query', { kind: 'magpie', action: 'list', name: 'demo' })).entries, [item])
  assert.equal((await run('extension_query', { kind: 'plugin', action: 'market', query: name })).entries[0].input, oldSpec)
})

test('conversation searches descriptions without returning the entire skill catalog', async context => {
  const { tools, skills } = await fixture(context)
  const query = async args => JSON.parse(await tools.get('extension_query').execute({ action: 'list', kind: 'skill', ...args }))
  for (let i = 0; i < 14; i++) {
    const name = 'reports-' + i
    skills.set(name, { name, description: '整理票据 PDF ' + 'x'.repeat(500), path: '/private/' + name })
  }
  const result = await query({ query: ' pdf ' })
  assert.equal(result.total, 14)
  assert.equal(result.entries.length, 10)
  assert.ok(result.entries[0].description.length <= 160)
  assert.equal(result.entries[0].path, undefined)
  assert.equal((await query({ query: '票据' })).total, 14)
  assert.equal((await query({ query: 'reports-1' })).entries[0].name, 'reports-1')
  assert.equal((await query({ name: 'reports-1' })).entries[0].path, '/private/reports-1')
  assert.equal((await query({})).entries.length, 18)
})

test('GitHub and wrapped archives discover curated skills but skip internal directories', async context => {
  const dirs = temporaryHome(context)
  const archive = writeTgz([
    ...['.curated', '.system', '.git'].map(section => ({ path: 'skills/' + section + '/demo/SKILL.md', data: '---\nname: demo\ndescription: Test\n---\n' })),
    { path: 'skills/.curated/demo/references/example.md', data: 'keep' },
  ], 'skills-main/')
  const api = createSkills({ paths: dirs, fetchImpl: async () => new Response(archive) })
  const file = join(dirs.home, 'skills.tgz')
  mkdirSync(dirs.home, { recursive: true })
  writeFileSync(file, archive)
  for (const input of [file, 'https://github.com/example/skills']) {
    const preview = await api.preview(input)
    assert.deepEqual(preview.skills.map(s => [s.name, s.files]), [['demo', 2]])
    api.import(preview.previewId, input === file ? [] : ['demo'])
  }
  assert.equal(text(join(dirs.skills, 'demo/references/example.md')), 'keep')
})

test('conversation tools install and update local bundles and skills', async context => {
  const { tools, skills, dirs, installed, manager, profileFile } = await fixture(context)
  assert.deepEqual([...skills.keys()], ['skill-creator', 'plugin-creator', 'magpie-plugin-creator', 'extension-manager'])
  const input = join(dirs.home, 'local').replaceAll('\\', '/').replace(/^[A-Z]:/i, '')
  mkdirSync(input)
  const pkg = version => writeJson(join(input, 'package.json'), { name, version, description: { zh: '整理日程', en: 'Calendar' }, dsh: { bundle: { patch: './plugin.yml' } } })
  writeFileSync(join(input, 'plugin.yml'), '- id: web\n  disabled: true')
  const invoke = async (tool, args) => {
    const definition = tools.get(tool)
    const result = await definition.execute(args, { agent: { session: { cwd: input.slice(0, -6) } } })
    assert.equal(snapshotJsonValue(result), result)
    const [block] = definition.output.render(args, result)
    return JSON.parse(block.text)
  }
  const manage = (action, args = {}) => invoke('extension_manage', { kind: 'plugin', name, action, ...args })
  pkg('1.0.0')
  const first = await manage('install', { input: './local', version: '1.0.0' })
  assert.ok(!first.error, JSON.stringify(first))
  const query = (kind, name) => invoke('extension_query', { action: 'list', kind, name })
  const [managerSkill] = (await query('skill', 'extension-manager')).entries
  assert.equal(managerSkill.name, 'extension-manager')
  assert.equal(managerSkill.description, skills.get('extension-manager').description)
  assert.deepEqual((await query('skill', 'opt5-check-731')).entries, [])
  assert.equal((await query('plugin')).entries.find(item => item.name === name).version, '1.0.0')
  const calendar = await invoke('extension_query', { action: 'list', kind: 'plugin', query: '日程' })
  assert.equal(calendar.entries[0].description, '整理日程')
  assert.equal((await query('skill')).entries.length, 4)
  await manage('disable')
  pkg('1.1.0')
  const next = { input, version: '1.1.0', previousVersion: '1.0.0' }
  manager.failNext = new Error('failed install')
  assert.ok((await manage('update', next)).error)
  assert.equal(installed().version, '1.0.0')
  const updated = await manage('update', next)
  assert.ok(!updated.error, JSON.stringify(updated))
  assert.equal(installed().version, '1.1.0')
  assert.deepEqual(readJson(profileFile).dsh.profile.bundles, [])
  assert.ok((await manage('update', next)).error)
  await manage('enable')
  assert.deepEqual(readJson(profileFile).dsh.profile.bundles, [name])
  await manage('remove')
  assert.ok(!installed())
  const skill = { kind: 'skill', name: 'conversation-demo', input: 'local/SKILL.md' }
  writeFileSync(join(input, 'SKILL.md'), '---\nname: conversation-demo\ndescription: Test skill\n---\nHello')
  const mismatch = await manage('install', { ...skill, name: 'wrong-name' })
  const inspected = await invoke('extension_query', { kind: 'plugin', action: 'inspect', input: skill.input })
  assert.equal(inspected.kind, 'skill')
  assert.equal(inspected.skills[0].name, skill.name)
  assert.deepEqual(mismatch.available, [skill.name])
  assert.deepEqual(readdirSync(join(dirs.staging, 'skills')), [])
  assert.equal(existsSync(join(dirs.skills, skill.name)), false)
  for (const action of ['install', 'update']) {
    const result = await manage(action, skill)
    assert.deepEqual(result.imported, [skill.name], JSON.stringify(result))
  }
  for (const action of ['disable', 'enable', 'remove']) assert.ok(!(await manage(action, skill)).error)
  assert.equal(existsSync(join(dirs.skills, skill.name)), false)
})

test('conversation queries distinguish deferred removal from an ordinary disabled plugin', async context => {
  const startedBundles = []
  const { tools, inspect, install, call } = await fixture(context, { startedBundles })
  await install(await inspect(oldSpec))
  const query = async () => JSON.parse(await tools.get('extension_query').execute({ action: 'list', kind: 'plugin', name })).entries[0]
  startedBundles.push(name)
  await call('setEnabled', { name, enabled: false })
  assert.equal((await query()).pendingRemoval, undefined)
  assert.equal((await call('remove', { name })).deferred, true)
  assert.equal((await query()).pendingRemoval, true)
})

test('only DSH can be listed, fetched, searched or selected, and legacy settings survive', async context => {
  const { call, requests, dirs } = await fixture(context)
  const allowed = { indexes: [{ url: DEFAULT_INDEX }] }
  assert.deepEqual(await call('market/indexes'), allowed)
  assert.deepEqual(await call('market/setIndexes', { urls: [DEFAULT_INDEX] }), allowed)
  for (const url of [...oldIndexes, `${DEFAULT_INDEX}?variant=1`]) {
    for (const method of ['market/entry', 'market/search', 'market/setIndexes']) {
      assert.equal((await call(method, { url, name, urls: [DEFAULT_INDEX, url] })).error.code, 'index-invalid')
    }
    await assert.rejects(fetchIndexResponse(url))
  }
  assert.equal((await call('market/setIndexes', { urls: [] })).error.code, 'index-invalid')
  assert.deepEqual(requests, [])
  await call('market/search', { url: DEFAULT_INDEX })
  await call('market/entry', { url: DEFAULT_INDEX, name })
  assert.deepEqual(requests, [DEFAULT_INDEX, DEFAULT_INDEX])
  assert.deepEqual(readState(dirs).marketIndexes, oldIndexes)
})

test('skill import rechecks both roots, requires explicit names and preserves disabled status', async context => {
  const dirs = temporaryHome(context)
  const api = createSkills({ paths: dirs })
  const source = join(dirs.home, 'incoming.md')
  const skill = '---\nname: phone\ndescription: new\n---\n'
  mkdirSync(dirs.home, { recursive: true })
  writeFileSync(source, skill)
  const preview = await api.preview(source)
  assert.equal(preview.skills[0].exists, false)
  const flat = join(dirs.skillsDisabled, 'phone.md')
  mkdirSync(dirs.skillsDisabled)
  writeFileSync(flat, skill.replace('new', 'old'))
  assert.equal(api.import(preview.previewId, ['phone'], 'phone').skipped[0].reason, 'exists')
  assert.equal(api.disabled()[0].description, 'old')
  const update = await api.preview(source)
  assert.equal(update.skills[0].exists, true)
  assert.deepEqual(api.import(update.previewId, ['phone'], ['phone']).imported, ['phone'])
  assert.equal(existsSync(flat), false)
  assert.equal(existsSync(join(dirs.skills, 'phone')), false)
  assert.equal(text(join(dirs.skillsDisabled, 'phone', 'SKILL.md')), skill)
  const disabled = await api.preview(source)
  assert.equal(disabled.skills[0].exists, true)
  api.setEnabled('phone', true)
  assert.equal(api.import(disabled.previewId, ['phone']).skipped[0].reason, 'exists')
  assert.equal(text(join(dirs.skills, 'phone', 'SKILL.md')), skill)
})

test('Git inspect echoes capability only after validating compatibility, identity and all patch files', async context => {
  const { inspect, install, calls, downloads, manager } = await fixture(context)
  const good = await inspect(oldSpec)
  assert.equal(good.marketSpec, oldSpec)
  assert.equal(good.kind, 'github')
  assert.equal(good.repo, repo)
  assert.equal(good.bundle, true)
  assert.equal(good.compatible, true)
  assert.match(good.spec, /^file:.*\.tgz$/)
  assert.deepEqual(good.overrides.map(row => row.rowId), ['web'])
  for (const [options, code] of [
    [{ patch: 'not a list' }, 'inspection-failed'],
    [{ patch: '- id: [' }, 'inspection-failed'],
    [{ patch: '- disabled: true' }, 'inspection-failed'],
    [{ manifest: { main: 'index.js', dsh: { bundle: { patch: './missing.yml' } } }, extra: [{ path: 'index.js', data: '' }] }, 'inspection-failed'],
    [{ manifest: { engines: { dsh: '>=99' } } }, 'incompatible-version'],
    [{ manifest: { engines: { dsh: 42 } } }, 'inspection-failed'],
    [{ manifest: { repository: 'https://github.com/other/plugins' } }, 'unexpected-package'],
    [{ manifest: { main: 'index.js', dsh: {} }, extra: [{ path: 'index.js', data: '' }] }, 'not-bundle'],
  ]) {
    downloads.set('a', tarball('1.0.0', options))
    const bad = await inspect(oldSpec)
    assert.equal(bad.error?.code, code, JSON.stringify(bad))
    assert.equal(bad.marketSpec, undefined)
    assert.equal((await install(good)).error.code, 'inspection-required')
  }
  downloads.set('a', tarball('1.0.0'))
  manager.inspect = async () => { throw new Error('manager unavailable') }
  const failed = await inspect(oldSpec)
  assert.equal(failed.error.code, 'inspection-failed')
  assert.equal(failed.marketSpec, undefined)
  assert.deepEqual(calls, [])
})

test('market install refuses uninspected paths, modified bytes and mismatching fields before pnpm', async context => {
  const { inspect, install, calls } = await fixture(context)
  const preview = await inspect(oldSpec)
  for (const overrides of [
    { input: `${preview.spec}.tgz` }, { marketSpec: newSpec }, { marketSpec: oldSpec.replace('a'.repeat(40), 'main') },
    { expectedName: 'different' }, { expectedVersion: '2.0.0' }, { expectedVersion: undefined }, { previousVersion: '1.0.0' },
  ]) assert.equal((await install(preview, undefined, overrides)).application, 'failed')
  writeFileSync(preview.spec.slice(5), Buffer.concat([readFileSync(preview.spec.slice(5)), Buffer.from('changed')]))
  assert.equal((await install(preview)).error.code, 'inspection-required')
  assert.deepEqual(calls, [])
})

test('same-origin Git upgrade persists its pinned input, keeps disabled and rejects implicit replacements', async context => {
  const { call, inspect, install, calls, dirs, downloads, requests } = await fixture(context)
  const original = await inspect(oldSpec)
  const first = await install(original)
  assert.equal(first.application, 'restart-required', JSON.stringify(first))
  assert.deepEqual(calls[0].options.expected, { name, version: '1.0.0' })
  assert.equal((await call('list')).plugins[0].source.input, oldSpec)
  const originalArchive = calls[0].spec.slice(5)
  assert.ok(existsSync(originalArchive))
  await call('setEnabled', { name, enabled: false })
  for (const input of [name, `${name}@2.0.0`, original.spec, newSpec]) {
    assert.equal((await call('install', { input })).result.error?.code, 'already-installed')
  }
  downloads.set('c', tarball('2.0.0', { manifest: { repository: undefined } }))
  assert.equal((await inspect(pinned('c', 'https://github.com/other/Plugins'))).error.code, 'source-mismatch')
  downloads.set('c', tarball('2.0.0', { path: 'other' }))
  assert.equal((await inspect(pinned('c', repo, 'other'))).error.code, 'source-mismatch')
  downloads.set('c', tarball('1.0.0'))
  assert.equal((await inspect(pinned('c'))).error.code, 'version-mismatch')
  const next = await inspect(newSpec)
  assert.equal(next.marketSpec, newSpec, JSON.stringify(next))
  assert.equal((await install(next)).error.code, 'already-installed')
  assert.equal((await install(next, '0.9.0')).error.code, 'version-mismatch')
  assert.equal(calls.length, 1)
  const upgrade = await install(next, '1.0.0')
  assert.equal(upgrade.application, 'restart-required', JSON.stringify(upgrade))
  const plugin = (await call('list')).plugins[0]
  assert.equal(plugin.source.kind, 'github')
  assert.equal(plugin.source.input, newSpec)
  assert.equal(plugin.version, '2.0.0')
  assert.equal(existsSync(originalArchive), false)
  assert.ok(existsSync(plugin.source.spec.slice(5)))
  assert.equal(plugin.enabled, false)
  assert.equal(plugin.askBeforeCall, true)
  assert.equal(plugin.updatable, false)
  assert.equal(readState(dirs).installedFrom[name].input, newSpec)
  assert.deepEqual(readState(dirs).activated, [])
  assert.deepEqual(await call('detail', { name }), {})
  assert.equal((await call('update', { name })).error.code, 'source-mismatch')
  assert.ok(requests.every(url => url.startsWith('https://codeload.github.com/')))
  await call('remove', { name })
  assert.equal(existsSync(plugin.source.spec.slice(5)), false)
})

test('missing or changed rollback archives stop both preview and commit before installation', async context => {
  const { inspect, install, dirs, calls, installed } = await fixture(context)
  await install(await inspect(oldSpec))
  const oldRecord = readState(dirs).installedFrom[name]
  const next = await inspect(newSpec)
  const archive = oldRecord.spec.slice(5)
  const bytes = readFileSync(archive)
  rmSync(archive)
  assert.equal((await install(next, '1.0.0')).error.code, 'rollback-unavailable')
  const unavailable = await inspect(newSpec)
  assert.equal(unavailable.error.code, 'rollback-unavailable')
  assert.equal(unavailable.marketSpec, undefined)
  writeFileSync(archive, Buffer.concat([bytes, Buffer.from('changed')]))
  assert.equal((await inspect(newSpec)).error.code, 'rollback-unavailable')
  assert.equal(installed().version, '1.0.0')
  assert.equal(calls.length, 1)
})

test('cancelled, thrown, binary and service precheck failures restore the Git file, enabled state and metadata', async context => {
  const { manager, inspect, install, calls, dirs, downloads, installed, call } = await fixture(context)
  await install(await inspect(oldSpec))
  const oldRecord = readState(dirs).installedFrom[name]
  const previousManifest = readManifest(dirs)
  for (const [failure, expected] of [
    [{ application: 'cancelled' }, 'cancelled'],
    [new Error('pnpm interrupted'), 'failed'],
    [{ application: 'failed', error: { code: 'incompatible-version' } }, 'failed'],
    [{ application: 'restart-required', bundle: 'other', version: '2.0.0' }, 'failed'],
  ]) {
    manager.failNext = failure
    const result = await install(await inspect(newSpec), '1.0.0', { force: true })
    assert.equal(result.application, expected, JSON.stringify(result))
    assert.equal(calls.at(-1).spec, oldRecord.spec)
    assert.equal(installed().version, '1.0.0')
    assert.deepEqual(readManifest(dirs), previousManifest)
    assert.deepEqual(readState(dirs).installedFrom[name], oldRecord)
  }
  downloads.set('c', tarball('2.1.0', { extra: [{ path: 'bad.node', data: 'binary' }] }))
  assert.equal((await install(await inspect(pinned('c')), '1.0.0')).error.code, 'prebuilt-binary')
  assert.deepEqual(readManifest(dirs), previousManifest)
  await call('setEnabled', { name, enabled: false })
  for (const rows of [() => { throw new Error('unreadable rows') }, () => [{ id: 'missing', name: './unavailable.mjs' }]]) {
    manager.bundleRows = rows
    const result = await install(await inspect(newSpec), '1.0.0')
    assert.equal(result.error?.code, 'precheck-failed', JSON.stringify(result))
    assert.equal(calls.at(-1).spec, oldRecord.spec)
    assert.equal(installed().version, '1.0.0')
    assert.deepEqual(readManifest(dirs).dsh.profile.bundles, [])
    assert.deepEqual(readState(dirs).installedFrom[name], oldRecord)
  }
  assert.ok(calls.every(call => call.spec.startsWith('file:')))
})

test('unknown installed packages never consume npm updates, cached versions or remote documentation', async context => {
  const { call, requests, inspect, calls } = await fixture(context, {
    setup({ dirs, packageDir, profileFile }) {
      writeJson(profileFile, { dependencies: { [name]: '^1.0.0' }, dsh: { profile: { bundles: [name] } } })
      writeJson(join(packageDir, 'package.json'), { name, version: '1.0.0' })
      writeState({ ...readState(dirs), updates: { checkedAt: Date.now(), latest: { [name]: { version: '3.0.0' } } } }, dirs)
    },
  })
  const plugin = (await call('list')).plugins[0]
  assert.equal(plugin.source.kind, 'unknown')
  assert.equal(plugin.updatable, false)
  assert.equal(plugin.update, undefined)
  assert.deepEqual((await call('updates')).updates, [])
  assert.deepEqual((await call('updates', { refresh: true })).updates, [])
  assert.equal((await call('update', { name, version: '2.0.0' })).error.code, 'source-mismatch')
  assert.deepEqual(await call('detail', { name }), {})
  assert.deepEqual(requests, [])
  assert.equal((await inspect(newSpec)).error.code, 'source-mismatch')
  assert.deepEqual(calls, [])
})

test('the existing npm install and update methods still work for a known npm source', async context => {
  const { call, packageDir, profileFile, dirs, manager } = await fixture(context)
  const specs = []
  manager.installBundle = async (spec, options) => {
    specs.push(spec)
    const version = options.expected?.version ?? '1.0.0'
    writeJson(join(packageDir, 'package.json'), { name, version, dsh: { bundle: { patch: [] } } })
    const manifest = readManifest(dirs)
    manifest.dependencies[name] = `^${version}`
    writeJson(profileFile, manifest)
    return { application: 'restart-required', bundle: name, version }
  }
  const original = await call('install', { input: name, requestId: 'npm' })
  assert.equal(original.result.application, 'restart-required', JSON.stringify(original))
  assert.equal((await call('list')).plugins[0].updatable, true)
  await call('setEnabled', { name, enabled: false })
  const update = await call('update', { name, version: '2.0.0' })
  assert.equal(update.application, 'restart-required', JSON.stringify(update))
  assert.deepEqual(specs, [name, `${name}@2.0.0`])
  const plugin = (await call('list')).plugins[0]
  assert.equal(plugin.source.kind, 'npm')
  assert.equal(plugin.source.spec, `${name}@2.0.0`)
  assert.equal(plugin.version, '2.0.0')
  assert.equal(plugin.enabled, false)
})

test('a legacy pinned archive can update while remaining suspended, with no npm lookup', async context => {
  const { call, inspect, install, dirs, requests } = await fixture(context, {
    setup({ dirs, packageDir, profileFile }) {
      const pkg = { name, version: '1.0.0', dsh: { bundle: { patch: './plugin.yml' } } }
      const bytes = writeTgz([{ path: 'package.json', data: JSON.stringify(pkg) }, { path: 'plugin.yml', data: '[]' }])
      const digest = createHash('sha256').update(bytes).digest('hex').slice(0, 12)
      const file = join(dirs.staging, `phone-1.0.0-${digest}.tgz`)
      mkdirSync(dirs.staging, { recursive: true })
      writeFileSync(file, bytes)
      writeJson(profileFile, { dependencies: { [name]: `file:${file}` }, dsh: { profile: { bundles: [] } } })
      writeJson(join(packageDir, 'package.json'), pkg)
      writeState({ ...readState(dirs), installedFrom: { [name]: { kind: 'github', spec: `file:${file}`, input: oldSpec, repo } },
        suspended: { [name]: { reason: 'crash' } } }, dirs)
    },
  })
  const next = await inspect(newSpec)
  assert.equal(next.marketSpec, newSpec, JSON.stringify(next))
  assert.equal((await install(next, '1.0.0')).application, 'restart-required')
  assert.deepEqual(readState(dirs).suspended[name], { reason: 'crash' })
  assert.equal((await call('list')).plugins[0].status, 'suspended')
  assert.deepEqual(requests, [`https://codeload.github.com/Example/Plugins/tar.gz/${'b'.repeat(40)}`])
})

test('a skipped worker precheck fails closed and a failed recovery is reported separately', async context => {
  const { inspect, install, manager, dirs, installed } = await fixture(context)
  await install(await inspect(oldSpec))
  const previous = readState(dirs).installedFrom[name]
  const next = await inspect(newSpec)
  const originalWorker = threads.Worker
  try {
    threads.Worker = class { constructor() { throw new Error('worker unavailable') } }
    syncBuiltinESMExports()
    assert.equal((await install(next, '1.0.0')).error.code, 'precheck-failed')
    assert.equal(installed().version, '1.0.0')
    const run = manager.installBundle
    manager.installBundle = async (spec, options) => spec === previous.spec ? { application: 'failed' } : run(spec, options)
    assert.equal((await install(next, '1.0.0')).error.code, 'rollback-failed')
    assert.deepEqual(readState(dirs).installedFrom[name], previous)
  } finally {
    threads.Worker = originalWorker
    syncBuiltinESMExports()
  }
})
