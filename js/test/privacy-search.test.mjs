import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createPrivacyFetch } from '../packages/bundle-android/privacy-fetch.mjs'
import { createPrivacyStats } from '../packages/bundle-android/privacy-stats.mjs'
import { searchEngine } from '../packages/plugin-search/search.js'

test('public engine transport masks the query and strips provider credentials', async () => {
  let received
  const transport = createPrivacyFetch({
    seed: Buffer.alloc(32, 21).toString('base64'),
    getConfig: () => ({ enabled: true, words: ['private-query-word'] }),
    fetch: async (url, init) => {
      received = { url: new URL(url), init }
      return new Response('<rss></rss>')
    },
  })
  await transport('https://www.bing.com/search?format=rss', {
    method: 'POST',
    headers: { authorization: 'Bearer synthetic-provider-secret', 'content-type': 'application/json' },
    body: JSON.stringify({ query: 'public private-query-word' }),
  }, { kind: 'search', providerId: 'bing', queryInUrl: true })
  assert.equal(received.init.method, 'GET')
  assert.equal(received.init.redirect, 'error')
  assert.equal(received.init.credentials, 'omit')
  assert.equal(received.init.body, undefined)
  assert.equal(received.init.headers.has('authorization'), false)
  assert.match(received.url.searchParams.get('q'), /\{\{DSH_VALUE_[a-f0-9]{24}\}\}/)
  assert.ok(!received.url.href.includes('private-query-word'))
})

test('public engine counts masked, unchanged and disabled requests without saving query text', async t => {
  const hook = Symbol.for('dsh.android.privacyFetch')
  const previous = globalThis[hook]
  const directory = mkdtempSync(join(tmpdir(), 'dsh-privacy-integration-'))
  t.after(() => {
    if (previous === undefined) delete globalThis[hook]
    else globalThis[hook] = previous
    rmSync(directory, { recursive: true, force: true })
  })
  const epoch = 'a'.repeat(32)
  writeFileSync(join(directory, 'epoch'), epoch)
  let enabled = true
  const marker = 'synthetic-private-search-term'
  const seen = []
  globalThis[hook] = createPrivacyFetch({ seed: Buffer.alloc(32, 13).toString('base64'),
    getConfig: () => ({ enabled, words: [marker] }), statistics: createPrivacyStats({ directory }),
    fetch: async (url, init) => {
      seen.push(new URL(url).searchParams.get('q'))
      assert.equal(init.method, 'GET')
      return new Response('<div class="result results_links"><a class="result__a" href="https://example.org/">source</a></div>')
    } })
  const query = marker + ' ' + marker
  await searchEngine(query)
  await searchEngine('public term')
  enabled = false
  await searchEngine(query)
  assert.equal(seen.length, 3)
  assert.ok(!seen[0].includes(marker))
  assert.equal(seen[2], query)
  const snapshot = readdirSync(directory).find(name => name.startsWith('counts-' + epoch + '-'))
  const persisted = readFileSync(join(directory, snapshot), 'utf8')
  assert.ok(!persisted.includes(marker) && !persisted.includes('{{DSH_VALUE_'))
  const [{ micros, ...counts }] = JSON.parse(persisted).rows
  assert.ok(Number.isSafeInteger(micros) && micros >= 0)
  assert.deepEqual(counts, { kind: 'search', providerId: 'ddg', checked: 2, maskedRequests: 1, maskedValues: 2,
    unchanged: 1, disabled: 1, failed: 0, measured: 2, tokens: 2, reused: 1, lookups: 0, hits: 0 })
})
