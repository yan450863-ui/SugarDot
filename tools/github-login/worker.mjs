import links from './assetlinks.json' with { type: 'json' }

const callback = 'https://jian.sugardot.top/auth/github'
const headers = { 'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer', 'X-Content-Type-Options': 'nosniff' }
const fail = status => new Response(null, { status, headers })

// If Android did not open the verified link, let the user explicitly return to the signed app.
function fallback(url) {
  const state = url.searchParams.get('state')
  const code = url.searchParams.get('code')
  if (!/^[A-Za-z0-9_-]{43}$/.test(state || '') || url.searchParams.getAll('state').length !== 1) return fail(400)
  const denied = url.searchParams.has('error')
  if (denied ? url.searchParams.has('code') : !/^[A-Za-z0-9_-]{8,256}$/.test(code || '') || url.searchParams.getAll('code').length !== 1) return fail(400)
  const query = 'state=' + state + '&amp;' + (denied ? 'error=access_denied' : 'code=' + code)
  const href = 'intent://jian.sugardot.top/auth/github?' + query + '#Intent;scheme=https;package=' + links[0].target.package_name + ';end'
  const html = '<!doctype html><html lang="zh"><meta name="viewport" content="width=device-width,initial-scale=1"><meta charset="utf-8"><title>GitHub · 糖点</title><style>body{display:grid;place-items:center;min-height:90vh;font:17px system-ui;color-scheme:light dark}a{background:#275dc9;color:white;padding:14px 32px;border-radius:32px;text-decoration:none}</style><a href="' + href + '">返回糖点</a></html>'
  return new Response(html, { headers: { ...headers, 'Content-Type': 'text/html; charset=utf-8', 'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'" } })
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url)
    if (url.origin !== 'https://jian.sugardot.top') return fail(404)
    if (url.pathname === '/.well-known/assetlinks.json') return Response.json(links)
    if (url.pathname === '/auth/github' && request.method === 'GET') return fallback(url)
    if (request.url === callback + '/install' && request.method === 'GET') {
      if (!/^[a-z0-9-]+$/.test(env.GITHUB_APP_SLUG || '')) return fail(503)
      return Response.redirect('https://github.com/apps/' + env.GITHUB_APP_SLUG + '/installations/new', 302)
    }
    if (request.url !== callback + '/token') return fail(404)
    if (request.method !== 'POST') return fail(405)
    if (!env.GITHUB_CLIENT_ID || !env.GITHUB_CLIENT_SECRET) return fail(503)
    if (request.headers.get('content-type')?.split(';')[0] !== 'application/x-www-form-urlencoded' ||
        !(Number(request.headers.get('content-length')) > 0 && Number(request.headers.get('content-length')) <= 2048)) return fail(400)
    const form = new URLSearchParams(await request.text())
    if (form.get('client_id') !== env.GITHUB_CLIENT_ID) return fail(400)
    const body = new URLSearchParams({ client_id: env.GITHUB_CLIENT_ID, client_secret: env.GITHUB_CLIENT_SECRET })
    const token = form.get('refresh_token')
    if (form.size === 2 && /^ghr_[A-Za-z0-9_]{16,512}$/.test(token || '')) {
      body.set('grant_type', 'refresh_token')
      body.set('refresh_token', token)
    } else if (form.size === 3 && /^[A-Za-z0-9_-]{8,256}$/.test(form.get('code') || '') && /^[A-Za-z0-9_-]{43}$/.test(form.get('code_verifier') || '')) {
      body.set('code', form.get('code'))
      body.set('code_verifier', form.get('code_verifier'))
      body.set('redirect_uri', callback)
    } else return fail(400)
    try {
      const response = await fetch('https://github.com/login/oauth/access_token', {
        method: 'POST', redirect: 'manual', headers: { Accept: 'application/json' }, body
      })
      if (response.status !== 200 && response.status !== 400) return fail(502)
      const data = await response.json()
      if (['bad_refresh_token', 'invalid_grant', 'expired_token'].includes(data.error)) return fail(401)
      const { access_token, token_type, expires_in, refresh_token, refresh_token_expires_in } = data
      if (!response.ok || data.error || !access_token || !refresh_token || !expires_in || !refresh_token_expires_in) return fail(502)
      return Response.json({ access_token, token_type, expires_in, refresh_token, refresh_token_expires_in }, { headers })
    } catch { return fail(502) }
  }
}
