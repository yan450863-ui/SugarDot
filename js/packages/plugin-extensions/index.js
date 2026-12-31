// @dsh-android/plugin-extensions — plugins, skills and MCP servers on the phone
// (ENGINE-CONTRACT §2.6, docs/PLUGINS-CONTRACT.md).
//
// dsh's own plugin manager installs, enables and removes plugins (pnpm in the profile, the
// bundled pnpm on the node launcher via profileContext.packageManager). This row adds what a
// phone needs around it and exposes it as SDK methods `android/ext/*` (patch 10):
//  - sources: npm names, npm/GitHub links, tarball/zip URLs, local files → one installable spec;
//  - three gates: the pnpmfile (native modules refused during resolution, @deepseek-ai/* made
//    peers), a binary scan after pnpm, a web-only-service precheck — then the bundle is enabled;
//  - status per plugin (Loader state, waiting services, suspension, compatibility), updates,
//    config forms (Schemastery → JSON Schema; edits through config-editor, applied live);
//  - "ask before call" per plugin / MCP server, the `extensions` tool category (androidExtensions
//    service read by deferred tools and plugin-guard), notices after a crash or safe mode;
//  - skill import and MCP helpers.
// Every operation returns plain JSON; failures are UserError objects (errors.js), never throws
// for an expected refusal.
import { createHash } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { basename, dirname, isAbsolute, join, normalize, resolve, sep } from 'node:path'
import { pathToFileURL } from 'node:url'
import semver from 'semver'
import { registerConversationExtensions } from './conversation.js'
import { DEFAULT_INDEXES, bundlesOf, installedOf, isThirdParty, settleSafeMode, registryPlanFromEnv, paths as pathsOf, preparePnpmProject, readJson, readManifest, readState, removeTree, writeState } from './boot.js'
import { packageRoot, readTar, subtree } from './archive.js'
import { parseGithub, parseNpmSpec } from './sources.js'
import { KNOWN_WEB_ONLY } from './precheck.js'
import { fromManagerResult, labelsOf, linkFailure, localizedString, localizedText, marketError, userError } from './errors.js'
import { fetchFirst, fetchLink, fetchLinkJson, fetchText, npmFileUrls, usePreferences } from './fetch-sources.js'
import { skillScripts } from './skills.js'
import { clientPlatform, clientPlatformOf, hasPlainConfig } from './rows.js'

export const name = 'android-extensions'
export const inject = ['loader', 'profileContext']

const NOTIFY = (ctx, method, params) => { try { ctx.emit('sdk-extensions/notify', method, params) } catch {} }
const log = (level, message) => process.stderr.write(`[android-extensions] ${level === 'info' ? '' : level + ': '}${message}\n`)

const FIBER = { PENDING: 0, LOADING: 1, ACTIVE: 2, FAILED: 3, DISPOSED: 4, UNLOADING: 5 }

function flatten(rows) { return rows.flatMap(row => [row, ...(row.group && Array.isArray(row.config) ? flatten(row.config) : [])]) }

/**
 * dsh's projector describes config *files*: every value may also be a `!!js` loader expression
 * and Schemastery types are nullable. A form edits plain values: drop the expression branch,
 * collapse single-branch anyOf, and make `[t, "null"]` types plain `t`.
 */
export function formSchema(node) {
  if (Array.isArray(node)) return node.map(formSchema)
  if (node === null || typeof node !== 'object') return node
  let out = {}
  for (const [k, v] of Object.entries(node)) out[k] = (k === 'default' || k === 'const' || k === 'enum' || k === 'examples') ? v : formSchema(v)
  if (Array.isArray(out.anyOf)) {
    const branches = out.anyOf.filter(b => !(b && b.$ref === '#/$defs/loaderExpression') && !(b && b.type === 'null' && Object.keys(b).length === 1))
      .flatMap(b => b && Array.isArray(b.anyOf) && Object.keys(b).length === 1 ? b.anyOf : [b])
    // A union of constants is a choice list.
    if (branches.length > 1 && branches.every(b => b && Object.hasOwn(b, 'const'))) {
      delete out.anyOf
      return { ...out, enum: branches.map(b => b.const) }
    }
    delete out.anyOf
    if (branches.length === 1) out = { ...branches[0], ...out }
    else if (branches.length > 1) out.anyOf = branches
  }
  if (Array.isArray(out.type)) {
    const types = out.type.filter(t => t !== 'null')
    out.type = types.length === 1 ? types[0] : types
  }
  return out
}

/** Readable names of the built-in rows plugins most often change ("会修改：…"). */
const ROW_LABELS = {
  web: ['联网搜索', 'web search'], 'tool-web': ['联网搜索工具', 'web tools'],
  'system-prompt': ['系统提示词', 'system prompt'], 'llm-deepseek': ['DeepSeek 模型', 'DeepSeek models'], 'llm-service-lite': ['第三方模型', 'third-party models'],
  approval: ['审批策略', 'approval policy'], permission: ['权限预设', 'permission presets'], 'sandbox-policy': ['沙箱策略', 'sandbox policy'],
  'compaction-basic': ['上下文压缩', 'context compaction'], skill: ['技能', 'skills'], 'skill-filesystem': ['技能目录', 'skill folders'],
  'agent-loop': ['智能体循环', 'agent loop'], tools: ['工具', 'tools'], subagent: ['子代理', 'subagents'],
}
export const rowLabel = id => (ROW_LABELS[id]?.[/^zh\b/i.test(process.env.DSH_ANDROID_LOCALE ?? '') ? 0 : 1]) ?? id

async function readPatchEntries(text) {
  const { load, Type, DEFAULT_SCHEMA } = (await import('js-yaml')).default ?? await import('js-yaml')
  const js = new Type('tag:yaml.org,2002:js', { kind: 'scalar', construct: value => value })
  const entries = load(String(text), { schema: DEFAULT_SCHEMA.extend([js]) })
  if (!Array.isArray(entries) || entries.some(entry => !entry || typeof entry !== 'object' || Array.isArray(entry) ||
      (entry.insert === undefined ? typeof entry.id !== 'string' || !entry.id : !Array.isArray(entry.insert)))) throw new Error('插件补丁格式无效')
  return entries
}

function overrideIds(entries) {
  const inserted = new Set(flatten(entries.flatMap(entry => entry.insert ?? [])).map(row => row.id))
  return [...new Set(entries.filter(entry => entry.insert === undefined && typeof entry.id === 'string' && !inserted.has(entry.id)).map(entry => entry.id))]
}

export async function overridesOfPatch(text) {
  try { return overrideIds(await readPatchEntries(text)) } catch { return [] }
}

/** `{description}` from the first usable LocalizedText candidate, else `{}`. */
const descriptionOf = (...candidates) => { const d = candidates.map(localizedText).find(t => t !== undefined); return d === undefined ? {} : { description: d } }

/** First line of an error for one-line status. */
const firstLine = e => String(e?.message ?? e ?? '').split('\n')[0].slice(0, 300)

const indexRefusal = () => userError('index-invalid', { reason: '仅支持 DSH 市场' })

export async function fetchIndexResponse(url, init) {
  if (!DEFAULT_INDEXES.includes(url)) throw new Error(indexRefusal().message)
  return (await fetchFirst([url], { init: { ...init, redirect: 'error' }, headerTimeoutMs: 6000, timeoutMs: 25000 })).response
}

const refusal = (code, reason) => userError(code, { reason }, { message: reason })
const identityError = () => refusal('unexpected-package', '插件包名、版本或来源与确认内容不一致，请重新检查。')
const previewError = () => refusal('inspection-required', '安装包已变化或预览已失效，请重新预览后再安装。')
const archiveError = () => refusal('rollback-unavailable', '旧版安装包缺失或校验失败，无法恢复原版本，已停止更新。')
const sha256 = bytes => createHash('sha256').update(bytes).digest('hex')
const validName = name => typeof name === 'string' && name.length <= 214 && parseNpmSpec(name)?.name === name
const exactVersion = version => typeof version === 'string' && /^\d/.test(version) && version.trim() === version && semver.valid(version) !== null
const matchesPackage = (manifest, expected) => manifest?.name === expected.name && manifest.version === expected.version

function npmPackage(spec) {
  const parsed = typeof spec === 'string' && parseNpmSpec(spec)
  return parsed && (!parsed.version || semver.validRange(parsed.version) || /^[\w.-]+$/.test(parsed.version)) ? parsed : undefined
}

function npmSource(name, record, dependency) {
  return record?.kind === 'npm' && npmPackage(record.spec)?.name === name &&
    typeof dependency === 'string' && dependency.trim() !== '' && semver.validRange(dependency) !== null
}

