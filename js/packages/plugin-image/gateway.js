import { createHash, timingSafeEqual } from 'node:crypto'
import { createServer } from 'node:http'
import { ImageError, IMAGE_TIMEOUT } from './image.js'

export const IMAGE_PORT = 3081
const BODY_LIMIT = 128 * 1024
const BASE64_FIELD = 'b64_json'

function digest(value) {
  return createHash('sha256').update(value).digest()
}

function authenticated(request, key) {
  if (!key || typeof request.headers.authorization !== 'string') return false
  const value = /^Bearer ([^\s]+)$/i.exec(request.headers.authorization)?.[1]
  return value !== undefined && timingSafeEqual(digest(value), digest(key))
}

function json(response, status, data) {
  if (response.destroyed || response.writableEnded) return
  response.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' })
  response.end(JSON.stringify(data))
}

function failure(response, error) {
  const problem = error instanceof ImageError ? error : new ImageError('生图接口处理失败。', 'image_server_error', 500)
  json(response, problem.status, { error: { message: problem.message, type: problem.status < 500 ? 'invalid_request_error' : 'server_error', code: problem.code } })
}

async function readJson(request) {
  if (!/^application\/json(?:\s*;|\s*$)/i.test(request.headers['content-type'] ?? '')) {
    throw new ImageError('请发送 JSON 请求。', 'invalid_content_type', 415)
  }
  let bytes = 0
  const chunks = []
  for await (const chunk of request.iterator({ destroyOnReturn: false })) {
    bytes += chunk.length
    if (bytes > BODY_LIMIT) {
      request.resume()
      throw new ImageError('生图请求太大。', 'image_request_too_large', 413)
    }
    chunks.push(chunk)
  }
  try { return JSON.parse(Buffer.concat(chunks, bytes).toString('utf8')) }
  catch { throw new ImageError('生图请求 JSON 无效。', 'invalid_image_json') }
}

export async function startImageGateway(current, generate, port = IMAGE_PORT) {
  const controllers = new Set()
  const server = createServer({ requestTimeout: IMAGE_TIMEOUT + 15_000, headersTimeout: 8_000 }, (request, response) => {
    async function handle() {
      const config = current()
      if (!config.gatewayEnabled || !authenticated(request, config.gatewayKey)) {
        throw new ImageError('请提供正确的本机接口 Key。', 'invalid_api_key', 401)
      }
      if (request.method === 'GET' && request.url === '/v1/models') {
        json(response, 200, { object: 'list', data: [...config.routes.keys()].map(id => ({ id, object: 'model', owned_by: 'android' })) })
        return
      }
      if (request.method !== 'POST' || request.url !== '/v1/images/generations') {
        throw new ImageError('此接口不存在。', 'not_found', 404)
      }
      const controller = new AbortController()
      if (controllers.size >= 8) throw new ImageError('已有生图请求正在处理。', 'image_busy', 429)
      const disconnected = () => { if (!response.writableEnded) controller.abort() }
      response.once('close', disconnected)
      controllers.add(controller)
      try {
        const input = await readJson(request)
        const latest = current()
        if (!latest.gatewayEnabled || !authenticated(request, latest.gatewayKey)) {
          throw new ImageError('本机接口 Key 已更新。', 'invalid_api_key', 401)
        }
        const image = await generate(latest, input, controller.signal)
        json(response, 200, { created: Math.floor(Date.now() / 1000), data: [{ [BASE64_FIELD]: image.bytes.toString('base64') }] })
      } finally {
        controllers.delete(controller)
        response.removeListener('close', disconnected)
      }
    }
    handle().catch(error => failure(response, error))
  })
  server.keepAliveTimeout = 2_000
  server.maxConnections = 16
  await new Promise((resolve, reject) => {
    server.once('error', reject)
    server.listen(port, '127.0.0.1', () => {
      server.removeListener('error', reject)
      resolve()
    })
  })
  server.unref()
  return {
    port: server.address().port,
    close() {
      for (const controller of controllers) controller.abort()
      return new Promise(resolve => {
        server.close(resolve)
        server.closeAllConnections()
      })
    },
  }
}
