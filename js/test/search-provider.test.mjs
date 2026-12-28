import test from 'node:test'
import assert from 'node:assert/strict'
import { apply } from '../packages/plugin-search/index.js'

const hook = Symbol.for('dsh.android.privacyFetch')
function fixture(t, transport) {
  const original = globalThis[hook]
  const previous = process.env.DSH_ANDROID_SEARCH_CONFIG
  t.after(() => {
    if (previous === undefined) delete process.env.DSH_ANDROID_SEARCH_CONFIG
    else process.env.DSH_ANDROID_SEARCH_CONFIG = previous
    if (original === undefined) delete globalThis[hook]
    else globalThis[hook] = original
  })
  process.env.DSH_ANDROID_SEARCH_CONFIG = JSON.stringify({ mode: 'auto', engineFallback: true, maxResults: 6 })
  globalThis[hook] = transport
  let provider, resolve, dispose
  const services = new Map()
  apply({ web: { registerSearchProvider(v) { provider = v } }, provide: (key, fn) => services.set(key, fn),
    on(name, fn) { if (name === 'sdk-extensions/resolve') resolve = fn }, effect(fn) { dispose = fn() } })
  return { provider, services, dispose, probe: resolve('android/search/test'), cancel: resolve('android/search/cancel') }
}

test('missing, malformed and legacy settings disable chat and probes without a request', async t => {
  let calls = 0
  const { provider, services, probe } = fixture(t, () => { calls++ })
  for (const value of [undefined, '{', '{}', '{"mode":"gateway"}', '{"mode":"independent"}', '{"mode":"auto","engineFallback":false}']) {
    if (value === undefined) delete process.env.DSH_ANDROID_SEARCH_CONFIG
    else process.env.DSH_ANDROID_SEARCH_CONFIG = value
    assert.equal(provider.available(), false)
    assert.equal(await provider.ready(), false)
    assert.deepEqual(await services.get('androidSearchStatus')(), { reason: 'disabled' })
    await assert.rejects(provider.search({ query: 'Android' }), { code: 'WEB_PROVIDER_UNAVAILABLE' })
    await assert.rejects(probe({ requestId: 'disabled', builtin: true, publicOnly: true }), { code: 'WEB_PROVIDER_UNAVAILABLE' })
  }
  assert.equal(calls, 0)
})

test('public search uses the same ranking and limits for chat and test', async t => {
  const { provider, services, probe } = fixture(t, async () => new Response('<rss>' + Array.from({ length: 8 }, (_, i) =>
    '<item><title>public test ' + i + '</title><link>https://source' + i + '.org/</link></item>').join('') + '</rss>'))
  assert.equal(await provider.ready(), true)
  assert.equal(services.get('androidSearchOptions')({}, ['public test']).n, 6)
  const result = await provider.search({ query: 'public test' })
  assert.equal(result.sources.length, 6)
  assert.deepEqual(await probe({ requestId: 'same', query: 'public test' }), result)
  const session = {}
  services.get('androidRecordSearch')(session, result.sources)
  assert.equal(services.get('androidRecentSearch')(session), result.sources)
  assert.equal(services.get('androidRecentSearch')({}), undefined)
  await assert.rejects(probe({ requestId: 'bad', maxResults: 21 }), { code: 'WEB_SEARCH_INVALID_QUERY' })
  await assert.rejects(probe({ requestId: '' }), /requestId/)
})

test('probe cancellation, SDK lifetime and unload abort outstanding transport and release IDs', async t => {
  const signals = []
  const { probe, cancel, dispose } = fixture(t, async (_, { signal }) => {
    signals.push(signal)
    await new Promise((_, reject) => signal.addEventListener('abort', () => reject(signal.reason), { once: true }))
  })
  const params = { requestId: 'cancel', query: 'public test' }
  for (const stop of ['cancel', 'lifetime', 'dispose']) {
    const controller = new AbortController()
    const running = probe(params, controller.signal)
    await assert.rejects(probe(params), /正在运行/)
    if (stop === 'cancel') assert.deepEqual(cancel(params), { cancelled: true })
    else if (stop === 'lifetime') controller.abort()
    else dispose()
    await assert.rejects(running, { name: 'AbortError' })
    assert.equal(signals.at(-1).aborted, true)
    assert.equal(cancel(params).cancelled, false)
  }
})

test('public search fails closed without the privacy hook', async t => {
  const { provider } = fixture(t, undefined)
  await assert.rejects(provider.search({ query: 'public test' }), { code: 'WEB_PRIVACY_UNAVAILABLE' })
})
