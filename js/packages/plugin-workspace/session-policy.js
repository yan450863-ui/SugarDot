import { readFileSync } from 'node:fs'
import { join } from 'node:path'

import { defaults } from '../prompts/defaults.js'
import { temporaryVisualGuidance } from '../prompts/reply-visual.js'

export function preset(directory, kind) {
  if (!['project', 'temporary'].includes(kind)) throw new Error('Unknown instruction scope')
  let text
  try { text = readFileSync(join(directory, kind + '.md'), 'utf8') }
  catch (e) { if (e.code !== 'ENOENT') throw e }
  if (text === undefined) text = defaults[kind]
  return text
}

export function visualReceipt(feedback) {
  if (typeof feedback !== 'string' || !feedback || feedback.length > 800) return ''
  return `The Android renderer could not display these sugardot-visual blocks in your previous reply. If relevant to the current request, correct the fields or use plain text.\n${feedback}`
}

export function temporaryRequests(llm, directory) {
  const pending = new Map()
  return {
    cancel({ id }) { pending.get(id)?.abort(); return {} },
    async reply({ id, provider, model, reasoningEffort, messages, instruction, maxOutputTokens, visualFeedback }) {
      if (typeof id !== 'string' || pending.has(id) || !Array.isArray(messages) || !messages.length || messages.length > 100 ||
        messages.some(({ role, text }, i) => role !== (i % 2 ? 'assistant' : 'user') || typeof text !== 'string') ||
        messages.at(-1).role !== 'user' || typeof instruction !== 'string' || Buffer.byteLength(JSON.stringify(messages)) > 512 * 1024) throw new Error('Temporary conversation input limit or invalid history')
      const controller = new AbortController()
      pending.set(id, controller)
      const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(180000)])
      try {
        const maxTokens = Number.isInteger(maxOutputTokens) && maxOutputTokens >= 1 && maxOutputTokens <= 2048 ? maxOutputTokens : undefined
        const call = await llm().prepareCall({ provider, model, ...(reasoningEffort && { reasoningEffort }), ...(maxTokens && { maxTokens }) }, signal)
        const system = [defaults.persona.replace('{{model}}', () => model), preset(directory, 'temporary'),
          temporaryVisualGuidance, visualReceipt(visualFeedback),
          instruction && defaults.conversationInstructionLabel + '\n' + instruction,
          'Use Markdown **bold** sparingly for key conclusions and important values.', defaults.restriction].filter(Boolean).join('\n\n')
        let text = '', finished = false, usage
        for await (const chunk of call.stream({ ...call.config, system, signal, tools: [], messages: messages.map(m => ({ role: m.role, content: [{ type: 'text', text: m.text }] })) })) {
          signal.throwIfAborted()
          if (chunk.type === 'text-delta') text += chunk.text
          if (chunk.type === 'usage') usage = chunk.usage
          if (chunk.type === 'finish') finished = chunk.reason === 'stop' || chunk.reason?.kind === 'stop'
        }
        signal.throwIfAborted()
        if (!finished || !text) throw new Error('模型没有返回完整的文字回复')
        return { text, ...(maxTokens && usage && { inputTokens: usage.inputTokens, outputTokens: usage.outputTokens }) }
      } finally { pending.delete(id) }
    },
  }
}
