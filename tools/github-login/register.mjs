// Run once on the build machine. Pass the client secret to Wrangler over stdin only.
import { createServer } from 'node:http'
import { randomBytes } from 'node:crypto'
import { spawnSync } from 'node:child_process'
import { existsSync, readFileSync, appendFileSync } from 'node:fs'
import { resolve } from 'node:path'

const home = 'https://jian.sugardot.top'
const gradle = resolve(import.meta.dirname, '../../../../toolchains/gradle/gradle.properties')
const wrangler = process.env.WRANGLER_JS || resolve(import.meta.dirname, '../../../../../网站/node_modules/wrangler/bin/wrangler.js')
const state = randomBytes(32).toString('hex')
const property = 'dsh.githubRepositoryClientId'
const configured = () => existsSync(gradle) && readFileSync(gradle, 'utf8').split(/\r?\n/).some(s => s.trim().startsWith(property + '='))
if (!existsSync(wrangler) || configured()) throw Error('Check Wrangler and the existing GitHub App configuration')
const host = '127.0.0.1:39471'
const origin = 'http://' + host
const manifest = {
  name: 'SugarDot Mobile', url: home, public: true,
  redirect_url: origin + '/complete', callback_urls: [home + '/auth/github'],
  hook_attributes: { active: false },
  default_permissions: { contents: 'write', issues: 'write', pull_requests: 'write', metadata: 'read' },
}
let busy = false
const server = createServer(async (req, res) => {
  res.setHeader('Cache-Control', 'no-store')
  res.setHeader('Referrer-Policy', 'no-referrer')
  res.setHeader('Content-Security-Policy', "default-src 'none'; frame-ancestors 'none'; form-action https://github.com 'self'; base-uri 'none'")
  res.setHeader('Content-Type', 'text/html; charset=utf-8')
  const url = new URL(req.url, origin)
  if (req.headers.host !== host || req.method !== 'GET' || busy) return res.writeHead(403).end()
  if (url.pathname === '/') {
    try {
      const reply = await fetch('https://api.github.com/rate_limit', { signal: AbortSignal.timeout(8000) })
      if (!reply.ok) throw Error()
      const { remaining, reset } = (await reply.json()).resources.core
      if (!remaining) {
        const delay = Math.max(15, reset - Math.floor(Date.now() / 1000) + 2)
        res.setHeader('Refresh', String(delay))
        return res.end('GitHub 请求额度已用完，' + new Date(reset * 1000).toLocaleTimeString('zh-CN') + ' 自动重试。')
      }
    } catch {
      res.setHeader('Refresh', '30')
      return res.end('暂时无法连接 GitHub，30 秒后自动重试。')
    }
    const payload = JSON.stringify(manifest).replaceAll('&','&amp;').replaceAll('"','&quot;')
    return res.end('<!doctype html><meta charset="utf-8"><title>糖点 · GitHub</title><form method="post" action="https://github.com/settings/apps/new?state=' + state + '"><input type="hidden" name="manifest" value="' + payload + '"><p>请使用 yan450863-ui 登录 GitHub。</p><button>前往 GitHub 创建 SugarDot Mobile</button></form>')
  }
  const code = url.searchParams.get('code')
  if (url.pathname !== '/complete' || url.searchParams.get('state') !== state || !/^[a-zA-Z0-9_-]{8,256}$/.test(code || '')) return res.writeHead(400).end()
  busy = true
  try {
    const reply = await fetch('https://api.github.com/app-manifests/' + code + '/conversions', {
      method:'POST', redirect:'error', headers: { Accept:'application/vnd.github+json', 'User-Agent':'SugarDot-registration' }
    })
    if (reply.status !== 201) throw Error()
    const { owner, client_id, client_secret, slug } = await reply.json()
    if (owner?.login.toLowerCase() !== 'yan450863-ui' || !/^(Iv1[.][a-fA-F0-9]{16}|Iv23[A-Za-z0-9]{16})$/.test(client_id) || !client_secret || !/^[a-z0-9-]+$/.test(slug) || configured()) throw Error()
    const result = spawnSync(process.execPath, [wrangler,'secret','bulk','--config','wrangler.jsonc'], {
      cwd:import.meta.dirname, windowsHide:true, timeout:90000, stdio:['pipe','ignore','ignore'],
      input: JSON.stringify({ GITHUB_CLIENT_ID:client_id, GITHUB_CLIENT_SECRET:client_secret, GITHUB_APP_SLUG:slug })
    })
    if (result.status !== 0) throw Error()
    appendFileSync(gradle, '\n' + property + '=' + client_id + '\n')
    res.end('配置完成。<a href="https://github.com/settings/apps/' + slug + '">启用 Device Flow</a> · <a href="https://github.com/apps/' + slug + '/installations/new">选择仓库</a>')
    console.log('GitHub App configured')
  } catch {
    res.writeHead(502).end('配置未完成。请在 GitHub 开发者设置中核对已创建的应用，勿重复创建。')
    console.error('Registration not confirmed')
  } finally { server.close() }
})
server.listen(39471, '127.0.0.1', () => console.log(origin))
setTimeout(() => server.close(), 3600000).unref()
