import test from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { spawn } from 'node:child_process'
import { mkdtemp, mkdir, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { createInterface } from 'node:readline'
import { pathToFileURL } from 'node:url'

test('tray owns Codex listener across pairing window closes and stops on parent exit', {
  skip:process.platform !== 'win32', timeout:25000,
}, async t => {
  const home = await mkdtemp(path.join(tmpdir(),'sugardot-tray-'))
  t.after(()=>rm(home,{recursive:true,force:true,maxRetries:3}))
  const project = path.join(home,'project')
  await mkdir(project)
  // Exercise the real server and DPAPI in a disposable profile. Isolate the LAN
  // and replace only the modal Windows form, which must not show real QR data.
  const entry = pathToFileURL(path.resolve(import.meta.dirname,'../codex-host.js')).href
  const script = [
    "import cp from 'node:child_process'", "import os from 'node:os'", "import net from 'node:net'",
    "import {syncBuiltinESMExports} from 'node:module'",
    "os.networkInterfaces=()=>({test:[{family:'IPv4',address:'192.168.7.8'}]})",
    "const listen = net.Server.prototype.listen",
    "net.Server.prototype.listen=function(port,ip,ready){return listen.call(this,0,'127.0.0.1',ready)}",
    "const spawn = cp.spawn",
    "cp.spawn=(cmd,args,opts)=>{if(!args.at(-1).endsWith('pairing.ps1'))throw Error('unexpected child');const p=spawn(process.execPath,['-e',\"process.stdout.write('ready\\\\n');setTimeout(()=>process.exit(),100)\"],opts);p.once('close',()=>console.log('closed'));return p}",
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
    for(const command of ['show-if-new','show']) {
      child.stdin.write(command+'\n')
      assert.equal((await lines.next()).value,'closed')
      assert.equal(child.exitCode,null)
    }
    const done=once(child,'exit')
    child.stdin.end(stop?'stop\n':'')
    assert.equal((await done)[0],0)
  }
})
