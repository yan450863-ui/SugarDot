import assert from 'node:assert/strict'
import test from 'node:test'
import {createHash, randomBytes} from 'node:crypto'
import {once} from 'node:events'
import {createInterface} from 'node:readline'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {mkdtemp, readFile, writeFile, mkdir, rm, link, readdir, realpath} from 'node:fs/promises'
import ssh2 from 'ssh2'
import {installCodex} from '../codex-host.js'
import {connectClient, createAccessRecord, privateAddresses} from '../transport.js'
import {channelRegistry} from '../connections.js'
import {pairingManager} from '../pairing.js'
import {lanFiles} from '../lan-files.js'

const digest = buffer => createHash('sha256').update(buffer).digest('hex')
async function folder(t) {
  const root = await mkdtemp(join(tmpdir(),'sugardot-lan-'))
  t.after(()=>rm(root,{recursive:true,force:true}))
  return realpath(root)
}

test('file-only QR and SSH, private LAN, bidirectional chunks, reconnect and revoke', {timeout:25000},async t=>{
  const root=await folder(t)
  const host = process.env.SUGARDOT_TEST_LAN === '1' ? privateAddresses()[0] : '127.0.0.1'
  assert.ok(host)
  const clients=new Map(),registry=channelRegistry()
  const record=createAccessRecord().payload
  const key='ssh-rsa '+ssh2.utils.parseKey(record.privateKey).getPublicSSH().toString('base64')
  const server=new ssh2.Server({hostKeys:[record.privateKey]},client=>{
    clients.set(client,undefined)
    connectClient(client,installCodex,manager,clients,registry)
    client.once('close',()=>clients.delete(client))
  })
  await new Promise((resolve,reject)=>{server.once('error',reject);server.listen(0,host,resolve)})
  const port=server.address().port
  const manager=pairingManager({record,host,port,user:'sugardot-files',key,root,save:async()=>{},fixedRoot:true,
    disconnect:username=>{void registry.disconnect(username)}})
  const opened=[]
  t.after(async()=>{
    await registry.stop()
    for(const c of opened)c.destroy()
    for(const c of clients.keys())c.end()
    server.close()
    await manager.close()
  })
  const qr=JSON.parse(manager.refresh().slice('SugarDot/1 '.length))
  assert.equal(qr.user,'sugardot-files')
  async function open(username,password,command){
    const client=new ssh2.Client()
    opened.push(client)
    const ready=once(client,'ready')
    client.connect({host,port,username,password,readyTimeout:3000,
      hostVerifier:b=>'SHA256:'+createHash('sha256').update(b).digest('base64').replace(/=+$/,'')===qr.fingerprint})
    await ready
    const stream=await new Promise((resolve,reject)=>client.exec(command,(e,s)=>e?reject(e):resolve(s)))
    return {stream,client,lines:createInterface({input:stream})[Symbol.asyncIterator]()}
  }
  const pair=await open(qr.user,qr.token,'sugardot-pair-v1')
  const device=JSON.parse((await pair.lines.next()).value)
  pair.client.end()
  assert.equal(manager.authenticate(qr.user,qr.token),undefined)
  for(const fn of ['canFull','canControl','canUseCodex','canCooperate','canUpload'])assert.equal(manager[fn](device.username),false)
  const second = JSON.parse(manager.refresh().slice('SugarDot/1 '.length))
  const resume = await open(device.username,device.password,'sugardot-resume-v1 '+digest(second.token))
  assert.equal((await resume.lines.next()).value,'OK')
  resume.client.end()
  assert.equal(manager.authenticate(second.user,second.token),undefined)
  assert.equal(manager.resume(device.username,digest(second.token)),false)
  async function session(){
    const {stream,client,lines}=await open(device.username,device.password,"sh -c 'while IFS= read -r l; do :; done; dsh --profile sdk'")
    stream.write('DSH_REMOTE_ID=lan-test\nDSH_REMOTE_WORKDIR=\n\n')
    assert.equal((await lines.next()).value,'DSH-REMOTE-OK lan-files')
    let id=0
    const rpc=async(method,params={})=>{
      stream.write(JSON.stringify({jsonrpc:'2.0',id:++id,method,params})+'\n')
      const r=JSON.parse((await lines.next()).value)
      assert.equal(r.id,id)
      return r.result
    }
    assert.deepEqual(await rpc('initialize'),{sugarDotFiles:1})
    return {rpc,client}
  }
  const {rpc,client}=await session()
  assert.equal((await rpc('desktop/list')).error,'unsupported')
  assert.equal((await rpc('session/send')).error,'unsupported')
  assert.equal((await rpc('lan/info')).version,1)
  const buf=randomBytes(805218)
  const relative='项目 图/测试视频.mp4'
  await mkdir(join(root,'项目 图'))
  await writeFile(join(root,relative),buf)
  const results=await rpc('lan/find',{query:'视频'})
  assert.equal(results.files[0].path,relative)
  let reply=await rpc('lan/fetch',{path:relative,offset:0})
  const parts=[]
  while(true){
    parts.push(Buffer.from(reply.data,'base64'))
    if(reply.sha256)break
    reply=await rpc('lan/next',{offset:reply.offset})
  }
  assert.equal(reply.sha256,digest(buf))
  assert.deepEqual(Buffer.concat(parts),buf)
  client.end()
  const other=await session()
  const {uploadId}=await other.rpc('lan/uploadStart',{name:'手机.mp4',size:buf.length})
  let offset=0
  for(const part of parts){
    const result=await other.rpc('lan/uploadChunk',{uploadId,offset,data:part.toString('base64')})
    assert.equal(result.offset,offset+=part.length)
  }
  const result=await other.rpc('lan/uploadFinish',{uploadId,offset,sha256:digest(buf)})
  assert.match(result.path,/^SugarDot-Inbox\/phone-[^/]+\/手机.mp4$/)
  assert.deepEqual(await readFile(join(root,result.path)),buf)
  await manager.change({permission:'remove',username:device.username})
  assert.equal(manager.paired(device.username),false)
  assert.equal(manager.authenticate(device.username,device.password),undefined)
  t.diagnostic((host==='127.0.0.1'?'loopback':'private interface')+' · 805218 bytes each way over SSH, exact bytes verified')
})

