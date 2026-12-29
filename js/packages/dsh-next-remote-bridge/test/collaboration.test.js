import test from 'node:test'
import assert from 'node:assert/strict'
import {randomUUID} from 'node:crypto'
import {tmpdir} from 'node:os'
import {createInterface} from 'node:readline'
import {spawn} from 'node:child_process'
import {mkdtemp,readFile,writeFile,mkdir,symlink,rm} from 'node:fs/promises'
import path from 'node:path'
import {mailbox,relayPhone} from '../collaboration.js'
import {peerChannel} from '../peer-channel.js'
import {manageClient} from '../client-config.js'
import {pairingManager} from '../pairing.js'
import {assistants} from '../assistants.js'
const rpc=(method,params={})=>({jsonrpc:'2.0',method,id:1,params})
const tool=(name,args={})=>rpc('tools/call',{name,arguments:args})
const data=r=>JSON.parse(r.result.content[0].text)

test('foreground phone tasks are bounded to a new verified link, claimed once and expired instead of replayed',()=>{
  let now=1
  const box=mailbox(()=>now), room=box.grant('Test'), old=box.grant('Old')
  const phone=(op,params={})=>box.phone('bound',{op,agent:'Test',...params})
  const desktop=(name,args={},r=room)=>data(box.mcp(r.key,tool(name,args)))
  const check={request:'one',action:'device_status'}
  assert.ok(box.phone('old',{agent:'Old',op:'link',pin:old.pin}).linked)
  assert.equal(desktop('phone_request',check,old).error,'phone_not_linked')
  assert.equal(phone('link',{pin:room.pin,phoneTools:1}).phoneTools,1)
  assert.equal(desktop('phone_request',{...check,action:'shell'}).error,'invalid_request')
  assert.equal(desktop('phone_request',{...check,action:'app_launch',package:'a/b'}).error,'invalid_request')
  assert.equal(desktop('phone_request',check).state,'queued')
  assert.equal(box.phone('other',{op:'phone_next',agent:'Test'}).error,'locked')
  const claim=phone('phone_next')
  assert.equal(claim.action,'device_status')
  assert.equal(phone('phone_next').pending,false)
  assert.equal(desktop('phone_request',check).state,'claimed')
  assert.equal(desktop('phone_request',{...check,request:'two'}).error,'busy')
  assert.equal(phone('phone_check',{request:'one',claim:'wrong'}).error,'expired')
  assert.ok(phone('phone_check',claim).active)
  assert.equal(phone('phone_done',{...claim,state:'done',text:'battery: 70%'}).recorded,true)
  assert.equal(desktop('phone_result',{request:'one'}).result,'battery: 70%')
  assert.equal(desktop('phone_request',{request:'app',action:'app_launch',package:'com.example.app'}).state,'queued')
  const other=phone('phone_next')
  now+=91000
  assert.equal(phone('phone_check',other).error,'expired')
  assert.equal(desktop('phone_result',{request:'app'}).state,'unknown')
  assert.equal(phone('phone_next').pending,false)
})

test('one-time PIN, device and conversation separation, deduplication and expiry',()=>{
  let now=1
  const b=mailbox(()=>now),a=b.grant('A'),other=b.grant('B')
  const phone=(op,x={},owner='one')=>b.phone(owner,{op,agent:'A',...x})
  assert.equal(phone('link',{pin:'wrong'}).error,'locked')
  const pin=a.pin
  assert.ok(phone('link',{pin}).linked)
  assert.equal(phone('link',{pin},'two').error,'locked')
  assert.equal(phone('read',{},'two').error,'locked')
  const p={text:'Build test',request:'one'}
  const first=phone('task',p)
  assert.deepEqual(phone('task',p),first)
  assert.equal(phone('task',{...p,text:'different'}).error,'conflict')
  assert.equal(data(b.mcp(other.key,tool('peer_read'))).error,'not_linked')
  assert.equal(phone('cancel',{task:first.task,request:'two'}).state,'cancel_requested')
  assert.equal(data(b.mcp(a.key,tool('peer_reply',{task:first.task,state:'failed',text:'Stopped'}))).state,'failed')
  assert.equal(phone('read').rows.length,3)
  now+=3600001;assert.equal(phone('read').error,'offline');assert.equal(b.mcp(a.key,tool('peer_read')),undefined)
})

