import { readFileSync, statSync } from 'node:fs'
import { createVault, PLACEHOLDER_PREFIX } from './privacy-core.mjs'
import { createPrivacyStats } from './privacy-stats.mjs'
import { isMagpieModelUrl, isMagpieSearchUrl, magpieFetch } from './magpie-transport.mjs'
import { publicSearchUrl } from '../plugin-search/public-sources.js'

const MAX_CONFIG_BYTES = 64 * 1024
const MAX_BODY_BYTES = 16 * 1024 * 1024
const MAX_EVENT_CHARS = 1024 * 1024
const encoder = new TextEncoder()

export class PrivacyTransportError extends Error {
  constructor(code, message) {
    super(message)
    this.name = 'PrivacyTransportError'
    this.code = code
  }
}

function environmentConfig() {
  const path = process.env.DSH_PRIVACY_CONFIG
  if (!path) return { enabled: false }
  if (statSync(path).size > MAX_CONFIG_BYTES) throw new Error('configuration limit')
  return JSON.parse(readFileSync(path, 'utf8'))
}

function validateConfig(value) {
  if (!value || typeof value !== 'object' || typeof value.enabled !== 'boolean' ||
      (value.personal !== undefined && typeof value.personal !== 'boolean') ||
      (value.protectionLevel !== undefined && ![1, 2, 3].includes(value.protectionLevel)) ||
      (value.words !== undefined && (!Array.isArray(value.words) || value.words.length > 64 ||
        value.words.some(word => typeof word !== 'string' || word.length < 3 || word.length > 256)))) {
    throw new PrivacyTransportError('PRIVACY_CONFIG', '隐私保护配置无效，请重新保存隐私设置。')
  }
  return { enabled: value.enabled, secrets: true, personal: value.personal === true,
    protectionLevel: value.protectionLevel ?? 2, words: value.words ?? [] }
}

function gatewayMetrics(header) {
  if (!header || !/^(?:\d{1,16} ){5}[012]$/.test(header)) return
  const fields = header.split(' ').map(Number)
  const [micros, tokens, reused, lookups, hits, model] = fields
  if (fields.every(Number.isSafeInteger) && reused <= tokens && hits <= lookups) {
    return { micros, tokens, reused, lookups, hits, model }
  }
}

function stripPrivacyHeaders(response) {
  if (!response.headers.has('x-dsh-local-privacy') && !response.headers.has('x-dsh-privacy-metrics')) return response
  const headers = new Headers(response.headers)
  headers.delete('x-dsh-local-privacy')
  headers.delete('x-dsh-privacy-metrics')
  return new Response(response.body, { status: response.status, statusText: response.statusText, headers })
}

function abortIfNeeded(signal) {
  if (signal?.aborted) throw new DOMException('请求已取消。', 'AbortError')
}

async function bodyText(input, init) {
  const body = init?.body ?? (input instanceof Request ? input.body : undefined)
  if (body == null) return undefined
  let text
  if (typeof body === 'string') text = body
  else if (body instanceof ArrayBuffer || ArrayBuffer.isView(body)) {
    const bytes = body instanceof ArrayBuffer ? new Uint8Array(body) :
      new Uint8Array(body.buffer, body.byteOffset, body.byteLength)
    text = new TextDecoder('utf-8', { fatal: true }).decode(bytes)
  } else if (input instanceof Request && init?.body === undefined) {
    const reader = input.clone().body.getReader()
    const chunks = []
    let length = 0
    try {
      while (true) {
        const next = await reader.read()
        if (next.done) break
        length += next.value.byteLength
        if (length > MAX_BODY_BYTES) throw new Error('request limit')
        chunks.push(next.value)
      }
      text = new TextDecoder('utf-8', { fatal: true }).decode(Buffer.concat(chunks))
    } finally {
      reader.cancel().catch(() => {})
      reader.releaseLock()
    }
  }
  else throw new PrivacyTransportError('PRIVACY_BODY', '隐私保护暂不支持此请求格式，已阻止发送。')
  if (Buffer.byteLength(text) > MAX_BODY_BYTES) {
    throw new PrivacyTransportError('PRIVACY_BODY_LIMIT', '请求超过隐私保护处理上限，已阻止发送。')
  }
  return text
}

