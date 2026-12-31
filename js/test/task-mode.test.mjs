import test from 'node:test'
import assert from 'node:assert/strict'
import { deviceFailure } from '../packages/plugin-device/index.js'
import { apply } from '../packages/plugin-guard/index.js'
import { assessStop } from '../packages/plugin-guard/continuation.js'
import { activeTaskMode, selectedTaskMode, taskModePrompt } from '../packages/plugin-guard/task-mode.js'

const start = { type: 'turn/start', data: { turn: 1 } }
const end = { type: 'turn/end', data: { turn: 1 } }
const message = (text, kind = 'user') => ({ type: 'user/message', data: { source: { kind }, content: [{ type: 'text', text }] } })
const reply = text => ({ type: 'assistant/message', data: { message: { content: [{ type: 'text', text }] } } })
const pending = { type: 'todo/write', data: { todos: [{ content: 'verify', status: 'pending' }] } }

test('modes latch to the first explicit human command and expire on turn/end', () => {
  const session = (events, id = 's1') => ({ id, snapshotEvents: () => events })
  assert.equal(activeTaskMode(session([start, message('/plan\n审查这段逻辑'), message('直接改代码')])), 'plan')
  assert.equal(activeTaskMode(session([start, message('/goal 审查这段逻辑')])), 'goal')
  assert.equal(activeTaskMode(session([start, message('/plan inspect'), end, start, message('implement')])), 'standard')
  assert.equal(activeTaskMode(session([start, message('/plan inspect')], 'auto_1')), 'standard')
  assert.equal(activeTaskMode(session([start, message('/plan inspect'), end, start, message('[DSH] continue')])), 'plan')
  assert.equal(activeTaskMode(session([start, message('/goal inspect'), end, start, message('[DSH] continue')])), 'goal')
  assert.equal(selectedTaskMode([{ ...message('/plan inspect'), surfaceOp: 'replace' }]), 'standard')
  assert.equal(selectedTaskMode([message('/plan inspect', 'android-continue')]), 'standard')
  assert.equal(selectedTaskMode([message('tell me what /goal means')]), 'standard')
  assert.equal(selectedTaskMode([message('/plan')]), 'standard')
  assert.match(taskModePrompt('goal'), /usual approvals|Do not change permissions/)
})

test('plans never execute and legacy records cannot drive goal continuation', () => {
  assert.deepEqual(assessStop([start, message('/plan inspect'), pending, reply('I will continue in the next round.')]),
    { continue: false, reason: 'done', nudges: 0 })
  assert.equal(assessStop([start, message('/goal verify that'), reply('I will continue.')]).reason, 'pending_work')
  assert.equal(assessStop([start, message('/goal verify that'), reply('Should I proceed?')]).reason, 'needs_user')
  assert.equal(assessStop([start, message('/goal verify that'), pending, reply('One item remains.')]).continue, false)
  assert.match(taskModePrompt('goal'), /acceptance criteria/)
  assert.doesNotMatch(taskModePrompt('goal') + taskModePrompt('plan'), /todo|checklist/i)
})

test('planning restriction is enforced at pre-execute and hard backstop, independent of preset', async () => {
  let events = [start, message('/plan improve this')]
  const root = { session: { id: 'root', snapshotEvents: () => events } }
  const sub = { session: { id: 'sub', header: { parentSession: 'root' } } }
  const handlers = new Map(), guards = []
  const services = { agents: { list: () => [root, sub] } }
  const ctx = {
    on: (name, fn) => { handlers.set(name, [...handlers.get(name) ?? [], fn]) }, get: name => services[name], inject() {}, effect() {},
    tools: { guard: fn => guards.push(fn) },
  }
  apply(ctx)
  handlers.get('sdk-extensions/resolve')[0]('android/session/permission')({ sessionId: 'root', preset: 'danger-full-access' })
  const pre = handlers.get('tools/pre-execute')[0]
  const allow = async () => ({ kind: 'allow' })
  for (const name of ['todo_write', 'bash', 'rule_create', 'send_sms', 'screen_tap', 'spawn_agent', 'write', 'mcp__x__custom']) {
    assert.match((await pre({ name, agent: root }, allow)).reason, /Plan mode is read-only/)
    assert.match(guards[0]({ name, agent: sub }), /Plan mode is read-only/)
  }
  assert.equal((await pre({ name: 'read', agent: root }, allow)).kind, 'allow')
  assert.equal((await pre({ name: 'read', agent: root }, async () => ({ kind: 'deny' }))).kind, 'deny')
  events = [start, message('/goal improve this')]
  assert.equal(guards[0]({ name: 'bash', arguments: { command: 'reboot' }, agent: root }).includes('HARDLINE_BLOCKED'), true)
})

