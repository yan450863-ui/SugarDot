import assert from 'node:assert/strict'
import test from 'node:test'
import {createHash} from 'node:crypto'
import {mkdtemp,rm} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import path from 'node:path'
import {pairingManager} from '../pairing.js'
import {pairingScope} from '../codex-host.js'
const digest = value => createHash('sha256').update(value).digest('hex')
const scan = m => JSON.parse(m.refresh().slice('SugarDot/1 '.length))
for (const fixedRoot of [false,true]) test((fixedRoot?'Codex':'DSH')+' verified rescan keeps one device and revoked controls',async()=>{
  const user=fixedRoot?'sugardot-codex':'sugardot'
  const record={devices:[]}
  let writes=0
  const boot=()=>pairingManager({fixedRoot,record,root:process.cwd(),host:'192.168.1.2',port:2222,user,key:'test',save:async devices=>{record.devices=devices; writes++},disconnect(){}})
  const first=boot(), code=scan(first)
  let phone
  await first.issue(first.authenticate(user,code.token).ticket,{writableEnded:true,end(line){phone=JSON.parse(line)}})
  await first.handle((fixedRoot?'control:':'desktop:')+JSON.stringify({username:phone.username,enable:false,directory:process.cwd()}))
  const upgraded=boot()
  for(let i=0;i<3;i++) {
    const next=scan(upgraded), id=upgraded.authenticate(phone.username,phone.password)
    assert.ok(id)
    assert.equal(upgraded.resume('unknown',digest(next.token)),false)
    assert.equal(upgraded.resume(id.username,digest('invalid')),false)
    assert.equal(upgraded.resume(id.username,digest(next.token)),true)
    assert.equal(upgraded.authenticate(user,next.token),undefined)
    assert.equal(upgraded.canControl(id.username),false)
  }
  assert.equal(writes,2)
  assert.equal(record.devices.length,1)
  const next=scan(upgraded)
  await upgraded.handle('remove:'+phone.username)
  assert.equal(upgraded.resume(phone.username,digest(next.token)),false)
  assert.equal(upgraded.authenticate(phone.username,phone.password),undefined)
})
test('same folder set retains legacy pairing file, different grants remain isolated',async t=>{
  const dir=await mkdtemp(path.join(tmpdir(),'sugar-scope-'))
  t.after(()=>rm(dir,{recursive:true,force:true}))
  const first=await pairingScope(dir,['Z','A','B'])
  assert.equal(path.basename(first.file),digest('z\0a\0b')+'.bin')
  assert.deepEqual(await pairingScope(dir,['b','Z','a']),first)
  assert.notEqual((await pairingScope(dir,['Z','A'])).file,first.file)
  assert.notEqual((await pairingScope(dir,['Z','B','C'])).file,first.file)
})