function registerCredentials(vault, input, init, payload, supplied) {
  const headers = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined))
  const authorization = headers.get('authorization')
  const secrets = [headers.get('x-api-key'), headers.get('api-key'), headers.get('x-dsh-auth-token'), payload?.api_key,
    authorization?.match(/^Bearer\s+(.+)$/i)?.[1], ...(supplied ?? [])]
  for (const secret of secrets) if (typeof secret === 'string' && secret.length >= 8) vault.rememberSecret(secret)
}

function trailingPlaceholder(text) {
  const start = text.lastIndexOf(PLACEHOLDER_PREFIX)
  if (start >= 0) {
    const tail = text.slice(start)
    if (tail.length <= 160 && !tail.includes('}}') && /^\{\{DSH_[A-Za-z0-9_}]*$/.test(tail)) return start
  }
  for (let length = PLACEHOLDER_PREFIX.length - 1; length > 0; length--) {
    if (text.endsWith(PLACEHOLDER_PREFIX.slice(0, length))) return text.length - length
  }
  return text.length
}

function pathValue(object, path) {
  return path.reduce((value, key) => value?.[key], object)
}

function setPath(object, path, value) {
  const parent = path.slice(0, -1).reduce((current, key) => current[key], object)
  parent[path.at(-1)] = value
}

function deltaTemplate(data, field) {
  const [root, index, , name, toolIndex] = field.path
  if (root === 'choices') {
    const choice = data.choices[index]
    const delta = name === 'tool_calls' ? { tool_calls: [{ index: choice.delta.tool_calls[toolIndex].index ?? toolIndex,
      function: { arguments: '' } }] } : name === 'function_call' ? { function_call: { arguments: '' } } : { [name]: '' }
    const template = { choices: [{ index: choice.index ?? index, delta, finish_reason: null }] }
    for (const key of ['id', 'model', 'object', 'created']) if (data[key] !== undefined) template[key] = data[key]
    return { template, path: name === 'tool_calls' ? ['choices', 0, 'delta', name, 0, 'function', 'arguments'] :
      name === 'function_call' ? ['choices', 0, 'delta', name, 'arguments'] : ['choices', 0, 'delta', name] }
  }
  if (data.type === 'content_block_delta') {
    return { template: { type: data.type, index: data.index, delta: { type: data.delta.type, [field.path.at(-1)]: '' } }, path: field.path }
  }
  if (root === 'candidates') {
    return { template: { candidates: [{ index: data.candidates[index].index ?? index, content: { parts: [{ text: '' }] } }] },
      path: ['candidates', 0, 'content', 'parts', 0, 'text'] }
  }
  const template = { type: data.type, delta: '' }
  for (const key of ['item_id', 'output_index', 'content_index', 'summary_index']) if (data[key] !== undefined) template[key] = data[key]
  return { template, path: field.path }
}

function streamFields(data) {
  const fields = []
  const add = (key, path, encoded = false) => {
    if (typeof pathValue(data, path) === 'string') fields.push({ key, path, encoded })
  }
  for (const [choiceIndex, choice] of (data.choices ?? []).entries()) {
    const channel = `chat:${choice.index ?? choiceIndex}`
    for (const name of ['content', 'refusal']) {
      add(`${channel}:${name}`, ['choices', choiceIndex, 'delta', name])
    }
    for (const [toolIndex, tool] of (choice.delta?.tool_calls ?? []).entries()) {
      add(`${channel}:tool:${tool.index ?? toolIndex}`, ['choices', choiceIndex, 'delta', 'tool_calls', toolIndex, 'function', 'arguments'], true)
    }
    add(`${channel}:function`, ['choices', choiceIndex, 'delta', 'function_call', 'arguments'], true)
  }
  const type = data.type ?? ''
  if (type === 'response.function_call_arguments.delta') {
    add(`responses:${data.item_id ?? data.output_index}:args`, ['delta'], true)
  } else if (['response.output_text.delta', 'response.refusal.delta'].includes(type)) {
    add(`responses:${data.item_id ?? data.output_index}:${data.content_index ?? data.summary_index ?? 0}:${type}`, ['delta'])
  }
  if (type === 'content_block_delta') {
    const channel = `anthropic:${data.index}`
    add(`${channel}:text`, ['delta', 'text'])
    add(`${channel}:args`, ['delta', 'partial_json'], true)
  }
  for (const [candidateIndex, candidate] of (data.candidates ?? []).entries()) {
    for (const [partIndex, part] of (candidate.content?.parts ?? []).entries()) {
      if (part.thought !== true) add(`gemini:${candidate.index ?? candidateIndex}:${partIndex}`,
        ['candidates', candidateIndex, 'content', 'parts', partIndex, 'text'])
    }
  }
  return fields
}

function terminalEvent(data) {
  return ['message_stop', 'response.completed', 'response.failed', 'response.incomplete'].includes(data.type)
}

function reasoningFields(data) {
  const fields = []
  const add = path => { if (typeof pathValue(data, path) === 'string') fields.push(path) }
  for (const [index] of (data.choices ?? []).entries()) {
    for (const field of ['reasoning_content', 'reasoning']) add(['choices', index, 'delta', field])
  }
  if (data.type === 'content_block_start' && data.content_block?.type === 'thinking') add(['content_block', 'thinking'])
  if (data.type === 'content_block_delta') add(['delta', 'thinking'])
  if (['response.reasoning_text.delta', 'response.reasoning_summary_text.delta'].includes(data.type)) add(['delta'])
  for (const [candidateIndex, candidate] of (data.candidates ?? []).entries()) {
    for (const [partIndex, part] of (candidate.content?.parts ?? []).entries()) {
      if (part.thought === true) add(['candidates', candidateIndex, 'content', 'parts', partIndex, 'text'])
    }
  }
  return fields
}

function encodeEvent(prefix, data) {
  return `${prefix}data: ${JSON.stringify(data)}\n\n`
}

function createEventRestorer(vault) {
  const pending = new Map()
  const flush = (predicate = () => true) => {
    const events = []
    for (const [key, held] of pending) {
      if (!predicate(key)) continue
      const data = structuredClone(held.template)
      const restored = held.encoded ? vault.restoreEncodedText(held.tail) : vault.restoreText(held.tail)
      setPath(data, held.path, restored)
      events.push(encodeEvent(held.prefix, data))
      pending.delete(key)
    }
    return events.join('')
  }
  return {
    flush,
    event(raw) {
      const lines = raw.split(/\r?\n/)
      const dataLines = lines.filter(line => line.startsWith('data:')).map(line => line.slice(5).replace(/^ /, ''))
      if (dataLines.length === 0) return raw + '\n\n'
      const source = dataLines.join('\n')
      if (source.trim() === '[DONE]') return flush() + raw + '\n\n'
      const data = JSON.parse(source)
      const prefix = lines.filter(line => !line.startsWith('data:')).filter(Boolean).join('\n')
      const metadata = prefix ? prefix + '\n' : ''
      const fields = streamFields(data)
      const reasoning = reasoningFields(data).map(path => ({ path, text: pathValue(data, path) }))
      const fragments = fields.map(field => ({ ...field, text: pathValue(data, field.path) }))
      const rest = structuredClone(data)
      for (const field of fields) setPath(rest, field.path, '')
      for (const field of reasoning) setPath(rest, field.path, '')
      const restored = vault.restoreJSON(rest)
      for (const field of reasoning) setPath(restored, field.path, field.text)
      for (const field of fragments) {
        const combined = (pending.get(field.key)?.tail ?? '') + field.text
        const split = trailingPlaceholder(combined)
        const emitted = combined.slice(0, split)
        setPath(restored, field.path, field.encoded ? vault.restoreEncodedText(emitted) : vault.restoreText(emitted))
        if (split < combined.length) {
          if (!pending.has(field.key) && pending.size >= 256) throw new Error('stream channel limit')
          pending.set(field.key, { ...deltaTemplate(data, field), tail: combined.slice(split), encoded: field.encoded, prefix: metadata })
        } else pending.delete(field.key)
      }
      let before = ''
      if (terminalEvent(data)) before = flush()
      else if (data.type === 'content_block_stop') before = flush(key => key.startsWith(`anthropic:${data.index}:`))
      else {
        for (const [index, choice] of (data.choices ?? []).entries()) {
          if (choice.finish_reason != null) before += flush(key => key.startsWith(`chat:${choice.index ?? index}:`))
        }
        for (const [index, candidate] of (data.candidates ?? []).entries()) {
          if (candidate.finishReason != null) before += flush(key => key.startsWith(`gemini:${candidate.index ?? index}:`))
        }
      }
      return before + encodeEvent(metadata, restored)
    },
  }
}

async function* restoreEvents(body, vault, signal, cancellation) {
  const reader = body.getReader()
  cancellation.cancel = () => reader.cancel().catch(() => {})
  const decoder = new TextDecoder('utf-8', { fatal: true })
  const restorer = createEventRestorer(vault)
  let buffer = ''
  let complete = false
  const onAbort = () => { reader.cancel().catch(() => {}) }
  signal?.addEventListener('abort', onAbort, { once: true })
  try {
    while (true) {
      abortIfNeeded(signal)
      const result = await reader.read()
      abortIfNeeded(signal)
      buffer += result.done ? decoder.decode() : decoder.decode(result.value, { stream: true })
      let end
      while ((end = /\r?\n\r?\n/.exec(buffer)) !== null) {
        if (end.index > MAX_EVENT_CHARS) throw new Error('event limit')
        yield encoder.encode(restorer.event(buffer.slice(0, end.index)))
        buffer = buffer.slice(end.index + end[0].length)
      }
      if (buffer.length > MAX_EVENT_CHARS) throw new Error('event limit')
      if (result.done) break
    }
    if (buffer.trim()) yield encoder.encode(restorer.event(buffer.replace(/\r?\n$/, '')))
    const remaining = restorer.flush()
    if (remaining) yield encoder.encode(remaining)
    complete = true
  } catch (error) {
    abortIfNeeded(signal)
    throw new PrivacyTransportError('PRIVACY_RESPONSE', '隐私保护无法还原服务响应，本次请求已停止。')
  } finally {
    signal?.removeEventListener('abort', onAbort)
    if (!complete) await reader.cancel().catch(() => {})
    reader.releaseLock()
  }
}

function iterableBody(iterator, cancellation) {
  return new ReadableStream({
    async pull(controller) {
      try {
        const result = await iterator.next()
        if (result.done) controller.close()
        else controller.enqueue(result.value)
      } catch (error) { controller.error(error) }
    },
    async cancel() {
      await cancellation.cancel()
      await iterator.return?.()
    },
  }, { highWaterMark: 0 })
}

async function restoreWhole(body, vault, signal, cancellation, json) {
  const reader = body.getReader()
  cancellation.cancel = () => reader.cancel().catch(() => {})
  const chunks = []
  let length = 0
  const onAbort = () => { reader.cancel().catch(() => {}) }
  signal?.addEventListener('abort', onAbort, { once: true })
  try {
    while (true) {
      abortIfNeeded(signal)
      const next = await reader.read()
      abortIfNeeded(signal)
      if (next.done) break
      length += next.value.byteLength
      if (length > MAX_BODY_BYTES) throw new Error('body limit')
      chunks.push(next.value)
    }
    const text = new TextDecoder('utf-8', { fatal: true }).decode(Buffer.concat(chunks))
    return encoder.encode(json ? JSON.stringify(vault.restoreJSON(JSON.parse(text))) : vault.restoreText(text))
  } finally {
    signal?.removeEventListener('abort', onAbort)
    await reader.cancel().catch(() => {})
    reader.releaseLock()
  }
}

function wrapResponse(response, vault, signal) {
  if (!response.body) return response
  const contentType = response.headers.get('content-type') ?? ''
  if (!contentType.includes('text/event-stream') && !contentType.includes('json') && !contentType.startsWith('text/')) return response
  const headers = new Headers(response.headers)
  headers.delete('content-length')
  headers.delete('content-encoding')
  const cancellation = { cancel: () => response.body.cancel().catch(() => {}) }
  const body = contentType.includes('text/event-stream') ?
    iterableBody(restoreEvents(response.body, vault, signal, cancellation), cancellation) : iterableBody((async function* () {
      try { yield await restoreWhole(response.body, vault, signal, cancellation, contentType.includes('json')) }
      catch (error) {
        abortIfNeeded(signal)
        throw new PrivacyTransportError('PRIVACY_RESPONSE', '隐私保护无法还原服务响应，本次请求已停止。')
      }
    })(), cancellation)
  return new Response(body, { status: response.status, statusText: response.statusText, headers })
}

export function createPrivacyFetch({ fetch: upstream = globalThis.fetch.bind(globalThis), getConfig = environmentConfig,
  localModelFetch = magpieFetch,
  seed = () => process.env.DSH_PRIVACY_SEED, statistics = createPrivacyStats() } = {}) {
  let vault
  return async function privacyFetch(input, init, options = {}) {
    // Only the gateway masks local model traffic. Count its decision once,
    // without inspecting the prompt or consuming the response stream.
    const endpoint = input instanceof Request ? input.url : String(input)
    const officialDeepSeek = !options.kind && ['deepseek-official', 'deepseek-account'].includes(options.providerId)
    if (officialDeepSeek) {
      // This exception to Magpie-only is restricted to the first-party inference endpoint.
      // Neither a changed base URL nor a server redirect may receive official credentials.
      if (endpoint !== 'https://api.deepseek.com/anthropic/v1/messages') {
        throw new PrivacyTransportError('DEEPSEEK_ORIGIN', 'The official DeepSeek model requires the official endpoint')
      }
      init = { ...init, redirect: 'error' }
    }
    if (isMagpieModelUrl(endpoint)) {
      if (!/\/v1\/(?:chat\/completions|messages|responses)$/.test(endpoint)) return stripPrivacyHeaders(await localModelFetch(input, init))
      const transaction = options.trackStatistics === false ? undefined : statistics.begin(options)
      let response
      try { response = await localModelFetch(input, init) }
      catch (error) { transaction?.finish({ ok: false }); throw error }
      const result = response.headers.get('x-dsh-local-privacy')
      const metrics = gatewayMetrics(response.headers.get('x-dsh-privacy-metrics'))
      if (!response.ok) transaction?.finish({ ok: false })
      else if (result === 'disabled') transaction?.finish({ ok: true, enabled: false })
      else if (result !== null && /^(0|[1-9]\d{0,8})$/.test(result)) {
        transaction?.finish({ ok: true, enabled: true, maskedValues: Number(result), metrics })
      }
      // No report (e.g. older gateways) is not evidence of a zero-hit check.
      return stripPrivacyHeaders(response)
    }
    if (!officialDeepSeek && process.env.DSH_MAGPIE_ONLY === '1' && options.providerId && !options.kind) {
      throw new PrivacyTransportError('MODEL_SERVICE_REQUIRED', 'The selected model must use the built-in model service')
    }
    const transaction = options.trackStatistics === false ? undefined : statistics.begin(options)
    const outcome = { enabled: false, maskedValues: 0, ok: false }
    try { return await send(input, init, options, outcome) }
    finally { transaction?.finish(outcome) }
  }

  async function send(input, init, options, outcome) {
    const signal = init?.signal ?? (input instanceof Request ? input.signal : undefined)
    abortIfNeeded(signal)
    let config
    try { config = validateConfig(await getConfig()) }
    catch (error) {
      if (error instanceof PrivacyTransportError) throw error
      throw new PrivacyTransportError('PRIVACY_CONFIG', '隐私保护配置读取失败，已阻止发送。')
    }
    outcome.enabled = config.enabled
    let outgoing = init
    if (config.enabled) {
      try {
        if (!vault) {
          const supplied = typeof seed === 'function' ? seed() : seed
          if (typeof supplied !== 'string' || !/^[A-Za-z0-9+/]{43}=$/.test(supplied) || Buffer.from(supplied, 'base64').length !== 32) {
            throw new PrivacyTransportError('PRIVACY_SEED', '隐私保护密钥不可用，已阻止发送。')
          }
          vault = createVault(Buffer.from(supplied, 'base64'))
        }
        const text = await bodyText(input, init)
        if (text !== undefined && text !== '') {
          const payload = JSON.parse(text)
          registerCredentials(vault, input, init, payload, options.providerSecrets)
          const start = performance.now()
          const { masked, maskedValues, reused } = vault.maskJSONWithCount(payload, config)
          outcome.metrics = { micros: Math.round((performance.now() - start) * 1000), tokens: maskedValues, reused }
          outgoing = { ...init, body: JSON.stringify(masked) }
          outcome.maskedValues = maskedValues
          if (input instanceof Request && init?.headers === undefined) outgoing.headers = input.headers
        }
      } catch (error) {
        abortIfNeeded(signal)
        if (error instanceof PrivacyTransportError) throw error
        if (error?.code === 'PRIVACY_SIGNED_CONTENT') {
          throw new PrivacyTransportError('PRIVACY_SIGNED_CONTENT', '此会话包含无法安全脱敏的历史签名内容，请新建会话后继续。')
        }
        throw new PrivacyTransportError('PRIVACY_MASK', '隐私保护处理失败，已阻止发送。')
      }
    }
    abortIfNeeded(signal)
    let response
    let endpoint = input instanceof Request ? input.url : String(input)
    try {
      if (options.kind === 'search' && options.queryInUrl === true) {
        // Keep the query in the JSON privacy pipeline until the final transport boundary.
        const query = JSON.parse(outgoing?.body ?? '{}').query
        const target = publicSearchUrl(options.providerId, endpoint, query)
        if (!target) {
          throw new PrivacyTransportError('PRIVACY_SEARCH_REQUEST', '搜索引擎请求格式无效，已阻止发送。')
        }
        endpoint = target
        input = endpoint
        // Never forward headers from a configured service to a public search endpoint.
        const original = new Headers(outgoing.headers)
        const headers = new Headers()
        for (const key of ['accept', 'user-agent']) if (original.has(key)) headers.set(key, original.get(key))
        outgoing = { method: 'GET', headers, redirect: 'error', credentials: 'omit', signal }
      }
      response = options.kind === 'search' && isMagpieSearchUrl(endpoint)
        ? await magpieFetch(input, outgoing) : await upstream(input, outgoing)
    }
    catch (error) {
      abortIfNeeded(signal)
      if (error instanceof PrivacyTransportError) throw error
      if (!config.enabled) throw error
      throw new PrivacyTransportError('PRIVACY_NETWORK', '受保护请求连接失败，请检查模型或搜索服务。')
    }
    outcome.ok = response.ok
    response = stripPrivacyHeaders(response)
    // Image responses are binary or structured file references, not conversational text.
    return vault && options.restoreResponse !== false ? wrapResponse(response, vault, signal) : response
  }
}

export const privacyFetch = createPrivacyFetch()