test('limit shared paths, reject links, changed snapshots, unknown methods, revocation and interrupted uploads',async t=>{
  const root=await folder(t)
  const life=new AbortController()
  const rpc=lanFiles(root,life.signal,()=>true)
  await writeFile(join(root,'demo.pdf'),Buffer.alloc(500000))
  await writeFile(join(root,'credentials.json'),'fixture')
  await writeFile(join(root,'empty.txt'),'')
  await link(join(root,'credentials.json'),join(root,'copy.txt'))
  for(const path of ['../demo.pdf','/demo.pdf','C:\\demo.pdf','credentials.json','copy.txt','.env','demo.pdf:more']){
    assert.equal((await rpc('fetch',{path,offset:0})).error,'unavailable')
  }
  assert.equal((await rpc('fetch',{path:'empty.txt',offset:0})).sha256,digest(''))
  const page=await rpc('fetch',{path:'demo.pdf',offset:0})
  await writeFile(join(root,'demo.pdf'),'changed')
  assert.equal((await rpc('next',{offset:page.offset})).error,'unavailable')
  assert.equal((await rpc('uploadStart',{name:'app.exe',size:0})).error,'unavailable')
  const {uploadId}=await rpc('uploadStart',{name:'ok.pdf',size:0})
  assert.equal((await rpc('uploadFinish',{uploadId,offset:0,sha256:'wrong'})).error,'unavailable')
  assert.deepEqual(await readdir(join(root,'SugarDot-Inbox')),[])
  assert.equal((await rpc('exec')).error,'unsupported')
  life.abort()
  assert.equal((await rpc('find',{query:''})).error,'disconnected')
})