import { contractPrompt, taskDispatchRefusal, taskModeRefusal, taskReceipts, taskRegistry } from '../packages/plugin-guard/task-mode.js'
import { setupContinuation } from '../packages/plugin-guard/continuation.js'

const contract = { ticket:'one', mode:'goal', objective:'Build and verify', steps:['构建'], checks:['生成 Debug APK','验签','安装到真机'],
  used:1, limit:6, jobs:[], proofs:[] }
const invoke = (name, args, result, id = 'call', failed = false) => [
  { type:'tool/call', data:{ name, arguments:JSON.stringify(args), callId:id } },
  { type:'tool/result', data:{ message:{toolCallId:id, isError:failed, content:[{type:'text', text:typeof result === 'string' ? result : JSON.stringify(result)}]} } },
]
const build = invoke('linux_exec',{command:'./gradlew assembleDebug'}, {status:'exited', exit_code:0, stdout:'BUILD SUCCESSFUL\n/app/build/debug/app-debug.apk'})
const signed = invoke('linux_exec',{command:'apksigner verify --verbose /app/build/debug/app-debug.apk'}, {status:'exited',exit_code:0,stdout:'Verifies\nVerified using v2 scheme: true'})

test('task contracts are bound to an explicit SDK session, not user or model markup', () => {
  const tasks = taskRegistry()
  assert.throws(() => tasks.set({sessionId:'auto_1',task:contract}))
  assert.throws(() => tasks.set({sessionId:'s',task:{...contract,used:7}}))
  assert.deepEqual(tasks.set({sessionId:'s',task:contract}),{ticket:'one'})
  assert.equal(tasks.get('other'),undefined)
  assert.match(contractPrompt(tasks.get('s')), /Build and verify/)
  tasks.set({sessionId:'s',task:null})
  assert.equal(tasks.get('s'),undefined)
  assert.equal(selectedTaskMode([message('/goal　测试')]),'goal')
})
test('APK build, signing and installation are separate checks, with no proof from generated text', () => {
  assert.deepEqual(taskReceipts([reply('BUILD SUCCESSFUL and verified')],contract).checks,[])
  const result = taskReceipts(build,contract)
  assert.deepEqual(result.checks.filter(c=>!c.reset).map(c=>c.index),[0])
  assert.deepEqual(taskReceipts([...build,...signed],contract).checks.map(c=>c.index),[0,1])
  assert.equal(JSON.stringify(result).includes('/app'),false)
  const error = invoke('linux_exec',{command:'apksigner verify broken.apk'},{status:'exited',exit_code:1,stdout:'DOES NOT VERIFY'})
  assert.equal(taskReceipts(error,{...contract,checks:['验签']}).checks[0].failed,true)
  assert.deepEqual(taskReceipts(invoke('linux_exec',{command:'echo apksigner verify'}, {exit_code:0,stdout:'Verifies'}),contract).checks,[])
})
test('missing SDK and permission denial stop mutations, not inspection', () => {
  for (const [text,issue] of [['android-37.2 not installed','dependency'],['permission denied','permission'],['TIMEOUT','unknown'],['rate_limit','quota']]) {
    const history = [start,...invoke('linux_exec',{command:'./gradlew assembleDebug'},text,'id',true)]
    assert.equal(taskReceipts(history,contract).issue,issue)
    const agent = {session:{snapshotEvents:()=>history}}
    assert.match(taskDispatchRefusal(contract,agent,'write',{}),/paused/)
    assert.equal(taskDispatchRefusal(contract,agent,'read',{}),undefined)
  }
})
test('connection errors allow a corrected step without overriding a denial', () => {
  for (const text of ['connect ECONNREFUSED', 'Connection refused', '连接被拒绝', '解析授权列表失败', 'permission.gradle not found']) {
    const history = [start,...invoke('linux_exec',{command:'check'},text,'id',true)]
    const agent = {session:{snapshotEvents:()=>history}}
    assert.equal(taskReceipts(history,contract).issue,'failed')
    assert.equal(taskDispatchRefusal(contract,agent,'edit',{file_path:'config'}),undefined)
    assert.match(taskDispatchRefusal(contract,agent,'linux_exec',{command:'check'}),/same operation failed/)
    history.at(-1).data.error = {code:'APPROVAL_REJECTED'}
    assert.match(taskDispatchRefusal(contract,agent,'edit',{}),/paused .permission/)
  }
  for (const text of ['EACCES', 'EPERM', '拒绝授权', 'approval denied', '用户拒绝', '[not_authorized] prevented', 'approval was not granted'])
    assert.equal(taskReceipts(invoke('write',{},text,'id',true),contract).issue,'permission')
  for (const error of [{code:'APPROVAL_REJECTED'}, {message:'permission denied'}, {code:'not_authorized'}]) {
    const history = [start,...invoke('write',{},'')]
    history.at(-1).data.error = error
    assert.equal(taskReceipts(history,contract).issue,'permission')
  }
  assert.equal(taskReceipts(invoke('linux_exec',{},'gradle: command not found','id',true),contract).issue,'dependency')
  assert.equal(taskReceipts(invoke('linux_exec',{},{error:{code:'connection_refused'}}),contract).issue,'failed')
})
test('a corrected Linux check supersedes its own failure without forgetting other blockers', async () => {
  const task = {...contract, checks:['测试通过','验签']}
  const args = {command:'npm test',cwd:'project'}
  const failed = invoke('linux_exec',args,'[linux_exit] exit 1','err',true)
  const fix = invoke('edit',{file_path:'main.js'},'saved','fix')
  const pass = cwd => invoke('linux_exec',{...args,cwd},{status:'exited',exit_code:0,stdout:'3 passed'},'pass')
  const events = [start,message('修复并测试'),...failed]
  const injected = [], records = []
  const agent = {session:{id:'s',snapshotEvents:()=>events},inject:m=>injected.push(m)}
  const retry = () => taskDispatchRefusal(task,agent,'linux_exec',args)
  assert.match(retry(),/check failed/)
  events.push(...invoke('read',{},'file','read'))
  assert.match(retry(),/check failed/)
  events.push(...fix)
  assert.equal(retry(),undefined)
  assert.equal(taskReceipts([...events,...pass('other')],task).issue,'failed')
  assert.equal(taskReceipts([...events,...build],task).issue,'failed')
  events.push(...invoke('linux_exec',args,'[linux_exit] exit 1','again',true))
  assert.match(retry(),/check failed/)
  events.push(...invoke('edit',{file_path:'main.js'},'saved again','fix2'))
  assert.equal(retry(),undefined)
  for (const [error,issue] of [['not_authorized','permission'],['command not found','dependency'],['permission denied','permission'],['timeout','unknown'],['rate_limit','quota']]) {
    const blocked = [...events,...invoke('linux_exec',args,error,'block',true),...fix,...pass('project')]
    assert.equal(taskReceipts(blocked,task).issue,issue)
  }
  events.push(...pass('project'),reply('测试通过，继续检查签名。'))
  let handler
  setupContinuation({on:(_,h)=>{handler=h}}, {missionOf:()=>task,appendRecord:(_s,_t,d)=>records.push(d),createMessage:x=>x})
  await handler({agent,turn:1})
  assert.equal(records[0].task.issue,'')
  assert.equal(records[0].task.checks[0].tool,'linux_exec')
  assert.equal(injected.length,1)
})

