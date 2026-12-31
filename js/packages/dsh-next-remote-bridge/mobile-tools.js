// Only public tool events, never reasoning or raw RPC payloads.
const clean = (value, limit) => typeof value === 'string' ? value
  .replace(/(authorization\s*[:=]\s*(?:bearer\s+)?|(?:api[_-]?key|token|passw[o]rd|secret)\s*[:=]\s*["']?)[^\s"']+/gi,'$1•••')
  .replace(/\b(?:sk-|ghp_|github_pat_)[\w-]{10,}/g,'•••').trim().slice(0,limit) : ''

export function mobileTool(item, running = false) {
  let kind, title, detail = '', output = ''
  const actions = item.commandActions ?? []
  switch (item.type) {
    case 'commandExecution': {
      const action = actions.length === 1 ? actions[0] : null
      kind = ({read:'read',listFiles:'list',search:'search'})[action?.type] ?? 'command'
      title = action?.name || action?.query || action?.path || item.command
      detail = item.command
      output = item.aggregatedOutput
      break
    }
    case 'fileChange': {
      const changes = item.changes ?? []
      const kinds = new Set(changes.map(c => c.kind?.type))
      kind = kinds.size === 1 && kinds.has('add') ? 'create' : kinds.size === 1 && kinds.has('delete') ? 'delete' : 'edit'
      title = changes.map(c => c.path?.split(/[\\/]/).pop()).join(', ')
      detail = changes.map(c => c.path).join('\n')
      break
    }
    case 'webSearch':
      kind = item.action?.type === 'openPage' ? 'web' : 'search'
      title = item.query || item.action?.url || item.action?.query
      break
    case 'mcpToolCall': case 'dynamicToolCall': {
      kind = 'tool'; title = [item.server,item.tool].filter(Boolean).join(' · ')
      const content = item.result?.content ?? item.contentItems
      output = item.error?.message || (Array.isArray(content) ? content.filter(x=>x?.type==='text'||x?.type==='inputText').map(x=>x.text).join('\n') : '')
      break
    }
    case 'imageView': kind='image'; title=item.path?.split(/[\\/]/).pop(); break
    case 'collabAgentToolCall': kind='tool'; title=item.tool; break
    default: return null
  }
  const exit = Number.isInteger(item.exitCode) ? item.exitCode : undefined
  const status = running || item.status === 'inProgress' ? 'running' :
    ['declined','rejected'].includes(item.status) ? 'rejected' :
    ['cancelled','canceled','interrupted','stopped'].includes(item.status) ? 'stopped' :
    ['failed','error'].includes(item.status) || item.error || item.result?.isError === true || item.success === false || (exit != null && exit !== 0) ? 'failed' : 'done'
  return { kind, status, exit, title:clean(title,300), detail:clean(detail,1500), output:clean(output,1800),
    ms: Number.isSafeInteger(item.durationMs) ? item.durationMs : undefined }
}
