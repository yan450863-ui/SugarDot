import assert from 'node:assert/strict'
import test from 'node:test'
import {createHash} from 'node:crypto'
import {mkdtemp,rm,realpath,mkdir} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import path from 'node:path'
import {pairingManager} from '../pairing.js'
import {loadPairing,pairingScope} from '../codex-host.js'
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

for(const fixedRoot of [true,false]) test((fixedRoot?'Codex':'DSH')+' same model phones keep different grants after folder change and rescan',{skip:process.platform!=='win32'},async t=>{
  const dir=await realpath(await mkdtemp(path.join(tmpdir(),'sugar-pair-')))
  t.after(()=>rm(dir,{recursive:true,force:true}))
  const root=path.join(dir,'旧'),target=path.join(dir,'新')
  await mkdir(root);await mkdir(target)
  const user=fixedRoot?'sugardot-codex':'sugardot'
  const record={devices:[]}
  const boot=folder=>pairingManager({root:folder,user,record,fixedRoot,host:'192.168.0.2',save:async devices=>{record.devices=devices},disconnect(){}})
  let m=boot(root)
  const pair=async()=>{
    let phone
    await m.issue(m.authenticate(user,scan(m).token).ticket,{writableEnded:true,end(line){phone=JSON.parse(line)}},'Redmi K70')
    return phone
  }
  const a=await pair(),b=await pair()
  assert.ok(m.allFolders(a.username)&&m.allFolders(b.username))
  const change=(kind,phone,enable)=>m.handle(kind+':'+JSON.stringify({username:phone.username,enable,directory:root}))
  await change('folders',a,false); await change('terminal',b,true); await change('coop',b,true)
  await change(fixedRoot?'control':'attachment',a,false)
  if(fixedRoot){
    const old=await loadPairing(dir,[root])
    const imported=await loadPairing(dir,[target],true,root)
    assert.equal(old.record.fingerprint,imported.record.fingerprint)
    const again=await loadPairing(dir,[root,target],true)
    assert.equal(again.record.fingerprint,old.record.fingerprint)
    const {moveGrants}=await import('../pairing.js')
    record.devices=moveGrants(record.devices,root,target)
  }else await m.handle('folder:'+target)
  m=boot(target)
  for(const phone of [a,b]){
    assert.ok(m.authenticate(phone.username,phone.password))
    assert.ok(m.resume(phone.username,digest(scan(m).token)))
    assert.ok(m.canPreview(phone.username))
  }
  assert.deepEqual(record.devices.map(d=>d.name),['Redmi K70','Redmi K70'])
  assert.equal(m.allFolders(a.username),false);assert.equal(m.allFolders(b.username),true)
  assert.equal(m.canTerminal(a.username),false);assert.equal(m.canTerminal(b.username),true)
  assert.equal(m.canCooperate(a.username),false);assert.equal(m.canCooperate(b.username),true)
  assert.equal(fixedRoot?m.canControl(a.username):m.canUpload(a.username),false)
  assert.ok(m.canControl(b.username)&&m.canUpload(b.username))
})
