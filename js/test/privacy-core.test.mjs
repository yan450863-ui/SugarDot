import test from 'node:test'
import assert from 'node:assert/strict'
import { createVault, PrivacyMaskError, PLACEHOLDER_PATTERN } from '../packages/bundle-android/privacy-core.mjs'

const seed = 'private-test-seed-32-bytes-or-longer'
const secret = 'sk-testABCDEFGHIJKLMNOPQRSTUVWXYZ123456'
const tokenExpression = new RegExp(PLACEHOLDER_PATTERN, 'g')

test('counts actual replacement positions across both passes and structured tool fields', () => {
  const vault = createVault(seed)
  const repeated = 'sample-counting-value'
  const existing = vault.rememberSecret('sample-already-masked')
  const payload = {
    model: repeated,
    content: `${repeated} ${existing}`,
    later: `token=${repeated}`,
    arguments: JSON.stringify({ token: 'sample-structured-value', query: 'overlapping phrase' }),
  }
  const options = { words: ['overlapping', 'overlapping phrase'] }
  const { masked, maskedValues } = vault.maskJSONWithCount(payload, options)
  assert.equal(maskedValues, 4)
  assert.equal(masked.model, repeated)
  assert.equal(masked.content.match(tokenExpression).length, 2)
  assert.match(masked.later, /^token=\{\{DSH_VALUE_[a-f0-9]{24}\}\}$/)
  assert.equal(masked.arguments.match(tokenExpression).length, 2)
  assert.deepEqual(vault.maskJSONWithCount(masked, options), { masked, maskedValues: 0, reused: 0 })
  assert.deepEqual(vault.maskJSONWithCount(payload, { enabled: false }), { masked: payload, maskedValues: 0, reused: 0 })
})

test('mobile levels protect codes, labelled personal fields and conversational cues', () => {
  const sample = '验证码：382 917，收件人：欧阳娜娜，地址：北京市海淀区春风路18号3栋506室，账号：user_927，住在上海市长宁路23号，我叫李明。'
  for (const [protectionLevel, count] of [[1, 1], [2, 3], [3, 4]]) {
    const vault = createVault(seed)
    const options = { protectionLevel, personal: true }
    const result = vault.maskJSONWithCount({ content: sample }, options)
    assert.equal(result.maskedValues, count)
    assert.equal(result.reused, 0)
    assert.equal(vault.restoreText(result.masked.content), sample)
    assert.deepEqual(vault.maskJSONWithCount({ content: sample }, options), { ...result, reused: count })
    assert.equal(vault.maskJSONWithCount({ content: sample }, { ...options, personal: false }).maskedValues, 1)
    const text = '手机号：138 0000 9933，订单号：138 0000 9933，姓名：未设置，地址：https://example.org，验证码：123456789'
    assert.equal(vault.maskText(text, options).replace(tokenExpression, '*'), text.replace('138 0000 9933', '*'))
  }
})

test('keeps names and ordinary numbers even after a previous match', () => {
  const plain = '姓名：赵明月，收件人：欧阳娜娜，我叫林小雨。周三下午三点见，2027-01-01，数量：482913，版本 4.2.1，12000元，订单号：4111111111111111，编号：11010519491231002X，3.13800138000，6222021234567890123，01234567'
  for (const protectionLevel of [1, 2, 3]) {
    const vault = createVault(seed)
    const options = { protectionLevel, personal: true }
    const sample = '密码：592718，验证码：482913，身份证：11010519491231002X，银行卡：4111111111111111，数量：482913'
    const masked = vault.maskText(sample, options)
    assert.equal(masked.replace(tokenExpression, '*'), '密码：*，验证码：*，身份证：*，银行卡：*，数量：482913')
    assert.equal(vault.maskText(sample, options), masked)
    assert.equal(vault.maskText(plain, options), plain)
    assert.equal(vault.maskText('{"count":13800138000}', options), '{"count":13800138000}')
    const code = '验证码：59271845'
    const first = vault.maskText(code, options)
    assert.equal(first.replace(tokenExpression, '*'), '验证码：*')
    for (const count of ['数量：59271845', '59271845件', '59271845']) {
      assert.equal(vault.maskText(count, options), count)
    }
    assert.equal(vault.maskText(code, options), first)
  }
})

