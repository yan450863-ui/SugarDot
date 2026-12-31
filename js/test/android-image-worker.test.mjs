import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { mkdtemp, rm, mkdir, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { once } from 'node:events'
import test from 'node:test'

const stage = process.env.DSH_TEST_ENGINE_STAGE
test('Android shares and retires the image worker across admission, reads and requests', { skip: !stage, timeout: 30000 }, async t => {
  const root = await mkdtemp(join(tmpdir(), 'dsh-raster-'))
  t.after(() => rm(root, { recursive: true, force: true }))
  const platform = "Object.defineProperties(process,{platform:{value:'android'},arch:{value:'arm64'}})"
  const preload = 'data:text/javascript,' + encodeURIComponent(platform)
  await import(preload)
  process.execArgv.push('--import', preload)
  const entry = pathToFileURL(join(stage, 'node_modules/@deepseek-ai/dsh-attachment-local/lib/index.js'))
  const { prepareImageFile, readImageFile, readRequestImageFile } = await import(entry)
  const workers = []
  const track = w => workers.push(w)
  process.on('worker', track)
  t.after(() => process.off('worker', track))
  const data = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64')
  const input = { data, mediaType: 'image/png' }
  const prepare = (item, pixels = 100) => prepareImageFile(item,
    { maxImageBytes: 1024, maxImagePixels: pixels, maxImageDimension: 10 },
    { maxPixels: 100, maxDimension: 10, maxBytes: 1024 })
  const [image] = await Promise.all([prepare(input),
    assert.rejects(prepare({ ...input, mediaType: 'image/jpeg' }), { name: 'AttachmentError', code: 'IMAGE_TYPE_MISMATCH' }),
    assert.rejects(prepare({ ...input, data: data.subarray(0, 40) }), { code: 'INVALID_IMAGE' }),
    assert.rejects(prepare(input, 0), { code: 'IMAGE_TOO_MANY_PIXELS' })])
  const hash = image.ref.attachmentId.slice(7)
  const dir = join(root, 'objects', hash.slice(0, 2))
  await mkdir(dir, { recursive: true })
  await writeFile(join(dir, hash), image.data)
  const stored = await readImageFile(root, image.ref)
  const target = { width: 1, height: 1, maxBytes: 1 }
  const request = await readRequestImageFile(root, stored, target)
  assert.deepEqual(Buffer.from((await readRequestImageFile(root, stored, target)).data), Buffer.from(request.data))
  assert.equal(Object.keys(createRequire(entry).cache).some(p => p.includes('sharp-wasm32')), false, 'sharp stayed in main engine')
  assert.equal(workers.length, 1)
  await once(workers[0], 'exit')
  assert.deepEqual(await prepare(input), image)
  assert.equal(workers.length, 2)
})
