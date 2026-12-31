// Ephemeral credentials are shared only with the JVM test via its child process pipe.
import { randomBytes, createHash } from 'node:crypto'
import ssh2 from 'ssh2'
import { createAccessRecord } from '../transport.js'
import { relayListener } from '../relay.js'
import { pairingManager } from '../pairing.js'
import { channelRegistry } from '../connections.js'
import { installCodex, sessionPool } from '../codex-host.js'

const url = process.env.SUGAR_RELAY_TEST
if (!url?.startsWith('ws://127.0.0.1:')) throw new Error('Local Worker required')
const record = createAccessRecord().payload
const password = randomBytes(32).toString('hex')
const remoteGrant = randomBytes(32).toString('base64url')
record.devices = [{ username:'phone', hash:createHash('sha256').update(password).digest('hex'), remoteGrant }]
const manager = pairingManager({root:process.cwd(), fixedRoot:true, record})
manager.pool = sessionPool(manager)
const stop = relayListener(manager, record.privateKey, installCodex, new Map(), channelRegistry(), url)
const key = 'ssh-rsa ' + ssh2.utils.parseKey(record.privateKey).getPublicSSH().toString('base64')
setTimeout(() => process.stdout.write([key,password,remoteGrant,''].join('\n')), 600)
process.stdin.resume()
process.stdin.once('end', () => { stop(); process.exit(0) })
setTimeout(() => process.exit(2), 45000).unref()