test('device errors recover only for direct checks after a matching exit zero', () => {
  const receipt = {status:'exited',error:'linux_exit',exit_code:1,stdout:'line 1429'}
  const failure = deviceFailure({error:{code:'linux_exit',message:'Linux 命令退出码为 1。'},content:[{type:'text',text:JSON.stringify(receipt)}]})
  for (const command of ['sugarapp gradle . test','sugarapp apk demo','npm test && echo done']) {
    const args = {command}
    const events = [start,...invoke('linux_exec',args,String(failure),'failed',true),...invoke('write',{},'saved','fix')]
    const retry = taskDispatchRefusal(contract,{session:{snapshotEvents:()=>events}},'linux_exec',args)
    if (command.includes('&&')) assert.match(retry,/same operation failed/)
    else {
      assert.equal(retry,undefined)
      const pass = invoke('linux_exec',args,{status:'exited',exit_code:0,stdout:''},'pass')
      assert.equal(taskReceipts([...events,...pass],contract).issue,'')
    }
  }
})

test('a failed background build needs a correction before retry and a matching success to clear', () => {
  const args = {command:'./gradlew assembleDebug',run_in_background:true}
  const launch = id => invoke('linux_exec',args,{job_id:id,status:'running'},id)
  const finish = (id,exit) => invoke('linux_output',{job_id:id},{job_id:id,status:'exited',exit_code:exit,
    stdout:exit ? 'line 1429' : 'BUILD SUCCESSFUL /app/debug.apk'},id+'-done')
  const events = [start,...launch('a'),...finish('a',1)]
  const retry = () => taskDispatchRefusal(contract,{session:{snapshotEvents:()=>events}},'linux_exec',args)
  assert.match(retry(),/check failed/)
  events.push(...invoke('write',{},'saved'))
  assert.equal(retry(),undefined)
  events.push(...launch('b'))
  assert.match(retry(),/linux_output/)
  const result = taskReceipts([...events,...finish('b',0)],contract)
  assert.equal(result.issue,'')
  assert.equal(result.checks[0].tool,'linux_output')
  assert.doesNotMatch(JSON.stringify(result),/gradlew/)
})

