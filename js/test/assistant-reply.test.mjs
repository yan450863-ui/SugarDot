import test from 'node:test'
import assert from 'node:assert/strict'
import { forwardAssistantReplies } from '../packages/plugin-guard/assistant-reply.js'

test('publishes body before completion and never sends queued chunks after settlement', context => {
  context.mock.timers.enable({ apis: ['setTimeout'] })
  let listener
  let dispose
  const notifications = []
  forwardAssistantReplies({
    on: (_, callback) => { listener = callback },
    effect: callback => { dispose = callback() },
    emit: (_event, method, payload) => notifications.push({ method, ...payload }),
  })
  context.after(dispose)
  const frame = (type, data = {}, id = 'attempt') => listener({
    agent: { session: { id: 'chat' } }, frame: { type, attemptId: id, turn: 2, step: 1, ...data },
  })
  const chunk = (text, type = 'text-delta') => frame('chunk', { chunk: { type, index: 0, text } })
  frame('start')
  chunk('private reasoning', 'reasoning-delta')
  chunk('another private chunk', 'reasoning-delta')
  assert.equal(notifications[1].phase, 'thinking')
  assert.equal(JSON.stringify(notifications).includes('private'), false)
  frame('chunk', { chunk: { type: 'reasoning-delta', index: 0, publicSummary: true, text: 'Checking', encrypted_content: 'private' } })
  frame('chunk', { chunk: { type: 'reasoning-delta', index: 0, publicSummary: true, text: ' files' } })
  assert.equal(JSON.stringify(notifications).includes('private'), false)
  assert.deepEqual(notifications.splice(2).map(({ phase, text }) => [phase, text]), [['thinking', 'Checking'], ['thinking', ' files']])
  chunk('First')
  chunk(' and')
  chunk(' second')
  assert.deepEqual(notifications.map(note => note.text ?? note.phase), ['start', 'thinking', 'First'])
  context.mock.timers.tick(50)
  assert.equal(notifications.at(-1).text, ' and second')
  chunk(' durable tail')
  frame('end')
  context.mock.timers.tick(50)
  assert.equal(notifications.at(-1).phase, 'end')
  assert.equal(notifications.at(-2).text, ' durable tail')
  assert.equal(notifications.length, 6)
})
