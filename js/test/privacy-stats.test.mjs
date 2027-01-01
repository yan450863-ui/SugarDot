import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, mkdirSync, readFileSync, readdirSync, renameSync, rmSync, symlinkSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createPrivacyStats } from '../packages/bundle-android/privacy-stats.mjs'
import { createPrivacyFetch } from '../packages/bundle-android/privacy-fetch.mjs'

const firstEpoch = 'a'.repeat(32)
const nextEpoch = 'b'.repeat(32)
const successful = { ok: true, enabled: true, maskedValues: 3 }

test('mobile gateway counts only its own reports and leaves streams and prompts intact', async context => {
  const { directory } = fixture(context)
  const url = 'http://dsh-magpie.internal/v1/'
  const meta = { providerId: 'magpie-core-fixture' }
  const wrapped = createPrivacyFetch({
    statistics: createPrivacyStats({ directory }),
    getConfig() { assert.fail('attempted to mask twice') },
    async localModelFetch(input, init) {
      assert.equal(init.body, 'private fixture')
      if (init.report === 'offline') throw new Error('offline')
      const headers = init.report == null ? {} : { 'X-Dsh-Local-Privacy': init.report }
      headers['X-Dsh-Privacy-Metrics'] = init.report === '0' ? '50 0 1 1 2 0' : '1234 2 1 4 3 2'
      return new Response('data: [DONE]', { headers, status: init.status })
    },
  })
  async function send(path, report, status = 200, options = meta) {
    const response = await wrapped(url + path, { body: 'private fixture', report, status }, options)
    assert.equal(response.bodyUsed, false)
    assert.equal(response.headers.has('X-Dsh-Local-Privacy'), false)
    assert.equal(response.headers.has('X-Dsh-Privacy-Metrics'), false)
    assert.equal(await response.text(), 'data: [DONE]')
  }
  await send('chat/completions', '2')
  await send('messages', '0')
  await send('responses', 'disabled')
  await send('responses', '12', 503)
  await assert.rejects(send('messages', 'offline'), /offline/)
  await send('messages', null)
  await send('responses', '2, 3')
  await send('responses', '3', 200, { ...meta, trackStatistics: false })
  await send('images/generations', null)
  await send('images/generations', '2')
  assert.deepEqual([...aggregate(directory).values()], [{ kind: 'model', providerId: meta.providerId,
    checked: 2, maskedRequests: 1, maskedValues: 2, unchanged: 1, disabled: 1, failed: 2,
    measured: 1, micros: 1234, tokens: 2, reused: 1, lookups: 4, hits: 3, scans: 1, fallbacks: 1 }])
  assert.equal(JSON.stringify(snapshots(directory)).includes('private fixture'), false)
})

test('direct responses cannot supply local reports', async () => {
  let outcome
  const wrapped = createPrivacyFetch({
    getConfig: () => ({ enabled: false }),
    statistics: { begin: () => ({ finish(value) { outcome = value } }) },
    fetch: async () => new Response('ok', { headers: { 'X-Dsh-Local-Privacy': '2', 'X-Dsh-Privacy-Metrics': '50 2 1 4 3 1' } }),
  })
  const response = await wrapped('https://example.org/')
  assert.equal(response.headers.has('x-dsh-local-privacy'), false)
  assert.equal(response.headers.has('x-dsh-privacy-metrics'), false)
  assert.equal(outcome.metrics, undefined)
  assert.equal(outcome.maskedValues, 0)
  assert.equal(await response.text(), 'ok')
})

function fixture(context) {
  const parent = mkdtempSync(join(tmpdir(), 'dsh-privacy-stats-'))
  const directory = join(parent, 'stats')
  mkdirSync(directory)
  writeFileSync(join(directory, 'epoch'), firstEpoch)
  context.after(() => rmSync(parent, { recursive: true, force: true }))
  return { parent, directory }
}

function snapshots(directory, epoch = readFileSync(join(directory, 'epoch'), 'utf8')) {
  return readdirSync(directory).filter(name => name.startsWith(`counts-${epoch}-`) && name.endsWith('.json'))
    .map(name => JSON.parse(readFileSync(join(directory, name), 'utf8')))
}

