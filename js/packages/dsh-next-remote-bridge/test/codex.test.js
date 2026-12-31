import assert from 'node:assert/strict'
import { realpath } from 'node:fs/promises'
import path from 'node:path'
import test from 'node:test'
import { codexChannel } from '../codex.js'

const root = await realpath(path.resolve(import.meta.dirname, '../../../../'))
const nested = path.join(root, 'js')
const outside = path.dirname(root)
const requestId = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'
const secondRequestId = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'

test('opening, polling and switching conversations never sends or acquires a writer', async () => {
  const ctrl = new AbortController()
  const writes = []
  const chat = codexChannel(root, () => true, ctrl.signal, async (signal, event) => {
    const rpc = await fixtureStart(signal,event)
    return async (method,params) => {
      if (['thread/resume','thread/start','turn/start'].includes(method)) writes.push(method)
      return rpc(method,params)
    }
  })
  for (const id of ['root-thread','nested-thread','root-thread']) {
    assert.equal((await chat('read',{id,stream:1})).attached,false)
    await chat('status',{id})
  }
  const id = 'root-thread'
  assert.equal((await chat('send',{id,text:'caption',requestId,attachments:[{name:'note.txt'}]})).error,'unsupported')
  assert.deepEqual(writes,[])
  assert.equal((await chat('attach',{id})).accepted,true)
  assert.deepEqual(writes,['thread/resume'])
  ctrl.abort()
})

test('detach releases just one writer and thread/closed invalidates the other attachment', async () => {
  const ctrl = new AbortController()
  const released = [], resumed = []
  let notify
  const chat = codexChannel(root, () => true, ctrl.signal, async (signal, event) => {
    notify = event
    const rpc = await fixtureStart(signal, event)
    return async (method, params) => {
      if (method === 'thread/unsubscribe') {
        released.push(params.threadId)
        return { status: 'unsubscribed' }
      }
      if (method === 'thread/resume') resumed.push(params.threadId)
      return rpc(method, params)
    }
  })
  const a = {id:'root-thread'}, b = {id:'nested-thread'}
  for (const thread of [a,b]) {
    await chat('read',thread)
    assert.equal((await chat('attach',thread)).accepted,true)
  }
  await chat('detach',a)
  assert.deepEqual(released,[a.id])
  assert.equal((await chat('read',b)).attached,true)
  notify('thread/closed',{threadId:b.id})
  assert.equal((await chat('read',b)).attached,false)
  await chat('attach',b)
  assert.deepEqual(resumed,[a.id,b.id,b.id])
  ctrl.abort()
})

test('stream is scoped to a turn and authorized connection; echo disappears on completion', async () => {
  const ctrl = new AbortController()
  let sendEvent, allowed = true, released = false
  const frames = [], id = 'root-thread'
  const channel = codexChannel(root, () => allowed, ctrl.signal, async (signal, event) => {
    sendEvent = event
    const call = await fixtureStart(signal, event)
    const rpc = async (method, params) => {
      if (method !== 'turn/start') return call(method, params)
      event('turn/started', {threadId:id,turn:{id:'t'}})
      return {turn:{id:'t'}}
    }
    rpc.releaseIdle = () => { released = true; event('released',{}); return true }
    return rpc
  })
  await channel('read', {id,stream:1,notify:f=>frames.push(f.text)})
  await channel('send', {id,text:'next',requestId})
  assert.equal((await channel('read',{id})).messages.at(-1).text, 'next')
  const delta = (turnId,delta) => sendEvent('item/agentMessage/delta',{threadId:id,itemId:'a',turnId,delta})
  delta('old','discard'); delta('t','one'); delta('t',' two')
  await new Promise(r=>setTimeout(r,100))
  assert.deepEqual(frames,['one two'])
  delta('t','private'); allowed=false
  await new Promise(r=>setTimeout(r,100))
  assert.equal(frames.length,1)
  allowed=true
  sendEvent('turn/completed',{threadId:id,turn:{id:'t'}})
  assert.equal((await channel('read',{id})).messages.at(-1).text,'world')
  await new Promise(r=>setTimeout(r,320))
  assert.equal(released,true)
  ctrl.abort()
})

