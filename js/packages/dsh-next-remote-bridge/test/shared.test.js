import test from 'node:test'
import assert from 'node:assert/strict'
import {mkdtemp, mkdir, readFile, realpath, rm, writeFile} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import path from 'node:path'
import {pathToFileURL} from 'node:url'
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

test('DSH history keeps decisions, interruptions and elapsed time private to each call',async t=>{
  const {root:cwd,signal}=await setup(t)
  const id='session',header={id,cwd}
  const call=(seq,time)=>({seq,time,type:'tool/call',data:{callId:'a',name:'shell',arguments:'private command'}})
  const refusal='The call to "shell" did not run because approval was not granted.'
  const result=(seq,time,isError,error)=>({seq,time,type:'tool/result',data:{error,
    message:{toolCallId:'a',isError,content:[{type:'text',text:refusal}]}}})
  const events=[call(1,100),result(2,151,false,{code:'APPROVAL_REJECTED'}),
    call(3,200),result(4,240,true),call(5,300),result(6,321,false),
    call(7,400),{seq:8,time:450,type:'app/stopped',data:{}},
    {seq:9,time:500,type:'turn/start',data:{}},call(10,550),
    {seq:11,time:570,type:'tool/result',data:{message:{toolCallId:'a',isError:true}}}]
  const services={workspaceRegistry:{archivedSessionIds:[]},sessionQuery:{observeSession:()=>({header,events,[Symbol.dispose](){}})},
    sessionController:{list:()=>({items:[{sessionId:id,cwd}]})}}
  const channel=desktopChannel({get:k=>services[k],agents:new Map()},cwd,()=>true,signal)
  const read=async before=>(await channel('read',{id,tools:1,before})).messages.filter(m=>m.tool).map(m=>m.tool)
  const tools=await read()
  assert.deepEqual(tools.map(t=>[t.status,t.ms]),[['rejected',51],['rejected',40],['done',21],['stopped',50],['failed',20]])
  assert.deepEqual(await read(2),[{kind:'command',title:'shell',status:'rejected',ms:51}])
  assert.doesNotMatch(JSON.stringify(tools),/private command|approval was not granted/)
  // The first call has no receipt. A later call with the same ID belongs to the newer page.
  events.splice(0,events.length,call(1,100),call(2,110),result(3,120,false),{seq:4,time:150,type:'turn/end',data:{}})
  assert.deepEqual(await read(2),[{kind:'command',title:'shell',status:'stopped',ms:50}])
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

test('file sharing and tools switch independently and respect old device scope', {skip:process.platform!=='win32'}, async t=>{
  const {root}=await setup(t)
  const settings=path.join(root,'SugarDot','Bridge')
  await mkdir(settings,{recursive:true})
  const devices=[{username:'old',desktopRoot:root,terminal:true,allFolders:false},
    {username:'new',desktopRoot:root,uploadRoot:root,allFolders:true}]
  const opts={root,record:{devices},save:async()=>{},disconnect(){}}
  const lan=pairingManager({...opts,user:'sugardot-work',fixedRoot:true})
  const legacy=pairingManager({...opts,user:'sugardot-files',fixedRoot:true})
  const dsh=pairingManager(opts)
  const codex=pairingManager({...opts,fixedRoot:true,user:'sugardot-codex'})
  for(const [files,tools] of [[true,true],[false,true],[false,false],[true,false],[true,true]]) {
    for(const [key,on] of [['files',files],['tools',tools]]) {
      const marker=path.join(settings,key+'.off')
      if(on)await rm(marker,{force:true});else await writeFile(marker,'off')
    }
    assert.equal(lan.lanEnabled(),files)
    assert.equal(lan.toolsEnabled(),tools)
    assert.equal(legacy.toolsEnabled(),false)
    assert.equal(dsh.canUpload('old'),false)
    for(const m of [codex,dsh]){
      assert.equal(m.canPreview('new'),files)
      assert.equal(m.canUpload('new'),files)
      assert.equal(m.allFolders('new'),files)
      assert.equal(m.allFolders('old'),false)
    }
  }
})

for(const fixedRoot of [false,true]) test((fixedRoot?'Codex':'DSH')+' per-device file sharing preserves directory and SSH grants',async t=>{
  const {root}=await setup(t)
  let saved
  const device={username:'phone',desktopRoot:root,allFolders:false,terminal:true}
  const m=pairingManager({root,fixedRoot,record:{devices:[device]},save:async d=>{saved=d[0]},disconnect(){}})
  const change=(action,enable)=>m.handle(action+':'+JSON.stringify({username:'phone',directory:root,enable,scope:'all'}))
  if(!fixedRoot){
    await change('desktop',true)
    assert.equal(m.canUpload('phone'),false)
  }
  for(const on of [false,true]){
    await change('files',on)
    assert.equal(m.canPreview('phone'),on)
    assert.equal(m.canUpload('phone'),on)
    assert.equal(m.allFolders('phone'),false)
    assert.equal(saved.terminal,true)
    assert.equal(saved.allFolders,false)
  }
})

test('legacy DSH device may receive attachments without gaining all folders or control',async()=>{
  const manager=pairingManager({root:'demo',record:{devices:[{username:'a',desktopRoot:'demo'}]},save:async()=>{},disconnect(){}})
  const change=enable=>manager.handle('attachment:'+JSON.stringify({username:'a',directory:'demo',enable}))
  assert.equal(manager.canUpload('a'),false);await change(true);assert.equal(manager.canUpload('a'),true)
  assert.equal(manager.canPreview('a'),true);assert.equal(manager.allFolders('a'),false);assert.equal(manager.canControl('a'),false)
  await change(false);assert.equal(manager.canUpload('a'),false)
})

for (const source of ['codex','dsh']) test(source+' opens shared project files, downloads, cancels and honors revocation',async t=>{
  const {root:cwd,signal}=await setup(t)
  const id='session',header={id,cwd},file='测试文档 1.docx', bytes=Buffer.alloc(734211,77)
  const text='[打开资料](测试文档%201.docx) ![预览](./photo.png) [网页](https://example.org/a.html) [上级](../no.pdf)'
  await writeFile(path.join(cwd,file),bytes)
  await writeFile(path.join(cwd,'index.html'),'<strong>Test</strong>')
  await writeFile(path.join(cwd,'photo.png'),Buffer.from([1,2,3]))
  let grant=true
  const agent={id,status:'idle',session:{header,seq:4},model:{current:()=>null}}
  const events=[{seq:1,type:'assistant/message',data:{message:{content:[{type:'text',text}]}}}]
  const services={workspaceRegistry:{archivedSessionIds:[]},sessionController:{list:()=>({items:[{sessionId:id,cwd}]}),resolveAgent:()=>({agent})},sessionQuery:{observeSession:()=>({header,events,[Symbol.dispose](){}})}}
  const thread={id,cwd,updatedAt:1,status:{type:'idle'},turns:[{id:'turn',status:'completed',items:[{id:'msg',type:'agentMessage',text}]}]}
  const channel=source==='dsh'?
    desktopChannel({get:k=>services[k],agents:new Map([[id,agent]]),workingDirectory:{get:()=>cwd}},cwd,()=>true,signal,{files:()=>grant}):
    codexChannel(cwd,()=>true,signal,async()=>async(method)=>method==='thread/list'?{data:[thread]}:{thread},()=>false,()=>false,()=>false,[],()=>grant)
  const call=(act,p={})=>channel(act,{id,...p})
  const page=await call('read',{workspace:1,tools:1})
  assert.equal(page.preview,'available', JSON.stringify(page))
  assert.equal(page.downloads,true)
  assert.deepEqual(page.messages[0].attachments.map(a=>a.path),[file,'photo.png'])
  const list=await call('files',{downloads:1})
  assert.ok(list.files.some(i=>i.name===file && i.kind==='file' && i.size===bytes.length))
  for (const link of [path.join(cwd,file), pathToFileURL(path.join(cwd,file)).href+'#L3',
    './'+encodeURIComponent(file)+':2:4', ...(process.platform==='win32'?['/'+path.join(cwd,file).replaceAll('\\','/')]:[])]) {
    assert.deepEqual((await call('files',{link})).files,[{name:file,path:file,kind:'file',size:bytes.length}])
  }
  for (const link of ['https://example.org/a.html','../missing.pdf','%2e%2e/outside.txt','file://host/share/a.txt']) {
    assert.ok((await call('files',{link})).error)
  }
  assert.equal((await call('preview',{path:'index.html'})).document.content,'<strong>Test</strong>')
  await writeFile(path.join(cwd,'style.css'),'p {color:red}')
  await writeFile(path.join(cwd,'index.html'),'<link rel="stylesheet" href="style.css"><img src="photo.png"><img src="https://example.org/external.png">')
  const rendered=(await call('preview',{path:'index.html',render:1})).document.content
  assert.match(rendered,/<style>p \{color:red\}<\/style>/)
  assert.ok(rendered.includes("data:image/png;base64,AQID"))
  assert.ok(rendered.includes("https://example.org/external.png"))
  assert.ok((await call('fileFetch',{transfer:'bad' ,offset:0,path:'../no.pdf'})).error)
  const first=await call('fileFetch',{transfer:'a',offset:0,path:file})
  assert.ok(first.offset, JSON.stringify(first))
  assert.ok((await call('fileNext',{transfer:'other',offset:first.offset})).error)
  const last=await call('fileNext',{transfer:'a',offset:first.offset})
  assert.equal(last.sha256,createHash('sha256').update(bytes).digest('hex'))
  assert.deepEqual(Buffer.concat([first,last].map(p=>Buffer.from(p.data,'base64'))),bytes)
  await call('fileFetch',{transfer:'b',offset:0,path:file})
  assert.equal((await call('fileCancel',{transfer:'b'})).accepted,true)
  assert.ok((await call('fileNext',{transfer:'b',offset:first.offset})).error)
  await call('fileFetch',{transfer:'c',offset:0,path:file})
  grant=false
  assert.equal((await call('fileNext',{transfer:'c',offset:first.offset})).error,'files-locked')
  assert.equal((await call('preview',{path:'photo.png'})).error,'files-locked')
  assert.equal((await call('files',{link:file})).error,'files-locked')
})

test('phone creates Codex and DSH chats only in approved folders',async t=>{
  const {root,signal}=await setup(t)
  const extra=path.join(root,'额外'), sub=path.join(extra,'设计')
  await mkdir(sub,{recursive:true})
  await writeFile(path.join(extra,'plain.txt'),'x')
  let grant=true
  const seen=[]
  const channel=codexChannel(root,()=>true,signal,async()=>async(method,{cwd})=>{
    assert.equal(method,'thread/start');seen.push(cwd);return {thread:{id:'one',cwd,turns:[]}}
  },()=>false,()=>false,()=>false,[extra],()=>grant)
  assert.equal((await channel('projectFolders')).files.length,2)
  assert.deepEqual((await channel('projectFolders',{project:1})).files.map(x=>x.name),['设计'])
  const params={project:1,path:'设计'}
  assert.equal((await channel('createInFolder',params)).id,'one')
  await channel('create')
  for(const path of ['..','../设计',sub,'plain.txt']) assert.ok((await channel('createInFolder',{project:1,path})).error)
  assert.ok((await channel('createInFolder',{project:2})).error)
  const ctx={get:key=>key==='sessionController'?{create:({cwd})=>{seen.push(cwd);return {sessionId:'two'}}}:{}}
  const dsh=desktopChannel(ctx,root,()=>true,signal,{files:()=>grant})
  assert.equal((await dsh('createInFolder',{project:0,path:'额外/设计'})).id,'two')
  grant=false
  for(const call of [channel,dsh]){
    assert.ok((await call('projectFolders')).error)
    assert.ok((await call('createInFolder',{project:0})).error)
  }
  assert.deepEqual(seen,[sub,root,sub])
})

for (const source of ['codex','dsh']) test(source+' default directory, chat links and live file scope', {skip:process.platform!=='win32'}, async t=>{
  const {root,signal}=await setup(t)
  const base=path.join(root,'默认'),cwd=path.join(base,'子目录'),id='nested'
  await mkdir(cwd,{recursive:true})
  await writeFile(path.join(cwd,'内部.txt'),'inside')
  await writeFile(path.join(base,'默认.txt'),'home')
  const outside=path.join(root,'外部.txt')
  await writeFile(outside,'x'.repeat(500000))
  let wide=true
  const thread={id,cwd,turns:[],updatedAt:1}
  const services={workspaceRegistry:{archivedSessionIds:[]},sessionController:{list:()=>({items:[{sessionId:id,cwd}]})},sessionQuery:{observeSession:()=>({header:{id,cwd},events:[],[Symbol.dispose](){}})}}
  const channel=source==='dsh'?desktopChannel({get:k=>services[k],agents:new Map()},base,()=>true,signal,{files:()=>true,allFolders:()=>wide}):
    codexChannel(base,()=>true,signal,async()=>async()=>({thread}),()=>false,()=>false,()=>false,[],()=>true,()=>wide)
  const call=(act,p={})=>channel(act,{id,...p})
  assert.equal((await call('read',{workspace:1})).preview,'available')
  const listing=await call('files')
  assert.ok(listing.drives && listing.files.some(f=>f.name==='默认.txt'),JSON.stringify(listing))
  const disks=await call('files',{path:'@drives'})
  assert.ok(disks.files.some(d=>d.name===root.slice(0,2)), JSON.stringify(disks))
  const link=await call('files',{link:outside})
  assert.ok(link.files?.length,JSON.stringify(link))
  const external=link.files[0].path
  assert.ok((await call('preview',{path:external,render:1})).document.truncated)
  const preview=await call('fileFetch',{path:external,transfer:'preview',previewOnly:1,offset:0})
  assert.ok(preview.data)
  await call('fileCancel',{transfer:'preview',previewOnly:1})
  const first=await call('fileFetch',{path:external,transfer:'outside',offset:0})
  assert.ok(first.offset)
  wide=false
  assert.equal((await call('fileNext',{transfer:'outside',offset:first.offset})).error,'files-locked')
  assert.equal((await call('preview',{path:external})).error,'files-locked')
  assert.equal((await call('files',{link:outside})).error,'files-locked')
  assert.equal((await call('files',{path:'@drives'})).error,'files-locked')
  assert.ok(!(await call('files')).drives)
  assert.equal((await call('preview',{path:'默认.txt'})).document.content,'home')
  const nested=await call('files',{link:'内部.txt'})
  assert.equal(nested.files[0].path,'子目录/内部.txt')
  assert.equal((await call('preview',{path:nested.files[0].path})).document.content,'inside')
  assert.ok((await call('fileFetch',{path:nested.files[0].path,transfer:'inside',offset:0})).sha256)
})
