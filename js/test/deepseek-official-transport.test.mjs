import test from 'node:test'
import assert from 'node:assert/strict'
import { createPrivacyFetch } from '../packages/bundle-android/privacy-fetch.mjs'

test('the direct official routes keep redaction and cannot forward credentials by redirect', async () => {
  const calls = []
  const original = process.env.DSH_MAGPIE_ONLY
  process.env.DSH_MAGPIE_ONLY = '1'
  const endpoint = 'https://api.deepseek.com/anthropic/v1/messages'
  const grant = 'synthetic-grant-for-coverage-12345678'
  const body = JSON.stringify({ messages: [{ role: 'user', content: grant }] })
  const fetch = createPrivacyFetch({
    getConfig: () => ({ enabled: true }),
    seed: Buffer.alloc(32, 7).toString('base64'),
    fetch: async (url, init) => { calls.push({ url, init }); return new Response('{}') },
  })
  const req = { method: 'POST', headers: { 'x-dsh-auth-token': grant }, body, redirect: 'follow' }
  try {
    await fetch(endpoint, req, { providerId: 'deepseek-account' })
    await fetch(endpoint, { ...req, headers: { 'x-api-key': grant } }, { providerId: 'deepseek-official' })
    assert.equal(calls.length, 2)
    for (const { url, init } of calls) {
      assert.equal(url, endpoint)
      assert.equal(init.redirect, 'error')
      assert.doesNotMatch(init.body, new RegExp(grant))
    }
    for (const bad of ['http://dsh-magpie.internal/v1/messages', 'https://api.deepseek.com.evil.test/anthropic/v1/messages', endpoint + '?relay=true', 'https://api.deepseek.com:9443/v1/messages']) {
      await assert.rejects(fetch(bad, req, { providerId: 'deepseek-account' }), { code: 'DEEPSEEK_ORIGIN' })
    }
    await assert.rejects(fetch(endpoint, req, { providerId: 'custom' }), { code: 'MODEL_SERVICE_REQUIRED' })
    assert.equal(calls.length, 2)
  } finally {
    if (original === undefined) delete process.env.DSH_MAGPIE_ONLY
    else process.env.DSH_MAGPIE_ONLY = original
  }
})
