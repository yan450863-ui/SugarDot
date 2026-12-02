import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { createServer as createSocketServer } from 'node:net'
import { once } from 'node:events'
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { createLinuxModelFixture, linuxShellCommand } from './fixtures/linux-model.mjs'

assert.equal(process.platform, 'linux', 'Run this script with the guest Linux Node.js')
const engineDir = resolve(process.argv[2] ?? process.env.E2E_ENGINE_DIR ?? '')
const root = mkdtempSync(join(process.env.TMPDIR || tmpdir(), 'dsh-linux-smoke-'))
const home = join(root, 'home')
const dshHome = join(root, 'dsh')
const temporary = join(root, 'tmp')
for (const directory of [home, temporary, join(dshHome, 'android')]) mkdirSync(directory, { recursive: true })
const approvals = []
const events = []
const invocations = []
const requests = []
const bridgeName = `dsh-smoke-${process.pid}-${Date.now()}`
let engine
let stderr = ''
let modelStep = 0

function createRpc(readable, writable, onRequest, onNotify = () => {}) {
  let buffer = ''
  let sequence = 0
  const pending = new Map()
  const send = message => writable.write(JSON.stringify(message) + '\n')
  readable.setEncoding('utf8')
  readable.on('data', chunk => {
    buffer += chunk
    let newline
    while ((newline = buffer.indexOf('\n')) >= 0) {
      const line = buffer.slice(0, newline)
      buffer = buffer.slice(newline + 1)
      if (!line.trim()) continue
      let message
      try { message = JSON.parse(line) } catch { continue }
      if (message.method && message.id !== undefined) {
        Promise.resolve().then(() => onRequest(message.method, message.params)).then(
          result => send({ jsonrpc: '2.0', id: message.id, result }),
          error => send({ jsonrpc: '2.0', id: message.id, error: { code: -32000, message: error.message } }),
        )
      } else if (message.method) onNotify(message.method, message.params)
      else {
        const response = pending.get(message.id)
        if (!response) continue
        pending.delete(message.id)
        clearTimeout(response.timer)
        if (message.error) response.reject(new Error(message.error.message))
        else response.resolve(message.result)
      }
    }
  })
  return {
    request(method, params = {}, timeout = 90_000) {
      const id = ++sequence
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          pending.delete(id)
          reject(new Error(`${method} timed out\n${stderr.slice(-4000)}`))
        }, timeout)
        pending.set(id, { resolve, reject, timer })
        send({ jsonrpc: '2.0', id, method, params })
      })
    },
  }
}

const steps = [
  { name: 'bash', args: { command: linuxShellCommand, description: 'Verify Linux tools and write a test file' } },
  { name: 'load_tools', args: { names: ['device_probe'] } },
  { name: 'device_probe', args: { value: 'bridge-ok' } },
]
const model = createLinuxModelFixture({
  selectTool(parsed) {
    const isSmoke = JSON.stringify(parsed.messages).includes('[linux-runtime-smoke]') && parsed.tools?.length > 0
    if (!isSmoke) return undefined
    requests.push(parsed)
    return steps[modelStep++]
  },
})
const sockets = new Set()
const bridge = createSocketServer(socket => {
  sockets.add(socket)
  socket.on('close', () => sockets.delete(socket))
  createRpc(socket, socket, async (method, params) => {
    if (method === 'capability/list') return { tools: [{
      name: 'device_probe', group: 'files', risk: 'write', needsUnlock: false,
      description: 'Write a test marker through the Android capability bridge.', timeoutMs: 10_000,
      inputSchema: { type: 'object', properties: { value: { type: 'string' } }, required: ['value'] },
    }] }
    if (method === 'capability/invoke') {
      assert.equal(params.tool, 'device_probe')
      invocations.push(params)
      writeFileSync(join(home, 'bridge-smoke.txt'), params.args.value)
      return { ok: true, content: [{ type: 'text', text: 'Bridge marker written' }] }
    }
    if (method === 'experience/turn') return { reflect: false }
    throw new Error(`Unexpected bridge method ${method}`)
  })
})

