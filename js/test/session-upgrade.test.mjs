import { temporaryVisualGuidance } from '../packages/prompts/reply-visual.js'
import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { runInNewContext } from 'node:vm'
import { preset, temporaryRequests } from '../packages/plugin-workspace/session-policy.js'

const missing = new URL('./nonexistent-preset-fixture/', import.meta.url).pathname
const request = { id: 'one', provider: 'test', model: 'local', instruction: 'reply briefly', messages: [{role:'user', text:'hello'}] }

test('temporary replies use their own default and immutable restriction without device tools', async () => {
  let input
  const api = temporaryRequests(() => ({prepareCall: async () => ({config:{}, async *stream(options) {
    input = options
    yield {type:'text-delta', text:'answer'}
    yield {type:'finish', reason:{kind:'stop'}}
  }})}), missing)
  assert.notEqual(preset(missing, 'temporary'), preset(missing, 'project'))
  assert.deepEqual(await api.reply(request), {text:'answer'})
  assert.deepEqual(input.tools, [])
  const defaults = JSON.parse(readFileSync(new URL('../packages/prompts/data/session-presets.json', import.meta.url)))
  assert.match(defaults.persona, /SugarDot.*糖点/)
  assert.equal(input.system, [defaults.persona.replace('{{model}}', 'local'), defaults.temporary, temporaryVisualGuidance,
    '本对话专属指令：\nreply briefly', 'Use Markdown **bold** sparingly for key conclusions and important values.',
    defaults.restriction].join('\n\n'))
  await api.reply({ ...request, visualFeedback: '#7 relationship.root', messages: [
    ...request.messages, { role: 'assistant', text: 'prior reply' }, { role: 'user', text: 'fix it' },
  ] })
  assert.match(input.system, /#7 relationship\.root/)
  assert.equal(input.messages.at(-1).content[0].text, 'fix it')
})

test('updated defaults leave each saved instruction independent', () => {
  const directory = mkdtempSync(join(tmpdir(), 'dsh-instructions-'))
  try {
    writeFileSync(join(directory, 'project.md'), 'custom project')
    assert.equal(preset(directory, 'project'), 'custom project')
    assert.equal(preset(directory, 'temporary'), preset(missing, 'temporary'))
    writeFileSync(join(directory, 'temporary.md'), 'custom temporary')
    assert.equal(preset(directory, 'temporary'), 'custom temporary')
  } finally {
    rmSync(directory, { recursive: true })
  }
})

test('temporary cancellation only aborts the named call', async () => {
  const api = temporaryRequests(() => ({async prepareCall(_, signal) {
    return {config:{}, async *stream() {
      await new Promise((_, reject) => { if (signal.aborted) reject(signal.reason); else signal.addEventListener('abort', () => reject(signal.reason), {once:true}) })
    }}
  }}), missing)
  const first = api.reply(request), second = api.reply({...request, id:'two'})
  api.cancel({id:'one'})
  await assert.rejects(first, {name:'AbortError'})
  await assert.rejects(api.reply({...request, id:'two'}), /invalid history/)
  api.cancel({id:'two'})
  await assert.rejects(second, {name:'AbortError'})
})

function browserClickFixture() {
  class Element {
    nodeType = 1
    get ownerDocument() { return document }
    isConnected = true; tagName = 'BUTTON'; innerText = 'Next'; clicks = 0
    getBoundingClientRect() { return {width:20, height:10, left:0, top:0, right:20, bottom:10} }
    getClientRects() { return [1] }
    getAttribute() { return null } hasAttribute() { return false } matches() { return false }
    getRootNode() { return document } closest() { return null }
    scrollIntoView() { this.scrolled = true }
    addEventListener(_type, listener) { this.listener = listener }
    removeEventListener() { this.listener = null }
    click() { this.clicks++; this.listener?.({defaultPrevented:false}) }
  }
  const element = new Element(), document = {createTreeWalker() { return {nextNode: () => null} }, documentElement:{scrollWidth:400,clientWidth:400,scrollHeight:1600,clientHeight:600},querySelectorAll: selector => selector === 'iframe' ? [] : [element]}
  const window = {innerWidth:400, innerHeight:600, getComputedStyle: () => ({})}
  runInNewContext(readFileSync(new URL('../../app/src/main/assets/browser/bridge.js', import.meta.url), 'utf8'), {
    window, document, location:{href:'https://test.invalid'}, Element, ShadowRoot:class {}, MutationObserver:class { observe() {} takeRecords() { return [] } },
  })
  return {bridge:window.__dshBrowser, element, document}
}

test('browser click rejects old references and changed target meaning before dispatch', () => {
  const {bridge, element} = browserClickFixture()
  const first = bridge.snapshot(), second = bridge.snapshot(), id = first.elements[0].id
  assert.equal(bridge.click(id, first.snapshotId).code, 'stale_snapshot')
  element.innerText = 'Delete'
  assert.equal(bridge.click(id, second.snapshotId).code, 'stale_element')
  assert.equal(element.clicks, 0)
  assert.equal(bridge.click(id, bridge.snapshot().snapshotId).dispatched, true)
  assert.equal(element.clicks, 1)
})

test('browser uses the visible part of a menu item without scrolling or selecting its neighbour', () => {
  const {bridge, element, document} = browserClickFixture()
  element.innerText = 'Private'
  const other = {innerText:'Public', matches: selector => selector.includes('button'), getRootNode: () => document}
  const click = () => {
    const snap = bridge.snapshot()
    return bridge.click(snap.elements[0].id, snap.snapshotId)
  }
  document.elementFromPoint = x => x < 7 ? element : other
  assert.equal(click().dispatched, true)
  assert.equal(element.scrolled, undefined)
  document.elementFromPoint = () => other
  assert.equal(click().code, 'occluded_element')
  assert.equal(element.clicks, 1)
})

test('browser accepts only the label associated with the requested control', () => {
  const {bridge, element, document} = browserClickFixture()
  const label = {control:null, matches: selector => selector === 'label', getRootNode: () => document}
  document.elementFromPoint = () => label
  const snap = bridge.snapshot(), id = snap.elements[0].id
  assert.equal(bridge.click(id, snap.snapshotId).code, 'occluded_element')
  label.control = element
  assert.equal(bridge.click(id, bridge.snapshot().snapshotId).dispatched, true)
  assert.equal(element.clicks, 1)
})

test('browser opens a Code menu and identifies the real ZIP attachment without dispatching it', () => {
  class Element {
    nodeType = 1
    get ownerDocument() { return document }
    isConnected = true
    constructor(tag, text, attrs = {}, parentElement = null) {
      Object.assign(this, {tagName:tag.toUpperCase(), innerText:text, attrs, parentElement})
    }
    getRootNode() { return document }
    getBoundingClientRect() { return {width:40, height:20, top:0, left:0, bottom:20, right:40} }
    getClientRects() { return [1] }
    getAttribute(key) { return this.attrs[key] ?? null }
    hasAttribute(key) { return key in this.attrs }
    matches(selector) { return selector.split(',').some(s => s === this.tagName.toLowerCase() || s === 'a[href]' && this.tagName === 'A') }
    closest(selector) { return this.matches(selector) ? this : null }
    scrollIntoView() {}
    addEventListener(_type, listener) { this.listener = listener }
    removeEventListener() { this.listener = null }
    click() { this.clicked = true; this.listener?.({defaultPrevented:false}); this.onClick?.() }
  }
  const menu = new Element('div', 'Download ZIP', {role:'menu'})
  menu.hidden = true
  const code = new Element('button', 'Code', {'aria-expanded':'false'})
  const zip = new Element('a', 'Download ZIP', {href:'https://example.test/repository.zip', download:''}, menu)
  zip.href = zip.attrs.href
  code.onClick = () => { menu.hidden = false; code.attrs['aria-expanded'] = 'true' }
  const document = {createTreeWalker() { return {nextNode: () => null} }, documentElement:{scrollWidth:400,clientWidth:400,scrollHeight:1600,clientHeight:600},body:{innerText:'Repository'}, querySelectorAll: selector => {
    if (selector === 'iframe' || selector === 'form') return []
    if (selector.startsWith('[role="dialog"]')) return [menu]
    return [code, zip]
  }}
  const window = {innerWidth:400, innerHeight:600, getComputedStyle: () => ({})}
  runInNewContext(readFileSync(new URL('../../app/src/main/assets/browser/bridge.js', import.meta.url), 'utf8'), {
    window, document, location:{href:'https://example.test/repo'}, Element, ShadowRoot:class {}, MutationObserver:class { observe() {} takeRecords() { return [] } },
  })
  const bridge = window.__dshBrowser
  const initial = bridge.snapshot()
  assert.equal(initial.openPopups, 0)
  assert.equal(initial.elements.length, 1)
  const click = bridge.click(initial.elements[0].id, initial.snapshotId)
  assert.equal(click.dispatched, true)
  assert.equal(click.expanded, true)
  const popup = bridge.snapshot(500, {section:'popup'})
  assert.equal(popup.openPopups, 1)
  assert.equal(popup.elements.length, 1)
  assert.equal(popup.elements[0].href, zip.href)
  assert.equal(bridge.click(popup.elements[0].id, popup.snapshotId).directAttachment, zip.href)
  assert.equal(zip.clicked, undefined)
})

test('browser reads the viewport and finds controls beyond the default result cap', () => {
  class Element {
    nodeType = 1
    get ownerDocument() { return document }
    isConnected = true
    constructor(name, top, tag = 'button', attrs = {}) {
      Object.assign(this, { innerText: name, top, tagName: tag.toUpperCase(), attrs, type: attrs.type })
    }
    getBoundingClientRect() { return {left:10, right:30, top:this.top, bottom:this.top + 20, width:20, height:20} }
    getClientRects() { return [this.getBoundingClientRect()] }
    getAttribute(key) { return this.attrs[key] ?? null }
    hasAttribute(key) { return key in this.attrs }
    matches(selector) { return selector.split(',').some(s => s === this.tagName.toLowerCase()) }
    getRootNode() { return document }
    closest() { return null }
  }
  const near = new Element('First control', 10)
  const far = new Element('Confirm shipping', 1400)
  const input = new Element('', 20, 'input', { autocomplete:'one-time-code', 'aria-label':'Verification', type:'text' })
  const nodes = [near, far].map(parentElement => ({ parentElement, nodeValue: parentElement.innerText }))
  nodes.push({ parentElement: far, nodeValue: 'Order   complete' })
  const controls = [near, ...Array.from({length:220}, (_, index) => new Element(`Option ${index}`, 1200)), far, input]
  const document = {documentElement:{scrollWidth:400,clientWidth:400,scrollHeight:1600,clientHeight:600},
    body:{innerText:'First control\n' + 'x'.repeat(900) + '\nConfirm shipping\nOrder   complete'},
    readyState:'complete', querySelectorAll:s => s === 'iframe' ? [] : controls,
    createTreeWalker() { let i = 0; return {nextNode: () => nodes[i++]} },
    createRange() { return {selectNodeContents(node) { this.parent = node.parentElement }, getClientRects() { return this.parent.getClientRects() }} },
  }
  const window = {innerHeight:600, innerWidth:400, getComputedStyle:() => ({})}
  runInNewContext(readFileSync(new URL('../../app/src/main/assets/browser/bridge.js', import.meta.url), 'utf8'), {
    window, document, location:{href:'https://test.invalid'}, Element, ShadowRoot:class {}, MutationObserver:class { observe() {} takeRecords() { return [] } },
  })
  const bridge = window.__dshBrowser
  const initial = bridge.snapshot()
  assert.equal(initial.elements.length, 48)
  assert.ok(initial.nextCursor)
  assert.equal(initial.elementsTruncated, true)
  const viewport = bridge.snapshot(500, {scope:'viewport', role:'button'})
  assert.equal(viewport.text, 'First control')
  assert.equal(viewport.matchedElements, 1)
  assert.equal(viewport.elements[0].inViewport, true)
  const targeted = bridge.snapshot(500, {query:'CONFIRM SHIPPING', role:'button', maxElements:3})
  assert.equal(targeted.elements.length, 1)
  assert.equal(targeted.elements[0].label, 'Confirm shipping')
  assert.equal(targeted.elements[0].inViewport, false)
  assert.match(targeted.text, /Confirm shipping/)
  assert.equal(bridge.click(viewport.elements[0].id, viewport.snapshotId).code, 'stale_snapshot')
  assert.equal(bridge.condition('order complete').matched, true)
  assert.equal(bridge.condition('order shipped').matched, false)
  const verification = bridge.snapshot(500, {query:'Verification'})
  assert.equal(bridge.type(verification.elements[0].id, verification.snapshotId, 'test').code, 'manual_signin_required')
})
