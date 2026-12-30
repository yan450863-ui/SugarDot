import test from 'node:test'
import assert from 'node:assert/strict'
import {realpathSync} from 'node:fs'
import {codexChannel} from '../codex.js'

const row = (n, text = 'message') => ({turnId:'turn',item:{type:'agentMessage',id:String(n),text}})
function fixture(t, rows, fail) {
  const cwd = realpathSync('.')
  const ctrl = new AbortController()
  t.after(()=>ctrl.abort())
  const calls = []
  const channel = codexChannel(cwd,()=>true,ctrl.signal,async()=>async(method,p,timeout)=>{
    calls.push({method,p,timeout})
    if (method==='thread/read') return {thread:{id:'thread',cwd,updatedAt:1,turns:[]}}
    if (method==='thread/items/list') {
      if (fail) throw fail
      const start = p.cursor ? rows.findIndex(r=>r.item.id===p.cursor) : 0
      const data = rows.slice(start,start+p.limit)
      return {data,nextCursor:rows[start+data.length]?.item.id}
    }
    if (method==='thread/turns/list') return {data:[{id:'turn',status:'completed'}]}
    if (method==='config/read') return {config:{model:'local'}}
    throw Error(method)
  })
  return {calls, read:before=>channel('read',{id:'thread',before,metrics:1,tools:1})}
}

test('Codex opens a bounded page, keeps positions on refresh and pages across a long turn',async t=>{
  const rows = Array.from({length:48},(_,i)=>row(48-i))
  const {calls,read}=fixture(t,rows)
  const first=await read()
  assert.equal(first.messages.length,36)
  assert.equal(first.more,true)
  assert.equal(first.summary.turns,undefined)
  rows.unshift(row(49))
  const refresh=await read()
  assert.equal(refresh.messages.at(-2).seq,first.messages.at(-1).seq)
  const older=await read(first.webBefore)
  assert.equal(older.more,false)
  assert.equal(older.messages.length,12)
  assert.equal(older.messages.at(-1).seq+1,first.messages[0].seq)
  assert.equal(older.messages.at(-1).itemId,'12')
  assert.ok(calls.every(c=>!c.p.includeTurns && c.p.itemsView!=='full'))
  assert.ok(calls.filter(c=>c.method==='thread/items/list').every(c=>c.p.sortDirection==='desc' && c.timeout<45000))
})

test('large replies split within a page without missing the preceding message',async t=>{
  const {read}=fixture(t,[row(3,'a'.repeat(80000)),row(2,'b'.repeat(80000)),row(1)])
  const first=await read()
  assert.deepEqual(first.messages.map(m=>m.itemId),['3'])
  const previous=await read(first.webBefore)
  assert.deepEqual(previous.messages.map(m=>m.itemId),['1','2'])
  assert.equal(previous.more,false)
})

test('a paging timeout never retries with the full transcript',async t=>{
  const {read,calls}=fixture(t,[],Error('Codex request timed out'))
  assert.equal((await read()).error,'unavailable')
  assert.ok(calls.every(c=>!c.p.includeTurns))
})