try {
  model.listen(0, '127.0.0.1')
  await once(model, 'listening')
  bridge.listen({ path: '\0' + bridgeName })
  await once(bridge, 'listening')
  const baseURL = `http://127.0.0.1:${model.address().port}/v1`
  assert.equal((await (await fetch(baseURL + '/models')).json()).data[0].id, 'linux-smoke')
  writeFileSync(join(dshHome, 'android', 'app-layer.patch.yml'), [
    '- id: llm-service-lite',
    `  config: ${JSON.stringify({ providers: { smoke: {
      displayName: 'Local smoke', interfaceType: 'openai-chat-completions', baseURL,
      apiKeyEnv: 'DSH_ANDROID_KEY_SMOKE', includeUsage: true,
      models: [{ id: 'linux-smoke', contextWindow: 131072, defaults: { maxTokens: 4096 } }],
    } } })}`,
    '- id: tool-web',
    '  config: {"search":false,"fetch":false,"searchTimeoutMs":60000}',
    '',
  ].join('\n'))
  const childEnv = {
    ...process.env, HOME: home, DSH_HOME: dshHome, TMPDIR: temporary, SHELL: '/bin/bash', LANG: 'C.UTF-8',
    DSH_RUNTIME: 'linux', DSH_NODE_BIN: process.execPath, DSH_BRIDGE_SOCKET: bridgeName,
    DSH_ANDROID_KEY_SMOKE: 'local-test-only', DSH_ANDROID_LOCALE: 'en-US', DSH_TELEMETRY_DISABLED: '1',
    DSH_ANDROID_PACKAGE: 'io.github.jackwener.dsh',
  }
  delete childEnv.DSH_NATIVE_DIR
  delete childEnv.DSH_BRIDGE_FD
  delete childEnv.DEEPSEEK_API_KEY
  const entry = join(engineDir, 'node_modules/@dsh-android/bundle-android/main.mjs')
  engine = spawn(process.execPath, ['--expose-internals', entry], { cwd: home, env: childEnv, stdio: ['pipe', 'pipe', 'pipe'] })
  engine.stderr.setEncoding('utf8')
  engine.stderr.on('data', chunk => { stderr += chunk })
  engine.on('error', error => { stderr += error.stack })
  const exited = once(engine, 'exit')
  const sdk = createRpc(engine.stdout, engine.stdin, async (method, params) => {
    assert.equal(method, 'approval/request')
    approvals.push(params)
    return { outcome: 'allowed-once' }
  }, (method, params) => { if (method === 'session.event') events.push(params) })
  await sdk.request('account/state')
  const initialized = await sdk.request('initialize', {
    cwd: home, provider: 'smoke', model: 'linux-smoke', approvalRequests: true, capabilities: { userQuestions: true },
  })
  assert.equal(initialized.serverInfo.name, 'deepseek-harness-sdk-runtime')
  await sdk.request('session/prompt', { sessionId: 'linux-smoke', contentBlocks: [{
    type: 'text', text: '[linux-runtime-smoke] Write test files with Bash and then call device_probe. This is an authorized local test.',
  }] })
  await sdk.request('session/wait', { sessionId: 'linux-smoke' }, 120_000)
  assert.equal(readFileSync(join(home, 'linux-smoke.txt'), 'utf8'), 'linux-ok\n')
  assert.equal(readFileSync(join(home, 'bridge-smoke.txt'), 'utf8'), 'bridge-ok')
  const toolResults = events.filter(event => event.event?.type === 'tool/result').map(event => JSON.stringify(event.event.data))
  assert.ok(toolResults.some(result => result.includes('bash=') && result.includes('42') && result.includes('git version') && result.includes('apt ')),
    'Bash, Python, Git and apt output must reach the SDK')
  assert.equal(invocations.length, 1)
  assert.ok(approvals.some(request => request.toolName === 'device_probe'), 'Bridge write must request approval')
  assert.ok(requests.length >= 4, 'Model must receive each tool result and stream the final answer')
  assert.ok(JSON.stringify(events).includes('Linux smoke complete'), 'Final streamed text must reach SDK')
  const requireEngine = createRequire(join(engineDir, 'package.json'))
  const sharp = requireEngine('sharp')
  const png = await sharp({ create: { width: 2, height: 2, channels: 3, background: 'red' } }).png().toBuffer()
  assert.ok(png.length > 0)
  await sdk.request('shutdown', {}, 15_000)
  const timeout = setTimeout(() => engine.kill('SIGKILL'), 10_000)
  const [code, signal] = await exited
  clearTimeout(timeout)
  assert.equal(signal, null, 'Engine must exit without being killed')
  assert.equal(code, 0)
  console.log(JSON.stringify({ result: 'PASS', arch: process.arch, node: process.version, root,
    checks: ['models', 'account', 'initialize', 'stream', 'bash', 'python', 'git', 'apt', 'abstract-bridge', 'approval', 'sharp', 'shutdown'] }))
} catch (error) {
  console.error(error.stack)
  console.error(stderr.slice(-12000))
  process.exitCode = 1
} finally {
  if (engine && engine.exitCode === null && engine.signalCode === null) engine.kill('SIGKILL')
  for (const socket of sockets) socket.destroy()
  bridge.close()
  model.closeAllConnections()
  model.close()
  writeFileSync(join(root, 'engine.log'), stderr)
  writeFileSync(join(root, 'events.json'), JSON.stringify(events, null, 2))
  writeFileSync(join(root, 'requests.json'), JSON.stringify(requests, null, 2))
  console.log(`Smoke records: ${root}`)
}
