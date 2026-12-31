import test from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { spawn } from 'node:child_process'
import { mkdtemp, mkdir, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { createInterface } from 'node:readline'
import { pathToFileURL } from 'node:url'

test('tray owns Codex listener during permission queries and stops on parent exit', {
  skip:process.platform !== 'win32', timeout:25000,
}, async t => {
  const home = await mkdtemp(path.join(tmpdir(),'sugardot-tray-'))
  t.after(()=>rm(home,{recursive:true,force:true,maxRetries:3}))
  const project = path.join(home,'project')
  await mkdir(project)
  const entry = pathToFileURL(path.resolve(import.meta.dirname,'../codex-host.js')).href
  const script = [
    "import os from 'node:os'", "import net from 'node:net'",
    "import {syncBuiltinESMExports} from 'node:module'",
    "os.networkInterfaces=()=>({test:[{family:'IPv4',address:'192.168.7.8'}]})",
    "const listen = net.Server.prototype.listen",
    "net.Server.prototype.listen=function(port,ip,ready){return listen.call(this,0,'127.0.0.1',ready)}",
    "syncBuiltinESMExports()",
    "const {run}=await import("+JSON.stringify(entry)+")",
    "await run(process.cwd(),true)"
  ].join(';')
  for(const stop of [true,false]) {
    const child=spawn(process.execPath,['--input-type=module','-e',script],{cwd:project,env:{...process.env,LOCALAPPDATA:home},windowsHide:true})
    t.after(()=>{if(child.exitCode===null)child.kill()})
    const lines=createInterface({input:child.stdout})[Symbol.asyncIterator]()
    child.stderr.pipe(process.stderr)
    assert.equal((await lines.next()).value,'ready:0')
    child.stdin.write('permissions:local:e30=\n')
    assert.equal((await lines.next()).value,'invite:local:W10=')
    const done=once(child,'exit')
    child.stdin.end(stop?'stop\n':'')
    assert.equal((await done)[0],0)
  }
})