function aggregate(directory, epoch) {
  const totals = new Map()
  for (const snapshot of snapshots(directory, epoch)) for (const row of snapshot.rows) {
    const key = `${row.kind}/${row.providerId}`
    const total = totals.get(key) ?? { ...row, checked: 0, maskedRequests: 0, maskedValues: 0, unchanged: 0, disabled: 0, failed: 0 }
    for (const field of ['checked', 'maskedRequests', 'maskedValues', 'unchanged', 'disabled', 'failed']) total[field] += row[field]
    totals.set(key, total)
  }
  return totals
}

test('counts successful checked, masked, unchanged, disabled and failed requests separately', context => {
  const { directory } = fixture(context)
  const stats = createPrivacyStats({ directory })
  const provider = { kind: 'model', providerId: 'personal-provider' }
  stats.begin(provider).finish(successful)
  stats.begin(provider).finish({ ok: true, enabled: true, maskedValues: 0 })
  stats.begin(provider).finish({ ok: true, enabled: false, maskedValues: 99 })
  stats.begin(provider).finish({ ok: false, enabled: true, maskedValues: 77 })
  assert.deepEqual(aggregate(directory).get('model/personal-provider'), {
    kind: 'model', providerId: 'personal-provider', checked: 2, maskedRequests: 1, maskedValues: 3,
    unchanged: 1, disabled: 1, failed: 1,
  })
  const snapshot = snapshots(directory)[0]
  assert.equal(snapshot.version, 1)
  assert.equal(snapshot.epoch, firstEpoch)
})

test('each transaction finishes once and only the successful retry adds successful counts', context => {
  const { directory } = fixture(context)
  const stats = createPrivacyStats({ directory })
  const first = stats.begin({ providerId: 'relay' })
  first.finish({ ...successful, ok: false })
  first.finish(successful)
  const retry = stats.begin({ providerId: 'relay' })
  retry.finish(successful)
  retry.finish(successful)
  const row = aggregate(directory).get('model/relay')
  assert.equal(row.failed, 1)
  assert.equal(row.checked, 1)
  assert.equal(row.maskedValues, 3)
})

test('independent instances and restarts keep separate shards without overwriting totals', context => {
  const { directory } = fixture(context)
  const first = createPrivacyStats({ directory })
  const second = createPrivacyStats({ directory })
  const waiting = first.begin({ providerId: 'relay' })
  second.begin({ providerId: 'relay' }).finish(successful)
  waiting.finish(successful)
  first.begin({ providerId: 'relay' }).finish(successful)
  const restarted = createPrivacyStats({ directory })
  restarted.begin({ providerId: 'relay' }).finish(successful)
  assert.equal(snapshots(directory).length, 3)
  assert.equal(aggregate(directory).get('model/relay').checked, 4)
  assert.equal(aggregate(directory).get('model/relay').maskedValues, 12)
})

test('reset excludes previous counts and old in-flight requests even after newer requests finish', context => {
  const { directory } = fixture(context)
  const stats = createPrivacyStats({ directory })
  stats.begin({ providerId: 'relay' }).finish(successful)
  const old = stats.begin({ providerId: 'relay' })
  writeFileSync(join(directory, 'epoch'), nextEpoch)
  stats.begin({ providerId: 'relay' }).finish({ ...successful, maskedValues: 1 })
  old.finish(successful)
  assert.equal(aggregate(directory).get('model/relay').checked, 1)
  assert.equal(aggregate(directory).get('model/relay').maskedValues, 1)
  assert.equal(aggregate(directory, firstEpoch).get('model/relay').checked, 1)
})

test('reset before any new begin drops the old transaction and accepts the next generation', context => {
  const { directory } = fixture(context)
  const stats = createPrivacyStats({ directory })
  const old = stats.begin({ kind: 'search', providerId: 'tavily' })
  writeFileSync(join(directory, 'epoch'), nextEpoch)
  old.finish(successful)
  assert.equal(snapshots(directory).length, 0)
  stats.begin({ kind: 'search', providerId: 'tavily' }).finish(successful)
  assert.equal(aggregate(directory).get('search/tavily').checked, 1)
})