test('authorization and room identity: no arbitrary thread selection or duplicate send',async()=>{
  const room=randomUUID(),calls=[];let enabled=true
  const dispatch=async(op,p)=>{calls.push([op,p]);return op==='create'?{id:'codex:dedicated'}:op==='send'?{accepted:true}:{messages:[{role:'user',text:'private'},{role:'assistant',text:'ok'}]}}
  const exec=peerChannel({target:'codex',scope:['alice'],allowed:()=>enabled,dispatch})
  const call=(op,p={})=>exec({room,mode:'native',op,...p})
  assert.equal((await call('link')).agent,'codex')
  assert.equal((await call('send',{room:randomUUID()})).error,'expired')
  const task={request:'a',text:'check',id:'injected',confirmFull:true}
  assert.ok((await call('task',task)).accepted);assert.ok((await call('task',task)).accepted)
  assert.equal(calls.filter(([action])=>action==='send').length,1)
  assert.equal(calls.at(-1)[1].id,'codex:dedicated');assert.equal(calls.at(-1)[1].confirmFull,undefined)
  assert.deepEqual((await call('read')).messages.map(m=>m.text),['ok'])
  enabled=false;assert.equal((await call('read')).error,'locked')
})

test('real assistant router requires control and preserves ordinary capabilities',async()=>{
  const life=new AbortController(),manager={root:process.cwd(),canUseCodex:()=>true,canUseDesktop:()=>false,canUseDesktopAll:()=>false,canControl:()=>false}
  const route=assistants(null,manager.root,manager,'phone',life.signal)
  assert.deepEqual(await route('capabilities'),{version:2,metrics:1,codex:true,dsh:false,dshScope:'none'})
  const p={op:'link',mode:'native',room:randomUUID()}
  assert.equal((await route('coop',p)).error,'locked');manager.canControl=()=>true;assert.equal((await route('coop',p)).error,'locked');manager.canCooperate=()=>true
  assert.equal((await route('coop',p)).agent,'codex');life.abort();assert.equal((await route('coop',{...p,op:'info'})).error,'locked')
})

test('client config install, remove, restore, refuse foreign registrations and symlinks',async t=>{
  const dir=await mkdtemp(path.join(tmpdir(),'sd-client-')),folder=path.join(dir,'.cursor'),file=path.join(folder,'mcp.json')
  t.after(()=>rm(dir,{recursive:true,force:true}))
  await mkdir(folder);await writeFile(file,'{"other":1}')
  const conf={args:['bridge','--stdio'],env:{SUGARDOT_MANAGED:'bridge-v1'}}
  const edit=op=>manageClient('Cursor',op,conf,dir)
  await edit('install');assert.equal(JSON.parse(await readFile(file)).other,1)
  await edit('remove');assert.deepEqual(JSON.parse(await readFile(file)).mcpServers,{})
  await edit('restore');assert.deepEqual(JSON.parse(await readFile(file)).mcpServers.sugardot,conf)
  await writeFile(file,'{"mcpServers":{"sugardot":{"command":"other"}}}');await assert.rejects(edit('install'));await assert.rejects(edit('restore'))
  await symlink(folder,path.join(dir,'.gemini'),process.platform==='win32'?'junction':'dir')
  await assert.rejects(manageClient('Gemini','install',conf,dir))
  await assert.rejects(readFile(path.join(folder,'settings.json')),{code:'ENOENT'})
})

