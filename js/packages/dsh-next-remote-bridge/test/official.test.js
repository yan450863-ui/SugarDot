import test from 'node:test'
import assert from 'node:assert/strict'
import {inspectCloud} from '../official-cloud.js'
import {desktopChannel} from '../desktop.js'
import {realpath} from 'node:fs/promises'
import path from 'node:path'
import {randomUUID} from 'node:crypto'
const binary=path.resolve('codex.exe')
test('probe reads only help, version and login status and strips raw output',async()=>{
 const calls=[]
 const info=await inspectCloud(async()=>binary,async(_,args)=>{
   calls.push(args.join(' '));return {stdout:'codex-cli 1.0 --cloud --json',stderr:'Logged in using ChatGPT PRIVATE'}
 })
 assert.deepEqual(calls,['--version','agents --cloud --help','exec resume --cloud --help','login status'])
 assert.deepEqual(info,{binary,version:'1.0',browse:true,follow:true,signedIn:true})
})
test('missing support does not imply connectivity',async()=>{
 const info=await inspectCloud(async()=>binary,async()=>{throw Error('missing')})
 assert.ok(!info.signedIn && !info.follow && !info.browse)
})
test('DSH host status wins over stale listing, resume and queue only once',async()=>{
 const cwd=await realpath('.'),id='example',header={id,cwd},sent=[]
 const agent={id,status:'running',session:{header,seq:3},model:{current:()=>null}}
 const services={workspaceRegistry:{archivedSessionIds:[]},sessionController:{list:()=>({items:[{sessionId:id,cwd,running:false}]}),resolveAgent:()=>({agent}),prompt:p=>{sent.push(p);return {accepted:true}}},sessionQuery:{readTitleSnapshots:()=>[{value:{session:header}}],observeSession:()=>({header,events:[],cursor:2,[Symbol.dispose](){}})}}
 const ctx={get:k=>services[k],agents:new Map([[id,agent]]),workingDirectory:{get:()=>cwd}}
 const connect=()=>desktopChannel(ctx,cwd,()=>true,new AbortController().signal)
 const first=connect(),next=connect(),msg={id,text:'继续',requestId:randomUUID()}
 assert.equal((await first('list')).sessions[0].running,true)
 assert.equal((await first('send',msg)).error,'busy')
 agent.status='idle'
 assert.equal((await next('read',{id})).cursor,2)
 assert.equal(sent.length,0)
 assert.ok((await next('send',msg)).accepted)
 assert.equal(sent.length,1);assert.equal(sent[0].sessionId,id)
 services.workspaceRegistry.archivedSessionIds.push(id)
 assert.equal((await next('read',{id})).error,'hidden')
})
