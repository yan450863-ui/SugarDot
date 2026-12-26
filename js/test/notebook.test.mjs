import test from 'node:test'
import assert from 'node:assert/strict'
import { notebookMessages } from '../packages/plugin-workspace/recent-history.js'
const history = [{role:'user'}, {role:'assistant',content:[{type:'tool-call', id:'r', name:'notebook_read',arguments:'private query'}, {type:'tool-call',id:'w',name:'notebook_add',arguments:'private value'}]}, {role:'tool',toolCallId:'r',content:[{type:'text',text:'private result'}]}, {role:'tool',toolCallId:'other',content:[{type:'text',text:'ordinary'}]}]
test('notebook stays out of compaction and leaves unrelated tools intact', () => {
  const input = notebookMessages(history, 'compaction')
  assert.doesNotMatch(JSON.stringify(input), /private/)
  assert.equal(input[3], history[3])
  assert.deepEqual(notebookMessages(history), history)
})
test('a subsequent turn must request notebook data again', () => {
  assert.doesNotMatch(JSON.stringify(notebookMessages([...history, {role:'user'}])), /private/)
})
