import { createServer } from 'node:http'

export const linuxShellCommand = "printf 'bash=%s\\n' \"$BASH_VERSION\" && python3 -c 'print(6 * 7)' && git --version && apt --version && printf 'linux-ok\\n' > linux-smoke.txt"

export function createLinuxModelFixture({ requests = [], selectTool = () => undefined, content = 'Linux smoke complete' } = {}) {
  let sequence = 0
  return createServer((request, response) => {
    if (request.method === 'GET' && request.url === '/v1/models') {
      response.writeHead(200, { 'content-type': 'application/json' })
      response.end(JSON.stringify({ object: 'list', data: [{ id: 'linux-smoke', supports_tools: true }] }))
      return
    }
    let body = ''
    request.on('data', chunk => { body += chunk })
    request.on('end', () => {
      try {
        const parsed = JSON.parse(body)
        requests.push(parsed)
        const probe = parsed.tools?.some(tool => tool.function?.name === 'dsh_connection_check')
        const tool = probe ? { name: 'dsh_connection_check', args: {} } : selectTool(parsed)
        response.writeHead(200, { 'content-type': 'text/event-stream' })
        const chunk = data => response.write(`data: ${JSON.stringify({
          id: 'smoke', object: 'chat.completion.chunk', created: 1, model: parsed.model, ...data,
        })}\n\n`)
        const delta = tool ? { tool_calls: [{ index: 0, id: `smoke_${++sequence}`, type: 'function',
          function: { name: tool.name, arguments: JSON.stringify(tool.args) } }] } : { role: 'assistant', content }
        chunk({ choices: [{ index: 0, delta, finish_reason: null }] })
        chunk({ choices: [{ index: 0, delta: {}, finish_reason: tool ? 'tool_calls' : 'stop' }] })
        chunk({ choices: [], usage: { prompt_tokens: 100, completion_tokens: 10, total_tokens: 110 } })
        response.end('data: [DONE]\n\n')
      } catch (error) {
        if (!response.headersSent) response.writeHead(500)
        response.end(error.message)
      }
    })
  })
}