test('same values have stable placeholders and round-trip within and across vaults', () => {
  const vault = createVault(seed)
  const masked = vault.maskText(`key ${secret}, again ${secret}`)
  const tokens = masked.match(tokenExpression)
  assert.equal(tokens.length, 2)
  assert.equal(tokens[0], tokens[1])
  assert.equal(vault.restoreText(masked), `key ${secret}, again ${secret}`)
  assert.equal(createVault(seed).maskText(secret), tokens[0])
  assert.equal(createVault(seed).rememberSecret(secret), tokens[0])
  assert.equal(createVault(seed).maskJSON({ arguments: JSON.stringify({ password: secret }) }).arguments,
    JSON.stringify({ password: tokens[0] }))
  assert.notEqual(createVault('a-different-private-seed').maskText(secret), tokens[0])
  assert.equal(vault.maskText(masked), masked)
  assert.equal(vault.count, 1)
})

test('API keys, authorization, private keys, assignments and URL passwords are masked', () => {
  const vault = createVault(seed)
  const texts = [
    `Bearer abcdefghijklmnopqrstuvwxyz==`,
    'password="a secret with spaces"',
    'token=my-unprefixed-secret',
    'https://username:hunter%2123@host.test',
    '-----BEGIN PRIVATE KEY-----\nVGhpcyBpcyBhIHRlc3Q=\n-----END PRIVATE KEY-----',
    'github_pat_0123456789012345678901234567890123456789012345',
  ]
  for (const text of texts) {
    const masked = vault.maskText(text)
    assert.notEqual(masked, text)
    assert.equal(vault.restoreText(masked), text)
  }
})

test('remembered secrets are replaced without field labels and in earlier text positions', () => {
  const vault = createVault(seed)
  const original = 'A secret-word then password=secret-word'
  const masked = vault.maskText(original)
  assert.ok(!masked.includes('secret-word'))
  assert.equal(vault.restoreText(masked), original)
  assert.equal(vault.maskText('secret-word'), masked.match(tokenExpression)[0])
  const exact = vault.rememberSecret('odd!known$value')
  assert.equal(vault.maskText('odd!known$value'), exact)
})

test('programming configuration prefixes identify credentials without matching flags', () => {
  const vault = createVault(seed)
  const password = 'ordinary-secret-123'
  const text = `DB_PASSWORD='${password}'\nPOSTGRES_PASSWORD="other-secret"\nAUTH_TOKEN=auth-value\nDATABASE_URL=postgresql://admin:database-password@db.test/app\n密码：中文测试密码\npassword_length=128\nhas_password=true\nIS_AUTH_TOKEN=enabled`
  const masked = vault.maskText(text)
  for (const value of [password, 'other-secret', 'auth-value', 'database-password', '中文测试密码']) assert.ok(!masked.includes(value))
  for (const flag of ['password_length=128', 'has_password=true', 'IS_AUTH_TOKEN=enabled']) assert.ok(masked.includes(flag))
  assert.equal(vault.restoreText(masked), text)
})

test('structured tool results detect prefixed cloud credentials and Chinese secret fields', () => {
  const vault = createVault(seed)
  const payload = { messages: [{ role: 'tool', tool_call_id: 'call1', content: {
    AWS_SECRET_ACCESS_KEY: 'cloud-key-without-public-prefix', OPENAI_API_KEY: 'custom-gateway-value',
    令牌: '中文令牌内容', password_length: '128', has_password: 'enabled',
  } }] }
  const masked = vault.maskJSON(payload)
  for (const field of ['AWS_SECRET_ACCESS_KEY', 'OPENAI_API_KEY', '令牌']) assert.match(masked.messages[0].content[field], new RegExp(`^${PLACEHOLDER_PATTERN}$`))
  assert.equal(masked.messages[0].content.password_length, '128')
  assert.equal(masked.messages[0].content.has_password, 'enabled')
  assert.deepEqual(vault.restoreJSON(masked), payload)
})

