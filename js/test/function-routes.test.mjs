import test from 'node:test'
import assert from 'node:assert/strict'
import { apply } from '../packages/plugin-search/index.js'
import { apply as applyMedia } from '../packages/plugin-image/index.js'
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
  const chat = { provider: 'magpie-core-a', model: 'a/1' }
  apply({web:{registerSearchProvider(value) { provider = value }},on(){},effect(){},
    get: () => ({ currentInitiator: () => ({ session: { requestContext: () => chat } }) }) })
  process.env.DSH_FUNCTION_ROUTES = JSON.stringify({ search: ['a/1'] })
  await assert.rejects(provider.search({query:'route check'}), {code:'WEB_RATE_LIMITED'})
  assert.deepEqual(calls.splice(0), ['a/1'])
  process.env.DSH_FUNCTION_ROUTES = JSON.stringify({ search: ['a/1', 'a/2', 'b/1'] })
  assert.equal((await provider.search({query:'route check'})).sources.length, 1)
  assert.deepEqual(calls.splice(0), ['a/1','a/2'])
  process.env.DSH_FUNCTION_ROUTES = JSON.stringify({ search: ['b/1'], searchChatModels: ['a/1'] })
  await provider.search({query:'route check', llmProvider: chat.provider})
  assert.deepEqual(calls.splice(0), ['a/1', 'b/1'])
  chat.model = 'a/unsupported'
  await provider.search({query:'route check', llmProvider: chat.provider})
  assert.deepEqual(calls, ['b/1'])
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
  const previous = process.env.DSH_VIDEO_ENABLED
  process.env.DSH_VIDEO_ENABLED = '1'
  t.after(() => {
    if (previous === undefined) delete process.env.DSH_VIDEO_ENABLED
    else process.env.DSH_VIDEO_ENABLED = previous
  })
  let resolveMethod
  const tools = new Map()
  applyMedia({ workingDirectory: { get: () => root },
    tools: { register(definition) {
      assert.ok(!tools.has(definition.name))
      tools.set(definition.name, definition)
      return () => tools.delete(definition.name)
    } },
    on(event, handler) { if (event === 'sdk-extensions/resolve') resolveMethod = handler },
    effect(factory) { t.after(factory()) },
  })
  assert.deepEqual([...tools.keys()], ['generate_video'])
  const configure = resolveMethod('android/video/configure')
  assert.deepEqual(configure({ enabled: false }), { enabled: false })
  assert.equal(tools.size, 0)
  configure({ enabled: true })
  await resolveMethod('android/image/configure')({ routes: [] })
  assert.throws(() => resolveMethod('android/image/configure')({ routes: [null] }))
  const tool = tools.get('generate_video')
  const result = await tool.execute({prompt:'fixture'}, {})
  const file = join(root, result.path)
  try { assert.equal(await readFile(file,'utf8'), 'fixture') } finally { await unlink(file) }
  assert.deepEqual(calls, ['POST','GET','GET'])
})

test('video reports a terminal state without resubmitting the job', async t => {
  const root = await mkdtemp(join(tmpdir(), 'route-video-failure-'))
  const prev = globalThis[hook]
  t.after(async () => { globalThis[hook] = prev; await rmdir(root) })
  const { videoTool } = await import('../packages/plugin-image/index.js')
  const calls = []
  globalThis[hook] = async (_url, init) => {
    calls.push(init.method)
    return init.method === 'POST' ? Response.json({ id: 'video_fixture.123' }) : Response.json({ status: 'expired' })
  }
  await assert.rejects(videoTool({ workingDirectory: { get: () => root } }).execute({ prompt: 'fixture' }, {}), /expired/)
  assert.deepEqual(calls, ['POST', 'GET'])
})
