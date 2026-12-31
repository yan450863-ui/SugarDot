import test from 'node:test'
import assert from 'node:assert/strict'
import {mkdtemp,readFile,rm,realpath,readdir} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import path from 'node:path'
import {randomUUID,createHash} from 'node:crypto'
import {codexChannel} from '../codex.js'
import {mobileTool} from '../mobile-tools.js'
import {pairingManager} from '../pairing.js'

async function fixture(t,items=[]) {
  const cwd=await realpath(await mkdtemp(path.join(tmpdir(),'sugardot-inbox-')))
  const prior=process.env.LOCALAPPDATA
  process.env.LOCALAPPDATA=cwd
  t.after(()=>{if(prior===undefined)delete process.env.LOCALAPPDATA;else process.env.LOCALAPPDATA=prior})
  const ctrl=new AbortController(), sent=[]
  t.after(async()=>{ctrl.abort();await rm(cwd,{recursive:true,force:true})})
  let granted=false, notify
  const chat=codexChannel(cwd,()=>true,ctrl.signal,async (_,event)=>{
    notify=event
    return async (method,p)=>{
      if(method==='config/read')return {config:{model:'test'}}
      if(method==='turn/start'){sent.push(p);return {turn:{id:'new'}}}
      return {thread:{id:p.threadId,cwd,updatedAt:1,turns:[{id:'t',items}]}}
    }
  },()=>false,()=>false,()=>granted)
  const call=(action,p={})=>chat(action,{id:'thread',...p})
  await call('read')
  return {call,cwd,sent,notify,allow:()=>{granted=true}}
}

test('paired Codex phone can select all three policies unless restricted',async()=>{
  const manager=pairingManager({fixedRoot:true,root:process.cwd(),record:{devices:[{username:'a'}]},save:async()=>{},disconnect:()=>{}})
  assert.equal(manager.canUpload('a'),true)
  assert.equal(manager.canUpload('other'),false)
  assert.equal(manager.canControl('a'),true)
  assert.equal(manager.canFull('a'),true)
  assert.equal(manager.canFull('other'),false)
})

test('real binary chunks and Chinese file name, exact digest, caption and request deduplication',async t=>{
  const {call,cwd,sent,allow}=await fixture(t)
  const data=Buffer.concat([Buffer.from([137,80,78,71]),Buffer.alloc(540000,0x71)])
  const name='手机 截图.png',start={name,size:data.length}
  assert.equal((await call('uploadStart',start)).error,'inbox_denied')
  allow()
  const {uploadId}=await call('uploadStart',start)
  for(let offset=0;offset<data.length;offset+=300000){
    const block=data.subarray(offset,offset+300000)
    assert.equal((await call('uploadChunk',{uploadId,offset,data:block.toString('base64')})).offset,offset+block.length)
  }
  const {uploadPath}=await call('uploadFinish',{uploadId,offset:data.length,sha256:createHash('sha256').update(data).digest('hex')})
  assert.equal(path.dirname(uploadPath),path.join(cwd,'SugarDot','Bridge','图片'))
  assert.equal(path.basename(uploadPath),name)
  assert.deepEqual(await readFile(uploadPath),data)
  assert.equal(sent.length,0)
  const send={text:'查看',requestId:randomUUID(),uploadId}
  assert.ok((await call('send',send)).accepted)
  assert.ok((await call('send',send)).accepted)
  assert.equal(sent.length,1)
  assert.equal(sent[0].sandboxPolicy.type,'readOnly')
  assert.ok(sent[0].input[0].text.includes(name+': '+uploadPath))
})

test('failed checksum, path, size and mismatched offsets cannot publish or send',async t=>{
  const {call,cwd,sent,allow}=await fixture(t);allow()
  for(const name of ['../a','..\\x','NUL.txt','a:b','.git','x\n.txt'])assert.equal((await call('uploadStart',{name,size:2})).error,'upload_failed')
  assert.equal((await call('uploadStart',{name:'x',size:536870913})).error,'upload_failed')
  const first=await call('uploadStart',{name:'x.txt',size:1})
  assert.equal((await call('uploadChunk',{uploadId:first.uploadId,offset:1,data:'YQ=='})).error,'upload_failed')
  const {uploadId}=await call('uploadStart',{name:'x.txt',size:0})
  assert.equal((await call('uploadFinish',{uploadId,offset:0,sha256:'wrong'})).error,'upload_failed')
  assert.deepEqual(await readdir(path.join(cwd,'SugarDot','Bridge','文件')),[])
  assert.equal((await call('send',{text:'不要单发',requestId:randomUUID(),uploadId})).error,'upload_failed')
  assert.equal(sent.length,0)
})

