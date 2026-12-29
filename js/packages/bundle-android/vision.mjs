import { magpieFetch } from './magpie-transport.mjs'

const direct = new Set(['deepseek-account', 'deepseek-official', 'sugardot-beta'])

// Runs only at dispatch for text-only adapters outside the Magpie chat gateway.
// Never replace stored history, resurrect offloaded attachments or send conversation text.
export async function describeForDirect(messages, options, attachments, transport = magpieFetch) {
  if (process.env.DSH_MAGPIE_VISION !== '1' || !direct.has(options.provider)) return messages
  const { signal } = options
  const descriptions = new Map()
  const result = []
  for (const message of messages) {
    let content
    for (const [index, block] of message.content.entries()) {
      if (block.type !== 'image' || block.offloaded) continue
      signal?.throwIfAborted()
      const ref = block.attachment
      if (!descriptions.has(ref.attachmentId)) {
        const scale = Math.min(1, 4096 / Math.max(ref.width, ref.height))
        const version = await attachments.readImageRequest(ref, {
          width: Math.max(1, Math.round(scale * ref.width)), height: Math.max(1, Math.round(scale * ref.height)), maxBytes: 2097152,
        }, signal)
        signal?.throwIfAborted()
        const response = await transport('http://dsh-magpie.internal/android/vision', {
          method: 'POST', signal, headers: { 'content-type': 'application/json' },
          body: JSON.stringify({ mediaType: version.mediaType, data: Buffer.from(version.data).toString('base64') }),
        })
        if (!response.ok) {
          await response.body?.cancel()
          throw new Error(response.status === 409 ? '识图模型不可用，请检查识图设置。' : '图片识别失败，请检查识图模型。')
        }
        const { text } = await response.json()
        if (typeof text !== 'string' || !text.trim()) throw new Error('识图模型未返回图片描述。')
        descriptions.set(ref.attachmentId, text)
      }
      content ??= [...message.content]
      content[index] = { type: 'text', text: '[图片描述]\n' + descriptions.get(ref.attachmentId) + '\n[图片描述结束]' }
    }
    result.push(content ? { ...message, content } : message)
  }
  return result
}
