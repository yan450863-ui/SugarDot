// Ephemeral integration fixture. The invitation goes only to the child pipe read by LanTransferTest.
import ssh2 from 'ssh2'
import { randomBytes } from 'node:crypto'
import {realpath} from 'node:fs/promises'
import {createAccessRecord,connectClient,privateAddresses,isPrivateIpv4} from '../transport.js'
import {installCodex} from '../codex-host.js'
import {channelRegistry} from '../connections.js'
import {pairingManager} from '../pairing.js'
import {lanJobs} from '../lan-jobs.js'
const host=privateAddresses()[0]
if(!host || !process.env.SUGARDOT_LAN_FIXTURE) throw Error('Private test network required')
const root=await realpath(process.env.SUGARDOT_LAN_FIXTURE)
const clients=new Map(),registry=channelRegistry()
const record=createAccessRecord().payload
const key='ssh-rsa '+ssh2.utils.parseKey(record.privateKey).getPublicSSH().toString('base64')
const server=new ssh2.Server({hostKeys:[record.privateKey]},(client,info)=>{
  if(!isPrivateIpv4(info.ip))return client.end()
  clients.set(client,undefined)
  connectClient(client,installCodex,manager,clients,registry)
  client.once('close',()=>clients.delete(client))
})
await new Promise((ready,fail)=>{server.once('error',fail); server.listen(0,host,ready)})
const tools=process.env.SUGARDOT_TEST_RECIPES==='1'
const manager=pairingManager({record,host,port:server.address().port,user:tools?'sugardot-work':'sugardot-files',key,root,
  save:async()=>{},fixedRoot:true,disconnect:username=>{void registry.disconnect(username)}})
if(tools)manager.jobs=await lanJobs(root,manager.paired)
const invite = () => process.stdout.write(manager.refresh(undefined,randomBytes(16).toString('hex'),false)+'\n')
invite()
process.stdin.once('data',invite)
process.stdin.resume()
process.stdin.once('end',()=>process.exit(0))
setTimeout(()=>process.exit(2),60000).unref()
