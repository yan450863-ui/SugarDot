import test from 'node:test'
import assert from 'node:assert/strict'
import { apply } from '../packages/plugin-search/index.js'

test('unavailable public sources never fall back to the integrated gateway', async t => {
  const hook = Symbol.for('dsh.android.privacyFetch')
  const previous = globalThis[hook]
  const env = { ...process.env }
  t.after(() => { globalThis[hook] = previous; process.env = env })
  Object.assign(process.env, { DSH_MAGPIE_ONLY: '1', DSH_MAGPIE_SOCKET: 'fixture', DSH_MAGPIE_LOCAL_TOKEN: 'fixture',
    DSH_ANDROID_SEARCH_CONFIG: JSON.stringify({ mode: 'auto', engineFallback: true, builtinSelected: true, preferConfigured: true }) })
  const hits = []
  globalThis[hook] = async url => {
    hits.push(new URL(url).hostname)
    return new Response('unavailable', { status: 503 })
  }
  let provider
  apply({ web: { registerSearchProvider(v) { provider = v } }, on() {}, effect() {} })
  assert.equal(await provider.ready(), true)
  assert.deepEqual(hits, [])
  await assert.rejects(provider.search({ query: 'Android' }), { code: 'WEB_SEARCH_ENGINE_UNAVAILABLE' })
  assert.deepEqual(hits, ['html.duckduckgo.com', 'www.bing.com'])
})
