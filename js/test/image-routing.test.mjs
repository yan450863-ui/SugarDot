import assert from 'node:assert/strict'
import { once } from 'node:events'
import { mkdtemp, readFile, readdir, rm } from 'node:fs/promises'
import { createServer } from 'node:http'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { createPrivacyFetch } from '../packages/bundle-android/privacy-fetch.mjs'
import { startImageGateway } from '../packages/plugin-image/gateway.js'
import { createImageService, normalizeConfig } from '../packages/plugin-image/image.js'
import { apply } from '../packages/plugin-image/index.js'

const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMB/axEY1sAAAAASUVORK5CYII=', 'base64')
const base64Field = 'b64_json'
const pngPayload = { data: [{ [base64Field]: png.toString('base64') }] }

async function httpFixture(context, handler) {
  const server = createServer(handler)
  const listening = once(server, 'listening')
  server.listen(0, '127.0.0.1')
  await listening
  context.after(async () => {
    server.closeAllConnections()
    await new Promise(resolve => server.close(resolve))
  })
  return `http://127.0.0.1:${server.address().port}`
}

function jsonReply(response, result) {
  response.writeHead(200, { 'Content-Type': 'application/json' })
  response.end(JSON.stringify(result))
}

const post = (base, payload, key = 'test-image-caller') => fetch(`${base}/v1/images/generations`, {
  method: 'POST', headers: { Authorization: `Bearer ${key}`, 'Content-Type': 'application/json' }, body: JSON.stringify(payload),
})

test('gateway uses default and explicit sources with independent credentials and a live model list', async context => {
  const requests = []
  const fixtures = []
  for (const [index, how] of ['inline', 'url'].entries()) {
    fixtures.push(await httpFixture(context, async (request, response) => {
      if (request.method === 'GET') {
        requests.push({ index, path: request.url, auth: request.headers.authorization })
        response.writeHead(200, { 'Content-Type': 'image/png' })
        return response.end(png)
      }
      const chunks = []
      for await (const chunk of request) chunks.push(chunk)
      requests.push({ index, path: request.url, auth: request.headers.authorization, body: JSON.parse(Buffer.concat(chunks).toString()) })
      jsonReply(response, how === 'inline' ? pngPayload : { data: [{ url: '/file.png?signature=fixture' }] })
    }))
  }
  const routes = [
    { id: 'relay-a/first', model: 'first', baseUrl: `${fixtures[0]}/v1`, key: 'fixture-image-upstream-a' },
    { id: 'magpie/b/second', model: 'b/second', baseUrl: `${fixtures[1]}/v1/images/generations`, key: 'fixture-image-upstream-b' },
  ]
  const patch = { routes, gatewayKey: 'test-image-caller', gatewayEnabled: true, defaultModel: routes[0].id }
  let config = normalizeConfig(patch)
  const gateway = await startImageGateway(() => config, createImageService({ getTransport: () => fetch }), 0)
  context.after(() => gateway.close())
  const gatewayBase = `http://127.0.0.1:${gateway.port}`
  const denied = await post(gatewayBase, { prompt: 'A pencil' }, 'wrong-key')
  assert.equal(denied.status, 401)
  assert.equal(requests.length, 0)
  const models = await fetch(`${gatewayBase}/v1/models`, { headers: { Authorization: 'Bearer test-image-caller' } })
  assert.deepEqual((await models.json()).data.map(row => row.id), routes.map(route => route.id))
  const first = await post(gatewayBase, { prompt: 'A pencil' })
  assert.equal(first.status, 200)
  assert.equal((await first.json()).data[0][base64Field], pngPayload.data[0][base64Field])
  assert.deepEqual(requests[0], { index: 0, path: '/v1/images/generations', auth: `Bearer ${routes[0].key}`, body: { prompt: 'A pencil', model: 'first', n: 1 } })
  const explicit = await post(gatewayBase, { prompt: 'A ball', model: routes[1].id, size: '1024x1024' })
  assert.equal(explicit.status, 200)
  assert.equal((await explicit.json()).data[0][base64Field], pngPayload.data[0][base64Field])
  assert.deepEqual(requests[1], { index: 1, path: '/v1/images/generations', auth: `Bearer ${routes[1].key}`, body: { prompt: 'A ball', model: 'b/second', size: '1024x1024', n: 1 } })
  assert.deepEqual(requests[2], { index: 1, path: '/file.png?signature=fixture', auth: undefined })
  config = normalizeConfig({ ...patch, defaultModel: routes[1].id })
  assert.equal((await post(gatewayBase, { prompt: 'A pen' })).status, 200)
  assert.equal(requests[3].index, 1)
  config = normalizeConfig({ ...patch, routes: [routes[0]], defaultModel: routes[1].id })
  const unavailable = await post(gatewayBase, { prompt: 'A pen' })
  assert.equal(unavailable.status, 404)
  assert.equal((await unavailable.json()).error.code, 'image_model_unavailable')
  config = normalizeConfig({ ...patch, defaultModel: undefined })
  const noDefault = await post(gatewayBase, { prompt: 'A pen' })
  assert.equal((await noDefault.json()).error.code, 'image_default_required')
  assert.equal(requests.length, 5)
})

