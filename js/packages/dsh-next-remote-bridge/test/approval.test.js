import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { realpath } from 'node:fs/promises'
import { codexChannel } from '../codex.js'
import { pairingManager } from '../pairing.js'
import { sessionPool } from '../codex-host.js'

const root = await realpath(process.cwd())
const id = 'one'
const mode = { id, expected: 'read-only', preset: 'workspace-write' }
const turn = { threadId: id, turnId: 'turn', itemId: 'item' }

test('shared terminal turns cannot be interrupted or approved by the phone', async () => {
  const c = new AbortController()
  let event, replies=0, interruptions=0
  const chat = codexChannel(root, () => true, c.signal, async (_, notify) => {
    event=notify
    return async method => {
      if (method==='turn/interrupt') interruptions++
      if (method==='config/read') return {config:{model:'test'}}
      return {thread:{id,cwd:root,turns:[],updatedAt:1}}
    }
  }, () => true)
  await chat('read',{id})
  await chat('attach',{id})
  await chat('permission',mode)
  event('turn/started',{threadId:id,turn:{id:turn.turnId}})
  event('item/commandExecution/requestApproval',{...turn,command:'echo test'},
    {shared:true,id:1,respond:()=>replies++})
  const page=await chat('read',{id,workspace:1})
  assert.equal(page.approval,undefined)
  assert.equal(page.interruptible,false)
  assert.equal((await chat('interrupt',{id,turn:turn.turnId})).error,'expired')
  c.abort()
  assert.equal(replies,0)
  assert.equal(interruptions,0)
})

test('manual attach never sends and interrupt targets only this phone turn', async () => {
  const c = new AbortController()
  let sends = 0, stops = 0
  const chat = codexChannel(root, () => true, c.signal, async (_, event) => async (method, p) => {
    if (method === 'config/read') return {config:{model:'test'}}
    if (method === 'turn/start') {
      sends++
      event('turn/started',{threadId:id,turn:{id:'local'}})
      return {turn:{id:'local'}}
    }
    if (method === 'turn/interrupt') {
      assert.deepEqual(p,{threadId:id,turnId:'local'})
      stops++
      event('turn/completed',{threadId:id,turn:{id:'local'}})
      return {}
    }
    return {thread:{id,cwd:root,turns:[],updatedAt:1}}
  })
  assert.equal((await chat('read',{id})).attached,false)
  assert.equal((await chat('attach',{id})).accepted,true)
  assert.equal((await chat('read',{id})).attached,true)
  await chat('detach',{id})
  assert.equal((await chat('read',{id})).attached,false)
  assert.equal(sends,0)
  await chat('attach',{id})
  await chat('send',{id,text:'test',requestId:randomUUID()})
  assert.equal((await chat('read',{id})).interruptible,true)
  assert.equal((await chat('interrupt',{id,turn:'other'})).error,'expired')
  assert.equal((await chat('interrupt',{id,turn:'local'})).accepted,true)
  assert.equal((await chat('interrupt',{id,turn:'local'})).error,'expired')
  assert.equal(stops,1)
  assert.equal((await chat('read',{id})).attached,true)
  await chat('detach',{id})
  assert.equal((await chat('read',{id})).attached,false)
  c.abort()
})

test('scoped policy, approval identity, decisions, file evidence and expiry', async t => {
  const controller = new AbortController()
  let granted = false, event, started
  const responses = []
  const start = async (_, notify) => {
    event = notify
    return async (method, params) => {
      if (method === 'config/read') return { config: { model: 'test' } }
      if (method === 'turn/start') {
        started = params
        notify('turn/started', { threadId:id, turn:{id:'turn'} })
        return {turn:{id:'turn'}}
      }
      return { thread:{id:params.threadId, cwd:root, turns:[], updatedAt:1} }
    }
  }
  const chat = codexChannel(root, () => true, controller.signal, start, () => granted)
  const read = () => chat('read', {id,workspace:1})
  assert.equal((await read()).permissions.writable,false)
  assert.equal((await chat('permission',mode)).error,'permission')
  granted = true
  assert.equal((await chat('permission',{...mode,preset:'danger-full-access'})).error,'permission')
  assert.equal((await chat('permission',mode)).permissions.current, mode.preset)
  assert.equal((await chat('permission',mode)).error,'permission')
  assert.equal((await chat('read',{id:'two',workspace:1})).permissions.current,'read-only')
  await chat('send',{id,text:'test',requestId:randomUUID()})
  assert.equal(started.sandboxPolicy.type,'workspaceWrite')
  assert.equal(started.approvalPolicy,'on-request')
  assert.equal((await chat('permission',mode)).error,'busy')
  const prompt = (n, kind = 'commandExecution', params = {}) => event('item/'+kind+'/requestApproval',
    {...turn,command:'git status',...params},{id:n,respond:r=>responses.push(r)})
  prompt(0,'commandExecution',{turnId:'other'})
  assert.deepEqual(responses,['decline'])
  prompt(1)
  const key = (await read()).approval.key
  assert.equal((await chat('approve',{id:'two',key,decision:'accept'})).error,'expired')
  assert.equal((await chat('approve',{id,key,decision:'accept'})).accepted,true)
  assert.equal((await chat('approve',{id,key,decision:'accept'})).error,'expired')
  prompt(2,'fileChange')
  assert.equal((await read()).approval,undefined)
  event('item/started',{...turn,item:{type:'fileChange',id:'item',changes:[{path:'a.txt',diff:'+ok'}]}})
  prompt(3,'fileChange')
  const file = (await read()).approval
  assert.match(file.detail,/a.txt/)
  await chat('approve',{id,key:file.key,decision:'acceptForSession'})
  prompt(4)
  event('serverRequest/resolved',{threadId:id,requestId:4})
  assert.equal((await read()).approval,undefined)
  prompt(5)
  const last=(await read()).approval.key
  granted=false
  assert.equal((await chat('approve',{id,key:last,decision:'accept'})).error,'permission')
  controller.abort()
  assert.deepEqual(responses,['decline','accept','decline','acceptForSession','decline'])
})

