import { randomUUID } from 'node:crypto'
import { canvasSkill } from '../prompts/reply-visual.js'

export const canvasEvent = 'plugin:android-workspace/canvas-update'
const outlines = ['rectangle', 'rounded', 'circle', 'ellipse', 'triangle', 'diamond', 'hexagon', 'cloud',
  'bubble', 'cylinder', 'funnel', 'capsule', 'star', 'gear', 'ring', 'polygon', 'curve']
const colors = ['default', 'muted', 'accent', 'success', 'warning', 'error']
const fonts = ['body', 'title', 'label', 'mono', 'art']
const idPattern = /^[a-zA-Z0-9][a-zA-Z0-9_-]{0,47}$/
const maxElements = 64
const maxCoordinate = 4096
const string = (maxLength, description) => ({ type: 'string', maxLength, description })
const number = { type: 'number', minimum: 0, maximum: maxCoordinate }
const choice = values => ({ type: 'string', enum: values })
const object = (properties, required = []) => ({ type: 'object', properties, required, additionalProperties: false })
const array = (items, maxItems) => ({ type: 'array', items, maxItems })
const id = string(48, 'Stable ID using letters, digits, hyphens or underscores.')
const point = object({ x: number, y: number }, ['x', 'y'])
const element = object({
  id, type: choice(['shape', 'text', 'line', 'arrow']),
  shape: choice(outlines),
  x: number, y: number, width: number, height: number,
  text: string(240, 'A short label, in the language of the reply.'),
  color: choice(colors), font: choice(fonts), dashed: { type: 'boolean' },
  from: id, to: id,
  points: array(point, 32),
}, ['id'])

const error = message => { throw new Error(message) }
const validId = value => typeof value === 'string' && idPattern.test(value)
const coordinate = value => Number.isFinite(value) && value >= 0 && value <= maxCoordinate
const limitedText = (value, limit) => typeof value === 'string' && value.length <= limit

function validateElement(item) {
  if (!item || !validId(item.id) || !['shape', 'text', 'line', 'arrow'].includes(item.type)) error('Invalid canvas element.')
  const expect = allowed => {
    if (Object.keys(item).some(key => !allowed.includes(key))) error('A field does not apply to this canvas element.')
  }
  const common = ['id', 'type', 'color', 'text', 'font']
  if (item.color !== undefined && !colors.includes(item.color) ||
      item.font !== undefined && !fonts.includes(item.font) ||
      item.text !== undefined && !limitedText(item.text, 240)) error('Invalid canvas label or style.')
  const checkPoints = (minimum, width = maxCoordinate, height = maxCoordinate) => {
    if (!Array.isArray(item.points) || item.points.length < minimum || item.points.length > 32 ||
        item.points.some(p => !p || !coordinate(p.x) || !coordinate(p.y) || p.x > width || p.y > height)) {
      error('Canvas points must fit their coordinate range.')
    }
  }
  if (item.type === 'shape' || item.type === 'text') {
    expect(item.type === 'shape' ? [...common, 'x', 'y', 'width', 'height', 'shape', 'points'] :
      [...common, 'x', 'y', 'width', 'height'])
    if (![item.x, item.y, item.width, item.height].every(coordinate) || item.width < 16 || item.height < 16 ||
        item.x + item.width > maxCoordinate || item.y + item.height > maxCoordinate) {
      error(`Canvas box for "${item.id}" is outside the region or too small. Use width and height of at least 16 and keep all edges within 0–4096.`)
    }
    if (item.type === 'text' && !item.text?.trim()) error('Text elements need a label.')
    if (item.type === 'shape') {
      if (!outlines.includes(item.shape)) error('Choose a supported shape.')
      if (item.shape === 'polygon' || item.shape === 'curve') checkPoints(3, item.width, item.height)
      else if (item.points !== undefined) error('Only polygon and curve shapes use local points.')
    }
  } else {
    expect([...common, 'points', 'from', 'to', 'dashed'])
    if (item.dashed !== undefined && typeof item.dashed !== 'boolean') error('Invalid canvas line style.')
    if (item.from !== undefined || item.to !== undefined) {
      if (!validId(item.from) || !validId(item.to) || item.from === item.to) error('A binding needs two different element IDs.')
      if (item.points !== undefined) checkPoints(1)
    } else checkPoints(2)
  }
}

function validateScene(elements) {
  if (elements.size < 1 || elements.size > maxElements) error('Use between 1 and 64 elements in one region.')
  for (const item of elements.values()) if (item.from !== undefined) {
    const canAnchor = key => ['shape', 'text'].includes(elements.get(key)?.type)
    if (!canAnchor(item.from) || !canAnchor(item.to)) error('A connector must bind to two existing shapes or text elements.')
  }
}

function inspectLayout(elements) {
  const corners = []
  const warnings = []
  for (const item of elements.values()) {
    if (item.type === 'shape' || item.type === 'text') {
      corners.push({ x: item.x, y: item.y }, { x: item.x + item.width, y: item.y + item.height })
      if (item.text?.trim()) {
        const height = item.font === 'title' || item.font === 'art' ? 56 : 40
        if (item.height < height) {
          warnings.push({ id: item.id, code: 'short_text_box', height: item.height, suggestedHeight: height })
        }
      }
    } else {
      corners.push(...(item.points ?? []))
    }
  }
  const xs = corners.map(point => point.x)
  const ys = corners.map(point => point.y)
  const x = Math.min(...xs)
  const y = Math.min(...ys)
  return { bounds: { x, y, width: Math.max(...xs) - x, height: Math.max(...ys) - y }, warnings }
}