async function fixtureStart(signal, onEvent) {
  const threads = new Map([
    ['root-thread', {
      id: 'root-thread', cwd: root, name: 'Root chat', updatedAt: 10,
      status: { type: 'notLoaded' },
      turns: [{ model: 'gpt-6.3-astra', effort: 'high', items: [
        { type: 'userMessage', content: [{ type: 'text', text: 'hello' }] },
        { type: 'agentMessage', text: 'world' },
      ] }],
    }],
    ['nested-thread', {
      id: 'nested-thread', cwd: nested, name: 'Nested chat', updatedAt: 9,
      status: { type: 'notLoaded' }, turns: [],
    }],
    ['created-thread', {
      id: 'created-thread', cwd: root, name: '', updatedAt: 11,
      status: { type: 'notLoaded' }, turns: [],
    }],
    ['outside-thread', {
      id: 'outside-thread', cwd: outside, name: 'Outside chat', updatedAt: 8,
      status: { type: 'notLoaded' }, turns: [],
    }],
  ])
  let turns = 0
  const copy = value => structuredClone(value)
  return async (method, params) => {
    if (method === 'model/list') return {
      data: [{
        model: 'gpt-6.3-astra',
        displayName: 'GPT-6.3-Astra',
        supportedReasoningEfforts: [{ reasoningEffort: 'high' }],
        defaultReasoningEffort: 'high',
        isDefault: true,
      }],
    }
    if (method === 'config/read') return { config: { model: 'gpt-6.3-astra', model_reasoning_effort: 'high' } }
    if (method === 'project/list') return { data: [] }
    if (method === 'thread/list') {
      assert.equal(params.cwd, undefined)
      const values = params.cursor === undefined
        ? [threads.get('root-thread'), threads.get('nested-thread'), threads.get('outside-thread')]
        : [threads.get('nested-thread')]
      return { data: values.map(copy), nextCursor: params.cursor === undefined ? 'page-2' : undefined }
    }
    if (method === 'thread/read') return { thread: copy(threads.get(params.threadId)) }
    if (method === 'thread/start') {
      assert.equal(params.cwd, root)
      assert.equal(params.sandbox, 'read-only')
      assert.equal(params.approvalPolicy, 'never')
      return { thread: copy(threads.get('created-thread')) }
    }
    if (method === 'thread/resume') return { thread: copy(threads.get(params.threadId)) }
    if (method === 'turn/start') {
      turns++
      const thread = threads.get(params.threadId)
      thread.status = { type: 'active' }
      onEvent('turn/started', { threadId: params.threadId })
      return { turn: { id: 'turn-' + turns } }
    }
    throw new Error('unexpected method ' + method)
  }
}

test('desktop permission changes expire phone approvals even after switching back', async t => {
  const ctrl = new AbortController()
  t.after(() => ctrl.abort())
  const id = 'root-thread', replies = []
  let notify
  const chat = codexChannel(root, () => true, ctrl.signal, async (signal, event) => {
    notify = event
    const rpc = await fixtureStart(signal, event)
    rpc.shared = true
    return rpc
  }, () => true, () => true)
  const read = () => chat('read', {id, workspace:1, syncPolicy:1})
  const change = type => notify('thread/settings/updated', {threadId:id, threadSettings:{sandboxPolicy:{type}}})
  await read()
  change('workspaceWrite')
  assert.equal((await chat('send', {id, text:'test', requestId, expectedPolicy:'workspace-write'})).accepted, true)
  notify('item/commandExecution/requestApproval', {threadId:id, turnId:'turn-1', itemId:'item', command:'git status'},
    {shared:true, id:1, respond:decision => replies.push(decision)})
  const key = (await read()).approval.key
  change('workspaceWrite')
  assert.equal((await read()).approval.key, key)
  change('readOnly')
  assert.deepEqual(replies, ['decline'])
  assert.equal((await read()).approval, undefined)
  change('workspaceWrite')
  assert.equal((await chat('approve', {id, key, decision:'accept'})).error, 'expired')
})

test('chat pairing lists and continues a thread outside the default project', async t => {
  const ctrl = new AbortController()
  t.after(() => ctrl.abort())
  const channel = codexChannel(root, () => true, ctrl.signal, fixtureStart,
    undefined, undefined, undefined, [], undefined, undefined, () => true)
  const id = 'outside-thread'
  const page = await channel('list', { offset: 0 })
  assert.ok(page.sessions.some(row => row.id === id))
  const chat = await channel('read', { id, workspace: 1 })
  assert.equal(chat.error, undefined)
  assert.equal((await channel('files', { id })).error, 'files-locked')
  assert.deepEqual(await channel('send', { id, text: 'continue', requestId }), { accepted: true })
})

test('Codex bridge follows DSH access, restore, pagination, and idempotency rules', async () => {
  const controller = new AbortController()
  let allowed = true
  const channel = codexChannel(root, () => allowed, controller.signal, fixtureStart)

  const created = await channel('create')
  assert.deepEqual(created, { id: 'created-thread' })

  const reopened = await channel('read', { id: 'root-thread', workspace: 1 })
  assert.equal(reopened.error, undefined)
  assert.deepEqual(reopened.messages.map(item => item.text), ['hello', 'world'])
  assert.equal(reopened.permissions.current, 'read-only')
  assert.equal(reopened.selected.model, 'gpt-6.3-astra')

  const hidden = await channel('read', { id: 'outside-thread' })
  assert.equal(hidden.error, 'hidden')

  const first = await channel('list', { offset: 0 })
  assert.deepEqual(first.sessions.map(item => item.id), ['root-thread', 'nested-thread'])
  assert.equal(first.next, 1)
  const second = await channel('list', { offset: first.next })
  assert.deepEqual(second.sessions.map(item => item.id), ['nested-thread'])
  const reset = await channel('list', { offset: 0 })
  assert.equal(reset.next, 1)
  assert.deepEqual((await channel('list', { offset: reset.next })).sessions.map(item => item.id), ['nested-thread'])

  const sent = await channel('send', { id: 'root-thread', text: 'continue', requestId })
  assert.deepEqual(sent, { accepted: true })
  assert.deepEqual(await channel('send', { id: 'root-thread', text: 'continue', requestId }), { accepted: true })
  assert.equal((await channel('send', { id: 'root-thread', text: 'another', requestId: secondRequestId })).error, 'busy')

  const selectedWhileBusy = await channel('select', { id: 'root-thread', provider: 'codex', model: 'gpt-6.3-astra', effort: 'high' })
  assert.equal(selectedWhileBusy.error, 'busy')

  controller.signal
  allowed = false
  assert.equal((await channel('list', { offset: 0 })).error, 'locked')
  controller.abort()
})