test('invalid or absent configuration and write errors never throw or redirect the request', context => {
  const { parent, directory } = fixture(context)
  assert.doesNotThrow(() => createPrivacyStats({ directory: null }).begin().finish(successful))
  assert.doesNotThrow(() => createPrivacyStats({ directory: 'relative' }).begin().finish(successful))
  writeFileSync(join(directory, 'epoch'), 'invalid')
  assert.doesNotThrow(() => createPrivacyStats({ directory }).begin().finish(successful))
  assert.equal(snapshots(directory).length, 0)
  writeFileSync(join(directory, 'epoch'), firstEpoch)
  const stats = createPrivacyStats({ directory })
  const pending = stats.begin({ providerId: 'relay' })
  renameSync(directory, join(parent, 'moved'))
  writeFileSync(directory, 'not a directory')
  assert.doesNotThrow(() => pending.finish(successful))
  assert.equal(readFileSync(directory, 'utf8'), 'not a directory')
})

test('only sanitized identifiers and numeric counters reach disk', context => {
  const { directory } = fixture(context)
  const stats = createPrivacyStats({ directory })
  const privateValue = 'private-password-that-must-never-be-written'
  for (const providerId of ['https://server.test/' + privateValue, '../escape', 'sk-' + 'z'.repeat(40)]) {
    stats.begin({ kind: 'search', providerId, name: privateValue }).finish({ ...successful, payload: privateValue, apiKey: privateValue })
  }
  const snapshot = snapshots(directory)[0]
  assert.equal(snapshot.rows.length, 1)
  assert.equal(snapshot.rows[0].providerId, 'unknown')
  assert.equal(snapshot.rows[0].checked, 3)
  const persisted = JSON.stringify(snapshot)
  assert.ok(!persisted.includes(privateValue))
  assert.ok(!persisted.includes('server.test'))
  assert.ok(!persisted.includes('sk-'))
  assert.deepEqual(Object.keys(snapshot.rows[0]).sort(),
    ['kind', 'providerId', 'checked', 'maskedRequests', 'maskedValues', 'unchanged', 'disabled', 'failed'].sort())
})

test('model and search stay separate and excessive providers merge into bounded unknown rows', context => {
  const { directory } = fixture(context)
  const stats = createPrivacyStats({ directory })
  for (let index = 0; index < 260; index++) {
    stats.begin({ providerId: `provider-${index}` }).finish(successful)
    stats.begin({ kind: 'search', providerId: `provider-${index}` }).finish(successful)
  }
  const rows = snapshots(directory)[0].rows
  assert.ok(rows.length <= 256)
  assert.ok(rows.some(row => row.kind === 'model' && row.providerId === 'unknown'))
  assert.ok(rows.some(row => row.kind === 'search' && row.providerId === 'unknown'))
  assert.equal(rows.reduce((total, row) => total + row.checked, 0), 520)
})

test('large values saturate at safe integer and malformed occurrence counts cannot poison totals', context => {
  const { directory } = fixture(context)
  const stats = createPrivacyStats({ directory })
  for (const maskedValues of [Number.MAX_VALUE, 100, -2, NaN, Infinity, '100', 2.9]) {
    stats.begin({ providerId: 'relay' }).finish({ ok: true, enabled: true, maskedValues })
  }
  const row = snapshots(directory)[0].rows[0]
  assert.equal(row.checked, 7)
  assert.equal(row.maskedRequests, 3)
  assert.equal(row.unchanged, 4)
  assert.equal(row.maskedValues, Number.MAX_SAFE_INTEGER)
})

test('symlinked statistics root is refused', context => {
  const { parent, directory } = fixture(context)
  const linked = join(parent, 'linked')
  symlinkSync(directory, linked, process.platform === 'win32' ? 'junction' : 'dir')
  const stats = createPrivacyStats({ directory: linked })
  assert.doesNotThrow(() => stats.begin({ providerId: 'relay' }).finish(successful))
  assert.equal(snapshots(directory).length, 0)
})
