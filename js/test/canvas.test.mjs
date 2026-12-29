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
  assert.deepEqual(created.warnings, [{ id: 'title', code: 'short_text_box', height: 20, suggestedHeight: 56, estimatedLines: 1 }])
  const edited = await call('canvas_update', { region: created.region, revision: created.revision,
    elements: [{ id: 'title', height: 56 }] })
  assert.equal(edited.revision, 2)
  assert.equal(edited.elements, 2)
  assert.deepEqual(edited.bounds, { x: 4, y: 12, width: 136, height: 56 })
  assert.deepEqual(edited.warnings, [{ id: 'path', code: 'connector_crosses_element', otherId: 'title' }])
})

test('phone feedback: bound and free connectors warn when crossing a third box', async () => {
  const { call } = engine()
  const created = await call('canvas_update', {
    fallback: '竖线经过两个端点和中间节点。',
    elements: [
      { ...shape('top', 320, 'rounded'), y: 16, height: 52 },
      { ...shape('bottom', 320, 'rounded'), y: 200, height: 52 },
      { ...shape('middle', 300, 'rounded'), y: 100, width: 160, height: 52 },
      { id: 'bound', type: 'arrow', from: 'top', to: 'bottom' },
      { id: 'free', type: 'line', points: [{ x: 380, y: 90 }, { x: 380, y: 165 }] },
    ],
  })
  assert.deepEqual(created.warnings, [
    { id: 'bound', code: 'connector_crosses_element', otherId: 'middle' },
    { id: 'free', code: 'connector_crosses_element', otherId: 'middle' },
  ])
  const routed = await call('canvas_update', { region: created.region, revision: created.revision,
    elements: [
      { id: 'bound', points: [{ x: 470, y: 80 }, { x: 470, y: 175 }] },
      { id: 'free', points: [{ x: 460, y: 90 }, { x: 460, y: 165 }] },
    ],
  })
  assert.deepEqual(routed.warnings, [])
})

test('replacing an element checks the final layout for overlaps and permits touching edges', async () => {
  const { call } = engine()
  const created = await call('canvas_update', {
    fallback: '相邻的两个节点。',
    elements: [shape('left', 20), shape('right', 140)],
  })
  assert.deepEqual(created.warnings, [])
  const replaced = await call('canvas_update', { region: created.region, revision: created.revision,
    remove: ['right'], elements: [{ ...shape('replacement', 120), text: '替换' }] })
  assert.deepEqual(replaced.warnings, [{ id: 'replacement', code: 'overlapping_elements', otherId: 'left' }])
  const moved = await call('canvas_update', { region: replaced.region, revision: replaced.revision,
    elements: [{ id: 'replacement', x: 140 }] })
  assert.deepEqual(moved.warnings, [])
})

test('narrow text estimates wrapping and reports the height it needs', async () => {
  const { call } = engine()
  const created = await call('canvas_update', { fallback: '窄框文字。',
    elements: [{ id: 'label', type: 'text', x: 16, y: 12, width: 80, height: 40, text: '汉字汉字汉字汉字' }] })
  assert.deepEqual(created.warnings, [
    { id: 'label', code: 'text_wrap', width: 80, estimatedLines: 2, suggestedWidth: 150 },
    { id: 'label', code: 'short_text_box', height: 40, suggestedHeight: 65, estimatedLines: 2 },
  ])
  const taller = await call('canvas_update', { region: created.region, revision: created.revision,
    elements: [{ id: 'label', height: 65 }] })
  assert.deepEqual(taller.warnings.map(warning => warning.code), ['text_wrap'])
  const wider = await call('canvas_update', { region: taller.region, revision: taller.revision,
    elements: [{ id: 'label', width: 150 }] })
  assert.deepEqual(wider.warnings, [])
})

