import test from 'node:test'
import assert from 'node:assert/strict'
import { deferredGroup } from '../packages/plugin-deferred-tools/deferred.js'
import * as guard from '../packages/plugin-guard/index.js'
test('memory tools need no discovery or independent review model', () => {
  assert.equal('reviewMemory' in guard, false)
  for (const name of ['memory_update','memory_search']) assert.equal(deferredGroup(name, () => ({group:'system'})), undefined)
})
