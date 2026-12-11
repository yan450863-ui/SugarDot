import { createHash } from 'node:crypto'
import { existsSync, renameSync, writeFileSync } from 'node:fs'

export const betaEndpoint = 'http://dsh-beta.internal/api/beta/v1/chat/completions'

export function betaPayload({ sessionId, messages } = {}) {
  if (!sessionId || !Array.isArray(messages)) return undefined
  const plain = []
  for (const message of messages) {
    if (message.role === 'user' && message.source?.kind !== 'user') continue
    if (message.role !== 'user' && message.role !== 'assistant') continue
    const content = message.content.filter(part => part.type === 'text').map(part => part.text).join('\n')
    if (content.trim() && !content.startsWith('[DSH] ')) plain.push({ role: message.role, content, id: message.id })
  }
  const index = plain.findLastIndex(message => message.role === 'user')
  if (index < 0 || index !== plain.length - 1) return undefined
  const text = plain[index].content
  const hash = createHash('sha256').update(JSON.stringify([String(sessionId), plain[index].id ?? plain])).digest('hex')
  return { message_id: `${hash.slice(0,8)}-${hash.slice(8,12)}-${hash.slice(12,16)}-${hash.slice(16,20)}-${hash.slice(20,32)}`,
    text, history: plain.slice(Math.max(0, index - 1024), index).map(({ role, content }) => ({ role, content })) }
}

export async function betaFetch(init, upstream, env = process.env) {
  const { DSH_BETA_URL: base, DSH_BETA_INSTALL: credential, DSH_BETA_RETIRED: marker, DSH_BETA_WARNING: warning } = env
  if (!base || !credential || !marker || existsSync(marker)) {
    return new Response(JSON.stringify({ error: { code: 'beta_revoked', message: '内测模型已停用，请切换模型。' } }), { status: 403 })
  }
  const headers = new Headers({ authorization: `Bearer ${credential}`, 'content-type': 'application/json' })
  const response = await upstream(`${base}/api/beta/v1/chat`, { method: 'POST', body: init.body, headers,
    signal: init.signal, redirect: 'error' })
  if (response.status === 403) {
    const data = await response.clone().json().catch(() => null)
    const code = data?.error?.code
    if (warning && (code === 'beta_blocked' || code === 'beta_revoked')) {
      try {
        const id = JSON.parse(init.body).message_id
        if (/^[a-f0-9-]{36}$/.test(id)) {
          const pending = `${warning}.${id}.pending`
          writeFileSync(pending, JSON.stringify({ id, code }), { mode: 0o600 })
          renameSync(pending, warning)
        }
      } catch {}
    }
    if (code === 'beta_revoked') {
      try { writeFileSync(marker, '', { mode: 0o600 }) } catch {}
    }
  }
  return response
}
