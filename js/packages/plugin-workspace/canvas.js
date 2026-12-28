import { randomUUID } from 'node:crypto'
import { canvasSkill, visualSkill } from '../prompts/reply-visual.js'

export const canvasEvent = 'plugin:android-workspace/canvas-update'
const outlines = ['rectangle', 'rounded', 'circle', 'ellipse', 'triangle', 'diamond', 'hexagon', 'cloud',
  'bubble', 'cylinder', 'funnel', 'capsule', 'star', 'gear', 'ring', 'polygon', 'curve', 'svg']
const colors = ['default', 'muted', 'accent', 'success', 'warning', 'error']
const fonts = ['body', 'title', 'label', 'mono', 'art']
const idPattern = /^[a-zA-Z0-9][a-zA-Z0-9_-]{0,47}$/
const maxElements = 64
const maxCoordinate = 4096
const maxOverlapWarnings = 24
const maxCrossingWarnings = 24
const maxTextLines = 4
// Keep combining marks, flag pairs and emoji joiner sequences together without native ICU segmentation.
const glyphPattern = /\p{Regional_Indicator}{2}|.\p{M}*\p{Emoji_Modifier}?(?:\u200d.\p{M}*\p{Emoji_Modifier}?)*/gsu
const wordPattern = /\s+|(?:(?!\p{Script=Han})[\p{L}\p{N}\p{M}_])+|\p{Regional_Indicator}{2}|.\p{M}*\p{Emoji_Modifier}?(?:\u200d.\p{M}*\p{Emoji_Modifier}?)*/gsu
const fullWidthGlyph = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}\p{Extended_Pictographic}\p{Regional_Indicator}\u20e3\u3000-\u303f\uff01-\uff60\uffe0-\uffe6]/u
const textSizes = { body: 18, label: 14, mono: 18, title: 24, art: 23 }
const string = (maxLength, description) => ({ type: 'string', maxLength, description })
const number = { type: 'number', minimum: 0, maximum: maxCoordinate }
const choice = values => ({ type: 'string', enum: values })
const object = (properties, required = []) => ({ type: 'object', properties, required, additionalProperties: false })
const array = (items, maxItems) => ({ type: 'array', items, maxItems })
const id = string(48, 'Stable ID using letters, digits, hyphens or underscores.')
const point = object({ x: number, y: number }, ['x', 'y'])
const element = object({
  id, type: choice(['shape', 'text', 'line', 'arrow']), group: id, locked: { type: 'boolean' },
  shape: choice(outlines), path: string(1200, 'SVG path: explicit absolute M L Q C Z, viewBox 0 0 100 100.'),
  x: number, y: number, width: number, height: number,
  text: string(240, 'A short label, in the language of the reply.'),
  color: choice(colors), font: choice(fonts), dashed: { type: 'boolean' },
  stroke: { type: 'integer', minimum: 1, maximum: 3 }, fill: choice(['auto', 'none', 'solid']),
  opacity: { type: 'integer', minimum: 10, maximum: 100 }, layer: { type: 'integer', minimum: -1000, maximum: 1000 },
  from: id, to: id,
  points: array(point, 32),
}, ['id'])

const error = message => { throw new Error(message) }
const validId = value => typeof value === 'string' && idPattern.test(value)
const coordinate = value => Number.isFinite(value) && value >= 0 && value <= maxCoordinate
const limitedText = (value, limit) => typeof value === 'string' && value.length <= limit

// No XML, resources, script or platform-dependent path parser. Mirror SessionCanvas.kt.
function validPath(path) {
  if (!limitedText(path, 1200) || /[^MLQCZ0-9., \n\r\t]/.test(path)) return false
  const tokens = path.replace(/([MLQCZ])/g, ' $1 ').trim().split(/[,\s]+/)
  if (tokens[0] !== 'M') return false
  let i = 0, count = 0, drawn = false
  while (i < tokens.length) {
    const op = tokens[i++]
    const n = ({M:2,L:2,Q:4,C:6,Z:0})[op]
    if (n === undefined || ++count > 80) return false
    if (op !== 'M' && n) drawn = true
    for (let j=0; j<n; j++) {
      const t = tokens[i++]
      if (!/^\d{1,3}(?:\.\d{1,4})?$/.test(t) || Number(t) > 100) return false
    }
  }
  return drawn
}

