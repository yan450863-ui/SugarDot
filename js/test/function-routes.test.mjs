import test from 'node:test'
import assert from 'node:assert/strict'
import { apply } from '../packages/plugin-search/index.js'
import { videoTool } from '../packages/plugin-image/index.js'
import { isMagpieModelUrl } from '../packages/bundle-android/magpie-transport.mjs'
import { mkdtemp, readFile, unlink, rmdir } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'

const hook = Symbol.for('dsh.android.privacyFetch')
test('ordered search respects a single locked target and only falls back in auto', async t => {
  const env = { ...process.env }
  const prev = globalThis[hook]
  t.after(() => { globalThis[hook] = prev; process.env = env })
  Object.assign(process.env, { DSH_ANDROID_SEARCH_CONFIG: JSON.stringify({ mode: 'auto', engineFallback: true }),
    DSH_MAGPIE_ONLY: '1', DSH_MAGPIE_SOCKET: 'fixture', DSH_MAGPIE_LOCAL_TOKEN: 'fixture' })
  let provider
  const calls = []
  globalThis[hook] = async (_, init) => {
    const { target } = JSON.parse(init.body)
    calls.push(target)
    return target === 'a/1' ? Response.json({code:'rate_limited'}, { status: 429 }) :
      Response.json({sources:[{title:'route check',url:'https://example.org/result',cited_text:'route check'}]})
  }
  apply({web:{registerSearchProvider(p) { provider = p }},on(){},effect(){}})
  process.env.DSH_FUNCTION_ROUTES = JSON.stringify({ search: ['a/1'] })
  await assert.rejects(provider.search({query:'route check'}), {code:'WEB_RATE_LIMITED'})
  assert.deepEqual(calls.splice(0), ['a/1'])
  process.env.DSH_FUNCTION_ROUTES = JSON.stringify({ search: ['a/1', 'a/2', 'b/1'] })
  assert.equal((await provider.search({query:'route check'})).sources.length, 1)
  assert.deepEqual(calls, ['a/1','a/2'])
})

test('video submits once and retrieves the same job through the local transport', async t => {
  const root = await mkdtemp(join(tmpdir(), 'route-video-'))
  const prev = globalThis[hook]
  t.after(async () => { globalThis[hook] = prev; await rmdir(root) })
  const calls = []
  globalThis[hook] = async (url, init) => {
    assert.ok(isMagpieModelUrl(url))
    calls.push(init.method)
    if (url.endsWith('/videos')) return Response.json({id:'video_fixture.123'})
    if (url.endsWith('/video_fixture.123')) return Response.json({status:'completed'})
    assert.ok(url.endsWith('/video_fixture.123/content'))
    return new Response('fixture')
  }
  const tool = videoTool({ workingDirectory: { get: () => root } })
  const result = await tool.execute({prompt:'fixture'}, {})
  const file = join(root, result.path)
  try { assert.equal(await readFile(file,'utf8'), 'fixture') } finally { await unlink(file) }
  assert.deepEqual(calls, ['POST','GET','GET'])
})