test('actual helper process + real loopback HTTP and stdio: link, task, reply, revoke', {timeout:15000},async t=>{
  const home=await mkdtemp(path.join(tmpdir(),'sd-relay-')),old=process.env.LOCALAPPDATA
  process.env.LOCALAPPDATA=home;t.after(()=>{if(old===undefined)delete process.env.LOCALAPPDATA;else process.env.LOCALAPPDATA=old})
  function start(args,env={}) {
    const p=spawn(process.execPath,args,{env:{...process.env,...env},stdio:['pipe','pipe','inherit']});t.after(()=>p.stdin.end())
    const lines=createInterface({input:p.stdout})[Symbol.asyncIterator]()
    return async x=>{if(x)p.stdin.write(JSON.stringify(x)+'\n');const res=await lines.next();assert.ok(!res.done);return JSON.parse(res.value)}
  }
  const service=start([path.resolve(import.meta.dirname,'../collaboration.js'),'--serve']);assert.ok((await service()).ready)
  const grant=await service({op:'grant',name:'Cursor'})
  const config=JSON.parse(grant.stdio).mcpServers.sugardot, http=JSON.parse(grant.http).mcpServers.sugardot
  const client=start(config.args,config.env)
  const call=(body,headers={})=>fetch(http.url,{method:'POST',headers:{'Content-Type':'application/json',...http.headers,...headers},body:JSON.stringify(body)})
  assert.equal((await call(rpc('ping'),{Authorization:'Bearer invalid'})).status,401)
  assert.equal((await call(rpc('ping'),{Origin:'https://example.org'})).status,403)
  const init=await client(rpc('initialize',{protocolVersion:'2025-03-26',clientInfo:{name:'Demo'}}))
  assert.equal(init.result.protocolVersion,'2025-03-26');assert.equal((await client(rpc('tools/list'))).result.tools.length,6)
  const phone=peerChannel({scope:'project',target:'dsh',allowed:()=>true,relay:relayPhone}),room=randomUUID()
  const send=(op,p={})=>phone({room,mode:'mcp',agent:'Cursor',op,...p})
  assert.ok((await send('link',{pin:grant.pin,phoneTools:1})).linked)
  assert.equal(data(await client(tool('phone_request',{request:'verify',action:'device_status'}))).state,'queued')
  const claim=await send('phone_next')
  assert.equal(claim.request,'verify')
  assert.ok((await send('phone_done',{...claim,state:'done',text:'battery: 75%'})).recorded)
  assert.equal(data(await client(tool('phone_result',{request:'verify'}))).state,'done')
  const receipt=await send('task',{request:'build1',text:'任务一'})
  assert.equal(data(await client(tool('peer_read'))).rows[0].text,'任务一')
  assert.ok(data(await (await call(tool('peer_reply',{text:'已收到',task:receipt.task,state:'working'}))).json()).accepted)
  assert.equal((await send('read',{after:1})).rows[0].text,'已收到')
  await service({op:'grant',name:'Cursor'})
  assert.equal(data(await client(tool('peer_info'))).linked,false)
  assert.equal((await call(rpc('ping'))).status,401)
  await service({op:'revoke',name:'Cursor'});assert.equal((await call(rpc('ping'))).status,401);assert.equal((await send('info')).error,'offline')
  await service({op:'grant',name:'Cursor'});assert.equal((await client(rpc('ping'))).error.code,-32000)
})

test('legacy remote permission is not collaboration; per-device revoke, coop-only has no full access',async()=>{
  const root=process.cwd(),device={username:'one',controlRoot:root,desktopRoot:root}
  const options={root,record:{devices:[device]},save:async()=>{}}
  const manager=pairingManager(options)
  const set=enable=>manager.handle('coop:'+JSON.stringify({username:'one',enable,directory:root}))
  assert.equal(manager.canCooperate('one'),false)
  await set(true);assert.equal(manager.canCooperate('one'),true);assert.equal(manager.canCooperate('two'),false)
  await set(false);assert.equal(manager.canCooperate('one'),false);assert.equal(manager.canControl('one'),true)
  const simple=pairingManager({...options,fixedRoot:true,user:'sugardot-coop'})
  assert.equal(simple.canCooperate('one'),true);assert.equal(simple.canFull('one'),false)
})

test('DSH bridge creates a new session, sends once and loses admission on revocation',async()=>{
  const root=process.cwd(),ctrl=new AbortController(),sent=[],id='work',header={id,cwd:root}
  const agent={id,status:'idle',session:{header,seq:1},model:{current:()=>null}}
  const services={workspaceRegistry:{archivedSessionIds:[]},sessionController:{create:()=>({sessionId:id}),resolveAgent:()=>({agent}),prompt:p=>{sent.push(p);return {accepted:true}}},sessionQuery:{observeSession:()=>({header,events:[],[Symbol.dispose](){}})}}
  const ctx={get:k=>services[k],agents:new Map([[id,agent]]),workingDirectory:{get:()=>root}}
  const manager=pairingManager({root,record:{devices:[{username:'one',desktopRoot:root,controlRoot:root,coopRoot:root}]},save:async()=>{}})
  const route=assistants(ctx,root,manager,'one',ctrl.signal),room=randomUUID()
  const call=(op,p={})=>route('coop',{op,mode:'native',room,...p})
  assert.ok((await call('link')).linked)
  const request={request:'alpha',text:'Check build'}
  assert.ok((await call('task',request)).accepted);assert.ok((await call('task',request)).accepted)
  assert.equal(sent.length,1);assert.equal(sent[0].sessionId,id)
  await manager.handle('coop:'+JSON.stringify({username:'one',directory:root,enable:false}))
  assert.equal((await call('read')).error,'locked');ctrl.abort()
})