test('phone feedback: a 27-character Chinese label exceeds a 120 by 40 box', async () => {
  const { call } = engine()
  const drawing = await call('canvas_update', { fallback: '窄框测试。',
    elements: [{ id: 'label', type: 'text', x: 16, y: 12, width: 120, height: 40, text: '字'.repeat(27) }] })
  const warning = drawing.warnings.find(warning => warning.code === 'short_text_box')
  assert.ok(warning?.estimatedLines >= 4)
  assert.ok(warning.suggestedHeight > 40)
})

test('explicit line breaks count towards the renderer line limit', async () => {
  const { call } = engine()
  const created = await call('canvas_update', { fallback: '五行说明。',
    elements: [{ id: 'note', type: 'text', x: 16, y: 12, width: 200, height: 200, text: '一\r\n二\n三\n四\n五' }] })
  assert.deepEqual(created.warnings, [{ id: 'note', code: 'text_line_limit', estimatedLines: 5, maxLines: 4 }])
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

test('visual examples and canvas style edits survive replay without duplicate IDs', async () => {
  const events = []
  const { skill, call } = engine(events)
  const visual = skill.find(s => s.name === 'sugardot-inline-visual')
  const examples = [...visual.content.matchAll(/```sugardot-visual\n([^\n]+)\n```/g)].map(m => JSON.parse(m[1]))
  const cards = examples.find(v => v.type === 'cards')
  assert.equal(cards.layout, 'grid')
  assert.ok(cards.fallback && cards.cards.length === 2)
  assert.ok(!('preview' in cards) && cards.cards.every(c => c.preview === true))
  for (const type of ['bars', 'trend', 'trends', 'metrics', 'changes', 'matrix', 'flowchart', 'mindmap', 'gantt']) {
    assert.ok(examples.some(v => v.type === type && v.fallback), type)
  }
  const { region, revision } = await call('canvas_update', { elements: [shape('a', 10)], fallback: '示意' })
  const style = { id: 'a', color: 'accent', text: '说明', fill: 'none', opacity: 70, stroke: 2, dashed: true, layer: 3 }
  await call('canvas_update', { region, revision, elements: [style] })
  assert.deepEqual((await engine(events).call('canvas_read', { region })).elements[0], { ...shape('a', 10), ...style })
  for (const invalid of [{ opacity: -1 }, { layer: 1001 }, { stroke: 1.5 }, { fill: 'invalid' }]) {
    await assert.rejects(call('canvas_update', { region, revision: 2, elements: [{ id: 'a', ...invalid }] }))
  }
  assert.equal(events.length, 2)
})

test('locked groups survive round trips and reject ordinary edits', async () => {
  const log = []
  const { call } = engine(log)
  const { region, revision } = await call('canvas_update', { elements: [{ ...shape('a', 20), group: 'g', locked: true }], fallback: '锁定' })
  await assert.rejects(call('canvas_update', { region, revision, elements: [{ id: 'a', x: 26 }] }), /Unlock/)
  await assert.rejects(call('canvas_update', { region, revision, remove: ['a'] }), /Unlock/)
  const data = await engine(log).call('canvas_read', { region })
  assert.equal(data.elements[0].group, 'g')
  assert.equal(data.elements[0].locked, true)
  assert.equal(log.length, 1)
})

test('SVG paths are scoped, bounded and survive collaborative updates', async () => {
  const { call } = engine()
  const shape1 = {...shape('wave', 12, 'svg'), path:'M0 50 C20 0 80 100 100 50 L0 50 Z'}
  const {region,revision} = await call('canvas_update',{fallback:'wave',elements:[shape1]})
  await call('canvas_update',{region,revision,elements:[{id:'wave',x:77}]})
  const read = await call('canvas_read',{region})
  assert.equal(read.elements[0].path,shape1.path)
  assert.equal(read.elements[0].x,77)
  for (const path of ['<svg/>','M0 0','M1 1 L101 50','M0 1 Q5','M0 0 L1 2 Z<script>', 'M0 0'+' L1 2'.repeat(81)]) {
    await assert.rejects(call('canvas_update',{fallback:'invalid',elements:[{...shape1,path}]}),/SVG path/)
  }
})
