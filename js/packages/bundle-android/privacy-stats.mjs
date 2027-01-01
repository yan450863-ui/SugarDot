import { randomBytes } from 'node:crypto'
import { constants, closeSync, fstatSync, fsyncSync, lstatSync, openSync, readFileSync, realpathSync, renameSync, unlinkSync, writeFileSync } from 'node:fs'
import { isAbsolute, join } from 'node:path'

const EPOCH = /^[a-f0-9]{32}$/
const PROVIDER_ID = /^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$/
const CREDENTIAL_PREFIX = /^(?:sk[-_]|gh[pousr]_|github_pat_|glpat-|xox[abposr]-|AIza|AKIA|ASIA|Bearer(?:[ _-]|$)|eyJ[A-Za-z0-9_-]*\.)/
const MAX_ROWS = 256
const MAX_COUNT = Number.MAX_SAFE_INTEGER

function counter(value) {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0
    ? Math.min(Math.floor(value), MAX_COUNT) : 0
}

function add(left, right = 1) {
  return Math.min(MAX_COUNT, left + right)
}

function identity(metadata) {
  const kind = metadata?.kind === 'search' ? 'search' : 'model'
  const value = metadata?.providerId
  const providerId = typeof value === 'string' && PROVIDER_ID.test(value) && !CREDENTIAL_PREFIX.test(value)
    ? value : 'unknown'
  return { kind, providerId }
}

function emptyRow(kind, providerId) {
  return { kind, providerId, checked: 0, maskedRequests: 0, maskedValues: 0, unchanged: 0, disabled: 0, failed: 0 }
}

function regularFile(path) {
  const status = lstatSync(path)
  if (!status.isFile() || status.isSymbolicLink()) throw new Error('Invalid statistics file')
  return status
}

function noTransaction() {
  return { finish() {} }
}

export function createPrivacyStats({ directory = process.env.DSH_PRIVACY_STATS_DIR } = {}) {
  let canonicalDirectory
  let currentEpoch
  let shard
  let rows = new Map()

  function root() {
    if (typeof directory !== 'string' || !isAbsolute(directory)) throw new Error('Statistics are unavailable')
    const status = lstatSync(directory)
    if (!status.isDirectory() || status.isSymbolicLink()) throw new Error('Invalid statistics directory')
    const canonical = realpathSync(directory)
    if (canonicalDirectory !== undefined && canonical !== canonicalDirectory) throw new Error('Statistics directory changed')
    canonicalDirectory = canonical
    return canonical
  }

  function epoch() {
    const path = join(root(), 'epoch')
    const status = regularFile(path)
    if (status.size !== 32) throw new Error('Invalid statistics generation')
    const descriptor = openSync(path, constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0))
    try {
      const opened = fstatSync(descriptor)
      if (!opened.isFile() || opened.size !== 32 || opened.ino !== status.ino || opened.dev !== status.dev) {
        throw new Error('Statistics generation changed')
      }
      const value = readFileSync(descriptor, 'utf8')
      if (!EPOCH.test(value)) throw new Error('Invalid statistics generation')
      return value
    } finally {
      closeSync(descriptor)
    }
  }

  function startEpoch(value) {
    if (currentEpoch === value) return
    currentEpoch = value
    shard = `counts-${value}-${randomBytes(16).toString('hex')}.json`
    rows = new Map()
  }

  function save(value) {
    const folder = root()
    const destination = join(folder, shard)
    try { regularFile(destination) } catch (error) { if (error.code !== 'ENOENT') throw error }
    const temporary = join(folder, `.counts-${randomBytes(16).toString('hex')}.tmp`)
    let descriptor
    try {
      descriptor = openSync(temporary, constants.O_WRONLY | constants.O_CREAT | constants.O_EXCL | (constants.O_NOFOLLOW ?? 0), 0o600)
      writeFileSync(descriptor, JSON.stringify({ version: 1, epoch: value, rows: [...rows.values()] }))
      fsyncSync(descriptor)
      closeSync(descriptor)
      descriptor = undefined
      if (epoch() !== value) return
      renameSync(temporary, destination)
    } finally {
      if (descriptor !== undefined) closeSync(descriptor)
      try { unlinkSync(temporary) } catch (error) { if (error.code !== 'ENOENT') throw error }
    }
  }

  return {
    begin(metadata = {}) {
      try {
        const generation = epoch()
        startEpoch(generation)
        const provider = identity(metadata)
        let finished = false
        return {
          finish(outcome = {}) {
            if (finished) return
            finished = true
            try {
              if (epoch() !== generation || currentEpoch !== generation) return
              let key = `${provider.kind}/${provider.providerId}`
              if (!rows.has(key) && rows.size >= MAX_ROWS - 2) key = `${provider.kind}/unknown`
              const row = rows.get(key) ?? emptyRow(provider.kind, key.slice(key.indexOf('/') + 1))
              if (outcome.ok !== true) row.failed = add(row.failed)
              else if (outcome.enabled !== true) row.disabled = add(row.disabled)
              else {
                const replaced = counter(outcome.maskedValues)
                row.checked = add(row.checked)
                if (replaced > 0) row.maskedRequests = add(row.maskedRequests)
                else row.unchanged = add(row.unchanged)
                row.maskedValues = add(row.maskedValues, replaced)
                const metrics = outcome.metrics
                if (metrics) {
                  row.measured = add(row.measured ?? 0)
                  for (const field of ['micros', 'tokens', 'reused', 'lookups', 'hits']) {
                    row[field] = add(row[field] ?? 0, counter(metrics[field]))
                  }
                  if (metrics.model === 1 || metrics.model === 2) row.scans = add(row.scans ?? 0)
                  if (metrics.model === 2) row.fallbacks = add(row.fallbacks ?? 0)
                }
              }
              rows.set(key, row)
              save(generation)
            } catch {}
          },
        }
      } catch {
        return noTransaction()
      }
    },
  }
}
