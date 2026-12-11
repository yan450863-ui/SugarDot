import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createInterface } from 'node:readline'
import { test } from 'node:test'
import { setupMainMemory } from '../packages/plugin-workspace/main-memory.js'
import { mainId } from '../packages/plugin-workspace/session-policy.js'

const executable = process.env.SUGARDOT_MEMORY_EXECUTABLE

test('embedded memory keeps explicit changes after process restarts and purges forgotten notes', { skip: !executable, timeout: 15_000 }, async t => {
  const home = await mkdtemp(join(tmpdir(), 'sugardot-memory-storage-'))
  const runtime = join(home, 'android')
  await mkdir(runtime)
  const database = join(home, 'db')
  await mkdir(database)
  const endpoint = join(runtime, 'lease.json')
  let processNumber = 0
  let stopActive
  t.after(async () => {
    await stopActive?.()
    await rm(home, { recursive: true, force: true })
  })

  async function start() {
    const tokenFile = join(home, `token-${++processNumber}`)
    const child = spawn(executable, ['--app-child', '--port', '0', '--data-dir', database, '--token-file', tokenFile],
      { cwd: home, windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] })
    let error = ''
    child.stderr.setEncoding('utf8').on('data', chunk => { error = (error + chunk).slice(-500) })
    const closed = once(child, 'close')
    stopActive = async () => {
      child.stdin.end()
      const timer = setTimeout(() => child.kill(), 1_500)
      try { await closed } finally { clearTimeout(timer); stopActive = undefined }
    }
    const lines = createInterface({ input: child.stdout })
    const firstLine = once(lines, 'line', { signal: AbortSignal.timeout(5_000) })
    const [line] = await Promise.race([firstLine, closed.then(([code]) => { throw new Error(`Memory exited before ready (${code}): ${error.trim()}`) })])
    lines.close()
    const port = Number(/^SugarDot Memory http:\/\/127\.0\.0\.1:(\d+)\/$/.exec(line)?.[1])
    assert.ok(port)
    const token = (await readFile(tokenFile, 'utf8')).trim()
    await writeFile(endpoint, JSON.stringify({ port, token }))
    await rm(tokenFile)

    let preStep, prompt, tool
    setupMainMemory({ on: (name, callback) => { if (name === 'agent/pre-step') preStep = callback },
      tools: { register: definition => { tool = definition } }, systemPrompt: { context: definition => { prompt = definition } },
    }, home, { endpoint })
    const agent = { session: { id: mainId, header: {} } }
    return {
      async prepare(text) {
        await preStep({ agent, messages: [{ role: 'user', source: { kind: 'user' }, content: [{ type: 'text', text }] }] }, () => {})
        return prompt.text({ agent })
      },
      execute: () => tool.execute({}, { agent }),
      async scope(id) {
        const response = await fetch(`http://127.0.0.1:${port}/v1/surface?scope_id=${id}`, { headers: { authorization: `Bearer ${token}` } })
        assert.ok(response.ok)
        return (await response.json()).surface.entries
      },
    }
  }

  const first = await start()
  await first.prepare('请记住：我喜欢蓝色测试标签')
  assert.match(await first.execute(), /saved in surface memory/)
  const [original] = await first.scope(mainId)
  assert.equal(original.text, '我喜欢蓝色测试标签')
  assert.deepEqual(await first.scope('12345678-1234-1234-1234-123456789abc'), [])
  await stopActive()

  const second = await start()
  assert.doesNotMatch(await second.prepare('你好'), /蓝色测试标签/)
  assert.match(await second.prepare('设计测试标签'), /蓝色测试标签/)
  await second.prepare('修改记忆：我喜欢蓝色测试标签 → 我喜欢灰色测试标签')
  assert.match(await second.execute(), /updated in surface memory/)
  assert.equal((await second.scope(mainId))[0].entry_id, original.entry_id)
  await stopActive()

  const third = await start()
  assert.match(await third.prepare('设计测试标签'), /灰色测试标签/)
  await third.prepare('忘掉：我喜欢灰色测试标签')
  assert.match(await third.execute(), /removed from surface memory/)
  assert.deepEqual(await third.scope(mainId), [])
  await stopActive()

  const fourth = await start()
  assert.equal(await fourth.prepare('你好'), '')
  assert.deepEqual(await fourth.scope(mainId), [])
})