test('history and live tools keep phase, exit and bounded output, preserve legacy reads',async t=>{
  const cmd={type:'commandExecution',id:'1',command:'echo test',exitCode:1,aggregatedOutput:'token=private '+ 'x'.repeat(3000)}
  const {call,notify}=await fixture(t,[{type:'agentMessage',phase:'commentary',text:'checking'},cmd,{type:'reasoning'},
    {type:'fileChange',changes:[{path:'a.js',kind:{type:'add'}}]},{type:'webSearch',query:'example'},
    {type:'agentMessage',phase:'final_answer',text:'done'}])
  assert.equal((await call('read')).messages.length,2)
  const page=await call('read',{tools:1})
  assert.deepEqual(page.messages.map(x=>x.phase||x.tool.kind),['commentary','command','create','search','final_answer'])
  assert.ok(page.messages.every(m=>Number.isSafeInteger(m.seq)))
  assert.equal(page.messages[1].tool.exit,1)
  assert.equal(page.messages[1].tool.output.length,1800)
  assert.ok(!page.messages[1].tool.output.includes('private'))
  notify('turn/started',{threadId:'thread',turn:{id:'live'}})
  const p={threadId:'thread',turnId:'live',item:cmd}
  notify('item/started',p)
  assert.equal((await call('read',{tools:1})).activeTools[0].status,'running')
  notify('item/completed',p)
  assert.deepEqual((await call('read',{tools:1})).activeTools,[])
  assert.equal(mobileTool({type:'mcpToolCall',tool:'lookup'}).kind,'tool')
})

test('phone history distinguishes rejected and stopped tools from failures',async t=>{
  const {call}=await fixture(t,[
    {type:'commandExecution',command:'review',status:'declined',exitCode:1},
    {type:'fileChange',status:'cancelled'},
    {type:'dynamicToolCall',tool:'lookup',status:'canceled',success:false},
    {type:'commandExecution',command:'check',status:'completed',exitCode:2},
    {type:'mcpToolCall',tool:'lookup',status:'completed',result:{isError:true}},
    {type:'commandExecution',command:'done',status:'completed',exitCode:0},
  ])
  const page=await call('read',{tools:1})
  assert.deepEqual(page.messages.map(m=>m.tool.status),['rejected','stopped','stopped','failed','failed','done'])
})

test('image views stay distinct from file reads in history and live events',async t=>{
  const image={type:'imageView',id:'photo',path:'D:\\pics\\截图.png'}
  const read={type:'commandExecution',id:'read',commandActions:[{type:'read',name:'notes.txt'}]}
  const {call,notify}=await fixture(t,[read,image])
  const page=await call('read',{tools:1})
  assert.deepEqual(page.messages.map(m=>m.tool.kind),['read','image'])
  assert.equal(page.messages[1].tool.title,'截图.png')
  notify('turn/started',{threadId:'thread',turn:{id:'live'}})
  notify('item/started',{threadId:'thread',turnId:'live',item:image})
  const [active]=(await call('read',{tools:1})).activeTools
  assert.equal(active.kind,'image')
  assert.equal(active.status,'running')
})

test('one flat folder per category, duplicate names preserve both files and send the resolved name',async t=>{
  const {call,cwd,allow,sent}=await fixture(t);allow()
  for (const [name,folder] of [['照片.JPG','图片'],['合同.pdf','文件']]) {
    for (const n of [0,1]) {
      const bytes=Buffer.from(String(n))
      const {uploadId}=await call('uploadStart',{name,size:1})
      await call('uploadChunk',{uploadId,offset:0,data:bytes.toString('base64')})
      const {uploadPath}=await call('uploadFinish',{uploadId,offset:1,sha256:createHash('sha256').update(bytes).digest('hex')})
      assert.equal(uploadPath,path.join(cwd,'SugarDot','Bridge',folder,n?name.replace('.',' (1).'):name))
      assert.equal(await readFile(uploadPath,'utf8'),String(n))
      if(n && folder==='文件') {
        assert.ok((await call('send',{text:'',requestId:randomUUID(),uploadId})).accepted)
        assert.ok(sent[0].input[0].text.includes('合同 (1).pdf: '+uploadPath))
      }
    }
    assert.equal(await readFile(path.join(cwd,'SugarDot','Bridge',folder,name),'utf8'),'0')
  }
})

test('desktop uploads respect the assistant attachment directory',async t=>{
  const {call,cwd,allow}=await fixture(t)
  const before=process.env.SUGARDOT_INBOX
  process.env.SUGARDOT_INBOX=path.join(cwd,'连接助手','附件')
  t.after(()=>{if(before===undefined)delete process.env.SUGARDOT_INBOX;else process.env.SUGARDOT_INBOX=before})
  allow()
  const data=Buffer.from('hello')
  const {uploadId}=await call('uploadStart',{name:'说明.txt',size:data.length})
  await call('uploadChunk',{uploadId,offset:0,data:data.toString('base64')})
  const {uploadPath}=await call('uploadFinish',{uploadId,offset:data.length,sha256:createHash('sha256').update(data).digest('hex')})
  assert.equal(uploadPath,path.join(process.env.SUGARDOT_INBOX,'文件','说明.txt'))
  assert.deepEqual(await readFile(uploadPath),data)
})