test('only the original in-flight job can be read back and it never counts as a build', () => {
  const launch = invoke('linux_exec',{command:'./gradlew assembleDebug'}, {job_id:'job1',status:'running',stdout:'BUILD SUCCESSFUL'})
  const receipt = taskReceipts(launch,contract)
  const agent = {session:{snapshotEvents:()=>[start,...launch]}}
  assert.match(taskDispatchRefusal(contract,agent,'write',{}),/linux_output/)
  assert.equal(taskDispatchRefusal(contract,agent,'linux_output',{job_id:'job1'}),undefined)
  assert.deepEqual(receipt.jobs,['job1']); assert.deepEqual(receipt.checks,[])
  assert.equal(taskModeRefusal('verify','linux_output',{job_id:'job1'},receipt),undefined)
  assert.match(taskModeRefusal('verify','linux_output',{job_id:'job2'},receipt),/Receipt/)
  assert.match(taskModeRefusal('verify','linux_exec',{},receipt),/Receipt/)
  const finished = invoke('linux_output',{job_id:'job1'}, {job_id:'job1',status:'exited',exit_code:0,stdout:'BUILD SUCCESSFUL\n/app/debug.apk'})
  const done = taskReceipts([...launch,...finished],contract)
  assert.deepEqual(done.jobs,[]); assert.deepEqual(done.checks.filter(c=>!c.reset).map(c=>c.index),[0])
})
test('read proof requires the requested target, subjective content still needs review', () => {
  const checks = ['读取 demo.md','读取 other.md','核对 demo.md 内容正确']
  const receipt = taskReceipts(invoke('read',{file_path:'demo.md'},'other.md'),{...contract,checks})
  assert.deepEqual(receipt.checks.map(c=>c.index),[0])
})
test('only an active goal with fresh evidence receives an in-turn continuation, bounded by attempts', async () => {
  for (const [mode,used,expected] of [['goal',1,1],['goal',6,0],['execute',1,0],['plan',0,0],['verify',1,0]]) {
    const task={...contract,mode,used}
    const injected=[], records=[]
    let handler
    const agent={session:{id:'s',snapshotEvents:()=>[start,message('开始'),...build,reply('构建完成。')]}, inject:m=>injected.push(m)}
    setupContinuation({on:(_,h)=>{handler=h}}, {missionOf:()=>task, appendRecord:(_s,_type,d)=>records.push(d),createMessage:x=>x})
    await handler({agent,turn:1})
    assert.equal(injected.length,expected,mode)
    assert.equal(records[0].task.used,used+expected)
  }
})
test('a cancellation while saving a receipt cannot revive the goal', async () => {
  let handler, task = contract
  const agent={session:{id:'s',snapshotEvents:()=>[start,message('go'),...build,reply('will verify')]}, inject:()=>assert.fail('revived')}
  setupContinuation({on:(_,h)=>{handler=h}}, {missionOf:()=>task, appendRecord:()=>{task=null},createMessage:x=>x})
  await handler({agent,turn:1})
  assert.equal(task,null)
})

test('only the original receipt definition may be loaded during recovery', () => {
  assert.equal(taskModeRefusal('verify','load_tools',{names:['linux_output']},contract),undefined)
  assert.match(taskModeRefusal('verify','load_tools',{names:['linux_output','linux_exec']},contract),/Receipt/)
  assert.equal(selectedTaskMode([message('/goal 怎么用？')]),'standard')
})
test('a JSON document is not a job receipt and an unrelated build cannot prove a version', () => {
  const read = invoke('read',{file_path:'demo.md'},'{"job_id":"wrong","status":"failed","exit_code":2}')
  const report = taskReceipts(read,{...contract,checks:['读取 demo.md']})
  assert.equal(report.issue,'')
  assert.equal(report.checks.length,1)
  assert.deepEqual(taskReceipts(build,{...contract,checks:['打包4.1.6版本 Debug APK']}).checks.filter(c=>!c.reset),[])
})