function restorePatch(scene, patch) {
  const previous = scene.get(patch.region)
  if (patch.revision !== (previous?.revision ?? 0) + 1) return
  const elements = new Map(previous?.elements)
  for (const id of patch.remove) elements.delete(id)
  for (const item of patch.elements) elements.set(item.id, item)
  scene.set(patch.region, { revision: patch.revision, originY: patch.originY, fallback: patch.fallback, elements })
}

let defaultWriter
const loadWriter = () => defaultWriter ??= import('@deepseek-ai/dsh-session').then(module => module.appendPluginRecord)

export function registerCanvas(ctx, ownerOf, writer) {
  ctx.inject(['skills'], child => { child.get('skills').register(canvasSkill) })
  const sessions = new WeakMap()
  async function canvasOf(agent, signal) {
    const session = ownerOf(agent)
    if (!session) error('The canvas is available in the current regular conversation.')
    let pending = sessions.get(session)
    if (!pending) {
      pending = (async () => {
        const scene = new Map()
        const records = await ctx.sessionQuery.listEvents(session.id)
        for (const { seq, type } of records) if (type === canvasEvent) {
          const { target } = await ctx.sessionQuery.readEvent({ sessionId: session.id, seq })
          restorePatch(scene, target.data)
        }
        return scene
      })()
      sessions.set(session, pending)
      pending.catch(() => { if (sessions.get(session) === pending) sessions.delete(session) })
    }
    const scene = await pending
    signal?.throwIfAborted()
    return { session, scene }
  }

  const common = {
    output: { schema: {}, render: (_args, result) => [{ type: 'text', text: JSON.stringify(result) }] },
    timeoutMs: 20_000,
    isConcurrencySafe: () => false,
  }
  ctx.tools.register({
    ...common, name: 'canvas_read',
    description: 'Read the current conversation canvas. Omit region for the latest region IDs, or supply a region ID for its revision and elements.',
    parameters: object({ region: id }),
    async execute(args, { agent, signal }) {
      const { scene } = await canvasOf(agent, signal)
      if (args.region === undefined) return { regions: [...scene].slice(-24).map(([region, item]) =>
        ({ region, revision: item.revision, originY: item.originY, fallback: item.fallback })) }
      const item = scene.get(args.region)
      if (!item) error('Canvas region not found in this conversation.')
      return { region: args.region, revision: item.revision, originY: item.originY, fallback: item.fallback, elements: [...item.elements.values()] }
    },
  })
  ctx.tools.register({
    ...common, name: 'canvas_update',
    description: 'Draw or edit a region of the current conversation canvas. Omit region to create. To edit, read the revision and send each changed element ID with only its changed properties. Including type replaces an element.',
    parameters: object({
      region: id, revision: { type: 'integer', minimum: 1 },
      elements: array(element, maxElements), remove: array(id, maxElements),
      fallback: string(320, 'Plain-text summary of the full region, required for a new region.'),
    }),
    async execute(args, { agent, signal }) {
      const append = writer ?? await loadWriter()
      const { session, scene } = await canvasOf(agent, signal)
      const changes = args.elements ?? []
      const remove = args.remove ?? []
      if (!Array.isArray(changes) || !Array.isArray(remove) || changes.length > maxElements || remove.length > maxElements ||
          remove.some(key => !validId(key))) error('Invalid canvas batch.')
      const previous = args.region === undefined ? undefined : scene.get(args.region)
      if (args.region !== undefined && (!previous || args.revision !== previous.revision)) error('Canvas region changed or is missing. Read it again before editing.')
      if (args.region === undefined && (args.revision !== undefined || remove.length)) error('A new canvas region accepts new elements only.')
      const fallback = args.fallback === undefined ? previous?.fallback : args.fallback
      if (!limitedText(fallback, 320) || !fallback.trim()) error('Provide a plain-text summary of the complete region.')
      const ids = new Set(remove)
      const merged = new Map(previous?.elements)
      const elements = []
      for (const key of remove) merged.delete(key)
      for (const change of changes) {
        if (!change || !validId(change.id)) error('Invalid canvas element ID.')
        const original = merged.get(change.id)
        const item = original && change.type === undefined ? { ...original, ...change } : change
        validateElement(item)
        if (ids.has(item.id)) error('Submit each element ID at most once.')
        ids.add(item.id)
        merged.set(item.id, item)
        elements.push(item)
      }
      validateScene(merged)
      const region = args.region ?? randomUUID()
      const revision = (previous?.revision ?? 0) + 1
      const originY = previous?.originY ?? scene.size * (maxCoordinate + 64)
      signal?.throwIfAborted()
      append(session, canvasEvent, { region, revision, originY, fallback: fallback.trim(), elements, remove })
      scene.set(region, { revision, originY, fallback: fallback.trim(), elements: merged })
      return { region, revision, elements: merged.size, ...inspectLayout(merged) }
    },
  })
}