test('image privacy masks the prompt and leaves upstream model, authentication and image data intact', async context => {
  const requests = []
  const baseUrl = await httpFixture(context, async (request, response) => {
    const chunks = []
    for await (const chunk of request) chunks.push(chunk)
    requests.push({ auth: request.headers.authorization, body: JSON.parse(Buffer.concat(chunks).toString()) })
    jsonReply(response, pngPayload)
  })
  const phrase = 'synthetic-private-image-term'
  const config = normalizeConfig({ defaultModel: `relay/${phrase}`, routes: [
    { id: `relay/${phrase}`, model: phrase, baseUrl, key: 'fixture-routing-key' },
  ] })
  const transport = createPrivacyFetch({ seed: () => Buffer.alloc(32, 22).toString('base64'),
    getConfig: () => ({ enabled: true, words: [phrase] }) })
  const generate = createImageService({ getTransport: () => transport })
  const image = await generate(config, { prompt: `Draw ${phrase}` })
  assert.deepEqual(image, { bytes: png, extension: 'png' })
  assert.equal(requests[0].body.model, phrase)
  assert.match(requests[0].body.prompt, /\{\{DSH_VALUE_[a-f0-9]{24}\}\}/)
  assert.ok(!requests[0].body.prompt.includes(phrase))
  assert.equal(requests[0].auth, 'Bearer fixture-routing-key')
  await assert.rejects(createImageService({ getTransport: () => undefined })(config, { prompt: phrase }), { code: 'image_privacy_unavailable' })
  assert.equal(requests.length, 1)
})

test('a failed source performs a single call and never exposes the upstream body', async () => {
  let calls = 0
  const config = normalizeConfig({ defaultModel: 'one/image', routes: [
    { id: 'one/image', model: 'image', baseUrl: 'https://example.test/v1' },
    { id: 'two/image', model: 'image', baseUrl: 'https://other.example.test/v1' },
  ] })
  const generate = createImageService({ getTransport: () => () => {
    calls++
    return new Response('private-upstream-debug-message', { status: 429 })
  } })
  await assert.rejects(generate(config, { prompt: 'a' }), error => error.status === 429 && !error.message.includes('private-upstream-debug-message'))
  assert.equal(calls, 1)
})

test('a cross-origin local image reference is refused without downloading it', async context => {
  let received = 0
  const target = await httpFixture(context, (_request, response) => { received++; response.end(png) })
  const baseUrl = await httpFixture(context, (_request, response) => jsonReply(response, { data: [{ url: `${target}/private.png` }] }))
  const config = normalizeConfig({ defaultModel: 'relay/a', routes: [{ id: 'relay/a', model: 'a', baseUrl }] })
  await assert.rejects(createImageService({ getTransport: () => fetch })(config, { prompt: 'a' }), { code: 'invalid_image_response' })
  assert.equal(received, 0)
})

