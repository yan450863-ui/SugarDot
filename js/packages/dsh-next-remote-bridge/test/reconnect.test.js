import assert from 'node:assert/strict'
import { EventEmitter } from 'node:events'
import { realpath } from 'node:fs/promises'
import path from 'node:path'
import test from 'node:test'
import { assistants } from '../assistants.js'
import { channelRegistry, lanListener } from '../connections.js'
import { pairingManager } from '../pairing.js'

class Channel extends EventEmitter {
  close() { this.closed = true; this.emit('close') }
}

test('only active DSH grants carry over, without restoring disabled files or controls',async()=>{
  const root = process.cwd()
  const record = {devices:[{username:'one',desktopRoot:root,desktopScope:'root',fileSharing:false,controlRoot:null,hash:'private'},
    {username:'two',desktopScope:null,desktopRoot:null},{username:'three',desktopRoot:'unrelated'}]}
  const m = pairingManager({root,record,save:async()=>{}})
  assert.ok(m.canUseDesktopAll('one'))
  assert.equal(m.canPreview('one'),false)
  assert.equal(m.canControl('one'),false)
  assert.equal(m.canUseDesktopAll('two'),false)
  assert.equal(m.canUseDesktopAll('three'),false)
  assert.ok(!JSON.stringify(m.permissions()).includes('private'))
  await assert.rejects(m.change({username:'one',permission:'unknown',enable:true}))
  await m.change({username:'one',permission:'control',enable:true})
  assert.ok(m.canControl('one'))
  assert.equal(m.canPreview('one'),false)
})

test('scanning the PC QR grants one selected phone all chats, preview and policy controls', async () => {
  const root = await realpath('.')
  const manager = pairingManager({ host: '192.168.1.2', port: 2222, user: 'dsh', key: 'fixture', root,
    record: { devices: [] }, save: async () => {} })
  const code = manager.refresh()
  const identity = JSON.parse(code.slice('SugarDot/1 '.length))
  const identityCheck = manager.authenticate('dsh', identity.token)
  assert.ok(identityCheck?.ticket)
  let returned
  await manager.issue(identityCheck.ticket, { writableEnded: false, end: value => { if (value) returned = JSON.parse(value) } })
  assert.match(returned.username, /^sd-[a-f0-9]{16}$/)
  assert.equal(manager.canUseDesktopAll(returned.username), true)
  assert.equal(manager.canPreview(returned.username), true)
  assert.equal(manager.canControl(returned.username), true)
  assert.equal(manager.authenticate('dsh', identity.token), undefined)
})

test('a reconnect drains the old journal, skips superseded attempts and isolates other phones', async () => {
  const registry = channelRegistry()
  const drained = Promise.withResolvers()
  const old = new Channel(), other = new Channel(), obsolete = new Channel(), live = new Channel()
  let starts = 0, stops = 0
  await registry.open('one', 'app', old, () => () => { stops++; return drained.promise })
  await registry.open('two', 'app', other, () => () => {})
  const first = registry.open('one', 'app', obsolete, () => assert.fail('superseded'))
  const second = registry.open('one', 'app', live, () => { starts++; return () => { stops++ } })
  assert.ok(old.closed && obsolete.closed && !other.closed)
  await Promise.resolve()
  assert.equal(starts, 0)
  drained.resolve()
  await Promise.all([first, second])
  old.emit('end')
  assert.equal(starts, 1)
  assert.equal(stops, 1)
  await registry.disconnect('one')
  assert.ok(live.closed && !other.closed)
  await registry.stop()
  assert.ok(other.closed)
  assert.equal(stops, 2)
})

test('disconnection during cleanup cancels a pending replacement', async () => {
  const registry = channelRegistry()
  const drained = Promise.withResolvers()
  const old = new Channel(), incoming = new Channel()
  await registry.open('one', 'main', old, () => () => drained.promise)
  old.emit('end')
  const next = registry.open('one', 'main', incoming, () => assert.fail('revoked'))
  const stop = registry.stop()
  drained.resolve()
  await Promise.all([stop, next])
  assert.ok(incoming.closed)
})

