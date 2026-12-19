import test from 'node:test'
import assert from 'node:assert/strict'
import { reviewMemory } from '../packages/plugin-guard/index.js'
import { deferredGroup } from '../packages/plugin-deferred-tools/deferred.js'
const input = {provider:'mem', model:'small', inputs:['我偏好简洁的界面']}
test('memory tool stays available without discovery', () => {
  assert.equal(deferredGroup('memory_update', () => ({group:'system'})), undefined)
})
test('memory uses only the selected model and verbatim user facts without tools', async () => {
  const fact = {index:0, quote:'偏好简洁的界面', category:'偏好'}
  const result = await reviewMemory({async prepareCall(route) {
    assert.equal(route.provider,'mem'); assert.equal(route.model,'small')
    return {async *stream(options) {
      assert.deepEqual(options.tools,[])
      assert.equal(options.messages.length,1)
      yield {type:'text-delta',text:JSON.stringify([{...fact,quote:'虚构的偏好'},fact,fact,{...fact,index:1}])}
      yield {type:'finish',reason:'stop'}
    }}
  }}, input)
  assert.deepEqual(result.items,[fact])
})
test('truncated model output cannot update memory', async () => {
  await assert.rejects(reviewMemory({async prepareCall(){return {async *stream(){yield {type:'text-delta',text:'[]'}}}}},input), /Incomplete/)
  await assert.rejects(reviewMemory(null,{...input,inputs:['x'.repeat(501)]}), /Invalid memory batch/)
})