test('private configure RPC adds the chat tool and saves a clickable file in the active session directory', async context => {
  const folder = await mkdtemp(join(tmpdir(), 'dsh-image-tool-'))
  const requests = []
  const baseUrl = await httpFixture(context, (_request, response) => { requests.push(response); jsonReply(response, pngPayload) })
  const privacyHook = Symbol.for('dsh.android.privacyFetch')
  const previous = globalThis[privacyHook]
  globalThis[privacyHook] = fetch
  let resolveMethod, dispose, tool
  context.after(async () => { globalThis[privacyHook] = previous; dispose?.(); await rm(folder, { recursive: true }) })
  apply({
    workingDirectory: { get: id => id === 'chat-1' ? folder : undefined },
    tools: { register: definition => { tool = definition; return () => { tool = undefined } } },
    on: (event, handler) => { if (event === 'sdk-extensions/resolve') resolveMethod = handler },
    effect: factory => { dispose = factory() },
  })
  assert.equal(tool, undefined)
  const configure = resolveMethod('android/image/configure')
  assert.deepEqual(await configure({ defaultModel: 'relay/image', routes: [{ id: 'relay/image', model: 'image', baseUrl }] }), { imageRegistered: true, gatewayListening: false })
  assert.equal(tool.name, 'generate_image')
  await assert.rejects(tool.execute({ prompt: 'A tree' }, { agent: { session: 'unknown' } }), { code: 'image_workspace_unavailable' })
  assert.equal(requests.length, 0)
  const artifact = await tool.execute({ prompt: 'A tree' }, { agent: { session: 'chat-1' } })
  assert.match(artifact.path, /^image-[\da-f-]+\.png$/)
  assert.match(tool.output.render({}, artifact)[0].text, /\]\(\.\/image-/)
  assert.deepEqual(await readdir(folder), [artifact.path])
  assert.deepEqual(await readFile(join(folder, artifact.path)), png)
  await configure({ routes: [] })
  assert.equal(tool, undefined)
})

test('private configure RPC switches the loopback gateway on, rotates its key, and releases the port', async context => {
  let resolveMethod, dispose, gateway
  const host = {
    on: (event, handler) => { if (event === 'sdk-extensions/resolve') resolveMethod = handler },
    effect: factory => { dispose = factory() },
  }
  apply(host, { startGateway: async (current, generate) => {
    gateway = await startImageGateway(current, generate, 0)
    return gateway
  } })
  context.after(() => dispose?.())
  const configure = resolveMethod('android/image/configure')
  assert.deepEqual(await configure({ gatewayEnabled: true }), { imageRegistered: false, gatewayListening: false, gatewayError: 'missing_gateway_key' })
  assert.deepEqual(await configure({ gatewayEnabled: true, gatewayKey: 'image-fixture-first' }), { imageRegistered: false, gatewayListening: true })
  const firstPort = gateway.port
  const list = (port, key) => fetch(`http://127.0.0.1:${port}/v1/models`, { headers: { Authorization: `Bearer ${key}` } })
  assert.equal((await list(firstPort, 'image-fixture-first')).status, 200)
  assert.deepEqual(await configure({ gatewayEnabled: true, gatewayKey: 'image-fixture-next' }), { imageRegistered: false, gatewayListening: true })
  assert.equal((await list(gateway.port, 'image-fixture-first')).status, 401)
  assert.equal((await list(gateway.port, 'image-fixture-next')).status, 200)
  const secondPort = gateway.port
  assert.deepEqual(await configure({ gatewayEnabled: false }), { imageRegistered: false, gatewayListening: false })
  await assert.rejects(list(secondPort, 'image-fixture-next'))
})

test('image tool registration is independent of HTTP and recovers on reconfiguration', async t => {
  let rpc, tool
  apply({
    tools: { get: () => tool, register(def) { tool = def; return () => { tool = undefined } } },
    on(event, handler) { if (event === 'sdk-extensions/resolve') rpc = handler },
    effect(factory) { t.after(factory()) },
  })
  const configure = rpc('android/image/configure')
  const status = rpc('android/image/status')
  const config = { routes: [{ id: 'relay/image', model: 'image', baseUrl: 'https://example.org' }] }
  assert.equal((await configure(config)).imageRegistered, true)
  const original = tool
  await configure(config)
  assert.equal(tool, original)
  tool = undefined
  assert.equal(status().imageRegistered, false)
  assert.equal((await configure(config)).imageRegistered, true)
  assert.equal((await configure({ routes: [] })).imageRegistered, false)
})
