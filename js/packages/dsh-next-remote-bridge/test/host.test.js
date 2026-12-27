import assert from 'node:assert/strict'
import test from 'node:test'
import { pairingManager } from '../pairing.js'
import { installCodex } from '../codex-host.js'
import { channelRegistry } from '../connections.js'
import { EventEmitter, once } from 'node:events'

test('one package isolates DSH and Codex invitations, even with legacy mixed grants', async () => {
  const root = process.cwd()
  const device = { username:'one', desktopRoot:root, desktopScope:'all', codexRoot:root }
  const setup = fixedRoot => pairingManager({fixedRoot, root, host:'192.168.1.20', port:fixedRoot ? 2223 : 2222,
    user:fixedRoot ? 'sugardot-codex' : 'sugardot', record:{devices:[device]} })
  const dsh = setup(false), codex = setup(true)
  const parse = m => JSON.parse(m.refresh().slice('SugarDot/1 '.length))
  const a = parse(dsh), b = parse(codex)
  assert.equal(dsh.authenticate(a.user,b.token),undefined)
  assert.equal(codex.authenticate(b.user,a.token),undefined)
  assert.ok(dsh.authenticate(a.user,a.token).ticket)
  assert.ok(codex.authenticate(b.user,b.token).ticket)
  assert.equal(dsh.canUseCodex('one'),false)
  assert.equal(codex.canUseDesktopAll('one'),false)
  assert.equal(codex.canUseDesktop('one'),false)
  assert.equal(codex.canUseCodex('one'),true)
  assert.equal(codex.canUseCodex('other'),false)
})

test('Codex only accepts desktop RPC and lists the current project', {skip: !process.env.SUGAR_CODEX_SMOKE, timeout:30000}, async t => {
  const registry = channelRegistry()
  t.after(() => registry.stop())
  const channel = Object.assign(new EventEmitter(), {setEncoding(){}, resume(){}, close(){}, write(line){this.emit('reply',line)}})
  const manager = pairingManager({fixedRoot:true, root:process.env.SUGAR_CODEX_SMOKE, record:{devices:[{username:'one'}]}})
  await installCodex(channel,{DSH_REMOTE_ID:'test'},Buffer.alloc(0),registry,manager,'one',()=>true)
  async function call(method) {
    const response = once(channel,'reply')
    channel.emit('data',JSON.stringify({method,id:1,params:{}})+'\n')
    return JSON.parse((await response)[0])
  }
  assert.ok((await call('desktop/list')).error)
  assert.equal((await call('initialize')).result.sugarDotDesktop,1)
  assert.ok((await call('session/start')).error)
  assert.deepEqual((await call('desktop/capabilities')).result,{codex:true,dsh:false,dshScope:'none',version:2,metrics:1})
  const { result } = await call('desktop/list')
  assert.equal(result.error,undefined)
  assert.ok(result.sessions.every(row=>row.assistant==='codex'))
  t.diagnostic('Existing Codex sessions on first page: '+result.sessions.filter(r=>r.id!=='codex:new').length)
})
