import { createHash, randomUUID } from 'node:crypto'
import { existsSync, lstatSync, readFileSync, realpathSync, renameSync, unlinkSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'

const fileName = '.sugardot-progress.json'
const limit = 32 * 1024
const hash = text => createHash('sha256').update(text).digest('hex')
const cleanText = (value, max) => {
  if (typeof value !== 'string' || value.length > max) throw new Error('Progress text is too long or invalid.')
  return value.trim()
}
const lines = value => {
  if (!Array.isArray(value) || value.length > 40) throw new Error('Use at most 40 progress entries per field.')
  return value.map(line => cleanText(line, 500)).filter(Boolean)
}

export function readProjectProgress(root) {
  const file = join(realpathSync(root), fileName)
  if (!existsSync(file)) return { revision: null, progress: null }
  if (lstatSync(file).isSymbolicLink() || lstatSync(file).size > limit) throw new Error('Project progress file is unavailable.')
  const text = readFileSync(file, 'utf8')
  const progress = JSON.parse(text)
  if (progress.schemaVersion !== 1 || typeof progress.goal !== 'string' || !Array.isArray(progress.pending)) {
    throw new Error('Project progress format is invalid. Inspect the file before replacing it.')
  }
  return { revision: hash(text), progress }
}

export function writeProjectProgress(root, input, expectedRevision) {
  const directory = realpathSync(root)
  const current = readProjectProgress(directory)
  if (current.revision !== (expectedRevision ?? null)) throw new Error('Project progress changed. Read it again before saving.')
  const progress = {
    schemaVersion: 1,
    goal: cleanText(input.goal, 2000),
    completed: lines(input.completed),
    pending: lines(input.pending),
    files: lines(input.files),
    updatedAt: new Date().toISOString(),
  }
  const text = JSON.stringify(progress, null, 2) + '\n'
  if (Buffer.byteLength(text) > limit) throw new Error('Project progress exceeds 32 KiB.')
  const temporary = join(directory, '.sugardot-progress-' + randomUUID() + '.tmp')
  try {
    writeFileSync(temporary, text, { mode: 0o600, flag: 'wx' })
    if (readProjectProgress(directory).revision !== current.revision) throw new Error('Project progress changed before saving. Read it again.')
    renameSync(temporary, join(directory, fileName))
  } finally {
    if (existsSync(temporary)) unlinkSync(temporary)
  }
  return { revision: hash(text), progress, path: fileName }
}

export function registerProjectProgress(ctx, rootOf) {
  ctx.tools.register({
    name: 'project_progress',
    description: 'Read or save this project’s progress for later conversations. Save the goal, observed completed work, pending work and relevant file paths. Read first and pass the returned revision when updating. Record verified outcomes and unresolved blockers accurately. The user can inspect .sugardot-progress.json in project files.',
    parameters: { type: 'object', properties: {
      operation: { type: 'string', enum: ['read', 'save'] },
      revision: { type: ['string', 'null'] },
      goal: { type: 'string' },
      completed: { type: 'array', items: { type: 'string' } },
      pending: { type: 'array', items: { type: 'string' } },
      files: { type: 'array', items: { type: 'string' } },
    }, required: ['operation'], additionalProperties: false },
    output: { schema: {}, render: (_args, result) => [{ type: 'text', text: result }] },
    isConcurrencySafe: () => false,
    execute: async (args, { agent }) => {
      const root = rootOf(agent)
      if (!root) throw new Error('Open a project conversation before using project progress.')
      if (args.operation === 'read') return JSON.stringify(readProjectProgress(root))
      if (args.operation !== 'save') throw new Error('Use read or save.')
      return JSON.stringify(writeProjectProgress(root, args, args.revision))
    },
  })
  // No second prompt section: only the active, authorized project may spend the remaining budget.
  return (agent, expectedRoot, available) => {
    if (!expectedRoot || available <= 0) return ''
    try {
      const root = rootOf(agent)
      if (!root || realpathSync(root) !== realpathSync(expectedRoot)) return ''
      const { progress } = readProjectProgress(root)
      if (!progress) return ''
      const items = [['目标', progress.goal], ...lines(progress.pending).map(s => ['待办', s]),
        ...lines(progress.completed).reverse().map(s => ['完成', s]), ...lines(progress.files).map(s => ['文件', s])]
      const selected = []
      for (const [label, text] of items) {
        if (!text) continue
        const line = `${label}：${text}`
        const cost = [...line].length + (selected.length ? 1 : 0)
        if (cost > available) continue
        available -= cost
        selected.push(line)
      }
      return selected.join('\n')
    } catch { return '' }
  }
}
