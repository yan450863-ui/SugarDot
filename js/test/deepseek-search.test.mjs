import test from 'node:test'
import assert from 'node:assert/strict'
import { apply } from '../packages/plugin-search/index.js'

test('retired provider and draft credentials cannot override a public probe', async t => {
  const hook = Symbol.for('dsh.android.privacyFetch')
  const previous = globalThis[hook]
  const env = { ...process.env }
  t.after(() => { globalThis[hook] = previous; process.env = env })
  let resolve
  apply({ web: { registerSearchProvider() {} }, on(_, fn) { resolve = fn }, effect() {} })
  const hits = []
  globalThis[hook] = async (url, init, meta) => {
    hits.push(new URL(url).hostname)
    assert.doesNotMatch(JSON.stringify([url, init, meta]), /draft-key|legacy-key/)
    return new Response('<rss></rss>')
  }
  process.env.DSH_ANDROID_SEARCH_KEY = 'legacy-key'
  process.env.DSH_ANDROID_SEARCH_CONFIG = JSON.stringify({ mode: 'auto', engineFallback: true })
  for (const source of ['deepseek-search', 'magpie', 'tavily']) {
    await resolve('android/search/test')({ requestId: source, query: 'Android', builtin: true, builtinOnly: true,
      config: { source, baseUrl: 'https://example.invalid' }, key: 'draft-key' })
  }
  assert.equal(hits.length, 6)
  assert.ok(hits.every(host => ['html.duckduckgo.com', 'www.bing.com'].includes(host)))
})