function validateElement(item) {
  if (!item || !validId(item.id) || !['shape', 'text', 'line', 'arrow'].includes(item.type)) error('Invalid canvas element.')
  const expect = allowed => {
    if (Object.keys(item).some(key => !allowed.includes(key))) error('A field does not apply to this canvas element.')
  }
  const common = ['id', 'type', 'color', 'text', 'font', 'opacity', 'layer', 'locked', 'group']
  if (item.group !== undefined && !validId(item.group)) error('Invalid group ID.')
  if (item.locked !== undefined && typeof item.locked !== 'boolean') error('Invalid lock state.')
  for (const [key, min, max] of [['stroke', 1, 3], ['opacity', 10, 100], ['layer', -1000, 1000]]) {
    if (item[key] !== undefined && (!Number.isInteger(item[key]) || item[key] < min || item[key] > max)) error('Invalid canvas style range.')
  }
  if (item.fill !== undefined && !['auto', 'none', 'solid'].includes(item.fill)) error('Invalid canvas fill.')
  if (item.dashed !== undefined && typeof item.dashed !== 'boolean') error('Invalid canvas line style.')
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
    expect(item.type === 'shape' ? [...common, 'x', 'y', 'width', 'height', 'shape', 'path', 'points', 'stroke', 'dashed', 'fill'] :
      [...common, 'x', 'y', 'width', 'height'])
    if (![item.x, item.y, item.width, item.height].every(coordinate) || item.width < 16 || item.height < 16 ||
        item.x + item.width > maxCoordinate || item.y + item.height > maxCoordinate) {
      error(`Canvas box for "${item.id}" is outside the region or too small. Use width and height of at least 16 and keep all edges within 0–4096.`)
    }
    if (item.type === 'text' && !item.text?.trim()) error('Text elements need a label.')
    if (item.type === 'shape') {
      if (item.shape === 'svg' ? !validPath(item.path) : item.path !== undefined) error('Invalid SVG path.')
      if (!outlines.includes(item.shape)) error('Choose a supported shape.')
      if (item.shape === 'polygon' || item.shape === 'curve') checkPoints(3, item.width, item.height)
      else if (item.points !== undefined) error('Only polygon and curve shapes use local points.')
    }
  } else {
    expect([...common, 'points', 'from', 'to', 'dashed', 'stroke'])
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

function glyphWidth(glyph, font) {
  if (fullWidthGlyph.test(glyph)) return 1
  if (glyph === '\t') return 1.4
  if (font === 'mono') return 0.62
  if (/^\s$/u.test(glyph)) return 0.34
  if (/^[ilI1.,'!|]$/u.test(glyph)) return 0.34
  if (/^[MW@%]$/u.test(glyph)) return 0.9
  return 0.6
}

function estimateTextLine(text, availableWidth, font, fontSize) {
  let lines = 1
  let lineWidth = 0
  let unwrappedWidth = 0
  let gap = 0
  for (const segment of text.match(wordPattern) ?? []) {
    const widths = Array.from(segment.match(glyphPattern) ?? [], glyph => glyphWidth(glyph, font) * fontSize)
    const width = widths.reduce((sum, value) => sum + value, 0)
    unwrappedWidth += width
    if (/^\s+$/u.test(segment)) {
      gap += width
      continue
    }
    if (lineWidth && lineWidth + gap + width > availableWidth) {
      lines++
      lineWidth = 0
    } else {
      lineWidth += gap
    }
    gap = 0
    if (width <= availableWidth) {
      lineWidth += width
      continue
    }
    for (const advance of widths) {
      if (lineWidth && lineWidth + advance > availableWidth) {
        lines++
        lineWidth = 0
      }
      lineWidth += advance
    }
  }
  return { lines, unwrappedWidth }
}

function inspectText(item, warnings) {
  const font = item.font ?? 'body'
  const fontSize = textSizes[font]
  const standalone = item.type === 'text'
  const maxPadding = standalone ? 3 : 9
  const padding = Math.min(maxPadding, Math.min(item.width, item.height) / (standalone ? 8 : 5))
  const availableWidth = Math.floor(item.width - 2 * padding)
  const paragraphs = item.text.split(/\r\n?|[\n\u2028\u2029]/u)
    .map(line => estimateTextLine(line, availableWidth, font, fontSize))
  const estimatedLines = paragraphs.reduce((sum, paragraph) => sum + paragraph.lines, 0)
  const unwrappedWidth = Math.max(...paragraphs.map(paragraph => paragraph.unwrappedWidth))
  if (unwrappedWidth > availableWidth) {
    warnings.push({ id: item.id, code: 'text_wrap', width: item.width, estimatedLines,
      suggestedWidth: Math.ceil(unwrappedWidth + 2 * maxPadding) })
  }
  if (estimatedLines > maxTextLines) {
    warnings.push({ id: item.id, code: 'text_line_limit', estimatedLines, maxLines: maxTextLines })
  }
  const baseHeight = font === 'title' || font === 'art' ? 56 : 40
  const suggestedHeight = baseHeight + (Math.min(estimatedLines, maxTextLines) - 1) * Math.ceil(fontSize * 1.35)
  if (item.height < suggestedHeight) {
    warnings.push({ id: item.id, code: 'short_text_box', height: item.height, suggestedHeight, estimatedLines })
  }
}

function boxCenter(item) {
  return { x: item.x + item.width / 2, y: item.y + item.height / 2 }
}

function connectorAnchor(item, toward) {
  const center = boxCenter(item)
  const dx = toward.x - center.x
  const dy = toward.y - center.y
  if (Math.hypot(dx, dy) < 0.001) return center
  const diameter = Math.min(item.width, item.height)
  const horizontal = 2 * Math.abs(dx) / (item.shape === 'circle' ? diameter : item.width)
  const vertical = 2 * Math.abs(dy) / (item.shape === 'circle' ? diameter : item.height)
  const distance = ['ellipse', 'circle', 'ring'].includes(item.shape) ? Math.hypot(horizontal, vertical)
    : item.shape === 'diamond' ? horizontal + vertical : Math.max(horizontal, vertical)
  return { x: center.x + dx / distance, y: center.y + dy / distance }
}

function connectorPoints(item, elements) {
  const via = item.points ?? []
  if (item.from === undefined) return via
  const from = elements.get(item.from)
  const to = elements.get(item.to)
  return [connectorAnchor(from, via[0] ?? boxCenter(to)), ...via, connectorAnchor(to, via.at(-1) ?? boxCenter(from))]
}

function crossesBox(start, end, box) {
  if (start.x === end.x && start.y === end.y) return false
  let enter = 0
  let leave = 1
  for (const [axis, size] of [['x', 'width'], ['y', 'height']]) {
    const delta = end[axis] - start[axis]
    const min = box[axis]
    const max = min + box[size]
    if (delta === 0) {
      if (start[axis] <= min || start[axis] >= max) return false
      continue
    }
    const first = (min - start[axis]) / delta
    const last = (max - start[axis]) / delta
    enter = Math.max(enter, Math.min(first, last))
    leave = Math.min(leave, Math.max(first, last))
    if (enter >= leave) return false
  }
  return true
}

function inspectLayout(elements) {
  const corners = []
  const warnings = []
  const boxes = []
  const connectors = []
  let overlaps = 0
  for (const item of elements.values()) {
    if (item.type === 'shape' || item.type === 'text') {
      corners.push({ x: item.x, y: item.y }, { x: item.x + item.width, y: item.y + item.height })
      if (item.text?.trim()) inspectText(item, warnings)
      for (const other of boxes) {
        const width = Math.min(item.x + item.width, other.x + other.width) - Math.max(item.x, other.x)
        const height = Math.min(item.y + item.height, other.y + other.height) - Math.max(item.y, other.y)
        if (width <= 0 || height <= 0) continue
        if (overlaps < maxOverlapWarnings) warnings.push({ id: item.id, code: 'overlapping_elements', otherId: other.id })
        overlaps++
      }
      boxes.push(item)
    } else {
      connectors.push(item)
    }
  }
  if (overlaps > maxOverlapWarnings) {
    warnings.push({ code: 'more_overlaps', count: overlaps - maxOverlapWarnings })
  }
  let crossings = 0
  for (const connector of connectors) {
    const points = connectorPoints(connector, elements)
    corners.push(...points)
    for (const box of boxes) {
      if (box.id === connector.from || box.id === connector.to) continue
      if (!points.some((point, index) => index > 0 && crossesBox(points[index - 1], point, box))) continue
      if (crossings < maxCrossingWarnings) warnings.push({ id: connector.id, code: 'connector_crosses_element', otherId: box.id })
      crossings++
    }
  }
  if (crossings > maxCrossingWarnings) {
    warnings.push({ code: 'more_connector_crossings', count: crossings - maxCrossingWarnings })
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
  ctx.inject(['skills'], child => { child.get('skills').register(canvasSkill); child.get('skills').register(visualSkill) })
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
    description: 'Use for shared drawing, annotation and manual editing only. Merge each ID once per batch. Keep data charts in chat. Omit region to create. To edit, read the revision and send each changed element ID with only its changed properties. Including type replaces an element.',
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
      for (const key of remove) {
        if (merged.get(key)?.locked) error('Unlock the element on the board before removing it.')
        merged.delete(key)
      }
      for (const change of changes) {
        if (!change || !validId(change.id)) error('Invalid canvas element ID.')
        const original = merged.get(change.id)
        if (original?.locked && change.locked !== false) error('Unlock the element on the board before editing it.')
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
      const layout = inspectLayout(merged)
      signal?.throwIfAborted()
      append(session, canvasEvent, { region, revision, originY, fallback: fallback.trim(), elements, remove })
      scene.set(region, { revision, originY, fallback: fallback.trim(), elements: merged })
      return { region, revision, elements: merged.size, ...layout }
    },
  })
}
