import assert from 'node:assert/strict'
import {test} from 'node:test'
import {budgetedTail, checkpointQuotes, summaryTarget, pruneBoundary, reduceHistory, nativeEligible, nativeReplay} from '../packages/plugin-workspace/recent-history.js'
import {isMagpieModelUrl} from '../packages/bundle-android/magpie-transport.mjs'
import {compactionInstruction} from '../packages/prompts/tasks.js'

const user = text => ({role:'user',source:{kind:'user'},content:[{type:'text',text}]})
const tool = n => ({role:'tool',toolCallId:String(n),content:[{type:'text',text:'head'+String(n)+'糖'.repeat(10000)+'tail'}]})
test('a large single turn has a priced balanced-tail starting point and preserves recent receipts',()=>{
  const events = [{type:'turn/start'},{type:'user/message', data:user('keep')},...Array.from({length:60},()=>({type:'tool/result'}))]
  const nodes = events.map((_,i)=>i).slice(1)
  const session = {surface:{nodes},eventAt:n=>events[n]}
  const measurement = {nodes:nodes.map(seq=>({seq,tokens:3000}))}
  const k = budgetedTail(session,measurement,40000,0,47)
  assert.equal(nodes.length-k,8)
  assert.equal(pruneBoundary(session),nodes.length-4)
  const src = [user('keep'),...Array.from({length:10},(_,i)=>tool(i))]
  const out = reduceHistory(src)
  assert.equal(out[0],src[0]);assert.equal(out.at(-2),src.at(-2))
  assert.deepEqual(out.map(m=>m.toolCallId),src.map(m=>m.toolCallId))
  assert.ok(Buffer.byteLength(out[1].content[0].text)<=8192)
  assert.ok(src[1].content[0].text.length>10000)
})
test('budget and rolling quotes exclude previous checkpoints, synthetic notices and common secrets',()=>{
  const turns=[user('保留需求'),{...user('old'),source:{kind:'compact-checkpoint'}},user('[DSH] Continue'),user('api_key: fixture')]
  assert.equal(summaryTarget(turns,4096),500)
  assert.equal(summaryTarget(Array(70).fill(tool(0)),8192),3200)
  assert.equal(summaryTarget(turns,400),300)
  const [quote] = checkpointQuotes(turns,1000,()=>10)
  assert.match(quote.text,/保留需求/);assert.doesNotMatch(quote.text,/fixture|old|Continue/)
  assert.deepEqual(checkpointQuotes(turns,10,()=>50),[])
  assert.match(compactionInstruction,/Replace earlier summaries/)
})
const profile={provider:'magpie-core-p',baseURL:'http://dsh-magpie.internal/v1'}
const opts={model:'p/m',purpose:'compaction',androidNative:true,messages:[user('history')]}
const routes=JSON.stringify(['p/m'])
const item=text=>({type:'message',role:'user',content:[{type:'input_text',text}]})
const seal={type:'compaction',encrypted_content:'test-fixture'}
const request={url:profile.baseURL+'/responses',headers:{'x-deepseek-harness-compact':'1'},body:JSON.stringify({model:'p/m',input:[item('history'),item('instruction')],tools:[{}]})}
const signal=new AbortController().signal
test('unsupported compact cools down only the current provider/model and expires',async t=>{
  t.mock.timers.enable({apis:['Date'],now:1000})
  const model='p/no-compact', options={...opts,model}, ids=JSON.stringify([model,'p/m'])
  const req={...request,body:JSON.stringify({...JSON.parse(request.body),model})}
  assert.ok(nativeEligible(options,profile,ids))
  assert.equal(await nativeReplay(req,async()=>new Response('',{status:405}),signal,profile.provider),null)
  assert.equal(nativeEligible(options,profile,ids),false)
  assert.ok(nativeEligible(opts,profile,ids))
  t.mock.timers.tick(1800000)
  assert.ok(nativeEligible(options,profile,ids))
  for (const status of [401,403,429,503]) {
    await assert.rejects(nativeReplay(req,async()=>new Response('',{status}),signal,profile.provider),new RegExp(String(status)))
    assert.ok(nativeEligible(options,profile,ids))
  }
})
test('only declared Magpie targets without an independent summarizer qualify',()=>{
  assert.ok(isMagpieModelUrl(request.url+'/compact'))
  assert.ok(!isMagpieModelUrl(request.url+'/compact/extra'))
  assert.ok(nativeEligible(opts,profile,routes))
  for(const patch of [{androidNative:false},{purpose:'chat'},{model:'q/m'},{messages:[{content:[{type:'image'}]}]}]) assert.equal(nativeEligible({...opts,...patch},profile,routes),false)
  assert.equal(nativeEligible(opts,profile,'[]'),false)
  assert.equal(nativeEligible(opts,{...profile,baseURL:'https://example.com/v1'},routes),false)
})
test('seal round trip uses two Responses calls, no tools, no summary prompt in compact',async()=>{
  const calls=[]
  const result=await nativeReplay(request,async(url,init,scope)=>{
    assert.equal(scope.providerId,profile.provider);assert.equal(init.signal,signal)
    assert.equal(init.headers['x-deepseek-harness-compact'],undefined)
    calls.push([url,JSON.parse(init.body)])
    return calls.length===1?Response.json({object:'response.compaction',output:[item('history'),seal]}):new Response('ok')
  },signal,profile.provider)
  assert.equal(await result.text(),'ok')
  assert.deepEqual(calls.map(c=>c[0]),[request.url+'/compact',request.url])
  assert.deepEqual(calls[0][1].input,[item('history')]);assert.deepEqual(calls[1][1].input,[item('history'),seal,item('instruction')])
  assert.equal(calls[1][1].tools,undefined);assert.equal(calls[1][1].store,false)
  assert.ok(!request.body.includes('test-fixture'))
})
test('no replay on malformed, extra, synthetic or injected items, no silent retries on ambiguous failures',async()=>{
  for(const output of [[],[seal,seal],[item('injected'),seal],[{...seal,encrypted_content:'magpie1:local'}]]){
    let n=0
    assert.equal(await nativeReplay(request,async()=>{n++;return Response.json({object:'response.compaction',output})},signal,profile.provider),null)
    assert.equal(n,1)
  }
  assert.equal(await nativeReplay(request,async()=>new Response('',{status:404}),signal,profile.provider),null)
  await assert.rejects(nativeReplay(request,async()=>new Response('',{status:503}),signal,profile.provider),/503/)
  const ctrl=new AbortController();ctrl.abort()
  await assert.rejects(nativeReplay(request,async()=>assert.fail(),ctrl.signal,profile.provider),{name:'AbortError'})
})
