import { createHmac } from 'node:crypto'

export const PLACEHOLDER_PREFIX = '{{DSH_'
export const PLACEHOLDER_PATTERN = '\\{\\{DSH_[A-Z][A-Z0-9_]*_[a-f0-9]{24}\\}\\}'

const protectedKeys = new Set([
  'id', 'ids', 'model', 'role', 'type', 'name', 'namespace', 'server_label', 'server_name',
  'signature', 'thoughtSignature', 'thought_signature', 'encrypted_content', 'data',
  'media_type', 'mime_type', 'mimeType', 'image_url', 'url', 'file_id',
  'previous_response_id', 'prompt_cache_key', 'reasoning_effort', 'effort',
  'stop_reason', 'finish_reason', 'status', 'object', 'event',
])
const definitionKeys = new Set(['parameters', 'input_schema', 'output_schema', 'json_schema', 'schema', 'grammar'])
const sealedKeys = ['signature', 'thoughtSignature', 'thought_signature', 'encrypted_content']
const secretName = '(?!(?:has|is|use|needs|requires|enable|enabled|disable|disabled)[_-])(?:[A-Za-z][A-Za-z0-9_]{0,62}[_-])?(?:api[-_]?key|access[-_]?token|refresh[-_]?token|auth[-_]?token|secret(?:[-_]?access)?(?:[-_]?key)?|client[-_]?secret|password|passwd|pwd|token|authorization)|密码|密钥|令牌|口令'
const secretField = new RegExp(`^(?:${secretName})$`, 'i')
const fieldStart = `(?<![A-Za-z0-9_])(?:${secretName})["']?[ \\t]*[:=：][ \\t]*`
const builtinRules = [
  { kind: 'PRIVATE_KEY', expression: /-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY(?: BLOCK)?-----[\s\S]+?-----END (?:[A-Z0-9]+ )*PRIVATE KEY(?: BLOCK)?-----/g },
  { kind: 'API_KEY', expression: /(?<![A-Za-z0-9_-])(?:sk-(?:(?:ant|proj|or|svcacct|admin)-)?[A-Za-z0-9_-]{20,}|(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{40,}|glpat-[A-Za-z0-9_-]{20,})|AIza[0-9A-Za-z_-]{35}|(?:AKIA|ASIA)[0-9A-Z]{16}|xox[abposr]-[0-9A-Za-z-]{10,}|(?:sk|rk)_live_[0-9A-Za-z]{20,}|(?:hf_|gsk_|xai-|npm_|pypi-)[A-Za-z0-9_-]{30,}|[a-z]{2,4}_sk_[A-Za-z0-9_-]{20,}|ark-[A-Za-z0-9][A-Za-z0-9_-]{15,})(?![A-Za-z0-9_-])/g },
  { kind: 'TOKEN', expression: /\bBearer[ \t]+([A-Za-z0-9._~+\/-]{8,}={0,2})/gi, group: 1 },
  { kind: 'PASSWORD', expression: /\b[a-z][a-z0-9+.-]*:\/\/[^\s/:@]+:([^\s/@]+)@/gi, group: 1 },
  { kind: 'SECRET', expression: new RegExp(fieldStart + '(?:"((?:\\\\.|[^"\\\\\\r\\n])+)"|\'((?:\\\\.|[^\'\\\\\\r\\n])+)\')', 'gi'), group: [1, 2] },
  { kind: 'SECRET', expression: new RegExp(fieldStart + '([^\\s"\'`,;<>]+)', 'gi'), group: 1 },
]
const labelSeparator = /["']?[ \t　]*(?:[:：=]|是|为)?[ \t　]*["']?/.source
const code = /(?:验证码|校验码|动态码|短信码|一次性密码|\botp\b|\bverification[ _-]*code\b)/.source
builtinRules.push({ kind: 'SECRET', group: 1, expression: new RegExp(code + labelSeparator + /(?:#\s*)?(\d{4,8}|\d{3}[ -]\d{3})(?!\w)/.source, 'gi') })

const idLabel = /(?:订单号?|订单编号|编号|工单号?|运单号|流水号|快递单号|\b(?:order|user)[_ -]?id\b|\b(?:id|uid|order)\b)\s*(?:是|为|[:：=#])?\s*$/i
const address = /([\p{Script=Han}A-Za-z0-9-]{2,48}(?:路|街|巷|弄|村|小区|大道)[\p{Script=Han}A-Za-z0-9-]{1,26}(?:号|栋|幢|楼|室|单元|层))/.source
const person = /([\p{Script=Han}]{2,4})(?!\p{Script=Han})/.source
const surname = /^(?:欧阳|司马|上官|诸葛|东方|皇甫|尉迟|公孙|慕容|令狐|司徒|夏侯|长孙|宇文|轩辕|端木|独孤|南宫|西门|钟离|呼延|申屠|闻人|澹台|拓跋|万俟|[王李张刘陈杨黄赵吴周徐孙马朱胡郭何高林罗郑梁谢宋唐许韩冯邓曹彭曾肖萧田董袁潘于蒋蔡余杜叶程苏魏吕丁任沈姚卢姜崔钟谭陆汪范金石廖贾夏韦付傅方白邹孟熊秦邱江尹薛闫段雷侯龙史陶黎贺顾毛郝龚邵万钱严覃武戴莫孔向汤常温康施文牛樊葛邢安齐易乔伍庞颜倪庄聂章鲁岳翟殷詹申欧耿关兰焦俞左柳甘祝包宁尚符舒阮柯纪梅童凌毕单季裴霍涂成苗谷盛曲翁冉骆蓝路游辛靳管柴蒙鲍华喻祁蒲房滕屈饶解牟艾尤阳时穆农司卓古吉缪简车项连芦麦褚娄窦戚岑景党宫费卜冷晏席卫米柏宗瞿桂全佟应臧闵苟邬边卞姬师仇栾隋商刁沙荣巫寇桑郎甄丛仲虞敖巩佘池查麻苑迟邝])/
const validName = value => surname.test(value) && !/^(?:[红橙黄绿蓝紫黑白灰褐棕粉赤]+|关键字|关键词|白名单|用户名|尚未设置)$/.test(value)
const personalRules = [
  { kind: 'EMAIL', expression: /(?<![A-Za-z0-9.!#$%&'*+/=?^_`{|}~-])[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?\.[A-Za-z]{2,}(?![A-Za-z0-9.-])/g,
    valid: value => !/(?:@|\.)(?:example\.(?:com|org|net)|test|invalid|localhost)$/i.test(value) },
  { kind: 'PHONE', expression: /(?<![\dA-Za-z])(?:\+86[ -]?)?1[3-9]\d[ -]?\d{4}[ -]?\d{4}(?![\dA-Za-z])/g },
  { kind: 'PERSON', level: 2, group: 1, expression: new RegExp('(?:姓名|联系人|收件人|收货人)' + labelSeparator + person, 'gu'), valid: validName },
  { kind: 'ADDRESS', level: 2, group: 1, expression: new RegExp('(?:地址|住址|收货地)' + labelSeparator + address, 'gu') },
  { kind: 'ACCOUNT', level: 2, group: 1, expression: new RegExp('(?:账号|帐号|账户|微信号|QQ号)' + labelSeparator + /([A-Za-z0-9][\w.-]{4,31})(?![\w.@-])/.source, 'g'), valid: value => /\d/.test(value) },
  { kind: 'PERSON', level: 3, group: 1, expression: new RegExp(/(?:我叫|他叫|她叫|名叫|我的名字是)[ \t]*/.source + person, 'gu'), valid: validName },
  { kind: 'ADDRESS', level: 3, group: 1, expression: new RegExp(/(?:住在|住址在|寄到|送到|家在)[ \t]*/.source + address, 'gu') },
  { kind: 'IDENTITY', expression: /(?<![\dA-Za-z])[1-9]\d{16}[\dXx](?![\dA-Za-z])/g, valid: validIdentity },
  { kind: 'CARD', expression: /(?<![\dA-Za-z])(?:\d[ -]?){12,18}\d(?![\dA-Za-z])/g, valid: validCard },
]

export class PrivacyMaskError extends Error {
  constructor(message, code = 'PRIVACY_MASK_LIMIT') {
    super(message)
    this.name = 'PrivacyMaskError'
    this.code = code
  }
}

function validIdentity(value) {
  const year = Number(value.slice(6, 10))
  const month = Number(value.slice(10, 12))
  const day = Number(value.slice(12, 14))
  const date = new Date(Date.UTC(year, month - 1, day))
  if (year < 1900 || year > 2100 || date.getUTCFullYear() !== year || date.getUTCMonth() !== month - 1 || date.getUTCDate() !== day) return false
  const weights = [7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2]
  const sum = weights.reduce((total, weight, index) => total + Number(value[index]) * weight, 0)
  return '10X98765432'[sum % 11] === value[17].toUpperCase()
}

function validCard(value) {
  const digits = value.replace(/[ -]/g, '')
  if (digits.length < 13 || digits.length > 19 || /^(\d)\1+$/.test(digits)) return false
  let sum = 0
  for (let index = 0; index < digits.length; index++) {
    const digit = Number(digits[digits.length - 1 - index])
    const doubled = index % 2 === 1 ? digit * 2 : digit
    sum += doubled > 9 ? doubled - 9 : doubled
  }
  return sum % 10 === 0
}

function isPlaceholder(value) {
  return new RegExp(`^${PLACEHOLDER_PATTERN}$`).test(value)
}

function isProtected(key) {
  return protectedKeys.has(key) || /(?:_ids?|Ids?)$/.test(key)
}

function meaningfulSecret(value) {
  return value.length >= 4 && !/^(?:true|false|null|undefined|none|password|changeme|example)$/i.test(value)
    && !/^(?:\$\{[^}]+\}|\$[A-Za-z_][A-Za-z0-9_]*|\{\{[^}]+\}\})$/.test(value)
}

function settings(options) {
  if (options === null || typeof options !== 'object') throw new PrivacyMaskError('Invalid privacy settings', 'PRIVACY_MASK_CONFIG')
  const result = { enabled: true, secrets: true, personal: false, protectionLevel: 2, words: [], ...options }
  if (!Array.isArray(result.words) || result.words.length > 64 || result.words.some(word => typeof word !== 'string' || word.length < 2 || word.length > 256)) {
    throw new PrivacyMaskError('Invalid privacy words', 'PRIVACY_MASK_CONFIG')
  }
  return result
}

export function createVault(seed, limits = {}) {
  if (!(typeof seed === 'string' || seed instanceof Uint8Array) || seed.length < 16) {
    throw new PrivacyMaskError('Privacy seed is unavailable', 'PRIVACY_MASK_CONFIG')
  }
  const maximum = { maxValues: 10_000, maxValueBytes: 4 * 1024 * 1024, maxTextLength: 8 * 1024 * 1024, maxDepth: 100, ...limits }
  if (Object.values(maximum).some(value => !Number.isSafeInteger(value) || value <= 0)) throw new PrivacyMaskError('Invalid privacy limits', 'PRIVACY_MASK_CONFIG')
  const values = new Map()
  const placeholders = new Map()
  let bytes = 0

  function checkText(text) {
    if (typeof text !== 'string') throw new PrivacyMaskError('Privacy text must be a string', 'PRIVACY_MASK_INPUT')
    if (text.length > maximum.maxTextLength) throw new PrivacyMaskError('Privacy text exceeds the local processing limit')
  }

  function put(value, kind = 'SECRET', category = 'secrets') {
    if (!value || isPlaceholder(value)) return value
    const existing = placeholders.get(value)
    if (existing) {
      existing.categories.add(category)
      return existing.token
    }
    const size = Buffer.byteLength(value)
    if (values.size >= maximum.maxValues || bytes + size > maximum.maxValueBytes) throw new PrivacyMaskError('Privacy memory limit reached')
    const digest = createHmac('sha256', seed).update(value).digest('hex').slice(0, 24)
    const token = `{{DSH_VALUE_${digest}}}`
    if (values.has(token) && values.get(token) !== value) throw new PrivacyMaskError('Privacy placeholder collision')
    values.set(token, value)
    placeholders.set(value, { token, kind, categories: new Set([category]) })
    bytes += size
    return token
  }

  function uncoveredParts(text) {
    const parts = []
    let offset = 0
    for (const match of text.matchAll(new RegExp(PLACEHOLDER_PATTERN, 'g'))) {
      if (match.index > offset) parts.push({ offset, text: text.slice(offset, match.index) })
      offset = match.index + match[0].length
    }
    if (offset < text.length) parts.push({ offset, text: text.slice(offset) })
    return parts
  }

  function knownAllowed(entry, options, value) {
    return options.secrets && entry.categories.has('secrets') || options.personal && entry.categories.has('personal') || entry.categories.has('custom') && options.words.includes(value)
  }

  function transformText(text, options, knownOnly = false, tally) {
    checkText(text)
    if (!options.enabled) return text
    const spans = []
    const addSpan = span => {
      if (spans.length >= 50_000) throw new PrivacyMaskError('Privacy match count exceeds the local processing limit')
      spans.push(span)
    }
    for (const part of uncoveredParts(text)) {
      for (const [value, entry] of placeholders) {
        if (!knownAllowed(entry, options, value)) continue
        let position = part.text.indexOf(value)
        while (position !== -1) {
          if (entry.kind !== 'PHONE' || !idLabel.test(part.text.slice(0, position))) {
            addSpan({ start: part.offset + position, end: part.offset + position + value.length, token: entry.token })
          }
          position = part.text.indexOf(value, position + value.length)
        }
      }
      if (knownOnly) continue
      const rules = [...options.secrets ? builtinRules : [], ...options.personal ? personalRules : []]
      for (const rule of rules) {
        if (rule.level > options.protectionLevel) continue
        for (const match of part.text.matchAll(rule.expression)) {
          const groups = Array.isArray(rule.group) ? rule.group : [rule.group ?? 0]
          const group = groups.find(index => match[index] !== undefined)
          const value = match[group]
          if (!value || rule.valid && !rule.valid(value) || isPlaceholder(value) || rule.kind === 'SECRET' && !meaningfulSecret(value)) continue
          const local = match.index + (group === 0 ? 0 : match[0].lastIndexOf(value))
          if (rule.kind === 'PHONE' && idLabel.test(part.text.slice(0, local))) continue
          addSpan({ start: part.offset + local, end: part.offset + local + value.length, value, kind: rule.kind, category: options.personal && personalRules.includes(rule) ? 'personal' : 'secrets' })
        }
      }
      for (const word of options.words) {
        let position = part.text.indexOf(word)
        while (position !== -1) {
          addSpan({ start: part.offset + position, end: part.offset + position + word.length, value: word, kind: 'CUSTOM', category: 'custom' })
          position = part.text.indexOf(word, position + word.length)
        }
      }
    }
    spans.sort((left, right) => left.start - right.start || right.end - left.end)
    let cursor = 0
    let output = ''
    for (const span of spans) {
      if (span.start < cursor) continue
      const token = span.token ?? put(span.value, span.kind, span.category)
      output += text.slice(cursor, span.start) + token
      if (tally && token !== text.slice(span.start, span.end)) tally.maskedValues++
      cursor = span.end
    }
    return output + text.slice(cursor)
  }

  function restoreText(text) {
    checkText(text)
    return text.replace(new RegExp(PLACEHOLDER_PATTERN, 'g'), token => values.get(token) ?? token)
  }

  function restoreEncodedText(text) {
    checkText(text)
    return text.replace(new RegExp(PLACEHOLDER_PATTERN, 'g'), token => values.has(token) ? JSON.stringify(values.get(token)).slice(1, -1) : token)
  }

  function walkJSON(value, options, restore, tally) {
    const visited = new Set()
    let textLength = 0
    function visit(current, context = 'normal', key = '', parentType = '', depth = 0) {
      if (depth > maximum.maxDepth) throw new PrivacyMaskError('Privacy JSON nesting exceeds the local processing limit')
      if (typeof current === 'string') {
        textLength += current.length
        if (textLength > maximum.maxTextLength) throw new PrivacyMaskError('Privacy payload exceeds the local processing limit')
        if (current.startsWith('data:') || context !== 'business' && isProtected(key)) return current
        if (context === 'definition' && key !== 'description') return current
        if (context === 'signed') {
          if (restore) return current
          if (transformText(current, options) !== current) {
            throw new PrivacyMaskError('Signed reasoning contains private text that cannot be safely remasked; start a new conversation', 'PRIVACY_SIGNED_CONTENT')
          }
          return current
        }
        if (key === 'arguments' || key === 'partial_json') {
          try {
            const parsed = JSON.parse(current)
            const result = visit(parsed, 'business', '', '', depth + 1)
            return JSON.stringify(result)
          } catch (error) {
            if (error instanceof PrivacyMaskError) throw error
            if (restore) return restoreEncodedText(current)
            throw new PrivacyMaskError('Invalid JSON in protected tool arguments', 'PRIVACY_MASK_INPUT')
          }
        }
        if (restore) return restoreText(current)
        if (context === 'business' && options.secrets && secretField.test(key) && meaningfulSecret(current)) {
          const token = put(current)
          if (tally && token !== current) tally.maskedValues++
          return token
        }
        return transformText(current, options, false, tally)
      }
      if (current === null || typeof current !== 'object') return current
      if (visited.has(current)) throw new PrivacyMaskError('Cyclic privacy payload', 'PRIVACY_MASK_INPUT')
      visited.add(current)
      try {
        if (Array.isArray(current)) return current.map(item => visit(item, context, key, parentType, depth + 1))
        const type = typeof current.type === 'string' ? current.type : parentType
        const signed = depth > 0 && context !== 'business' && sealedKeys.some(field => typeof current[field] === 'string' && current[field])
        const result = {}
        for (const [field, item] of Object.entries(current)) {
          let childContext = context
          if (context !== 'business') {
            if (signed) childContext = 'signed'
            else if (definitionKeys.has(field) || field === 'tools' || field === 'functions') childContext = 'definition'
            else if (field === 'arguments' || field === 'input' && /(?:tool_use|function_call|mcp_call|custom_tool_call)$/.test(type)
              || field === 'content' && (type === 'tool_result' || current.role === 'tool')
              || field === 'output' && /(?:function_call_output|mcp_call_output|custom_tool_call_output)$/.test(type)
              || field === 'args' && key === 'functionCall' || field === 'response' && key === 'functionResponse') childContext = 'business'
          }
          if (depth === 0 && secretField.test(field)) {
            Object.defineProperty(result, field, { value: item, enumerable: true, configurable: true, writable: true })
          } else {
            Object.defineProperty(result, field, { value: visit(item, childContext, field, type, depth + 1), enumerable: true, configurable: true, writable: true })
          }
        }
        return result
      } finally {
        visited.delete(current)
      }
    }
    return visit(value)
  }

  function maskJSON(value, options, tally) {
    const configured = settings(options)
    if (!configured.enabled) return value
    const masked = walkJSON(value, configured, false, tally)
    return walkJSON(masked, configured, false, tally)
  }

  return {
    maskText(text, options = {}) {
      const configured = settings(options)
      const masked = transformText(text, configured)
      return transformText(masked, configured, true)
    },
    restoreText,
    restoreEncodedText,
    maskJSON(value, options = {}) {
      return maskJSON(value, options)
    },
    maskJSONWithCount(value, options = {}) {
      const tally = { maskedValues: 0 }
      const before = values.size
      const masked = maskJSON(value, options, tally)
      return { masked, maskedValues: tally.maskedValues, reused: tally.maskedValues - (values.size - before) }
    },
    restoreJSON(value) { return walkJSON(value, settings({}), true) },
    rememberSecret(value) { checkText(value); return put(value) },
    get count() { return values.size },
  }
}
