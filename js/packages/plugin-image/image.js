import { lookup } from 'node:dns/promises'
import { request } from 'node:https'
import { BlockList, isIP } from 'node:net'

const PRIVACY_FETCH = Symbol.for('dsh.android.privacyFetch')
const MAX_IMAGE = 12 * 1024 * 1024
const MAX_RESPONSE = 17 * 1024 * 1024
export const MAX_PROMPT = 24_000
export const IMAGE_TIMEOUT = 150_000

const privateAddresses = new BlockList()
for (const [address, prefix] of [
  ['0.0.0.0', 8], ['10.0.0.0', 8], ['100.64.0.0', 10], ['127.0.0.0', 8], ['169.254.0.0', 16],
  ['172.16.0.0', 12], ['192.0.0.0', 24], ['192.168.0.0', 16], ['198.18.0.0', 15], ['224.0.0.0', 3],
]) privateAddresses.addSubnet(address, prefix, 'ipv4')
const globalV6 = new BlockList()
globalV6.addSubnet('2000::', 3, 'ipv6')
const specialV6 = new BlockList()
for (const [address, prefix] of [['2001::', 23], ['2001:db8::', 32], ['2002::', 16], ['3fff::', 20]]) {
  specialV6.addSubnet(address, prefix, 'ipv6')
}

export class ImageError extends Error {
  constructor(message, code, status = 400) {
    super(message)
    this.name = 'ImageError'
    this.code = code
    this.status = status
  }
}

function scalar(value, limit) {
  return typeof value === 'string' && value.length <= limit && !/[\u0000-\u001f\u007f]/.test(value) && value.trim()
    ? value.trim() : undefined
}

function invalidConfig() {
  return new ImageError('生图服务配置有误。', 'invalid_image_configuration')
}

function imageUrl(value, base) {
  let url
  try { url = new URL(value, base) } catch { return undefined }
  if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password || url.hash) return undefined
  return url
}

export function normalizeConfig(config = {}) {
  if (!config || typeof config !== 'object' || Array.isArray(config)) throw invalidConfig()
  const inputs = config.routes ?? []
  if (!Array.isArray(inputs) || inputs.length > 256) throw invalidConfig()
  const routes = new Map()
  for (const input of inputs) {
    const id = scalar(input?.id, 512)
    const model = scalar(input?.model, 384)
    const url = imageUrl(scalar(input?.baseUrl, 2048))
    if (!id || !id.includes('/') || !model || !url || url.search || routes.has(id)) throw invalidConfig()
    if (url.port === '3081' && ['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname)) throw invalidConfig()
    url.pathname = url.pathname.replace(/\/+$/, '')
    if (!url.pathname.endsWith('/images/generations')) url.pathname += '/images/generations'
    const headers = new Headers()
    try {
      for (const [name, value] of Object.entries(input.headers ?? {})) {
        if (typeof value !== 'string' || /^(?:content-length|connection|host|transfer-encoding|proxy-)/i.test(name)) continue
        headers.set(name, value)
      }
      if (input.key) headers.set('Authorization', `Bearer ${input.key}`)
      headers.set('Accept', 'application/json')
      headers.set('Content-Type', 'application/json')
    } catch { throw invalidConfig() }
    routes.set(id, { id, model, url, headers })
  }
  return {
    routes,
    defaultModel: scalar(config.defaultModel, 512),
    gatewayEnabled: config.gatewayEnabled === true,
    gatewayKey: scalar(config.gatewayKey, 512),
  }
}

export function imageArguments(input) {
  if (!input || typeof input !== 'object' || Array.isArray(input)) throw new ImageError('生图请求格式无效。', 'invalid_image_request')
  const prompt = typeof input?.prompt === 'string' && input.prompt.length <= MAX_PROMPT ? input.prompt.trim() : ''
  if (!prompt) throw new ImageError('请提供生图提示词。', 'invalid_image_prompt')
  const output = { prompt }
  if (input.model != null && input.model !== '') {
    output.model = scalar(input.model, 512)
    if (!output.model) throw new ImageError('生图模型 ID 无效。', 'invalid_image_model')
  }
  if (input.n !== undefined && input.n !== 1) throw new ImageError('当前每次生成一张图片。', 'invalid_image_count')
  if ('image' in input || 'images' in input || 'reference_images' in input || 'mask' in input) {
    throw new ImageError('此接口只支持文生图。', 'image_edit_unavailable')
  }
  if (input.response_format !== undefined && input.response_format !== 'b64_json') {
    throw new ImageError('图片接口仅提供 b64_json 响应。', 'invalid_image_response_format')
  }
  for (const field of ['size', 'quality', 'background', 'output_format', 'style']) {
    if (input[field] === undefined) continue
    const value = scalar(input[field], 40)
    if (!value || !/^[a-zA-Z0-9_-]+$/.test(value)) throw new ImageError('生图参数含有无效值。', 'invalid_image_parameter')
    output[field] = value
  }
  return output
}

function responseError(message = '生图服务未返回可用的图片。') {
  return new ImageError(message, 'invalid_image_response', 502)
}

async function readBounded(body, limit) {
  if (!body) throw responseError()
  const chunks = []
  let total = 0
  for await (const chunk of body) {
    total += chunk.length
    if (total > limit) throw responseError('生图响应超过大小上限。')
    chunks.push(chunk)
  }
  return Buffer.concat(chunks, total)
}

function fromBase64(value) {
  if (typeof value !== 'string' || !value.length || value.length > Math.ceil(MAX_IMAGE / 3) * 4 ||
      !/^[a-zA-Z0-9+/]+={0,2}$/.test(value)) throw responseError()
  const data = Buffer.from(value, 'base64')
  if (!data.length || data.length > MAX_IMAGE) throw responseError()
  return data
}

function imageExtension(bytes) {
  if (bytes.length < 12) throw responseError()
  if (bytes.subarray(0, 8).equals(Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]))) return 'png'
  if (bytes[0] === 255 && bytes[1] === 216 && bytes[2] === 255) return 'jpg'
  if (bytes.toString('ascii', 0, 4) === 'RIFF' && bytes.toString('ascii', 8, 12) === 'WEBP') return 'webp'
  if (['GIF87a', 'GIF89a'].includes(bytes.toString('ascii', 0, 6))) return 'gif'
  throw responseError('生图服务返回的文件不是支持的图片格式。')
}

