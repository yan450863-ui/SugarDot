import test from 'node:test'
import assert from 'node:assert/strict'
import { canvasEvent, registerCanvas } from '../packages/plugin-workspace/canvas.js'

function engine(records = []) {
  const tools = new Map()
  const skill = []
  const agent = { session: { id: 'chat' } }
  const ctx = {
    inject: (_services, setup) => setup({ get: () => ({ register: value => skill.push(value) }) }),
    tools: { register: tool => tools.set(tool.name, tool) },
    sessionQuery: {
      listEvents: async id => records.filter(record => record.session === id),
      readEvent: async ({ seq }) => ({ target: records[seq] }),
    },
  }
  registerCanvas(ctx, owner => owner?.session, (session, type, data) => {
    records.push({ session: session.id, seq: records.length, type, data })
  })
  return { agent, tools, skill, call: (tool, args, owner = agent) => tools.get(tool).execute(args, { agent: owner }) }
}

const shape = (id, x, outline = 'cloud') => ({ id, type: 'shape', shape: outline, x, y: 20, width: 120, height: 72, text: id })

test('the built-in canvas skill contains a runnable creation example', async () => {
  const { skill, call } = engine()
  const example = skill[0].content.match(/```json\n([\s\S]+?)\n```/)
  assert.ok(example, 'Expected the skill to include JSON call arguments')
  const args = JSON.parse(example[1])
  const { region, revision } = await call('canvas_update', args)
  const drawing = await call('canvas_read', { region })
  assert.equal(revision, 1)
  assert.equal(drawing.fallback, args.fallback)
  assert.deepEqual(drawing.elements, args.elements)
})

test('canvas tools publish and replay stable regions through the session log', async () => {
  const events = []
  const first = engine(events)
  assert.equal(first.skill[0].name, 'sugardot-canvas')
  const created = await first.call('canvas_update', { elements: [shape('cloud', 20), shape('disk', 260, 'cylinder'),
    { id: 'link', type: 'arrow', from: 'cloud', to: 'disk', text: '传输' }], fallback: '云朵连接存储。' })
  assert.equal(events[0].type, canvasEvent)
  const second = engine(events)
  await second.call('canvas_update', { region: created.region, revision: created.revision,
    elements: [{ id: 'disk', x: 220 }, { id: 'link', color: 'warning' }] })
  const read = await engine(events).call('canvas_read', { region: created.region })
  assert.equal(read.revision, 2)
  assert.equal(read.elements.find(item => item.id === 'disk').x, 220)
  assert.equal(read.elements.find(item => item.id === 'disk').shape, 'cylinder')
  assert.equal(read.elements.find(item => item.id === 'link').to, 'disk')
  assert.equal(read.elements.find(item => item.id === 'link').color, 'warning')
  assert.deepEqual(await second.call('canvas_read', {}, { session: { id: 'another' } }), { regions: [] })
})

test('canvas update estimates layout from the merged drawing and flags short labels', async () => {
  const { call } = engine()
  const created = await call('canvas_update', {
    fallback: '标题和连线。',
    elements: [
      { id: 'title', type: 'text', text: '标题', font: 'title', x: 16, y: 12, width: 120, height: 20 },
      { id: 'path', type: 'arrow', points: [{ x: 4, y: 37 }, { x: 140, y: 45 }] },
    ],
  })
  assert.deepEqual(created.bounds, { x: 4, y: 12, width: 136, height: 33 })
  assert.deepEqual(created.warnings, [{ id: 'title', code: 'short_text_box', height: 20, suggestedHeight: 56 }])
  const edited = await call('canvas_update', { region: created.region, revision: created.revision,
    elements: [{ id: 'title', height: 56 }] })
  assert.equal(edited.revision, 2)
  assert.equal(edited.elements, 2)
  assert.deepEqual(edited.bounds, { x: 4, y: 12, width: 136, height: 56 })
  assert.deepEqual(edited.warnings, [])
})

test('invalid geometry, dangling links and stale edits leave the event log unchanged', async () => {
  const events = []
  const { call } = engine(events)
  await assert.rejects(call('canvas_update', { elements: [shape('outside', 4050)], fallback: '图。' }), /outside/)
  const { region, revision } = await call('canvas_update', { elements: [shape('left', 20), shape('right', 220),
    { id: 'link', type: 'arrow', from: 'left', to: 'right' }], fallback: '左接右。' })
  await assert.rejects(call('canvas_update', { region, revision, remove: ['left'] }), /bind/)
  await assert.rejects(call('canvas_update', { region, revision: revision + 1, elements: [shape('left', 50)] }), /changed/)
  assert.equal(events.length, 1)
})
