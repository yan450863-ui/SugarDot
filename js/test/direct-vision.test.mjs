import assert from 'node:assert/strict'
import test from 'node:test'
import { describeForDirect } from '../packages/bundle-android/vision.mjs'

const image = { type: 'image', attachment: { attachmentId: 'image-id', width: 800, height: 600 } }
const messages = [{ role: 'user', content: [{ type: 'text', text: 'private question' }, image, image, { ...image, offloaded: true }] }]
const attachments = { readImageRequest: async () => ({ mediaType: 'image/png', data: Buffer.from('fixture') }) }
const options = { provider: 'deepseek-account' }

test('direct text adapters delegate once per image without sharing the question or modifying history', async () => {
  process.env.DSH_MAGPIE_VISION = '1'
  for (const provider of ['deepseek-account', 'deepseek-official', 'sugardot-beta']) {
    let calls = 0
    const result = await describeForDirect(messages, { provider }, attachments, async (url, request) => {
      calls++
      assert.equal(url, 'http://dsh-magpie.internal/android/vision')
      assert.deepEqual(JSON.parse(request.body), { mediaType: 'image/png', data: 'Zml4dHVyZQ==' })
      return Response.json({ text: 'a red square' })
    })
    assert.equal(calls, 1)
    assert.equal(result[0].content[0].text, 'private question')
    assert.equal(result[0].content[1].type, 'text')
    assert.match(result[0].content[2].text, /red square/)
    assert.equal(result[0].content[3].offloaded, true)
    assert.equal(messages[0].content[1], image)
  }
})

test('disabled route and gateway calls never pre-process images', async () => {
  process.env.DSH_MAGPIE_VISION = '0'
  assert.equal(await describeForDirect(messages, options), messages)
  process.env.DSH_MAGPIE_VISION = '1'
  assert.equal(await describeForDirect(messages, { provider: 'magpie-core-relay' }), messages)
})

test('do not continue with missing descriptions, propagate cancellation', async () => {
  process.env.DSH_MAGPIE_VISION = '1'
  await assert.rejects(describeForDirect(messages, options, attachments, async () => new Response(null, { status: 409 })), /识图模型不可用/)
  await assert.rejects(describeForDirect(messages, options, attachments, async () => Response.json({ text: '' })), /未返回/)
  await assert.rejects(describeForDirect(messages, { ...options, signal: AbortSignal.abort() }), { name: 'AbortError' })
})