function publicAddress(address, family) {
  if (family === 4) return !privateAddresses.check(address, 'ipv4')
  return family === 6 && globalV6.check(address, 'ipv6') && !specialV6.check(address, 'ipv6')
}

/** Resolve and pin the destination so an upstream-provided CDN URL cannot reach private hosts. */
async function publicImage(url, signal) {
  if (url.protocol !== 'https:' || url.port) throw responseError('生图服务返回了不受支持的下载地址。')
  const host = url.hostname.replace(/^\[|\]$/g, '')
  const family = isIP(host)
  const ips = family ? [{ address: host, family }] : await lookup(host, { all: true })
  signal.throwIfAborted()
  if (!ips.length || ips.some(ip => !publicAddress(ip.address, ip.family))) throw responseError('生图服务返回了非公开的下载地址。')
  return new Promise((resolve, reject) => {
    const client = request(url, {
      signal,
      agent: false,
      autoSelectFamily: false,
      lookup: (_host, _options, done) => done(null, ips[0].address, ips[0].family),
      headers: { Accept: 'image/*' },
    }, response => {
      if (response.statusCode !== 200) {
        response.destroy()
        reject(responseError('图片下载失败。'))
      } else resolve(readBounded(response, MAX_IMAGE))
    })
    client.on('error', reject)
    client.end()
  })
}

async function downloadImage(rawUrl, source, fetcher, signal) {
  const url = typeof rawUrl === 'string' && rawUrl.length <= 8192 ? imageUrl(rawUrl, source) : undefined
  if (!url) throw responseError()
  if (url.origin !== source.origin) return publicImage(url, signal)
  const response = await fetcher(url, { redirect: 'error', signal, headers: { Accept: 'image/*' } })
  if (!response.ok) {
    await response.body?.cancel().catch(() => {})
    throw responseError('图片下载失败。')
  }
  return readBounded(response.body, MAX_IMAGE)
}

export function createImageService({ fetcher = globalThis.fetch, getTransport = () => globalThis[PRIVACY_FETCH] } = {}) {
  let active = 0
  return async function generate(config, input, lifetime) {
    const { model, ...data } = imageArguments(input)
    const selected = model ?? config.defaultModel
    const route = config.routes.get(selected)
    if (!route) {
      if (!selected) throw new ImageError('请先在生图设置中选择默认模型。', 'image_default_required')
      throw new ImageError('选定的生图模型未配置或已停用。', 'image_model_unavailable', 404)
    }
    if (active >= 2) throw new ImageError('已有生图任务正在运行，请稍后再试。', 'image_busy', 429)
    const transport = getTransport()
    if (typeof transport !== 'function') throw new ImageError('隐私模块未就绪，生图请求已停止。', 'image_privacy_unavailable', 503)
    const timeout = AbortSignal.timeout(IMAGE_TIMEOUT)
    const signal = lifetime ? AbortSignal.any([timeout, lifetime]) : timeout
    active++
    try {
      signal.throwIfAborted()
      const response = await transport(route.url, {
        method: 'POST', headers: route.headers, redirect: 'error', signal,
        body: JSON.stringify({ ...data, model: route.model, n: 1 }),
      }, { kind: 'image', providerId: route.id.split('/')[0], restoreResponse: false })
      if (!response.ok) {
        await response.body?.cancel().catch(() => {})
        const status = response.status
        const message = status === 401 || status === 403 ? '生图服务拒绝了凭据，请检查当前 Key。' : `生图服务返回 HTTP ${status}。`
        throw new ImageError(message, 'image_upstream_rejected', status >= 400 && status <= 599 ? status : 502)
      }
      let payload
      const bytes = await readBounded(response.body, MAX_RESPONSE)
      try { payload = JSON.parse(bytes.toString('utf8')) } catch { throw responseError() }
      const result = payload?.data?.[0]
      if (!result || typeof result !== 'object') throw responseError()
      const image = typeof result.b64_json === 'string' && result.b64_json.length
        ? fromBase64(result.b64_json) : await downloadImage(result.url, route.url, fetcher, signal)
      return { bytes: image, extension: imageExtension(image) }
    } catch (error) {
      if (error instanceof ImageError) throw error
      if (timeout.aborted) throw new ImageError('生图等待超时，请先检查上游任务状态。', 'image_timeout', 504)
      if (lifetime?.aborted) throw new ImageError('生图请求已取消。', 'image_cancelled', 499)
      if (error?.name === 'PrivacyTransportError' && error.code !== 'PRIVACY_NETWORK') {
        throw new ImageError('隐私保护处理失败，生图请求已停止。', 'image_privacy_error', 503)
      }
      throw new ImageError('连接生图服务或下载图片失败，请检查服务状态。', 'image_network_error', 502)
    } finally { active-- }
  }
}
