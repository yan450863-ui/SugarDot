import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import worker from './worker.mjs'
const base = 'https://jian.sugardot.top/auth/github'
const env = { GITHUB_CLIENT_ID: 'app', GITHUB_CLIENT_SECRET: 'test-only' }
function post(fields, config = env) {
  const body = new URLSearchParams({client_id:'app', ...fields})
  return worker.fetch(new Request(base+'/token', {method:'POST', body, headers:{'content-length':String(body.toString().length)}}), config)
}
test('links match release identity, fallback returns only to SugarDot', async () => {
  const file = name => readFileSync(new URL('../'+name, import.meta.url),'utf8').trim()
  const [{target}] = await (await worker.fetch(new Request('https://jian.sugardot.top/.well-known/assetlinks.json'))).json()
  assert.equal(target.sha256_cert_fingerprints[0].replaceAll(':',''),file('signing-certificate.sha256').toUpperCase())
  assert.equal(target.package_name, file('release.properties').match(/applicationId=(.+)/)[1])
  const install = await worker.fetch(new Request(base+'/install'), { GITHUB_APP_SLUG:'demo' })
  assert.equal(install.headers.get('location'), 'https://github.com/apps/demo/installations/new')
  const url = base+'?state='+'a'.repeat(43)+'&code=abcdefgh'
  const page = await worker.fetch(new Request(url))
  assert.equal(page.headers.get('referrer-policy'),'no-referrer')
  assert.ok((await page.text()).includes('package='+target.package_name+';end'))
  assert.equal((await worker.fetch(new Request(url+'&code=other'))).status,400)
})
test('web exchange and renewal use fixed endpoints and filter responses', async t => {
  let calls = 0
  const refresh_token = 'ghr_'+'x'.repeat(24)
  const code = {code:'abcdefgh',code_verifier:'a'.repeat(43)}
  t.mock.method(globalThis,'fetch',async (url, options) => {
    assert.equal(url,'https://github.com/login/oauth/access_token')
    assert.equal(options.redirect,'manual')
    assert.equal(options.body.get('client_secret'),env.GITHUB_CLIENT_SECRET)
    if (!calls++) assert.equal(options.body.get('redirect_uri'),base)
    else assert.equal(options.body.get('grant_type'),'refresh_token')
    if (calls===3) return Response.json({error:'bad_refresh_token'})
    if (calls===4) return Response.redirect('https://example.org')
    return Response.json({access_token:'ghu_'+'a'.repeat(23), token_type:'bearer',expires_in:28800,refresh_token,refresh_token_expires_in:15552000, extra:'omit'})
  })
  assert.equal((await post(code,{})).status,503)
  assert.equal((await post({...code,redirect_uri:'https://example.org'})).status,400)
  assert.equal((await post({...code,client_id:'other'})).status,400)
  assert.equal(calls,0)
  for(const fields of [code,{refresh_token}]) {
    const reply=await post(fields)
    assert.equal(reply.headers.get('cache-control'),'no-store')
    const result=await reply.json()
    assert.equal(result.refresh_token,refresh_token)
    assert.ok(!('extra' in result))
  }
  assert.equal((await post({refresh_token})).status,401)
  assert.equal((await post({refresh_token})).status,502)
})