test('personal matching is optional and validates identity/card checksums', () => {
  const vault = createVault(seed)
  const text = 'person@private.org 13800138000 11010519491231002X 4111 1111 1111 1111'
  assert.equal(vault.maskText(text), text)
  const masked = vault.maskText(text, { personal: true })
  assert.equal(masked.match(tokenExpression).length, 4)
  assert.equal(vault.restoreText(masked), text)
  assert.equal(vault.maskText(text, { personal: false }), text)
  const invalid = '110105194912310021 4111 1111 1111 1112 test@example.com'
  assert.equal(vault.maskText(invalid, { personal: true }), invalid)
})

test('literal words and disabled mode have explicit behavior', () => {
  const vault = createVault(seed)
  assert.equal(vault.maskText(secret, { enabled: false }), secret)
  assert.equal(vault.count, 0)
  const masked = vault.maskText('project alpha.*', { words: ['alpha.*'] })
  assert.equal(vault.restoreText(masked), 'project alpha.*')
  assert.equal(vault.maskText('project alphabet'), 'project alphabet')
  assert.equal(vault.maskText('alpha.*', { words: [] }), 'alpha.*')
  assert.equal(vault.maskText('alpha.*', { words: ['another-word'] }), 'alpha.*')
  assert.throws(() => vault.maskText('anything', { words: [''] }), PrivacyMaskError)
})

test('ordinary flags and placeholder references are not remembered as secrets', () => {
  const vault = createVault(seed)
  const text = [`token=${1}`, 'password=true', 'api_key=${MY_KEY}', 'token=$TOKEN', 'password=changeme'].join(' ')
  assert.equal(vault.maskText(text), text)
  assert.equal(vault.count, 0)
  assert.deepEqual(vault.maskJSON({ arguments: JSON.stringify({ password: 'true', token: '{{TOKEN}}' }) }),
    { arguments: JSON.stringify({ password: 'true', token: '{{TOKEN}}' }) })
})

test('protocol identifiers, schema and authentication remain valid while descriptions and text are protected', () => {
  const vault = createVault(seed)
  const payload = {
    model: secret,
    api_key: secret,
    tools: [{ type: 'function', function: { name: secret, description: `Uses ${secret}`,
      parameters: { type: 'object', properties: { [secret]: { type: 'string', enum: [secret], description: `About ${secret}` } }, required: [secret] } } }],
    messages: [{ role: 'user', content: [{ type: 'text', text: `Use ${secret}` },
      { type: 'image_url', image_url: { url: `data:image/png;base64,${secret}` } }] }],
  }
  const masked = vault.maskJSON(payload)
  assert.equal(masked.model, secret)
  assert.equal(masked.api_key, secret)
  assert.equal(masked.tools[0].function.name, secret)
  assert.equal(masked.tools[0].function.parameters.properties[secret].enum[0], secret)
  assert.equal(masked.tools[0].function.parameters.required[0], secret)
  assert.notEqual(masked.tools[0].function.description, payload.tools[0].function.description)
  assert.notEqual(masked.messages[0].content[0].text, payload.messages[0].content[0].text)
  assert.equal(masked.messages[0].content[1].image_url.url, payload.messages[0].content[1].image_url.url)
  assert.deepEqual(vault.restoreJSON(masked), payload)
  assert.deepEqual(vault.maskJSON(payload, { enabled: false }), payload)
})

test('tool arguments use business semantics and JSON-safe restoration', () => {
  const vault = createVault(seed)
  const args = { password: 'a"b\\c\nsecret', user_id: secret, nested: { token: 'short' }, query: `use ${secret}` }
  const payload = { choices: [{ message: { role: 'assistant', tool_calls: [{ id: 'call_123', type: 'function', function: { name: 'send', arguments: JSON.stringify(args) } }] } }] }
  const masked = vault.maskJSON(payload)
  const encoded = masked.choices[0].message.tool_calls[0].function.arguments
  const maskedArgs = JSON.parse(encoded)
  assert.match(maskedArgs.password, new RegExp(`^${PLACEHOLDER_PATTERN}$`))
  assert.notEqual(maskedArgs.user_id, secret)
  assert.equal(masked.choices[0].message.tool_calls[0].id, 'call_123')
  assert.deepEqual(vault.restoreJSON(masked), payload)
  assert.deepEqual(JSON.parse(vault.restoreEncodedText(encoded)), args)
  assert.throws(() => vault.maskJSON({ arguments: '{invalid' }), error => error.code === 'PRIVACY_MASK_INPUT')
})

