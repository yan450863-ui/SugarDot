import { once } from 'node:events'
import { appendFileSync } from 'node:fs'
import { createLinuxModelFixture, linuxShellCommand } from './fixtures/linux-model.mjs'

const steps = [
  { name: 'bash', args: { command: linuxShellCommand, description: 'Verify Linux tools and write a test file' } },
  { name: 'load_tools', args: { names: ['device_status'] } },
  { name: 'device_status', args: {} },
]
const searchSteps = [
  { name: 'load_tools', args: { names: ['file_search'] } },
  { name: 'file_search', args: { dir: '/sdcard/Download', name: 'dsh-linux-search.txt' } },
]
const server = createLinuxModelFixture({
  content: '本地测试模型已完成本轮工具调用。运行结果请查看上方工具输出。',
  selectTool(request) {
    if (process.env.DSH_FIXTURE_LOG) appendFileSync(process.env.DSH_FIXTURE_LOG, JSON.stringify(request) + '\n')
    const messages = request.messages ?? []
    const marker = messages.findLastIndex(message => message.role === 'user' && /\[linux-(?:runtime-smoke|file-search)\]/.test(JSON.stringify(message.content)))
    if (marker < 0 || !request.tools?.length) return undefined
    const completed = messages.slice(marker + 1).filter(message => message.role === 'tool').length
    return JSON.stringify(messages[marker].content).includes('[linux-file-search]') ? searchSteps[completed] : steps[completed]
  },
})
server.listen(Number(process.argv[2] ?? 18080), '127.0.0.1')
await once(server, 'listening')
console.log(JSON.stringify({ baseURL: `http://127.0.0.1:${server.address().port}/v1`, model: 'linux-smoke',
  key: 'local-test-only', prompt: '[linux-runtime-smoke] 请运行 Linux 测试并读取设备信息。' }))
