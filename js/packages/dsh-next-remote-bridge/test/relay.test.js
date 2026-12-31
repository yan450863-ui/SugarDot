import test from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { createHash, randomBytes } from 'node:crypto'
import { Duplex } from 'node:stream'
import { setTimeout as wait } from 'node:timers/promises'
import ssh2 from 'ssh2'
import { relayListener } from '../relay.js'
import { createAccessRecord } from '../transport.js'
import { pairingManager } from '../pairing.js'
import { installCodex, sessionPool } from '../codex-host.js'
import { channelRegistry } from '../connections.js'

function fixture() {
  const password = randomBytes(32).toString('hex')
  const record = createAccessRecord().payload
  record.devices = ['one','two'].map(username => ({username,hash:createHash('sha256').update(password).digest('hex')}))
  const root = process.cwd()
  const manager = pairingManager({root, fixedRoot:true,record,save:async devices=>{record.devices=devices},disconnect(){}})
  const toggle = enable => manager.change({username:'one',permission:'remote',enable})
  return {record,password,manager,toggle}
}

test('opt-in per device, rotation and unpair', async () => {
  const {record,manager,toggle} = fixture()
  assert.equal(manager.remoteGrant('one'), undefined)
  await toggle(true)
  assert.equal(manager.permissions()[0].remote,true)
  const saved = manager.remoteGrant('one')
  assert.match(saved,/^[A-Za-z0-9_-]{43}$/)
  assert.equal(record.devices[0].remoteGrant, saved)
  assert.equal(manager.remoteGrant('two'), undefined)
  await toggle(false)
  assert.equal(manager.paired('one'),true)
  assert.equal(manager.remoteGrant('one'),undefined)
  await toggle(true)
  assert.notEqual(manager.remoteGrant('one'),saved)
  await manager.change({username:'one',permission:'remove'})
  assert.equal(manager.remoteGrant('one'),undefined)
  await manager.close()
})

test('a disconnected turn and its approval survive the five-minute idle timeout', async t => {
  const { manager } = fixture()
  const pool = sessionPool(manager)
  t.after(() => pool.drop())
  const root = process.cwd()
  const id = 'codex:one'
  let event, sends = 0, decisions = 0
  await manager.change({username:'one',permission:'control',enable:true})
  manager.codexStart = async (_, notify) => {
    event = notify
    return async method => {
      if (method === 'config/read') return {config:{model:'test'}}
      if (method === 'turn/start') {
        sends++
        notify('turn/started',{threadId:'one',turn:{id:'turn'}})
        return {turn:{id:'turn'}}
      }
      return {thread:{id:'one',cwd:root,turns:[],updatedAt:1}}
    }
  }
  const first = new AbortController()
  const chat = pool.attach('one','app',first.signal)
  await chat('read',{id,workspace:1})
  await chat('permission',{id,expected:'read-only',preset:'workspace-write'})
  assert.equal((await chat('send',{id,text:'sample',requestId:crypto.randomUUID()})).accepted,true)
  t.mock.timers.enable({apis:['setTimeout']})
  first.abort()
  t.mock.timers.tick(301000)
  event('item/commandExecution/requestApproval',{threadId:'one',turnId:'turn',itemId:'item',command:'echo sample'},
    {id:1,respond:()=>decisions++})
  t.mock.timers.tick(301000)
  const next = new AbortController()
  const resumed = pool.attach('one','app',next.signal)
  assert.equal(resumed,chat)
  assert.ok((await resumed('read',{id,workspace:1})).approval?.key)
  assert.equal(sends,1)
  assert.equal(decisions,0)
  pool.drop('one')
  assert.equal(decisions,1)
})

const url = process.env.SUGAR_RELAY_TEST
test('SSH over relay, SDK initialization and revocation', {skip:!url,timeout:25000}, async t => {
  const {record,manager,password,toggle} = fixture()
  const registry = channelRegistry()
  manager.pool = sessionPool(manager)
  const stop = relayListener(manager,record.privateKey,installCodex,new Map(),registry,url)
  t.after(async()=> { stop(); manager.pool.drop(); await registry.stop(); await manager.close() })
  await toggle(true)
  const grant = manager.remoteGrant('one')
  async function login(username) {
    const ws = new WebSocket(url+'/phone',{headers:{Authorization:'Bearer '+grant}})
    ws.binaryType='arraybuffer'
    const client = new ssh2.Client()
    t.after(()=>{ client.end(); ws.close() })
    const sock = new Duplex({read(){},write(buf,_,done){ws.send(buf);done()},destroy(err,done){ws.close();done(err)}})
    ws.onclose=()=>sock.destroy()
    ws.onerror=()=>sock.destroy()
    let started=false
    ws.onmessage=({data})=> {
      if (!started) {
        started=true
        client.connect({sock,username,password,readyTimeout:8000,hostVerifier:key=>'SHA256:'+createHash('sha256').update(key).digest('base64').replace(/=+$/,'')===record.fingerprint})
      }
      sock.push(Buffer.from(data))
    }
    client.on('error',()=>{})
    await once(client,'ready')
    return client
  }
  await wait(url.startsWith('wss:')?3500:500)
  await assert.rejects(login('two'),/authentication methods failed/)
  const client = await login('one')
  const channel=await new Promise((resolve,reject)=>client.exec("sh -c 'while IFS= read -r l --profile sdk'",(err,c)=>err?reject(err):resolve(c)))
  channel.setEncoding('utf8')
  channel.write('DSH_REMOTE_ID=test\n\n')
  assert.match((await once(channel,'data'))[0],/^DSH-REMOTE-OK/)
  async function call(id,method) {
    channel.write(JSON.stringify({id,method,params:{}})+'\n')
    return JSON.parse((await once(channel,'data'))[0]).result
  }
  assert.equal((await call(1,'initialize')).sugarDotDesktop,1)
  assert.equal((await call(2,'desktop/capabilities')).codex,true)
  const closed = once(client,'close')
  await toggle(false)
  await closed
  assert.equal(manager.paired('one'),true)
})