test('only the same phone instance resumes pending work and revocation discards it', async () => {
  const record={devices:[{username:'one',controlRoot:null},{username:'two',controlRoot:null}]}
  const manager=pairingManager({root,fixedRoot:true,record,save:async()=>{},disconnect:user=>pool.drop(user)})
  const pool=sessionPool(manager)
  const grant=enable=>manager.handle('control:'+JSON.stringify({username:'one',directory:root,enable}))
  assert.equal(manager.canControl('one'),false)
  await grant(true)
  assert.equal(manager.canControl('one'),true)
  assert.equal(manager.canFull('one'),true)
  await manager.handle('full:'+JSON.stringify({username:'one',directory:root,enable:false}))
  assert.equal(manager.canFull('one'),false)
  await manager.handle('full:'+JSON.stringify({username:'one',directory:root,enable:true}))
  assert.equal(manager.canFull('one'),true)
  assert.equal(manager.canFull('two'),false)
  assert.equal(manager.canControl('two'),false)
  const old=new AbortController()
  const first=pool.attach('one','app',old.signal)
  old.abort()
  const current=new AbortController()
  assert.equal(pool.attach('one','app',current.signal),first)
  assert.notEqual(pool.attach('two','app',current.signal),first)
  await grant(false)
  assert.equal(manager.canFull('one'),false)
  assert.equal(manager.canControl('one'),false)
  assert.notEqual(pool.attach('one','app',current.signal),first)
  pool.drop()
})

test('shared settings follow all three desktop policies and reject stale writes', async () => {
  const controller = new AbortController()
  let event, updates = 0, granted = true
  const chat = codexChannel(root, () => true, controller.signal, async (_, notify) => {
    event = notify
    const rpc = async (method, p) => {
      if (method === 'config/read') return {config:{model:'test'}}
      if (method === 'thread/settings/update') {
        updates++
        assert.equal(p.threadId, id)
        assert.equal(p.sandboxPolicy.type, 'readOnly')
        throw new Error('rejected')
      }
      return {thread:{id,cwd:root,turns:[],updatedAt:1}}
    }
    rpc.shared = true
    return rpc
  }, () => granted, () => true)
  const read = async () => (await chat('read',{id,workspace:1})).permissions
  const change = type => event('thread/settings/updated', {threadId:id,threadSettings:{sandboxPolicy:{type},approvalPolicy:'on-request'}})
  await read()
  await chat('attach',{id})
  change('workspaceWrite')
  assert.equal((await read()).current,'workspace-write')
  assert.equal((await chat('permission',mode)).error,'permission')
  assert.equal((await chat('permission',{id,expected:'workspace-write',preset:'read-only'})).error,'unavailable')
  assert.equal((await read()).current,'workspace-write')
  change('dangerFullAccess')
  assert.equal((await read()).current,'danger-full-access')
  granted = false
  change('workspaceWrite')
  assert.equal((await read()).current,'read-only')
  assert.equal(updates,1)
  controller.abort()
})


test('shared phone reads full on open and retains explicit policy until changed',async()=>{
  const ctrl=new AbortController(), starts=[]
  let event,allowed=true
  const mobile=codexChannel(root,()=>true,ctrl.signal,async(_,notify)=>{
    event=notify
    const rpc=async(method,p)=>{
      if(method==='config/read')return {config:{model:'test'}}
      if(method==='turn/start'){starts.push(p.sandboxPolicy.type);return {turn:{id:'turn'}}}
      if(method==='thread/settings/update')return {}
      return {thread:{id,cwd:root,turns:[],updatedAt:1},sandbox:{type:'dangerFullAccess'}}
    }
    rpc.shared=true;return rpc
  },()=>true,()=>allowed)
  const read=async()=> (await mobile('read',{id,workspace:1,syncPolicy:1})).permissions
  const send=()=>mobile('send',{id,text:'hello',requestId:randomUUID(),confirmFull:true,expectedPolicy:'danger-full-access'})
  assert.equal((await read()).current,'danger-full-access');assert.deepEqual(starts,[])
  assert.equal((await send()).accepted,true)
  event('turn/completed',{threadId:id,turn:{id:'turn',status:'completed'}})
  assert.equal((await read()).current,'danger-full-access')
  allowed=false;assert.equal((await send()).error,'permission');assert.deepEqual(starts,['dangerFullAccess'])
  ctrl.abort()
})
