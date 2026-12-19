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
test('use UTF8 bytes, not string length, and only reduce once',()=>{
  assert.equal(smallerHistory(history,'a'.repeat(1048576),false),history)
  const out=smallerHistory(history,'中'.repeat(1048576),false)
  assert.match(out[2].content[0].text,/已节选/)
  assert.deepEqual(out.slice(3),history.slice(3))
  assert.equal(smallerHistory(out,'',true),out)
})
test('413 can reduce old results under the soft limit but never the current request',()=>{
  assert.notEqual(smallerHistory(history,'small',true),history)
  const recent=history.slice(3)
  assert.equal(smallerHistory(recent,'',true),recent)
})
