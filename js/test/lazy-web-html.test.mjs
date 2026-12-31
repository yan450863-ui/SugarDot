import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { resolve } from 'node:path'
import { test } from 'node:test'
import { pathToFileURL } from 'node:url'

const entry = resolve(process.env.DSH_STAGE_NM ?? 'toolchains/out/engine-build/stage/node_modules',
  '@deepseek-ai/dsh-tool-web/lib/index.js')
const require = createRequire(entry)
const modules = ['turndown', '@mixmark-io/domino', '@joplin/turndown-plugin-gfm'].map(id => require.resolve(id))

test('web_fetch defers HTML modules until conversion and reuses them across pages', async () => {
  const { formatFetchOutput } = await import(pathToFileURL(entry))
  const render = (kind, content) => formatFetchOutput({
    url: 'https://example.org', statusCode: 200, truncated: false, body: { kind, content },
  }, 4096)
  const loaded = () => modules.filter(id => require.cache[id])
  assert.deepEqual(loaded(), [])
  assert.match(render('text', 'plain <b>text</b>'), /plain <b>text<\/b>/)
  assert.match(render('html', '<div>'.repeat(2000)), /HTML content omitted/)
  assert.deepEqual(loaded(), [])
  const page = render('html', '<nav>menu</nav><main><h1>Title</h1><p hidden>hidden</p><script>code()</script></main>')
  assert.match(page, /# Title/)
  assert.doesNotMatch(page, /menu|hidden|code\(\)/)
  assert.deepEqual(loaded(), modules)
  const table = render('html', '<table><tr><th>Key</th></tr><tr><td>Value</td></tr></table>')
  assert.match(table, /\| Key \|\s*\| --- \|\s*\| Value \|/)
  assert.doesNotMatch(table, /Title/)
})
