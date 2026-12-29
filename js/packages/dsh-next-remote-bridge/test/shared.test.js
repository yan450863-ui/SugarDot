import test from 'node:test'
import assert from 'node:assert/strict'
import {mkdtemp, mkdir, readFile, realpath, rm} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import path from 'node:path'
import {randomUUID,createHash} from 'node:crypto'
import {desktopChannel} from '../desktop.js'
import {codexChannel} from '../codex.js'
import {pairingManager} from '../pairing.js'

async function setup(t) {
  const root=await realpath(await mkdtemp(path.join(tmpdir(),'sugardot-shared-')))
  const prior=process.env.LOCALAPPDATA
  process.env.LOCALAPPDATA=root
  t.after(()=>{if(prior===undefined)delete process.env.LOCALAPPDATA;else process.env.LOCALAPPDATA=prior})
  const ctrl=new AbortController()
  t.after(async()=>{ctrl.abort();await rm(root,{recursive:true,force:true})})
  return {root,signal:ctrl.signal}
}

test('DSH uploads require a send grant, surface tools, and wait for explicit send',async t=>{
  const {root:cwd,signal}=await setup(t)
  const manager=pairingManager({root:cwd,record:{devices:[{username:'a',desktopRoot:cwd,previewRoot:cwd}]}})
  assert.equal(manager.canUpload('a'),false)
  const id='session',header={id,cwd},sent=[]
  const agent={id,status:'idle',session:{header,seq:4},model:{current:()=>null}}
  const events=[{seq:1,type:'tool/call',data:{callId:'a',name:'shell'}},{seq:2,type:'tool/result',data:{message:{toolCallId:'a'}}}]
  const services={workspaceRegistry:{archivedSessionIds:[]},sessionController:{list:()=>({items:[{sessionId:id,cwd}]}),resolveAgent:()=>({agent}),prompt:p=>{sent.push(p);return {accepted:true}}},sessionQuery:{observeSession:()=>({header,events,[Symbol.dispose](){}})}}
  let grant=false
  const channel=desktopChannel({get:k=>services[k],agents:new Map([[id,agent]]),workingDirectory:{get:()=>cwd}},cwd,()=>true,signal,{files:()=>true,uploads:()=>grant})
  const call=(act,p={})=>channel(act,{id,...p})
  const page=await call('read',{workspace:1,tools:1})
  assert.equal(page.uploadAllowed,false);assert.equal(page.messages[0].tool.kind,'command')
  assert.equal(page.messages[0].tool.status,'done')
  events.pop()
  assert.equal((await call('read',{tools:1})).messages.length,0)
  agent.status='running'
  assert.equal((await call('read',{tools:1})).messages[0].tool.status,'running')
  agent.status='idle'
  const file={name:'文档.txt',size:3}
  assert.equal((await call('uploadStart',file)).error,'inbox_denied')
  grant=true;assert.equal((await call('status')).uploadAllowed,true)
  const {uploadId}=await call('uploadStart',file)
  assert.equal((await call('uploadChunk',{uploadId,offset:0,data:'YWJj'})).offset,3)
  const {uploadPath}=await call('uploadFinish',{uploadId,offset:3,sha256:createHash('sha256').update('abc').digest('hex')})
  assert.equal(await readFile(uploadPath,'utf8'),'abc');assert.equal(sent.length,0)
  const request={text:'查看',requestId:randomUUID(),uploadId}
  grant=false;assert.equal((await call('send',request)).error,'inbox_denied')
  grant=true;assert.ok((await call('send',request)).accepted)
  assert.ok(sent[0].content[0].text.includes(uploadPath));assert.equal(sent.length,1)
})

test('Codex lists only selected projects and uploads to Bridge without sharing a folder',async t=>{
  const {root,signal}=await setup(t)
  const data=[]
  for(const id of ['one','two','other']){const cwd=path.join(root,id);await mkdir(cwd);data.push({id,cwd,turns:[]})}
  const channel=codexChannel(data[0].cwd,()=>true,signal,async()=>async(method,p)=>method==='thread/list'?{data}:{thread:data.find(x=>x.id===p.threadId)},()=>false,()=>false,()=>true,[data[1].cwd])
  assert.deepEqual((await channel('list')).sessions.map(x=>x.id),['one','two'])
  assert.equal((await channel('read',{id:'other'})).error,'hidden')
  const id='two';assert.equal((await channel('read',{id})).uploadAllowed,true)
  const {uploadId}=await channel('uploadStart',{id,name:'empty.txt',size:0})
  const {uploadPath}=await channel('uploadFinish',{id,uploadId,offset:0,sha256:createHash('sha256').digest('hex')})
  assert.equal(uploadPath,path.join(root,'SugarDot','Bridge','文件','empty.txt'))
})

test('legacy DSH device may receive attachments without gaining project preview or control',async()=>{
  const manager=pairingManager({root:'demo',record:{devices:[{username:'a',desktopRoot:'demo'}]},save:async()=>{},disconnect(){}})
  const change=enable=>manager.handle('attachment:'+JSON.stringify({username:'a',directory:'demo',enable}))
  assert.equal(manager.canUpload('a'),false);await change(true);assert.equal(manager.canUpload('a'),true)
  assert.equal(manager.canPreview('a'),false);assert.equal(manager.canControl('a'),false)
  await change(false);assert.equal(manager.canUpload('a'),false)
})