function pinnedGithub(input) {
  const parsed = typeof input === 'string' && parseGithub(input)
  if (!parsed?.pinned) return undefined
  const repo = `${parsed.owner}/${parsed.repo}`.toLowerCase()
  return { repo, directory: parsed.dir, commit: parsed.ref }
}

function matchesRepository(manifest, pin) {
  const repository = manifest.repository
  if (repository == null) return true
  const url = typeof repository === 'string' ? repository : repository.url
  if (typeof url !== 'string') return false
  const slug = url.replace(/^(?:(?:git\+)?(?:https?|git|ssh):\/\/(?:git@)?github\.com\/|git@github\.com:|github:)/i, '').replace(/\/$/, '')
  if (repository.directory != null && typeof repository.directory !== 'string') return false
  const directory = repository.directory?.replace(/^\.\/?$/, '').replace(/^\.\//, '').replace(/\/$/, '')
  return slug.replace(/\.git$/i, '').toLowerCase() === pin.repo && (directory == null || directory === pin.directory)
}

function readBundleArchive(bytes) {
  const entries = readTar(bytes)
  const root = packageRoot(entries)
  if (root === undefined) throw new Error('Missing package.json')
  const files = subtree(entries, root)
  const byPath = new Map()
  for (const file of files) {
    if (byPath.has(file.path) || file.path.split('/').some(segment => !segment || segment === '.')) throw new Error('Ambiguous package path')
    byPath.set(file.path, file)
  }
  const manifest = JSON.parse(byPath.get('package.json').data.toString('utf8'))
  if (!validName(manifest?.name)) throw new Error('Invalid package name')
  return { files: byPath, manifest }
}

function fileDependency(profileDir, dependency, spec) {
  if (typeof dependency !== 'string' || !dependency.startsWith('file:') || typeof spec !== 'string' || !spec.startsWith('file:')) return false
  const path = dependency.slice(5).replace(/^~(?=$|[\\/])/, () => homedir())
  return isAbsolute(spec.slice(5)) && resolve(profileDir, path) === resolve(spec.slice(5))
}

function saveArchive(directory, bytes, digest) {
  mkdirSync(directory, { recursive: true })
  const file = join(directory, `${digest}.tgz`)
  try { writeFileSync(file, bytes, { flag: 'wx', mode: 0o600 }) } catch (error) {
    if (error.code !== 'EEXIST' || sha256(readFileSync(file)) !== digest) throw error
  }
  return `file:${file}`
}

export function apply(ctx) {
  const p = pathsOf()
  const profile = ctx.profileContext
  const appBoot = import('@deepseek-ai/dsh-app-boot')
  // dsh's plugin manager and market are mounted on first use, as children of this row: they cost
  // ~110 ms of module loading, which no boot should pay before the user opens Extensions.
  const registryConfig = registryPlanFromEnv(process.env)
  let managerReady
  const pm = () => managerReady ??= (async () => {
    const existing = ctx.get('pluginManager')
    if (existing !== undefined) return existing
    const mod = await import('@deepseek-ai/dsh-plugin-manager')
    await ctx.plugin(mod.default ?? mod.PluginManager, { ...registryConfig, idleTimeoutMs: 180000 })
    return ctx.get('pluginManager')
  })().catch(error => { managerReady = undefined; throw error })
  let marketReady
  const market = () => marketReady ??= (async () => {
    await pm()
    const mod = await import('@deepseek-ai/dsh-plugin-market')
    const PluginMarket = mod.default ?? mod.PluginMarket
    PluginMarket.fetchResponse = fetchIndexResponse
    await ctx.plugin(PluginMarket, { indexes: [...DEFAULT_INDEXES], fetchTimeoutMs: 30000 })
    return ctx.get('pluginMarket')
  })().catch(error => { marketReady = undefined; throw error })
  const dshVersion = () => { try { return JSON.parse(readFileSync(join(profile.installAnchor), 'utf8')).version } catch { return '' } }
  let state = readState(p)
  const save = () => writeState(state, p)
  /** Safe mode ends with the last plugin it paused (resumed, re-enabled, removed); see boot.js. */
  const settle = () => { if (settleSafeMode(state, installedOf(readManifest(p)))) save() }
  // The mirror that answered last (GitHub files, npm package files), kept across restarts.
  usePreferences(state.sourcePreferences, prefs => { state.sourcePreferences = prefs; try { save() } catch {} })
  const cancels = new Map()
  const inspected = new Map()
  let chain = Promise.resolve()
  /** One extension operation at a time (pnpm and the profile files are shared). */
  const exclusive = fn => { const next = chain.then(fn, fn); chain = next.catch(() => {}); return next }
  const changed = () => NOTIFY(ctx, 'android.ext.changed', {})
  let restartPending = false

  // ── ownership: which tools come from third-party bundles / MCP servers ─────
  /** rowId → third-party bundle name, for the bundles selected at boot. */
  let rowOwners = new Map()
  /** Ids of the rows a profile-installed bundle's patch inserts (selected or not). */
  const bundleRowIds = async bundle => {
    const boot = await appBoot
    try {
      const dir = join(p.profile, 'node_modules', bundle)
      const manifest = boot.readProfileManifest('dsh', dir)
      if (manifest.dsh?.bundle === undefined) return []
      const patches = boot.bundlePatchPaths(dir, manifest.dsh.bundle).flatMap(f => boot.loadOverlayPatches('dsh', f))
      return flatten(boot.composeEntries([patches.filter(x => x.insert !== undefined)])).map(row => row.id).filter(id => typeof id === 'string')
    } catch { return [] }
  }
  const computeRowOwners = async () => {
    const owners = new Map()
    for (const bundle of bundlesOf(readManifest(p)).filter(isThirdParty)) for (const id of await bundleRowIds(bundle)) owners.set(id, bundle)
    rowOwners = owners
  }
  const ownerRow = toolName => { try { return ctx.get('tools')?.ownerOf?.(toolName) } catch { return undefined } }
  const mcpServerOf = toolName => /^mcp__([A-Za-z0-9_-]+?)__/.exec(toolName)?.[1]
  const bundleOfTool = toolName => { const o = ownerRow(toolName); return o?.rowId === undefined ? undefined : rowOwners.get(o.rowId) }
  const extensionsApi = {
    /** Whether [toolName] is a third-party plugin's or an MCP server's tool (mode category `extensions`). */
    isExtensionTool: toolName => toolName.startsWith('mcp__') || bundleOfTool(toolName) !== undefined,
    /** Whether the user asked to approve every call of [toolName]'s plugin / server. */
    askBeforeCall: toolName => {
      const server = mcpServerOf(toolName)
      if (server !== undefined) return state.askBeforeCall.includes(`mcp:${server}`)
      const bundle = bundleOfTool(toolName)
      return bundle !== undefined && state.askBeforeCall.includes(bundle)
    },
    bundleOfTool,
  }
  ctx.provide('androidExtensions', extensionsApi)

  // ── per-entry Loader state ─────────────────────────────────────────────────
  const entries = () => { try { return [...ctx.loader.entries()] } catch { return [] } }
  const entryByRow = rowId => entries().find(e => e.options?.id === rowId)
  async function rowState(entry) {
    if (entry === undefined) return { phase: 'missing' }
    try { if (entry.disabled) return { phase: 'disabled' } } catch (error) { return { phase: 'failed', error: firstLine(error) } }
    const fiber = entry.fiber
    if (fiber === undefined || fiber.state === FIBER.DISPOSED) {
      let error = 'failed to import'
      try { await entry.parent.tree.import(entry.options.name) } catch (e) { error = firstLine(e) }
      return { phase: 'failed', error }
    }
    if (fiber.state === FIBER.ACTIVE) return { phase: 'active' }
    if (fiber.state === FIBER.FAILED) {
      let error = 'failed'
      try { await Promise.race([fiber.await(), new Promise(r => setTimeout(r, 50))]) } catch (e) { error = firstLine(e) }
      return { phase: 'failed', error }
    }
    if (fiber.state === FIBER.PENDING) return { phase: 'waiting', waitingFor: Object.keys(fiber.inject ?? {}).filter(s => fiber.ctx.get(s) === undefined) }
    return { phase: fiber.state === FIBER.LOADING ? 'loading' : 'unloading' }
  }
  // `dsh.client.platform` of a row's package, found the way the engine resolves it (as declaredRows does for meta).
  const clientOfRow = (row, entry, bundleDir) => {
    const packages = ctx.get('pluginPackages')
    let base
    try { base = entry?.parent?.tree?.ctx?.baseUrl } catch {}
    base ??= bundleDir === undefined ? undefined : pathToFileURL(join(bundleDir, 'package.json')).href
    if (typeof packages?.packageOf === 'function' && base !== undefined) {
      try { return clientPlatform(packages.packageOf(row.moduleName, base)?.manifest) } catch {}
    }
    return clientPlatformOf(row.moduleName, p.profile, bundleDir)
  }
  const entryIdOf = async entry => { try { return (await import('@deepseek-ai/dsh-host-plugin-inventory')).pluginEntryId(entry.id) } catch { return entry?.id } }

  const toolsByBundle = () => {
    const out = new Map()
    let names = []
    try { names = ctx.get('tools')?.schemas?.().map(s => s.name) ?? [] } catch {}
    for (const n of names) {
      const b = bundleOfTool(n)
      if (b !== undefined) out.set(b, [...out.get(b) ?? [], n])
    }
    return out
  }

  // ── list ───────────────────────────────────────────────────────────────────
  async function list() {
    const manager = await pm()
    settle()
    const manifest = readManifest(p) ?? {}
    const selected = bundlesOf(manifest)
    const deps = Object.keys(manifest.dependencies ?? {})
    const started = profile.startedBundles ?? []
    let bundles = []
    try { bundles = manager === undefined ? [] : await manager.listBundles() } catch (error) { log('warn', `listBundles failed: ${error?.message ?? error}`) }
    const byName = new Map(bundles.map(b => [b.name, b]))
    const names = [...new Set([...deps, ...selected.filter(isThirdParty), ...Object.keys(state.suspended)])].filter(isThirdParty)
    const tools = toolsByBundle()
    const commands = new Map()
    try {
      const reg = ctx.get('commands')
      for (const c of reg?.list?.(undefined) ?? []) {
        const b = rowOwners.get(reg.ownerOf?.(c.name)?.rowId)
        if (b !== undefined) commands.set(b, [...commands.get(b) ?? [], c.name])
      }
    } catch {}
    const skills = new Map()
    try {
      const { bundlesOwning } = await import('./boot.js')
      const nmDir = join(p.profile, 'node_modules')
      const thirdParty = selected.filter(isThirdParty)
      for (const sk of await ctx.get('skills')?.list({}) ?? []) {
        const m = typeof sk.path === 'string' ? new RegExp(`^${nmDir.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}/((?:@[^/]+/)?[^/]+)/`).exec(sk.path) : null
        if (m === null) continue
        const owners = thirdParty.includes(m[1]) ? [m[1]] : bundlesOwning(m[1], thirdParty, nmDir)
        if (owners.length === 1) skills.set(owners[0], [...skills.get(owners[0]) ?? [], sk.name])
      }
    } catch {}
    const plugins = []
    for (const nm of names) {
      const b = byName.get(nm) ?? { name: nm, rows: [], overrides: [] }
      const enabled = selected.includes(nm)
      const rows = []
      let bundleDir
      try { bundleDir = realpathSync(join(p.profile, 'node_modules', nm)) } catch {}
      for (const row of b.rows ?? []) {
        const entry = entryByRow(row.rowId)
        const st = enabled && started.includes(nm) ? await rowState(entry) : { phase: 'inactive' }
        const client = clientOfRow(row, entry, bundleDir)
        // A row without a Schemastery Config (dsh-engramory) still has its patch config: edited as a form inferred from it.
        const schema = entry?.fiber?.runtime?.Config !== undefined
        rows.push({ id: row.rowId, module: row.moduleName, ...(entry ? { entryId: await entryIdOf(entry) } : row.entryId ? { entryId: row.entryId } : {}), ...st,
          configurable: schema || (entry !== undefined && hasPlainConfig(entry.options?.config)), ...client !== undefined ? { client } : {} })
      }
      const suspended = state.suspended[nm]
      const from = state.installedFrom[nm]
      const updatable = npmSource(nm, from, manifest.dependencies?.[nm])
      let status
      let statusDetail
      if (b.error?.code === 'incompatible-version') {
        status = 'incompatible'
        statusDetail = fromManagerResult({ error: b.error }, { name: nm, dsh: dshVersion() })
      } else if (b.error !== undefined && b.error.code !== 'not-bundle' && enabled) {
        status = 'failed'
        statusDetail = userError('activation-failed', { name: nm, error: b.error.diagnostic ?? b.error.code })
      } else if (!enabled && suspended) {
        status = 'suspended'
        statusDetail = userError(suspended.reason === 'crash' ? 'crash-suspended' : 'safe-mode', { name: nm, count: Object.values(state.suspended).filter(x => x?.reason === 'safe-mode').length, why: state.safeMode.reason ?? 'boot-failures' })
      } else if (!enabled) status = 'disabled'
      else if (!started.includes(nm)) status = 'restart-pending'
      else if (rows.some(r => r.phase === 'failed')) {
        status = 'failed'
        statusDetail = userError('activation-failed', { name: nm, error: rows.find(r => r.phase === 'failed').error })
      } else if (rows.some(r => r.phase === 'waiting')) {
        status = 'waiting'
        const services = [...new Set(rows.flatMap(r => r.waitingFor ?? []))]
        statusDetail = userError('waiting-service', { name: nm, services: services.join(', '), labels: labelsOf(services) })
      } else status = 'active'
      const meta = b.meta ?? {}
      const pkgDir = join(p.profile, 'node_modules', nm)
      let pkg = {}
      try { pkg = JSON.parse(readFileSync(join(pkgDir, 'package.json'), 'utf8')) } catch {}
      plugins.push({
        name: nm,
        // Manifest text may be a string or a locale map ({en, "zh-CN"}): normalized to LocalizedText here, once.
        title: [meta.title, meta.displayName, pkg.displayName].map(localizedText).find(t => t !== undefined) ?? nm,
        ...descriptionOf(meta.description, b.description, pkg.description),
        ...(b.version ?? pkg.version) ? { version: b.version ?? pkg.version } : {},
        source: { kind: from?.kind ?? (b.source && /^(file:|link:)/.test(b.source) ? 'file' : /^https?:/.test(b.source ?? '') ? 'tarball' : 'unknown'), spec: from?.spec ?? b.source ?? nm, ...from?.input ? { input: from.input } : {}, ...from?.registry ? { registry: from.registry } : {}, ...from?.repo ? { repo: from.repo } : {} },
        ...pkg.license ? { license: typeof pkg.license === 'string' ? pkg.license : pkg.license.type } : {},
        ...pkg.homepage ? { homepage: pkg.homepage } : {},
        ...pkg.author ? { publisher: typeof pkg.author === 'string' ? pkg.author : pkg.author.name } : {},
        enabled,
        status,
        ...state.pendingRemoval.includes(nm) ? { pendingRemoval: true } : {},
        ...statusDetail ? { statusDetail } : {},
        rows,
        tools: tools.get(nm) ?? [],
        skills: skills.get(nm) ?? [],
        commands: commands.get(nm) ?? [],
        overrides: (b.overrides ?? []).map(id => ({ rowId: id, label: rowLabel(id) })),
        skippedOptional: state.skippedOptional?.[nm] ?? [],
        updatable,
        ...updatable && state.updates.latest[nm] && b.version && state.updates.latest[nm].version !== b.version ? { update: state.updates.latest[nm] } : {},
        askBeforeCall: state.askBeforeCall.includes(nm),
        ...suspended ? { suspended } : {},
      })
    }
    const boot = await appBoot
    return {
      plugins,
      safeMode: state.safeMode.active === true,
      ...state.safeMode.active === true ? { safeModeReason: state.safeMode.reason ?? 'boot-failures' } : {},
      restartPending: restartPending || JSON.stringify(selected) !== JSON.stringify(started),
      dshVersion: dshVersion() || boot.getDshRuntimeVersion?.() || '',
      registries: plan(),
      notices: state.notices ?? [],
    }
  }

  // Registries without asking pnpm (`pnpm config get registry` is a process spawn).
  const plan = () => [...new Set([registryConfig.registry, ...registryConfig.fallbackRegistries])]

  const changeView = (result, extra = {}) => {
    const application = result?.application ?? 'failed'
    const restartRequired = application === 'restart-required'
    if (restartRequired) restartPending = true
    return { application, restartRequired, ...result?.version ? { version: result.version } : {}, ...result?.warnings?.length ? { warnings: result.warnings } : {}, ...extra }
  }
  const failed = (error, extra = {}) => ({ application: 'failed', restartRequired: false, error, ...extra })

  // ── install pipeline ───────────────────────────────────────────────────────
  function readReport() {
    const out = { skipped: [], peers: [] }
    try {
      for (const line of readFileSync(p.pnpmReport, 'utf8').split('\n')) {
        if (!line) continue
        const e = JSON.parse(line)
        if (e.kind === 'skipped-optional') out.skipped.push(...e.dependencies)
        if (e.kind === 'peer') out.peers.push(e.dependency)
      }
    } catch {}
    return { skipped: [...new Set(out.skipped)], peers: [...new Set(out.peers)] }
  }

  const installedPackage = name => readJson(join(p.profile, 'node_modules', name, 'package.json'))
  const selected = name => bundlesOf(readManifest(p)).includes(name)
  const archiveDir = join(p.android, 'extension-archives')
  const hasPackage = (manifest, name) => installedOf(manifest).includes(name) || Object.hasOwn(manifest?.devDependencies ?? {}, name) ||
    Object.hasOwn(manifest?.optionalDependencies ?? {}, name) || Object.hasOwn(state.installedFrom, name) || Object.hasOwn(state.suspended, name)

  function releaseArchive(spec) {
    if (typeof spec !== 'string' || !spec.startsWith('file:')) return
    const file = spec.slice(5)
    if (dirname(file) !== archiveDir || !/^[0-9a-f]{64}\.tgz$/.test(basename(file))) return
    const manifest = readManifest(p)
    if (!manifest || Object.values(state.installedFrom).some(record => record?.spec === spec)) return
    for (const dependencies of [manifest.dependencies, manifest.optionalDependencies, manifest.devDependencies]) {
      if (Object.values(dependencies ?? {}).some(value => fileDependency(p.profile, value, spec))) return
    }
    try { rmSync(file, { force: true }) } catch {}
  }

  function previousArchive(manifest, expected, version, pin) {
    const { name } = expected
    const record = state.installedFrom[name]
    const original = record?.kind === 'github' && pinnedGithub(record.input)
    if (pin && (!original || original.repo !== pin.repo || original.directory !== pin.directory ||
        (record.repo && !matchesRepository({ repository: record.repo }, original)))) {
      return { error: refusal('source-mismatch', '无法确认插件来自同一 GitHub 仓库和目录，已停止更新。') }
    }
    const current = installedPackage(name)
    if (!pin && record?.kind !== 'file') return { error: identityError() }
    if (!exactVersion(version) || !matchesPackage(current, { name, version }) ||
        (pin && (!matchesRepository(current, original) || original.commit === pin.commit)) || !semver.gt(expected.version, version)) {
      return { error: refusal('version-mismatch', '当前版本已变化，或新提交没有更高版本，请重新检查更新。') }
    }
    if (!fileDependency(p.profile, manifest.dependencies?.[name], record.spec)) return { error: archiveError() }
    try {
      const bytes = readFileSync(record.spec.slice(5))
      const digest = sha256(bytes)
      const validDigest = record.sha256 ? record.sha256 === digest : record.spec.endsWith(`-${digest.slice(0, 12)}.tgz`)
      if (!validDigest) return { error: archiveError() }
      const old = readBundleArchive(bytes).manifest
      if (!matchesPackage(old, { name, version }) || !old.dsh?.bundle || (pin && !matchesRepository(old, original))) return { error: archiveError() }
      return { previous: { spec: record.spec, version, input: record.input, sha256: digest, enabled: bundlesOf(manifest).includes(name) } }
    } catch { return { error: archiveError() } }
  }

  function checkTarget(expected, pin, previousVersion, local = false) {
    const { name } = expected
    const manifest = readManifest(p)
    const engine = readJson(profile.installAnchor)
    if (!manifest || !engine) return { error: userError('installer-broken') }
    if (!isThirdParty(name) || Object.hasOwn(engine.dependencies ?? {}, name)) return { error: userError('management-required', { name }) }
    if (state.pendingRemoval.includes(name)) return { error: refusal('pending-removal', '插件正在等待移除，请重启后再安装。') }
    if (previousVersion != null && (pin || local)) return previousArchive(manifest, expected, previousVersion, pin)
    if (hasPackage(manifest, name)) return { error: userError('already-installed', { name }) }
    return {}
  }

  async function inspectPinned(source, archive, digest, pin, out) {
    const { files, manifest } = archive
    const { name, version } = manifest
    if (!source.spec.endsWith(`-${digest.slice(0, 12)}.tgz`) || name !== source.display || !exactVersion(version) || !matchesRepository(manifest, pin)) {
      return { ...out, error: identityError() }
    }
    if (!manifest.dsh?.bundle || typeof manifest.dsh.bundle !== 'object') return { ...out, bundle: false, error: userError('not-bundle', { name }) }
    const current = hasPackage(readManifest(p), name) ? installedPackage(name)?.version : undefined
    const target = checkTarget({ name, version }, pin, current)
    if (target.error) return { ...out, error: target.error }
    const boot = await appBoot
    const issue = boot.evaluatePluginCompatibility(manifest)
    if (issue !== undefined) {
      const error = fromManagerResult({ error: { code: 'incompatible-version', incompatible: [issue] } }, { name, dsh: dshVersion() })
      return { ...out, compatible: false, incompatible: [issue], error }
    }
    const entries = []
    for (const path of boot.bundlePatchFiles(manifest.dsh.bundle)) {
      const relative = path.replace(/^\.\//, '')
      const patch = files.get(relative)
      if (!patch) throw new Error('插件补丁缺失')
      entries.push(...await readPatchEntries(patch.data.toString('utf8')))
    }
    const overrides = overrideIds(entries).map(id => ({ rowId: id, label: rowLabel(id) }))
    inspected.set(source.input, { ...source, sha256: digest, previousInput: target.previous?.input })
    if (inspected.size > 64) inspected.delete(inspected.keys().next().value)
    return { ...out, bundle: true, compatible: true, overrides, marketSpec: source.input }
  }

  async function planInstall(params, signal) {
    const { input, marketSpec, expectedName, expectedVersion, previousVersion } = params
    let source
    if (marketSpec != null) {
      if (!pinnedGithub(marketSpec) || !validName(expectedName) || !exactVersion(expectedVersion)) return { error: identityError() }
      source = inspected.get(marketSpec)
      if (!source || input !== source.spec) return { error: previewError() }
    } else {
      const resolved = await resolveInput(input)
      if (resolved.error) return resolved
      source = resolved.source
      if (previousVersion != null && (source.kind !== 'file' || !validName(expectedName) || !exactVersion(expectedVersion))) return { error: identityError() }
    }
    const pin = source.kind === 'github' && pinnedGithub(source.input)
    let expected
    let bytes
    if (source.kind === 'npm') {
      const parsed = npmPackage(source.spec)
      if (!parsed) return { error: identityError() }
      expected = { name: parsed.name, version: exactVersion(parsed.version) ? parsed.version : expectedVersion }
    } else {
      if (source.kind === 'tarball') {
        try { bytes = (await fetchLink(source.spec, { urls: [source.spec], signal })).bytes } catch (error) {
          return { error: userError(...linkFailure(error, source.spec)) }
        }
      } else {
        try { bytes = readFileSync(source.spec.slice(5)) } catch { return { error: marketSpec ? previewError() : userError('bad-archive') } }
      }
      const digest = sha256(bytes)
      if (marketSpec && digest !== source.sha256) return { error: previewError() }
      let pkg
      try { pkg = readBundleArchive(bytes).manifest } catch { return { error: userError('bad-archive') } }
      if (!pkg.dsh?.bundle) return { error: userError('not-bundle', { name: pkg.name }) }
      if (pin && (!exactVersion(pkg.version) || !matchesRepository(pkg, pin))) return { error: identityError() }
      expected = { name: pkg.name, version: pkg.version }
      source = { ...source, sha256: digest }
    }
    const { name, version } = expected
    if (!validName(name) || (expectedName != null && name !== expectedName) ||
        (expectedVersion != null && (!exactVersion(expectedVersion) || version !== expectedVersion))) return { error: identityError() }
    const { previous, error } = checkTarget(expected, pin, previousVersion, source.kind === 'file')
    if (error) return { error }
    if (marketSpec && source.previousInput !== previous?.input) return { error: previewError() }
    if (bytes) {
      source = { ...source, spec: saveArchive(pin || source.kind === 'file' ? archiveDir : p.staging, bytes, source.sha256) }
    }
    return { source, previous, expected }
  }

  async function restoreInstallation(manager, name, previous) {
    const dependency = readManifest(p)?.dependencies?.[name]
    if (!previous) {
      if (dependency !== undefined || selected(name)) {
        const removal = await manager.removeBundle(name)
        if (removal.application === 'failed' || readManifest(p)?.dependencies?.[name] !== undefined || selected(name)) throw new Error('无法移除未完成的安装')
      }
      return
    }
    const expected = { name, version: previous.version }
    const restored = () => matchesPackage(installedPackage(name), expected) &&
      (!previous.sha256 || fileDependency(p.profile, readManifest(p)?.dependencies?.[name], previous.spec))
    if (!restored()) {
      if (previous.sha256 && sha256(readFileSync(previous.spec.slice(5))) !== previous.sha256) throw new Error('旧版安装包校验失败')
      const result = await manager.installBundle(previous.spec, { enabled: false, saveExact: true, expected })
      if (result.application === 'failed' || !restored()) throw new Error('旧版安装包恢复失败')
    }
    if (selected(name) !== previous.enabled) await manager.setBundleEnabled(name, previous.enabled)
    if (selected(name) !== previous.enabled) throw new Error('原启停状态恢复失败')
  }

  async function installSpec(options) {
    const { previous, expected, source } = options
    let result
    try {
      const manager = await pm()
      if (manager === undefined) return failed(userError('installer-broken'))
      try { result = await applyInstall(manager, options) } catch (error) {
        result = failed(userError('unknown', { reason: firstLine(error) }))
      }
      if (result.application === 'failed' || result.application === 'cancelled') {
        try { await restoreInstallation(manager, expected.name, previous) } catch (error) {
          return failed(refusal('rollback-failed', `未能恢复安装前的状态，请检查插件。${firstLine(error)}`))
        }
      } else if (previous?.sha256) releaseArchive(previous.spec)
      return result
    } finally {
      if (source.sha256 && result?.application !== 'restart-required') releaseArchive(source.spec)
      removeTree(p.store)
    }
  }

  async function applyInstall(manager, { requestId, force, previous, expected, source, signal }) {
    const { spec } = source
    const enable = previous?.enabled ?? true
    const pinned = source.kind === 'github' && pinnedGithub(source.input)
    const { installedPackages, changedPackages, scanInstall } = await import('./scan.js')
    const nm = join(p.profile, 'node_modules')
    const progress = (phase, extra = {}) => NOTIFY(ctx, 'android.ext.progress', { requestId, phase, ...extra })
    preparePnpmProject(p.profile, p)
    const before = installedPackages(nm)
    try { writeFileSync(p.pnpmReport, '') } catch {}
    const off = ctx.on('plugin-manager/install-state', event => {
      if (event?.requestId !== requestId) return
      if (event.phase === 'installing') progress('installing', { ...event.attempt })
    })
    let result
    try {
      if (signal?.aborted) return { application: 'cancelled', restartRequired: false }
      progress('installing')
      const options = { enabled: false, ...requestId ? { requestId } : {}, ...expected.version ? { expected } : {} }
      result = await manager.installBundle(spec, options)
      if (result.application === 'failed' && result.error?.code === 'incompatible-version' && force === true && !pinned && !signal?.aborted) {
        for (const inc of result.error.incompatible ?? []) await manager.setVersionExemption(`${inc.name}@${inc.version}`, inc.runtimeVersion ?? dshVersion(), true, true)
        result = await manager.installBundle(spec, options)
      }
    } finally { off?.() }
    if (signal?.aborted || result.application === 'cancelled') return { application: 'cancelled', restartRequired: false }
    if (result.application !== 'restart-required' && result.application !== 'applied') return failed(fromManagerResult(result, { name: source?.display ?? spec, dsh: dshVersion() }))
    const bundle = result.bundle
    const actual = installedPackage(expected.name)
    if (bundle !== expected.name || actual?.name !== bundle || !actual?.dsh?.bundle || (expected.version && !matchesPackage(actual, expected)) ||
        (result.version && result.version !== actual.version) || (source.sha256 && !fileDependency(p.profile, readManifest(p)?.dependencies?.[bundle], spec))) {
      return failed(identityError())
    }
    const report = readReport()
    progress('checking')
    // gate 2: binaries no manifest announced
    const hit = scanInstall(nm, changedPackages(before, installedPackages(nm)), [bundle])
    if (hit !== undefined) return failed(userError(hit.code, { name: bundle, pkg: hit.pkg, file: hit.file }))
    // gate 3: services only the web app has
    try {
      const boot = await appBoot
      const { precheckBundle } = await import('./precheck.js')
      const dir = boot.resolveBundleDir('dsh', bundle, profile.installAnchor, profile.dir)
      const rows = manager.bundleRows(bundle).filter(r => typeof r.name === 'string' && !r.group)
      const from = pathToFileURL(join(dir, 'package.json')).href
      const check = await precheckBundle(rows.map(r => ({ rowId: r.id, specifier: r.name, from })), pathToFileURL(profile.installAnchor).href)
      if (pinned && (check.skipped !== undefined || check.rows?.length !== rows.length || check.rows.some(row => row.error))) {
        return failed(refusal('precheck-failed', '未能完成插件服务预检，已停止安装。'))
      }
      if (check.skipped) log('warn', `service precheck skipped for ${bundle}: ${check.skipped}`)
      else if (check.unavailable.length > 0) {
        if (!previous) {
          state.webOnly[bundle] = { services: check.unavailable }
          save()
        }
        return failed(userError('needs-web-services', { name: bundle, services: check.unavailable, labels: labelsOf(check.unavailable) }))
      }
    } catch (error) {
      if (pinned) return failed(refusal('precheck-failed', `插件服务预检失败。${firstLine(error)}`))
      log('warn', `service precheck failed for ${bundle}: ${error?.message ?? error}`)
    }
    if (signal?.aborted) return { application: 'cancelled', restartRequired: false }
    progress('applying')
    if (selected(bundle) !== enable) {
      const enabled = await manager.setBundleEnabled(bundle, enable)
      if (enabled.application === 'failed') return failed(fromManagerResult(enabled, { name: bundle, dsh: dshVersion() }))
      if (selected(bundle) !== enable) return failed(refusal('activation-failed', '未能保存插件的启停状态。'))
    }
    if (signal?.aborted) return { application: 'cancelled', restartRequired: false }
    const record = { kind: source.kind, input: source.input, spec, registry: result.registries?.at(-1), repo: source.repo, sha256: source.sha256, at: Date.now() }
    const activated = (state.activated ?? []).filter(name => name !== bundle)
    if (enable) activated.push(bundle)
    const next = { ...state, activated, installedFrom: { ...state.installedFrom, [bundle]: record }, skippedOptional: { ...state.skippedOptional, [bundle]: report.skipped } }
    writeState(next, p)
    state = next
    changed()
    return { application: 'restart-required', restartRequired: true, name: bundle, ...actual.version ? { version: actual.version } : {}, ...report.skipped.length ? { skippedOptional: report.skipped } : {}, ...report.peers.length ? { sharedWithEngine: report.peers } : {} }
  }

  async function resolveInput(input) {
    const { resolveSource, SourceError } = await import('./sources.js')
    try {
      if (input.startsWith('file:') && isAbsolute(input.slice(5)) && /\.(tgz|tar\.gz|tar)$/i.test(input) && statSync(input.slice(5), { throwIfNoEntry: false })?.isFile()) {
        return { source: { input, spec: input, kind: 'file', display: basename(input.slice(5)), updatable: false } }
      }
      return { source: { ...await resolveSource(input, { registry: plan()[0], staging: p.staging }), input: String(input) } }
    } catch (error) {
      if (error instanceof SourceError) return { error: userError(error.code, { input: String(input).slice(0, 200), ...error.params }) }
      return { error: userError('unknown', { reason: firstLine(error) }) }
    }
  }

  // ── profile patch cleanup after removal ────────────────────────────────────
  async function dropPatchRows(ids) {
    if (ids.length === 0) return
    const file = join(p.profile, 'cordis.patch.yml')
    let text
    try { text = readFileSync(file, 'utf8') } catch { return }
    const { parseDocument, isMap, isSeq } = await import('yaml')
    const doc = parseDocument(text, { customTags: [{ tag: 'tag:yaml.org,2002:js', resolve: v => v }] })
    if (!isSeq(doc.contents)) return
    const before = doc.contents.items.length
    doc.contents.items = doc.contents.items.filter(item => !(isMap(item) && !item.has('insert') && ids.includes(item.get('id'))))
    if (doc.contents.items.length !== before) writeFileSync(file, String(doc))
  }

  async function removeNow(bundle) {
    const manager = await pm()
    const ids = await bundleRowIds(bundle)
    const archive = state.installedFrom[bundle]?.spec
    const result = await manager.removeBundle(bundle)
    removeTree(p.store)
    if (result.application === 'failed') return failed(fromManagerResult(result, { name: bundle }))
    await dropPatchRows(ids)
    for (const key of ['installedFrom', 'suspended']) delete state[key][bundle]
    if (state.skippedOptional) delete state.skippedOptional[bundle]
    state.askBeforeCall = state.askBeforeCall.filter(k => k !== bundle)
    state.pendingRemoval = state.pendingRemoval.filter(n => n !== bundle)
    save()
    releaseArchive(archive)
    settle()
    changed()
    return changeView(result)
  }

  // ── SDK methods ────────────────────────────────────────────────────────────
  const need = (params, key) => {
    const v = params?.[key]
    if (typeof v !== 'string' || v === '') throw new TypeError(`${key} must be a non-empty string`)
    return v
  }
  let skillsApi
  const skills = async () => skillsApi ??= (await import('./skills.js')).createSkills({ paths: p })
  let mcpApi
  const mcp = async () => mcpApi ??= (await import('./mcp.js')).createMcp({ paths: p, registries: plan })
  const skillError = error => error?.code ? userError(error.code, error.params) : userError('unknown', { reason: firstLine(error) })
  /**
   * A market entry marked `webOnly: { services, labels }` when the plugin needs services only the DSH
   * web app has (#76): known ones, and every one whose install here already failed that gate.
   */
  const withWebOnly = entry => {
    const services = state.webOnly[entry?.name]?.services ?? KNOWN_WEB_ONLY[entry?.name]
    return Array.isArray(services) && services.length > 0 ? { ...entry, webOnly: { services, labels: labelsOf(services) } } : entry
  }
  /** An unreadable catalog is different from one with no skills. */
  const listedSkills = async () => {
    const catalog = ctx.get('skills')
    if (catalog === undefined) throw new Error('The local skill catalog is not ready')
    return await catalog.list({})
  }
  /** The directory of a skill in an `.agents/skills/` root inside the app's HOME (the user's own installs), else undefined. */
  const agentsSkillDir = path => {
    const home = process.env.HOME
    if (!home || !path.startsWith(home + '/')) return undefined
    const dir = basename(path) === 'SKILL.md' ? dirname(path) : path
    return dirname(dir).endsWith('/.agents/skills') ? dir : undefined
  }

  const methods = new Map(Object.entries({
    'android/ext/list': () => list(),
    'android/ext/resolve': async params => {
      const r = await resolveInput(need(params, 'input'))
      return r.error ? { error: r.error } : { spec: r.source.spec, kind: r.source.kind, display: r.source.display, updatable: r.source.updatable, ...r.source.repo ? { repo: r.source.repo } : {}, ...r.source.note ? { note: r.source.note } : {} }
    },
    'android/ext/inspect': async params => {
      const input = need(params, 'input')
      inspected.delete(input)
      const r = await resolveInput(input)
      if (r.error) return { error: r.error }
      const pin = r.source.kind === 'github' && pinnedGithub(r.source.input)
      const base = { spec: r.source.spec, kind: r.source.kind, display: r.source.display, ...r.source.repo ? { repo: r.source.repo } : {}, ...pin ? { bundle: false, compatible: false } : {} }
      let inspection
      try {
        const manager = await pm()
        if (manager === undefined) return { ...base, error: userError('installer-broken') }
        inspection = await manager.inspect(r.source.spec)
        if (pin && !['accepted', 'refused'].includes(inspection.status)) throw new Error('插件检查未返回结果')
      } catch (error) { return { ...base, error: refusal('inspection-failed', `未能检查插件。${firstLine(error)}`) } }
      if (inspection.status === 'refused' && !(pin && inspection.problem === 'already-installed' && hasPackage(readManifest(p), r.source.display))) {
        const code = { 'not-a-bundle': 'not-bundle', 'already-installed': 'already-installed', 'not-found': 'not-found', network: 'network', 'invalid-spec': 'bad-input', 'not-a-package': 'bad-archive' }[inspection.problem] ?? 'unknown'
        const registry = inspection.registries?.at(-1) ?? plan()[0]
        return { ...base, error: userError(code, { name: r.source.display, input: r.source.input, registry: new URL(registry).host, host: new URL(registry).host, reason: firstLine(inspection.reason) }, { detail: inspection.reason }) }
      }
      const out = { ...base, name: inspection.name ?? r.source.display, version: inspection.version, ...descriptionOf(inspection.description), ...localizedText(inspection.title) ? { title: localizedText(inspection.title) } : {}, bundle: inspection.bundle === true, registry: inspection.registry }
      if (r.source.spec.startsWith('file:') && /\.(tgz|tar\.gz|tar)$/i.test(r.source.spec)) {
        let archive
        let digest
        try {
          const bytes = readFileSync(r.source.spec.slice(5))
          archive = readBundleArchive(bytes)
          if (pin) digest = sha256(bytes)
        } catch { return { ...base, error: userError('bad-archive') } }
        const { files: pkgEntries, manifest: m } = archive
        Object.assign(out, { name: m.name, version: m.version, ...descriptionOf(m.description), ...localizedText(m.displayName) ? { title: localizedText(m.displayName) } : {}, bundle: m.dsh?.bundle !== undefined, ...m.license ? { license: typeof m.license === 'string' ? m.license : m.license.type } : {} })
        if (pin) {
          try { return await inspectPinned(r.source, archive, digest, pin, out) } catch (error) {
            return { ...out, compatible: false, error: refusal('inspection-failed', `未能核验插件兼容性或覆盖项。${firstLine(error)}`) }
          }
        }
        try {
          const ids = []
          for (const rel of [m.dsh?.bundle?.patch].flat().filter(x => typeof x === 'string')) {
            const e = pkgEntries.get(rel.replace(/^\.\//, ''))
            if (e) ids.push(...await overridesOfPatch(e.data.toString('utf8')))
          }
          out.overrides = [...new Set(ids)].map(id => ({ rowId: id, label: rowLabel(id) }))
          const boot = await appBoot
          const issue = boot.evaluatePluginCompatibility(m, boot.readProfileVersionExemptions(profile.dir))
          out.compatible = issue === undefined || issue.exempted
        } catch {}
      }
      // Registry metadata for the trust card (publisher, provenance, size, compatibility).
      if (inspection.kind === 'registry' && inspection.name) {
        try {
          const metaUrl = `${(inspection.registry ?? plan()[0]).replace(/\/?$/, '/')}${inspection.name.replace('/', '%2F')}/${encodeURIComponent(inspection.version ?? 'latest')}`
          const v = await fetchLinkJson(metaUrl, { urls: [metaUrl], timeoutMs: 15000, headerTimeoutMs: 15000, bodyTimeoutMs: 30000 }).catch(() => undefined)
          if (v !== undefined) {
            const boot = await appBoot
            const issue = boot.evaluatePluginCompatibility(v, boot.readProfileVersionExemptions(profile.dir))
            Object.assign(out, {
              compatible: issue === undefined || issue.exempted,
              ...issue && !issue.exempted ? { incompatible: [{ name: issue.name, version: issue.version, requirements: issue.requirements }], error: fromManagerResult({ error: { code: 'incompatible-version', incompatible: [issue] } }, { name: issue.name, dsh: dshVersion() }) } : {},
              ...v._npmUser?.name ? { publisher: v._npmUser.name } : {},
              ...Array.isArray(v.maintainers) ? { maintainers: v.maintainers.map(m => m.name).filter(Boolean) } : {},
              ...v.license ? { license: typeof v.license === 'string' ? v.license : v.license.type } : {},
              ...v.dist?.unpackedSize ? { sizeBytes: v.dist.unpackedSize } : {},
              provenance: v.dist?.attestations !== undefined,
              ...v.homepage ? { homepage: v.homepage } : {},
              ...v.repository ? { repository: typeof v.repository === 'string' ? v.repository : v.repository.url } : {},
            })
            // The built-in rows its bundle patch changes, read from a CDN copy of the published patch.
            const patches = [v.dsh?.bundle?.patch].flat().filter(x => typeof x === 'string')
            const ids = []
            for (const rel of patches) {
              const text = await fetchText(npmFileUrls(inspection.name, v.version, rel), { family: 'npm-file', headerTimeoutMs: 5000, staggerMs: 1500, init: { signal: AbortSignal.timeout(15000) } }).catch(() => undefined)
              if (text !== undefined) ids.push(...await overridesOfPatch(text))
            }
            out.overrides = [...new Set(ids)].map(id => ({ rowId: id, label: rowLabel(id) }))
          }
        } catch {}
        try {
          const dlUrl = `https://api.npmjs.org/downloads/point/last-week/${inspection.name}`
          const dl = await fetchLinkJson(dlUrl, { urls: [dlUrl], timeoutMs: 8000, headerTimeoutMs: 8000, bodyTimeoutMs: 10000 })
          if (typeof dl?.downloads === 'number') out.downloads = dl.downloads
        } catch {}
      }
      return out
    },
    'android/ext/install': params => exclusive(async () => {
      need(params, 'input')
      const requestId = typeof params.requestId === 'string' ? params.requestId : undefined
      const abort = new AbortController()
      if (requestId) cancels.set(requestId, abort)
      try {
        NOTIFY(ctx, 'android.ext.progress', { requestId, phase: 'resolving' })
        const installation = await planInstall(params, abort.signal)
        if (abort.signal.aborted) return { result: { application: 'cancelled', restartRequired: false } }
        if (installation.error) return { result: failed(installation.error) }
        return { result: await installSpec({ ...installation, requestId, force: params.force === true, signal: abort.signal }) }
      } catch (error) {
        return { result: failed(userError('unknown', { reason: firstLine(error) })) }
      } finally { if (requestId) cancels.delete(requestId) }
    }),
    'android/ext/cancel': async params => {
      const requestId = need(params, 'requestId')
      cancels.get(requestId)?.abort()
      const r = await (await pm())?.cancelInstall(requestId)
      return { cancelled: r?.status === 'cancelled' || cancels.has(requestId), status: r?.status ?? 'not-running' }
    },
    'android/ext/setEnabled': params => exclusive(async () => {
      const nm = need(params, 'name')
      if (!isThirdParty(nm)) return failed(userError('management-required', { name: nm }))
      const enabled = params.enabled === true
      const result = await (await pm()).setBundleEnabled(nm, enabled)
      if (result.application !== 'failed') {
        delete state.suspended[nm]
        save()
        settle()
        changed()
        return changeView(result)
      }
      return failed(fromManagerResult(result, { name: nm, dsh: dshVersion() }))
    }),
    'android/ext/setRowEnabled': params => exclusive(async () => {
      const entryId = need(params, 'entryId')
      const result = await (await pm()).setPluginEnabled(entryId, params.enabled === true)
      changed()
      return result.application === 'failed' ? failed(fromManagerResult(result, { name: entryId })) : changeView(result)
    }),
    'android/ext/remove': params => exclusive(async () => {
      const nm = need(params, 'name')
      if (!isThirdParty(nm)) return failed(userError('not-removable', { name: nm }))
      const manifest = readManifest(p) ?? {}
      if (!Object.hasOwn(manifest.dependencies ?? {}, nm) && !bundlesOf(manifest).includes(nm)) return failed(userError('not-installed', { name: nm }))
      // A running bundle cannot be unloaded without HMR: deselect now, remove at the next start.
      if ((profile.startedBundles ?? []).includes(nm)) {
        if (bundlesOf(manifest).includes(nm)) {
          const r = await (await pm()).setBundleEnabled(nm, false)
          if (r.application === 'failed') return failed(fromManagerResult(r, { name: nm }))
        }
        state.pendingRemoval = [...new Set([...state.pendingRemoval, nm])]
        delete state.suspended[nm]
        save()
        settle()
        changed()
        restartPending = true
        return { application: 'restart-required', restartRequired: true, deferred: true }
      }
      return removeNow(nm)
    }),
    'android/ext/updates': async params => {
      const { latestOf, compatibility, newer } = await import('./updates.js')
      const fresh = params?.refresh === true || Date.now() - (state.updates.checkedAt ?? 0) > 6 * 3600_000
      const manifest = readManifest(p) ?? {}
      const boot = await appBoot
      const exemptions = boot.readProfileVersionExemptions(profile.dir)
      if (fresh) {
        const latest = {}
        for (const nm of Object.keys(manifest.dependencies ?? {}).filter(isThirdParty)) {
          if (!npmSource(nm, state.installedFrom[nm], manifest.dependencies[nm])) continue
          try {
            const l = await latestOf(nm, plan())
            latest[nm] = { version: l.version, ...compatibility(l.manifest, exemptions) }
          } catch {}
        }
        state.updates = { checkedAt: Date.now(), latest }
        save()
      }
      const updates = []
      for (const [nm, l] of Object.entries(state.updates.latest)) {
        if (!npmSource(nm, state.installedFrom[nm], manifest.dependencies?.[nm])) continue
        let current
        try { current = JSON.parse(readFileSync(join(p.profile, 'node_modules', nm, 'package.json'), 'utf8')).version } catch { continue }
        if (newer(l.version, current)) updates.push({ name: nm, current, latest: l.version, compatible: l.compatible, ...l.range ? { range: l.range } : {} })
      }
      return { updates, checkedAt: state.updates.checkedAt }
    },
    'android/ext/update': params => exclusive(async () => {
      const nm = need(params, 'name')
      const manifest = readManifest(p)
      const record = state.installedFrom[nm]
      if (!Object.hasOwn(manifest?.dependencies ?? {}, nm)) return failed(userError('not-installed', { name: nm }))
      if (!validName(nm) || !isThirdParty(nm) || state.pendingRemoval.includes(nm) || !npmSource(nm, record, manifest?.dependencies?.[nm])) {
        return failed(refusal('source-mismatch', '无法确认原 npm 来源，请从 DSH 市场检查原仓库的固定提交。'))
      }
      const current = installedPackage(nm)
      if (current?.name !== nm || !exactVersion(current.version)) return failed(userError('not-installed', { name: nm }))
      let version = typeof params.version === 'string' && params.version !== '' ? params.version : state.updates.latest[nm]?.version
      if (version === undefined) {
        try { version = (await (await import('./updates.js')).latestOf(nm, plan())).version } catch (error) {
          return failed(userError('network', { host: new URL(plan()[0]).host, reason: firstLine(error) }))
        }
      }
      if (!exactVersion(version) || !semver.gt(version, current.version)) return failed(identityError())
      const spec = `${nm}@${version}`
      return installSpec({ requestId: params.requestId, force: params.force === true, expected: { name: nm, version },
        previous: { spec: `${nm}@${current.version}`, version: current.version, enabled: bundlesOf(manifest).includes(nm) }, source: { ...record, input: spec, spec } })
    }),
    'android/ext/detail': async params => {
      const nm = need(params, 'name')
      if (!validName(nm)) return {}
      const lang = String(params.language ?? '').toLowerCase()
      const dir = join(p.profile, 'node_modules', nm)
      const candidates = [lang && `README.${lang}.md`, lang.startsWith('zh') && 'README.zh.md', lang.startsWith('zh') && 'README.zh-CN.md', 'README.md', 'readme.md', 'Readme.md'].filter(Boolean)
      for (const f of candidates) {
        try { return { markdown: readFileSync(join(dir, f), 'utf8'), origin: `file:${join(dir, f)}` } } catch {}
      }
      if (!npmSource(nm, state.installedFrom[nm], readManifest(p)?.dependencies?.[nm])) return {}
      try {
        const { response, url } = await fetchFirst(npmFileUrls(nm, params.version, 'README.md'), { family: 'npm-file', headerTimeoutMs: 6000, staggerMs: 1500, init: { signal: AbortSignal.timeout(20000) } })
        return { markdown: await response.text(), origin: url }
      } catch { return {} }
    },
    'android/ext/config/get': async params => {
      const id = need(params, 'entryId')
      const entry = await findEntry(id)
      if (entry === undefined) return { error: userError('not-installed', { name: id }) }
      const Config = entry.fiber?.runtime?.Config
      let schema = null
      let limitations = []
      if (Config !== undefined) {
        try {
          const project = await (await appBoot).createConfigProjector()
          const projected = project(Config, 'config')
          const defs = Object.fromEntries(Object.entries(projected.definitions ?? {}).filter(([k]) => k !== 'loaderExpression').map(([k, v]) => [k, formSchema(v)]))
          schema = { ...formSchema(projected.schema), ...Object.keys(defs).length ? { $defs: defs } : {} }
          limitations = projected.limitations ?? []
        } catch (error) { limitations = [firstLine(error)] }
      }
      const managed = (profile.overlays ?? []).some(o => o.id === entry.options.id && o.insert === undefined && Object.hasOwn(o, 'config'))
      return { entryId: id, rowId: entry.options.id, module: entry.options.name, schema, limitations, value: entry.options.config ?? {}, overridden: managed ? ['*'] : [], managedByApp: managed }
    },
    'android/ext/config/set': async params => {
      const id = need(params, 'entryId')
      const entry = await findEntry(id)
      if (entry === undefined) return { ok: false, errors: [{ path: '', message: `unknown entry ${id}` }] }
      const editor = ctx.get('configEditor')
      if (editor === undefined) return { ok: false, errors: [{ path: '', message: 'config editor unavailable' }] }
      const value = params.value ?? {}
      try {
        await editor.edit(entry, () => structuredClone(value))
        changed()
        return { ok: true }
      } catch (error) {
        const issues = error?.issues ?? error?.cause?.issues
        const errors = Array.isArray(issues) && issues.length > 0
          ? issues.map(i => ({ path: (i.path ?? []).map(s => typeof s === 'object' ? s.key : s).join('.'), message: String(i.message) }))
          : String(error?.message ?? error).split('\n').filter(Boolean).map(m => { const mm = /^\s*(?:at\s+)?([\w.[\]]+):\s*(.*)$/.exec(m); return mm ? { path: mm[1], message: mm[2] } : { path: '', message: m } })
        return { ok: false, errors }
      }
    },
    'android/ext/askBeforeCall': params => {
      const key = need(params, 'key')
      const set = new Set(state.askBeforeCall)
      if (params.enabled === true) set.add(key); else set.delete(key)
      const previous = state.askBeforeCall
      state.askBeforeCall = [...set]
      try { save() } catch (error) { state.askBeforeCall = previous; throw error }
      changed()
      return { key, enabled: state.askBeforeCall.includes(key) }
    },
    'android/ext/resume': params => exclusive(async () => {
      const nm = need(params, 'name')
      const result = await (await pm()).setBundleEnabled(nm, true)
      if (result.application === 'failed') return failed(fromManagerResult(result, { name: nm, dsh: dshVersion() }))
      delete state.suspended[nm]
      save()
      settle()
      changed()
      return changeView(result)
    }),
    'android/ext/log': params => {
      const root = join(p.profile, '.plugin-manager', 'logs')
      let dirs = []
      try { dirs = readdirSync(root).map(d => ({ d, t: statSync(join(root, d)).mtimeMs })).sort((a, b) => b.t - a.t) } catch {}
      const pick = dirs.find(({ d }) => {
        if (!params?.name) return true
        try { return readFileSync(join(root, d, 'pnpm.log'), 'utf8').includes(params.name) } catch { return false }
      })
      if (pick === undefined) return { text: '', path: '' }
      const path = join(root, pick.d, 'pnpm.log')
      const text = readFileSync(path, 'utf8')
      return { text: text.slice(-65536), path }
    },
    // dsh's plugin market (index format 1), passed through
    'android/ext/market/indexes': async () => ({ indexes: (await market()).listIndexes() }),
    'android/ext/market/setIndexes': async params => {
      const urls = params?.urls
      if (!Array.isArray(urls) || urls.length !== DEFAULT_INDEXES.length || DEFAULT_INDEXES.some((url, index) => urls[index] !== url)) return { error: indexRefusal() }
      return { indexes: (await market()).listIndexes() }
    },
    // A failed read answers `{error: UserError}` (index-unreachable names the sources tried).
    'android/ext/market/search': async params => {
      const url = params?.url
      if (!DEFAULT_INDEXES.includes(url)) return { error: indexRefusal() }
      const text = params.query ?? params.text ?? ''
      try {
        const result = await (await market()).search(url, {
          text,
          sort: params.sort ?? { kind: text.trim() === '' ? 'index' : 'relevance' },
          offset: params.offset ?? 0,
          limit: params.limit ?? 30,
          refresh: params.refresh === true,
          category: params.category || undefined,
        })
        return Array.isArray(result?.entries) ? { ...result, entries: result.entries.map(withWebOnly) } : result
      } catch (error) { return { error: marketError(error, url) } }
    },
    'android/ext/market/entry': async params => {
      const url = params?.url
      if (!DEFAULT_INDEXES.includes(url)) return { error: indexRefusal() }
      try { const entry = await (await market()).entry(url, need(params, 'name')); return { entry: entry ? withWebOnly(entry) : null } } catch (error) { return { error: marketError(error, url) } }
    },
    // skills
    'android/ext/skills/list': async () => {
      try {
        const disabled = (await skills()).disabled()
        const disabledNames = new Set(disabled.map(s => s.name))
        // Files move immediately, while the filesystem catalog may still contain the old entry.
        const items = (await listedSkills()).filter(s => !(disabledNames.has(s.name) &&
          (s.source === 'user-dsh' || normalize(s.path ?? '').startsWith(p.skills + sep)))).map(s => {
          const path = s.path ?? ''
          const local = normalize(path)
          // Android may report a canonical path instead of the mounted DSH_HOME alias.
          const imported = local.startsWith(p.skills + sep) || (s.source === 'user-dsh' &&
            /^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(s.name) &&
            (existsSync(join(p.skills, s.name, 'SKILL.md')) || existsSync(join(p.skills, s.name + '.md'))))
          const plugin = local.includes(sep + 'node_modules' + sep)
          const agents = local.includes(sep + '.agents' + sep + 'skills' + sep)
          let scripts = []
          try { if (imported) scripts = skillScripts(join(p.skills, s.name)) } catch {}
          const source = imported ? 'imported' : plugin ? 'plugin' : agents ? 'agents' : s.source ?? s.provider ?? 'builtin'
          return { name: s.name, description: localizedString(s.description), scripts, source, enabled: true, removable: imported || agentsSkillDir(path) !== undefined, ...path ? { path } : {} }
        })
        return { skills: [...items, ...disabled] }
      } catch (error) { return { error: skillError(error) } }
    },
    'android/ext/skills/preview': async params => { try { return await (await skills()).preview(need(params, 'input')) } catch (error) { return { error: skillError(error) } } },
    'android/ext/skills/import': async params => { try { return (await skills()).import(need(params, 'previewId'), params.names ?? [], params.overwrite ?? []) } catch (error) { return { error: skillError(error) } } },
    'android/ext/skills/setEnabled': async params => { try { return (await skills()).setEnabled(need(params, 'name'), params.enabled === true) } catch (error) { return { error: skillError(error) } } },
    'android/ext/skills/remove': async params => {
      try {
        const name = need(params, 'name')
        // #76: a skill installed into an `.agents/skills/` root in the app's HOME (by the agent, `npx skills add`) is removable too.
        const dir = (await listedSkills()).filter(s => s.name === name).map(s => agentsSkillDir(s.path ?? '')).find(d => d !== undefined)
        if (dir !== undefined) rmSync(dir, { recursive: true, force: true })
        return (await skills()).remove(name)
      } catch (error) { return { error: skillError(error) } }
    },
    // MCP
    'android/ext/mcp/parse': async params => ({ servers: (await import('./mcp.js')).classifyText(need(params, 'text')) }),
    'android/ext/mcp/test': async params => (await mcp()).test(params.config ?? {}, params.timeoutMs ?? 20000),
    'android/ext/mcp/install': params => exclusive(async () => (await mcp()).install(need(params, 'package'))),
    'android/ext/mcp/remove': params => exclusive(async () => (await mcp()).remove(need(params, 'package'))),
    'android/ext/mcp/status': async () => {
      let names = []
      try { names = ctx.get('tools')?.schemas?.().map(s => s.name) ?? [] } catch {}
      const servers = []
      for (const entry of entries().filter(e => e.options?.name === '@deepseek-ai/dsh-mcp-client')) {
        const serverName = entry.options.config?.serverName ?? entry.options.id
        const st = await rowState(entry)
        servers.push({ id: entry.options.id, serverName, ...st, tools: names.filter(n => n.startsWith(`mcp__${serverName}__`)), askBeforeCall: state.askBeforeCall.includes(`mcp:${serverName}`) })
      }
      const installed = (await mcp()).installed()
      return { servers, installed, maxLocalServers: (await import('./mcp.js')).MAX_LOCAL_SERVERS }
    },
  }))

  async function findEntry(id) {
    for (const entry of entries()) {
      if (entry.options?.id === id || entry.id === id) return entry
      if (await entryIdOf(entry) === id) return entry
    }
    return undefined
  }

  ctx.on('sdk-extensions/resolve', method => methods.get(method))
  registerConversationExtensions(ctx, (method, params) => methods.get('android/ext/' + method)(params))
  ctx.on('plugin-manager/changed', () => { void computeRowOwners() })

  // A first boot creates the profile inside dsh's boot, after main.mjs prepared it.
  try { if (existsSync(join(p.profile, 'package.json'))) preparePnpmProject(p.profile, p) } catch {}

  // After the tree is up: ownership table, deferred removals, notices for the app.
  void (async () => {
    try { await ctx.loader.await?.() } catch {}
    await computeRowOwners().catch(() => {})
    try { ctx.emit('tools/change') } catch {}
    for (const nm of [...state.pendingRemoval]) {
      if (bundlesOf(readManifest(p)).includes(nm) || (profile.startedBundles ?? []).includes(nm)) continue
      await exclusive(() => removeNow(nm)).catch(error => log('warn', `deferred removal of ${nm} failed: ${error?.message ?? error}`))
    }
    const tools = toolsByBundle()
    for (const nm of state.activated ?? []) {
      if (!(profile.startedBundles ?? []).includes(nm)) continue
      const b = (await list()).plugins.find(x => x.name === nm)
      const notice = b?.status === 'active'
        ? { kind: 'activated', name: nm, tools: tools.get(nm) ?? [], message: '' }
        : { kind: 'activation-failed', name: nm, message: b?.statusDetail?.message ?? '' }
      state.notices = [...state.notices ?? [], { ...notice, at: Date.now() }]
    }
    state.activated = []
    save()
    for (const n of state.notices ?? []) NOTIFY(ctx, 'android.ext.notice', n)
  })()
}