test('a signature can cover only the latest build at the same path, even across a resume', () => {
  const apk = taskReceipts(build,contract).apk
  assert.match(apk,/^[a-f0-9]{64}$/)
  const other = invoke('linux_exec',{command:'apksigner verify --verbose /other/app-debug.apk'},
    {status:'exited',exit_code:0,stdout:'Verifies'})
  const signature = (events,prior = '') => taskReceipts(events,{...contract,apk:prior}).checks.find(c=>c.index===1)
  assert.equal(signature([...build,...other]).reset,true)
  assert.equal(signature([...signed,...build]).reset,true)
  assert.equal(signature(other,apk).reset,true)
  assert.equal(signature(signed,apk).tool,'linux_exec')
})

test('read back a background build after reopening using only its ID and operation class', () => {
  const started = invoke('linux_exec',{command:'./gradlew assembleDebug -Plocal=private'},
    {job_id:'job1',status:'running'})
  const pending = taskReceipts(started,contract)
  assert.deepEqual(pending.jobKinds,{job1:'debug'})
  assert.equal(JSON.stringify(pending).includes('private'),false)
  const restored = {...contract,mode:'verify',jobs:pending.jobs,jobKinds:pending.jobKinds}
  const result = id => invoke('linux_output',{job_id:id},{job_id:id,status:'exited',exit_code:0,
    stdout:'BUILD SUCCESSFUL\n/app/build/debug/app-debug.apk'})
  const done = taskReceipts(result('job1'),restored)
  assert.deepEqual(done.jobs,[])
  assert.equal(done.checks[0].tool,'linux_output')
  assert.equal(done.apk,taskReceipts(build,contract).apk)
  const unrelated = taskReceipts(result('job2'),restored)
  assert.deepEqual(unrelated.jobs,['job1'])
  assert.deepEqual(unrelated.checks,[])
  assert.deepEqual(taskReceipts(result('job1'),{...restored,jobKinds:{}}).checks,[])
})
test('a different version or unrelated Gradle task cannot verify the build', () => {
  const proof = (command,version) => taskReceipts(invoke('linux_exec',{command},{status:'exited',exit_code:0,
    stdout:'BUILD SUCCESSFUL\nversion '+version+'\n/app/build/debug/app-debug.apk'}),{...contract,checks:['生成4.1.6版本 Debug APK']})
    .checks.filter(c=>c.tool).length
  assert.equal(proof('./gradlew assembleDebug','4.1.60'),0)
  assert.equal(proof('./gradlew help','4.1.6'),0)
  assert.equal(proof('./gradlew assembleDebug','4.1.6'),1)
})

test('a missing progress record stops the next step even if a fresh tool succeeded', async () => {
  let handler
  const agent={session:{id:'s',snapshotEvents:()=>[start,message('go'),...build,reply('will verify')]}, inject:()=>assert.fail('unexpected retry')}
  setupContinuation({on:(_,h)=>{handler=h}}, {missionOf:()=>contract, appendRecord:()=>{throw new Error('disk unavailable')},createMessage:x=>x})
  await handler({agent,turn:1})
})

test('reading a diagnostic report cannot create a shell failure or permission blocker', () => {
  const task = {...contract, checks:['读取 report.md']}
  const report = invoke('read',{file_path:'report.md'},'exit code: 1\npermission denied')
  const result = taskReceipts(report,task)
  assert.equal(result.issue,'')
  assert.equal(result.checks[0].tool,'read')
})

test('a wrapped foreground failure supersedes earlier test proof and supports a corrected retry', () => {
  const task = {...contract, checks:['测试通过']}
  const args = {command:'npm test'}
  const pass = invoke('linux_exec',args,{status:'exited',exit_code:0,stdout:'3 passed'})
  const receipt = {status:'exited',error:'linux_exit',exit_code:1,stdout:'1 failed'}
  const failure = deviceFailure({error:{code:'linux_exit',message:'Linux 命令退出码为 1。'},content:[{type:'text',text:JSON.stringify(receipt)}]})
  const events = [start,...pass,...invoke('linux_exec',args,String(failure),'failed',true)]
  const result = taskReceipts(events,task)
  assert.equal(result.issue,'failed')
  assert.equal(result.checks[0].failed,true)
  const fixed = taskReceipts([...events,...invoke('edit',{},'saved'),...pass],task)
  assert.equal(fixed.issue,'')
  assert.equal(fixed.checks[0].failed,undefined)
})

test('an ordinary test filename is not a tool timeout or a quota response', () => {
  for (const file of ['timeout.test.js','quota.test.js','android-35/src/main.kt']) {
    const error = {status:'exited',exit_code:1,error:'linux_exit',stdout:file+':23 assertion error'}
    assert.equal(taskReceipts(invoke('linux_exec',{command:'npm test'},error),contract).issue,'failed',file)
  }
})
