import test from 'node:test'
import assert from 'node:assert/strict'
import { apply } from '../packages/plugin-search/index.js'

test('explicit Magpie uses the local unified upstream and never silently substitutes another provider', async t => {
  const env = ['DSH_MAGPIE_ONLY', 'DSH_MAGPIE_SOCKET', 'DSH_MAGPIE_LOCAL_TOKEN', 'DSH_ANDROID_SEARCH_CONFIG', 'DSH_ANDROID_SEARCH_KEY']
  const before = env.map(k => process.env[k])
  const hook = Symbol.for('dsh.android.privacyFetch')
  const beforeHook = globalThis[hook]
  t.after(() => {
    env.forEach((k, i) => { if (before[i] === undefined) delete process.env[k]; else process.env[k] = before[i] })
    if (beforeHook === undefined) delete globalThis[hook]; else globalThis[hook] = beforeHook
  })
  Object.assign(process.env, { DSH_MAGPIE_ONLY: '1', DSH_MAGPIE_SOCKET: 'fixture', DSH_MAGPIE_LOCAL_TOKEN: 'fixture', DSH_ANDROID_SEARCH_KEY: 'do-not-send' })
  const calls = []
  let ready = true
  let resolve
  let provider
  globalThis[hook] = async (url, request) => {
    calls.push(request.method)
    assert.equal(url, 'http://dsh-magpie.internal/android/search')
    assert.equal(new Headers(request.headers).has('authorization'), false)
    if (request.method === 'GET') return Response.json({ ready })
    return Response.json({ sources: [{ title: 'integration probe', url: 'https://example.org/magpie', cited_text: 'Magpie result' }] })
  }
  apply({ web: {
    registerSearchProvider(value) { provider = value },
    searchReadyWithProvider() { return true },
    async searchWithProvider() {
      calls.push('native')
      return { sources: [{ title: 'integration probe', url: 'https://example.org/native' }] }
    },
  }, on(name, callback) { if (name === 'sdk-extensions/resolve') resolve = callback }, effect() {} })
  const query = { query: 'integration probe', llmProvider: 'deepseek-account' }
  const set = (mode, first = false) => {
    process.env.DSH_ANDROID_SEARCH_CONFIG = JSON.stringify({ mode, engineFallback: mode === 'auto', builtinSelected: true, preferConfigured: first })
  }
  set('gateway')
  assert.equal((await provider.search(query)).sources[0].url, 'https://example.org/magpie')
  assert.deepEqual(calls.splice(0), ['GET', 'POST'])
  set('auto', true)
  assert.equal((await provider.search(query)).sources[0].url, 'https://example.org/magpie')
  assert.deepEqual(calls.splice(0), ['GET', 'POST'])
  set('auto')
  assert.equal((await provider.search(query)).sources[0].url, 'https://example.org/magpie')
  assert.deepEqual(calls.splice(0), ['GET', 'POST'])
  ready = false
  await assert.rejects(resolve('android/search/test')({ requestId: 'only-magpie', builtin: true, builtinOnly: true, maxResults: 3 }), { code: 'WEB_PROVIDER_UNAVAILABLE' })
  set('gateway')
  assert.equal(await provider.ready(query.llmProvider), false)
  await assert.rejects(provider.search(query), { code: 'WEB_PROVIDER_UNAVAILABLE' })
  assert.deepEqual(calls, ['GET', 'GET', 'GET'])
})
