import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { codexChannel } from '../codex.js'

async function setup(t) {
  const id = 'thread', cwd = process.cwd(), ctrl = new AbortController()
  t.after(() => ctrl.abort())
  const turns = [], calls = []
  let notify, snapshot, running = false
  const call = codexChannel(cwd, () => true, ctrl.signal, async (_, event) => {
    notify = event
    return async (method, p) => {
      if (method === 'config/read') return {config:{model:'test'}}
      if (method === 'thread/turns/list') return {data:turns.slice(-2).reverse()}
      if (method === 'turn/start') {
        calls.push(method)
        running = true
        const turn = {id:'first',status:'inProgress',items:[{type:'agentMessage',phase:'final_answer',text:'answer'}]}
        turns.push(turn)
        event('turn/started',{threadId:id,turn})
        return {turn}
      }
      if (method === 'turn/interrupt') {
        calls.push(method)
        assert.equal(p.turnId,'first')
        turns[0].status = 'interrupted'
        running = false
        return {} // Lost turn/completed
      }
      return {thread:{id,cwd,updatedAt:1,status:{type:running?'active':'idle'},turns:snapshot ?? turns}}
    }
  })
  const run = (action,p={}) => call(action,{id,...p})
  await run('read')
  await run('attach')
  await run('send',{requestId:randomUUID(),text:'test'})
  return {run,turns,calls,notify, idle(){running=false}, freeze(){snapshot=turns.slice()}}
}

test('final answer alone does not clear a running task, stop recovers without continue', async t => {
  const {run,calls} = await setup(t)
  assert.equal((await run('read')).interruptible,true)
  assert.equal((await run('status')).running,true)
  assert.equal((await run('interrupt',{turn:'first'})).accepted,true)
  const page = await run('read')
  assert.equal(page.running,false)
  assert.equal(page.attached,true)
  assert.equal(page.liveTurn,undefined)
  assert.equal(page.messages.at(-1).text,'answer')
  assert.deepEqual(calls,['turn/start','turn/interrupt'])
})

test('same-second continuation without a user item repairs stale history and missing completion', async t => {
  const {run,turns,calls,idle,freeze} = await setup(t)
  const before = await run('read')
  turns[0].status='interrupted'
  freeze()
  turns.push({id:'second',status:'completed',items:[{type:'agentMessage',phase:'final_answer',text:'continued'}]})
  idle()
  const status = await run('status')
  assert.equal(status.running,false)
  assert.notEqual(status.cursor,before.cursor)
  const page = await run('read',{tools:1})
  assert.deepEqual(page.messages.map(m=>m.text),['answer','continued'])
  assert.equal(page.cursor,(await run('status')).cursor)
  assert.deepEqual(calls,['turn/start'])
})

test('late completion cannot stop a new desktop turn or transfer cancel rights', async t => {
  const {run,notify,calls,turns} = await setup(t)
  turns[0].status='completed'
  notify('turn/started',{threadId:'thread',turn:{id:'second'}})
  notify('turn/completed',{threadId:'thread',turn:{id:'first'}})
  const page = await run('read')
  assert.equal(page.running,true)
  assert.equal(page.liveTurn,'second')
  assert.equal(page.interruptible,false)
  assert.equal((await run('interrupt',{turn:'second'})).error,'expired')
  assert.deepEqual(calls,['turn/start'])
})
