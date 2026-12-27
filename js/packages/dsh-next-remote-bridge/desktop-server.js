// Local app-server transport selected explicitly by the user on desktop launch.
// Keep the desktop protocol opaque: no logging, message synthesis or replay.
import { randomBytes } from 'node:crypto'
import { createInterface } from 'node:readline'
import { unlink } from 'node:fs/promises'
import { desktopTicket, publishDesktop, startShared } from './codex-host.js'

const [binary, name, ...args] = process.argv.slice(2)
const ticket = desktopTicket(name)
const token = randomBytes(32).toString('hex')
const server = await startShared(token, () => process.exit(1), args, binary)
const socket = new WebSocket('ws://127.0.0.1:'+server.port, {headers:{Authorization:'Bearer '+token}})
let closing = false
async function close(code) {
  if (closing) return
  closing = true
  server.close()
  await unlink(ticket).catch(()=>{})
  process.exit(code)
}
socket.addEventListener('error',()=>close(1))
socket.addEventListener('close',()=>close(1))
process.stdout.on('error',()=>close(1))
process.stdin.on('end',()=>close(0))
socket.addEventListener('message',e=>process.stdout.write(e.data+'\n'))
socket.addEventListener('open',async ()=>{
  const input = createInterface({input:process.stdin,crlfDelay:Infinity})
  input.on('line',line=>{ if (line && socket.readyState===WebSocket.OPEN) socket.send(line) })
  try { await publishDesktop(name,server.port,token) }
  catch { process.stderr.write('SugarDot desktop sharing unavailable.\n') }
})
