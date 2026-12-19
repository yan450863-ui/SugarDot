import test from 'node:test'
import assert from 'node:assert/strict'
import { reduceHistory, smallerHistory } from '../packages/plugin-workspace/recent-history.js'
const user = {role:'user',content:[{type:'text',text:'保留'}]}
const tool = id => ({role:'tool',toolCallId:id,content:[{type:'text',text:'数据'.repeat(5000)}]})
const history = [user,tool('a'),tool('b'),user,tool('c'),user,tool('d')]
test('older duplicates keep IDs and leave the source and recent turns intact',()=>{
  const out=reduceHistory(history)
  assert.match(out[1].content[0].text,/重复工具输出/)
  assert.equal(out[1].toolCallId,'a')
  assert.equal(history[1].content[0].text.length,10000)
  assert.deepEqual(out.slice(2),history.slice(2))
})
test('use UTF8 bytes, not string length, and apply a tighter budget only after rejection',()=>{
  assert.equal(smallerHistory(history,'a'.repeat(1048576),false),history)
  const out=smallerHistory(history,'中'.repeat(1048576),false)
  assert.match(out[2].content[0].text,/已节选/)
  assert.deepEqual(out.slice(3),history.slice(3))
  const retry=smallerHistory(history,'',true)
  assert.ok(Buffer.byteLength(retry[2].content[0].text) <= 1536)
  assert.equal(smallerHistory(retry,'',true),retry)
})
test('413 can reduce old results under the soft limit but never the current request',()=>{
  assert.notEqual(smallerHistory(history,'small',true),history)
  const recent=history.slice(3)
  assert.equal(smallerHistory(recent,'',true),recent)
})

test('compaction can shrink even a single old turn without editing the summary request', () => {
  const messages = [user, tool('old'), {role:'user', content:[{type:'text',text:'Summarize'}]}]
  const reduced = smallerHistory(messages, '', true, 'compaction')
  assert.match(reduced[1].content[0].text, /已节选/)
  assert.equal(reduced[2], messages[2])
  assert.equal(smallerHistory(messages, '', true), messages)
})

test('engine notices and injected context do not displace recent users', () => {
  const messages = [user, tool('x'), user, tool('y'), {...user,source:{kind:'runtime-context'}}, user,
    {role:'user',content:[{type:'text',text:'[DSH] Continue'}]}]
  const out = smallerHistory(messages, '', true)
  assert.notEqual(out[1], messages[1])
  assert.deepEqual(out.slice(2), messages.slice(2))
})

test('only old image occurrences are offloaded after rejection', () => {
  const image = Object.freeze({type:'image',attachment:{attachmentId:'img'}})
  const old = {role:'user',content:[image, ...user.content]}
  const messages = [old, user, old]
  assert.equal(smallerHistory(messages, 'a'.repeat(4*1024*1024), false), messages)
  const out = smallerHistory(messages, '', true)
  assert.equal(out[0].content[0].offloaded, true)
  assert.equal(out[0].content[1],user.content[0])
  assert.equal(out[2],old)
  assert.equal(image.offloaded,undefined)
})

test('multipart tools retain complete Unicode code points, call metadata, head and tail', () => {
  const text = '开始' + '🍬世界'.repeat(5000) + '结束'
  const old = {...tool('id'), isError:true,content:Array.from({length:4},()=>({type:'text',text}))}
  const out = smallerHistory([user,old,user,user],'',true)[1]
  assert.equal(out.isError,true)
  assert.equal(out.toolCallId,'id')
  assert.ok(out.content.every(b => b.text.startsWith('开始') && b.text.endsWith('结束') && !b.text.includes('�')))
  assert.ok(out.content.reduce((n,b)=>n+Buffer.byteLength(b.text),0)<=1536)
})