test('Anthropic and Gemini tool argument objects retain their data structures', () => {
  const vault = createVault(seed)
  const payload = { contents: [{ parts: [{ functionCall: { name: 'write', args: { password: 'exact-value' } } }] }],
    messages: [{ role: 'assistant', content: [{ type: 'tool_use', id: 'call1', name: 'write', input: { token: 'other-value' } }] }] }
  const masked = vault.maskJSON(payload)
  assert.notEqual(masked.contents[0].parts[0].functionCall.args.password, 'exact-value')
  assert.notEqual(masked.messages[0].content[0].input.token, 'other-value')
  assert.deepEqual(vault.restoreJSON(masked), payload)
})

test('structured tool results protect named credentials even without recognizable key prefixes', () => {
  const vault = createVault(seed)
  const payload = { input: [{ type: 'function_call_output', call_id: 'call-id', output: { password: 'first-secret' } }],
    messages: [{ role: 'tool', tool_call_id: 'call-id', content: { api_key: 'second-secret' } },
      { role: 'user', content: [{ type: 'tool_result', tool_use_id: 'call-id', content: { token: 'third-secret' } }] }] }
  const masked = vault.maskJSON(payload)
  assert.notEqual(masked.input[0].output.password, 'first-secret')
  assert.notEqual(masked.messages[0].content.api_key, 'second-secret')
  assert.notEqual(masked.messages[1].content[0].content.token, 'third-secret')
  assert.deepEqual(vault.restoreJSON(masked), payload)
})

test('signed reasoning remains byte-identical and private old signed text is blocked', () => {
  const vault = createVault(seed)
  const placeholder = vault.maskText(secret)
  const upstream = { content: [{ type: 'thinking', thinking: `known ${placeholder}`, signature: 'signed-by-provider' }], encrypted_content: 'sealed-content' }
  const restored = vault.restoreJSON(upstream)
  assert.deepEqual(restored, upstream)
  assert.deepEqual(vault.maskJSON(restored), upstream)
  const oldSigned = { messages: [{ role: 'assistant', content: [{ type: 'thinking', thinking: `password=old-secret`, signature: 'old-signature' }] }] }
  assert.throws(() => vault.maskJSON(oldSigned), error => error.code === 'PRIVACY_SIGNED_CONTENT')
  assert.equal(oldSigned.messages[0].content[0].thinking, 'password=old-secret')
  const response = { content: [{ type: 'thinking', thinking: placeholder, signature: 'sig' }, { type: 'text', text: placeholder }] }
  assert.equal(vault.restoreJSON(response).content[0].thinking, placeholder)
  assert.equal(vault.restoreJSON(response).content[1].text, secret)
})

test('fail closed for resource limits and preserve active mappings', () => {
  const vault = createVault(seed, { maxValues: 1 })
  const first = vault.rememberSecret('first-secret')
  assert.throws(() => vault.rememberSecret('second-secret'), error => error.code === 'PRIVACY_MASK_LIMIT')
  assert.equal(vault.restoreText(first), 'first-secret')
  assert.throws(() => createVault(seed, { maxValueBytes: 3 }).rememberSecret('long'), PrivacyMaskError)
  assert.throws(() => createVault(seed, { maxTextLength: 3 }).maskText('long'), PrivacyMaskError)
  assert.throws(() => createVault('short'), PrivacyMaskError)
  const cycle = {}; cycle.next = cycle
  assert.throws(() => vault.maskJSON(cycle), error => error.code === 'PRIVACY_MASK_INPUT')
  assert.throws(() => createVault(seed, { maxDepth: 1 }).maskJSON({ first: { second: { third: 'x' } } }), PrivacyMaskError)
})
