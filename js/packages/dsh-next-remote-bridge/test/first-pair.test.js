import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, mkdir, realpath, rm, writeFile, readdir, rename } from 'node:fs/promises'
import { watch } from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { EventEmitter } from 'node:events'
import { PassThrough, Writable } from 'node:stream'
import cp from 'node:child_process'
import { syncBuiltinESMExports } from 'node:module'
import { consumeTrayRequest, pairingManager } from '../pairing.js'
import { pairingCommand } from '../codex-host.js'

async function setup(t, options = {}) {
  const root = await realpath(await mkdtemp(path.join(os.tmpdir(), 'sd-first-')))
  const folder = path.join(root, '测试 项目')
  await mkdir(folder)
  const file = path.join(root, 'show-dsh')
  const opens = [], saves = []
  // Replace only the Windows form. No real device store or UI is opened.
  t.mock.method(cp, 'spawn', (cmd, args) => {
    assert.match(args.at(-1), /pairing\.ps1$/)
    const child = new EventEmitter()
    child.stdout = new PassThrough()
    child.stdin = new Writable({ write(chunk, enc, done) { done() } })
    opens.push(child)
    queueMicrotask(() => child.stdout.write('ready\n'))
    return child
  })
  syncBuiltinESMExports()
  const manager = pairingManager({ record: {devices:[]}, host:'192.168.1.10', port:2222,
    root, user:'sugardot', save:async (...args) => saves.push(args), disconnect(){}, ...options })
  t.after(async () => {
    await manager.close()
    for (const child of opens) child.stdout.end()
    t.mock.restoreAll(); syncBuiltinESMExports()
    await rm(root,{recursive:true,force:true})
  })
  async function signal(payload) {
    await writeFile(file, payload, {flag:'wx'})
    await consumeTrayRequest(file, manager)
  }
  return { root, folder, file, manager, opens, saves, signal }
}

test('DSH first with folder consumes a tray message once, initializes one project and grants nothing', async t => {
  const {root, folder, file, manager, opens, saves} = await setup(t)
  await writeFile(file,JSON.stringify({first:true,folder}))
  await Promise.all([consumeTrayRequest(file,manager),consumeTrayRequest(file,manager)])
  assert.deepEqual(await readdir(root),[path.basename(folder)])
  assert.deepEqual(saves,[[[],folder,true]])
  assert.equal(manager.root,folder)
  assert.equal(opens.length,1)
  await manager.showIfNew(root)
  assert.equal(opens.length,1)
  assert.equal(saves.length,1)
})

test('DSH first without folder preserves default and ignores malformed signals', async t => {
  const {root,manager,opens,saves,signal} = await setup(t)
  for(const payload of ['bad','{}','{"first":false}', '{"first":true,"folder":42}', '{"first":true,"folder":"abc","devices":[]}']) await signal(payload)
  assert.equal(opens.length,0)
  await signal('first')
  assert.equal(opens.length,1)
  assert.equal(manager.root,root)
  assert.equal(saves.length,0)
})

test('DSH watches an atomic tray rename and ignores repeated notifications', {timeout:4000}, async t=>{
  const {root,folder,file,manager,opens,saves}=await setup(t)
  const received=Promise.withResolvers()
  const watcher=watch(root,(_,name)=>{
    if(name!=='show-dsh')return
    consumeTrayRequest(file,manager).then(()=>{if(opens.length)received.resolve()},received.reject)
  })
  t.after(()=>watcher.close())
  watcher.on('error',received.reject)
  await writeFile(file+'.pending',JSON.stringify({first:true,folder}))
  await rename(file+'.pending',file)
  await received.promise
  watcher.close()
  assert.equal(manager.root,folder)
  assert.equal(saves.length,1)
  assert.equal(opens.length,1)
})

for (const options of [{configuredRoot:true},{record:{root:'stored',devices:[]}}]) {
  test('DSH keeps '+(options.configuredRoot?'plugin':'stored')+' directory, still shows first invitation',async t=>{
    const {root,folder,manager,opens,saves,signal}=await setup(t,options)
    await signal(JSON.stringify({first:true,folder}))
    assert.equal(opens.length,1)
    assert.equal(manager.root,root)
    assert.equal(saves.length,0)
  })
}

test('Codex tray opens one window for simultaneous first requests and ignores unknown commands',async t=>{
  const {manager,opens,saves}=await setup(t,{fixedRoot:true})
  await pairingCommand(manager,'show-if-new:folder')
  assert.equal(opens.length,0)
  await Promise.all([pairingCommand(manager,'show-if-new'),pairingCommand(manager,'show-if-new')])
  assert.equal(opens.length,1)
  assert.equal(saves.length,0)
})

for(const fixedRoot of [true,false]) test((fixedRoot?'Codex':'DSH')+' offline paired device stays silent, explicit management still opens',async t=>{
  const record={devices:[{username:'phone',controlRoot:null,allowFull:false}]}
  const {manager,opens,saves,signal,folder,root}=await setup(t,{fixedRoot,record})
  assert.equal(manager.online,0)
  await pairingCommand(manager,'show-if-new')
  await signal(JSON.stringify({first:true,folder}))
  assert.equal(opens.length,0)
  assert.equal(manager.canControl('phone'),false)
  assert.equal(manager.root,root)
  assert.equal(saves.length,0)
  if (fixedRoot) await pairingCommand(manager,'show')
  else await signal('')
  assert.equal(opens.length,1)
})

test('DSH rejects invalid first project and failed write without showing or changing scope',async t=>{
  const {root,folder,manager,opens,signal}=await setup(t,{save:async()=>{throw Error('conflict')}})
  for(const bad of ['relative',path.parse(root).root,os.homedir(),path.join(folder,'missing')]) {
    await assert.rejects(signal(JSON.stringify({first:true,folder:bad})),/Invalid initial workspace/)
  }
  await assert.rejects(signal(JSON.stringify({first:true,folder})),/conflict/)
  assert.equal(manager.root,root)
  assert.equal(opens.length,0)
})