test('offline boot, port busy, resumed Wi-Fi, new address and plugin stop', async () => {
  const changes = [], closed = []
  let addresses = [], busy = true
  const watcher = lanListener({
    addresses: () => addresses, changed: host => changes.push(host),
    listen: async host => {
      if (busy) throw Object.assign(new Error('port busy (fixture)'), { code: 'EADDRINUSE' })
      return { address: () => host }
    },
    detach: server => closed.push(server.address()),
  })
  await watcher.start()
  addresses = ['192.168.1.2']
  await watcher.check()
  busy = false
  await watcher.check()
  addresses.unshift('192.168.1.7')
  await watcher.check()
  addresses.pop()
  await watcher.check()
  await watcher.stop()
  await watcher.check()
  assert.deepEqual(changes, [null, null, '192.168.1.2', null, '192.168.1.7'])
  assert.deepEqual(closed, ['192.168.1.2', '192.168.1.7'])
})

test('reconnect retains grants, revalidates original chat and never expands folder scope', async () => {
  const root = await realpath('.'), other = path.dirname(root)
  let record = { devices: [{ username: 'one', desktopRoot: root }] }
  const disconnected = []
  const manager = () => pairingManager({
    root, record, disconnect: user => disconnected.push(user),
    save: async devices => { record = { devices } },
  })
  const items = [
    { sessionId: 'here', cwd: root }, { sessionId: 'elsewhere', cwd: other },
    { sessionId: 'gone', cwd: root }, { sessionId: 'side', cwd: other, origin: 'side' },
    { sessionId: 'child', cwd: root, parentSessionId: 'here' }, { sessionId: 'sugardot_internal', cwd: root },
  ]
  const header = id => ({ id, cwd: items.find(item => item.sessionId === id).cwd })
  const ctx = { agents: new Map(), get: key => ({
    sessionController: { list: async () => ({ items }) },
    workspaceRegistry: { archivedSessionIds: ['gone'], state: { defaultWorkspaceId: 'default' }, list: () => [
      {id:'default',path:root,title:'已改名',sessionIds:['here']},
      {id:'work',path:other,title:'工作间',sessionIds:['elsewhere']}
    ] },
    sessionQuery: {
      readTitleSnapshots: async ids => ids.map(id => ({ value: { session: header(id) } })),
      observeSession: async id => ({ header: header(id), events: [], [Symbol.dispose]() {} }),
    },
  })[key] }
  const phone = m => assistants(ctx, root, m, 'one', new AbortController().signal)
  const m = manager()
  assert.deepEqual((await phone(m)('list')).sessions.map(row=>[row.id,row.project,row.projectId]),
    [['here','DSH · ',undefined],['elsewhere','DSH · 工作间','work']])
  const restored = manager()
  const remote = phone(restored)
  assert.deepEqual(await remote('capabilities'), { dsh: true, codex: false, version: 2, metrics: 1, dshScope: 'all' })
  assert.equal((await remote('send', { id: 'elsewhere' })).error, 'hidden')
  assert.deepEqual((await remote('read', { id: 'elsewhere' })).messages, [])
  assert.equal((await remote('read', { id: 'gone' })).error, 'hidden')
  assert.deepEqual((await remote('list')).sessions.map(row => row.id), ['here', 'elsewhere'])
  await restored.change({username:'one',permission:'remove'})
  assert.deepEqual(disconnected,['one'])
  assert.equal((await remote('list')).error, 'locked')
})

test('DSH pause persists over network changes until explicit resume',async()=>{
  let opens=0,closed=0
  const l=lanListener({addresses:()=>['192.168.1.8'],changed(){},detach(){closed++},listen:async()=>{opens++;return {address:()=>true}}})
  await l.start(true);await l.check();assert.equal(opens,0)
  await l.resume();assert.equal(l.active,true);await l.pause();await l.check();assert.equal(opens,1);assert.equal(closed,1)
  await l.resume();assert.equal(opens,2);await l.stop();assert.equal(closed,2)
})
