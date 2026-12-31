import assert from 'node:assert/strict'
import { registerHooks } from 'node:module'
import { resolve } from 'node:path'
import { test } from 'node:test'
import { pathToFileURL } from 'node:url'

const root = resolve(process.env.DSH_STAGE_NM ?? 'toolchains/out/engine-build/stage/node_modules', '@deepseek-ai')
const entry = name => pathToFileURL(resolve(root, name, 'lib/index.js')).href

test('file comparisons and WebSocket service load dependencies only when used', async t => {
  // Expose the internal entry points only in this test process.
  const expose = new Map([
    [entry('dsh-tool-fs'), 'computeHunkDiffs'],
    [entry('dsh-workspace-changes'), 'compareText'],
    [entry('dsh-api-gateway'), 'RemoteStreamMuxServer'],
  ])
  const loaded = new Set()
  const hooks = registerHooks({
    load(url, context, next) {
      const result = next(url, context)
      if (url.includes('/node_modules/diff/')) loaded.add('diff')
      if (url.includes('/node_modules/ws/')) loaded.add('ws')
      if (!expose.has(url)) return result
      return { ...result, source: result.source + '\nexport { ' + expose.get(url) + ' }\n' }
    },
  })
  t.after(() => hooks.deregister())
  const { computeHunkDiffs } = await import(entry('dsh-tool-fs'))
  const { compareText } = await import(entry('dsh-workspace-changes'))
  const { RemoteStreamMuxServer } = await import(entry('dsh-api-gateway'))
  assert.deepEqual([...loaded], [])
  assert.deepEqual(computeHunkDiffs('a', '旧行\n', '新行\n'), [
    { path: 'a', oldText: '旧行', newText: '新行' },
  ])
  assert.deepEqual([...loaded], ['diff'])
  const change = compareText(null, 'one\ntwo', 1000)
  assert.equal(change.added, 2)
  assert.equal(change.deleted, 0)
  assert.deepEqual(change.hunks[0].lines, ['+one', '+two'])
  assert.deepEqual(compareText('same', 'same\n', 1000).hunks, [])
  assert.deepEqual([...loaded], ['diff'])
  for (const compression of [false, true]) {
    const mux = new RemoteStreamMuxServer(null, null, { compression })
    try {
      assert.deepEqual([...loaded], ['diff', 'ws'])
      assert.equal(mux.server.options.noServer, true)
      assert.equal(Boolean(mux.server.options.perMessageDeflate), compression)
    } finally {
      await mux.close()
    }
  }
})
