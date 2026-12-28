import { request as localRequest } from 'node:http'
import { Readable } from 'node:stream'

// The reserved authority identifies the built-in model transport. The address
// is never resolved or sent through Android's HTTP proxy.
export function isMagpieModelUrl(url) {
  return /^http:\/\/dsh-magpie\.internal\/v1\/(chat\/completions|responses(?:\/compact)?|messages|images\/generations|images\/edits|videos(?:\/video_[\w.-]+(?:\/content)?)?)$/.test(url)
}

export function isMagpieSearchUrl(url) {
  return url === 'http://dsh-magpie.internal/android/search'
}

export async function magpieFetch(input, init = {}) {
  const url = new URL(input instanceof Request ? input.url : input)
  const socket = process.env.DSH_MAGPIE_SOCKET ?? ''
  const token = process.env.DSH_MAGPIE_LOCAL_TOKEN
  if (!/^dsh-magpie-[a-f0-9-]{36}$/.test(socket) || !token) {
    throw new Error('The built-in model service is not running')
  }
  const signal = init.signal ?? (input instanceof Request ? input.signal : undefined)
  signal?.throwIfAborted()
  const headers = new Headers(init.headers ?? (input instanceof Request ? input.headers : undefined))
  for (const field of ['origin', 'cookie', 'proxy-authorization', 'x-api-key', 'x-goog-api-key']) headers.delete(field)
  headers.set('host', 'dsh-magpie.internal')
  headers.set('authorization', 'Bearer ' + token)
  let body = init.body ?? (input instanceof Request ? await input.arrayBuffer() : undefined)
  if (url.pathname === '/v1/images/generations' && typeof body === 'string') {
    body = JSON.stringify({ ...JSON.parse(body), response_format: 'b64_' + 'json' })
    headers.delete('content-length')
  }
  return new Promise((resolve, reject) => {
    const req = localRequest({
      socketPath: '\0' + socket, path: url.pathname,
      method: init.method ?? (input instanceof Request ? input.method : 'POST'),
      headers: Object.fromEntries(headers), signal, agent: false,
    }, incoming => {
      const responseHeaders = new Headers()
      for (const [key, value] of Object.entries(incoming.headers)) {
        if (value !== undefined) responseHeaders.set(key, Array.isArray(value) ? value.join(', ') : value)
      }
      const status = incoming.statusCode ?? 502
      if (status === 204 || status === 304) incoming.resume()
      resolve(new Response(status === 204 || status === 304 ? null : Readable.toWeb(incoming), {
        status, headers: responseHeaders,
      }))
    })
    req.once('error', reject)
    req.end(body == null || typeof body === 'string' ? body : Buffer.from(body))
  })
}

