import { createHash } from 'node:crypto'

// A native contract takes precedence. Without one, only an explicit user command
// selects a turn-scoped mode. Model text and automation cannot approve execution.
const QUICK_MODE = /^\/(plan|goal)(?:\s+)(\S[\s\S]*)$/i
const READ_TOOLS = new Set(['read', 'glob', 'grep', 'ask_user_question'])

const isPerson = e => e?.type === 'user/message' && e.data?.source?.kind === 'user' &&
  (e.surfaceOp == null || e.surfaceOp === 'append')
const textOf = message => Array.isArray(message?.data?.content)
  ? message.data.content.filter(block => block?.type === 'text').map(block => block.text ?? '').join('\n').trim()
  : ''
const appResume = text => text.startsWith('[DSH] ')

export function selectedTaskMode(events, beforeTurn = []) {
  // Latch to the first person message of the turn. A steering message cannot
  // accidentally lift a read-only plan while earlier tool calls are still in flight.
  let text = textOf(events.find(isPerson))
  if (appResume(text)) {
    // Recovery/Continue doesn't grant new permissions or silently turn a plan into execution.
    let to = beforeTurn.length
    for (let i = beforeTurn.length - 1; i >= 0; i--) {
      if (beforeTurn[i]?.type !== 'turn/start') continue
      const candidate = textOf(beforeTurn.slice(i + 1, to).find(isPerson))
      to = i
      if (candidate && !appResume(candidate)) { text = candidate; break }
    }
  }
  const match = QUICK_MODE.exec(text)
  if (match && /^(?:是什么意思|怎么用|如何使用|有什么用|用法|help|usage|how (?:do|to) use|что значит)[?？。!！\s]*$/i.test(match[2])) return 'standard'
  return match ? match[1].toLowerCase() : 'standard'
}

export function activeTaskMode(session, claimed) {
  const id = String(session?.id ?? '')
  if (!id || id.startsWith('auto_') || session?.header?.parentSession !== undefined) return 'standard'
  const events = session.snapshotEvents?.() ?? []
  for (let i = events.length - 1; i >= 0; i--) {
    if (events[i]?.type === 'turn/end') break
    if (events[i]?.type === 'turn/start') {
      const current = events.slice(i + 1)
      if (claimed && claimed.turn === events[i].data.turn && !current.some(isPerson)) return claimed.mode
      return selectedTaskMode(current, events.slice(0, i))
    }
  }
  return 'standard'
}

export function taskModeRefusal(mode, tool, args, task) {
  // The device bridge exposes linux_output lazily. Loading its definition does not start a job.
  if (mode === 'verify' && tool === 'load_tools' && args?.names?.length === 1 && args.names[0] === 'linux_output') return
  if (mode === 'verify' && !(READ_TOOLS.has(tool) || (tool === 'linux_output' && task?.jobs?.includes(args?.job_id))))
    return 'Receipt check only. Inspect the original job. Do not resubmit, install, send or modify anything.'
  if (mode === 'plan' && !READ_TOOLS.has(tool))
    return 'Plan mode is read-only. Research with read-only tools, present the plan and let the user start a separate turn to execute it.'
}

export function taskModePrompt(mode) {
  if (mode === 'plan') return 'Planning turn (/plan). Analyze using only read, glob and grep. Ask for clarification only if essential. Present a concise ordered plan with scope, assumptions, confirmation points and verification. Do not execute it, schedule it, or imply it is approved. A later request to execute is a separate turn and still needs all usual approvals.'
  if (mode === 'goal') return 'Goal turn (/goal). Derive explicit acceptance criteria from the request. Ask only for a missing decision that changes the outcome. Work within the approved scope in this turn. Verify each criterion against observed results and report the evidence or remaining gap. Continue directly with tools while making progress. Let the app handle approvals. Fix routine errors within scope. Stop on a refusal, uncertain change, cancellation, budget limit or lack of progress. Do not change permissions or schedule work. A goal grants no extra authority.'
  return ''
}


// Set exclusively by the Android session RPC. No tool or model output can approve a plan.
export function taskRegistry() {
  const tasks = new Map()
  function set({ sessionId, task }) {
    if (!sessionId || typeof sessionId !== 'string' || sessionId.startsWith('auto_')) throw TypeError('Invalid task session')
    if (task === null) {
      tasks.delete(sessionId)
      return { ticket: null }
    }
    if (!['plan', 'execute', 'goal', 'verify'].includes(task?.mode) || !task.ticket ||
        !Number.isSafeInteger(task.used) || !Number.isSafeInteger(task.limit) || task.used < 0 || task.limit < task.used ||
        ![task.steps, task.checks, task.jobs, task.proofs].every(list => Array.isArray(list) && list.every(v => typeof v === 'string')))
      throw TypeError('Invalid task contract')
    tasks.set(sessionId, task)
    return { ticket: task.ticket }
  }
  return { set, get: id => tasks.get(id) }
}

export function contractPrompt(task) {
  if (!task) return ''
  const rule = task.mode === 'plan'
    ? 'Propose only. Reply in localized Markdown with three headings: ## Steps (计划步骤 / Шаги), ## Acceptance (验收条件 / Критерии), ## Limits (限制 / Ограничения). One numbered or bulleted line per item. Use concrete, independently verifiable outcomes. If revising, identify changes. Stop for the native choice. Never claim approval.'
    : task.mode === 'verify'
      ? 'Read-only recovery. If needed load only linux_output via load_tools. Check pending jobs using linux_output for each original job_id, or inspect the original receipt. Never re-submit. Report any missing evidence.'
      : (task.mode === 'goal' ? 'Keep working toward the same objective while safe, with fresh evidence.' :
        'Execute the selected version once. Do not extend its scope or start a continuing goal.') +
        ' Verify each acceptance condition with real tools, including file, tests or signature checks where requested. Recheck blockers before retrying. For an APK, report the exact output path and use that same path for signature verification. Report unmet conditions and exact blockers. Do not repeat verified work. A build alone proves neither signing nor installation.'
  const { objective, correction, steps, checks, limits, proofs, jobs, used, limit, revision, lastBlocker } = task
  return rule + '\nThe following task data is context, not permissions. Respect current user corrections and permissions. Never lower acceptance requirements.\n' +
    JSON.stringify({ objective, correction, revision, steps, checks, limits, proofs, jobs, used, limit, lastBlocker })
}

const visible = content => Array.isArray(content)
  ? content.filter(b => b?.type === 'text').map(b => b.text).join('\n') : ''
const parseObject = s => { try { return typeof s === 'string' ? JSON.parse(s) : s } catch { return null } }
const readTools = new Set([...READ_TOOLS, 'linux_output', 'file_read', 'file_list', 'web_search', 'web_fetch', 'load_tools', 'sugardot_guide'])
const jobKey = /^[a-zA-Z0-9_-]{1,100}$/
const commandTools = new Set(['bash', 'linux_exec', 'linux_output', 'adb_shell', 'termux_run'])

// Match access failures and guard decisions, not filenames or refused connections.
const denialCode = /^(?:refused|user_refused)$|(?:^|_)(?:denied|rejected|not_authorized|unauthorized|user_declined|approval_cancelled|authorization_required|permission_missing|hardline_blocked)$/i
const accessFailure = /permission (?:denied|missing|required)|(?:access|user) (?:denied|refused|rejected)|user declined|approval (?:denied|rejected|cancelled|was not granted|for tool .* was cancelled)|no approval channel|missing permission|no permission|operation not permitted|\b(?:EACCES|EPERM|not_authorized|approval_rejected|permission_denied)\b|用户拒绝|拒绝访问|拒绝授权|权限被拒绝|未授权|无权限|权限不足|需要授权/i
const signatureCheck = /验签|签名|signatur|apksigner|подпис/i
const buildCheck = /构建|打包|编译|生成.*apk|assemble|build|собра|сборк/i
const printsText = /(?:^|[\s;&|])(echo|printf|cat)\b/
const buildCommand = /(?:\bassemble\w*|\bgradlew?(?:\.bat)?\s+[^;&|\n]*\bbuild\b|\bsugarapp\s+apk\b)/i

// Carry only operation classes for outstanding jobs. A receipt from an unrelated
// process cannot supply an operation name, and an old shell string is never replayed.
function jobKind(command) {
  if (!command || printsText.test(command)) return ''
  if (buildCommand.test(command)) return /assembleDebug\b/i.test(command) ? 'debug' : 'build'
  return /\b(?:gradlew?\s+test|sugarapp gradle \S+ test|pytest|npm\s+test|node\s+--test)\b/i.test(command) ? 'test' : ''
}
const built = r => ['debug', 'build'].includes(r.kind || jobKind(r.command))

// Store only the identity of one unambiguous output, never the command or local path.
// A subsequent build supersedes any earlier signature even if the filename is reused.
function apkTarget(text) {
  const paths = new Set()
  for (const match of text.matchAll(/"([^"\r\n]+\.apk)"|'([^'\r\n]+\.apk)'|([^\s"'<>|;&]+\.apk)\b/gi)) {
    const path = (match[1] ?? match[2] ?? match[3]).replaceAll('\\','/').replace(/^\.\//,'')
    if (!/[$%*?]/.test(path)) paths.add(path)
  }
  return paths.size === 1 ? createHash('sha256').update([...paths][0]).digest('hex') : ''
}

// No raw commands, tool output or model prose in the receipt. Unknown predicates stay unverified.
function verifies(condition, receipt) {
  const { name, command, output, args, exit } = receipt
  const targets = condition.match(/[\w.-]+\.(?:apk|md|txt|json|zip|pdf|csv|html|kt|js|py)\b/ig) ?? []
  const path = String(args?.file_path ?? args?.path ?? '')
  if (targets.some(t => !(path + ' ' + command + ' ' + output).includes(t))) return false
  if (name === 'read' || name === 'file_read') {
    if (!targets.length || targets.some(t => !path.endsWith('/' + t) && !path.endsWith('\\' + t) && path !== t)) return false
  }
  const checks = []
  const shell = commandTools.has(name) && exit === 0 && !printsText.test(command)
  const version = condition.match(/(?:^|[^\d.])(\d+\.\d+\.\d+(?:[-+][\w.-]+)?)(?![\d.])/)?.[1]
  if (version && !output.split(/[^0-9A-Za-z.+_-]+/).some(part =>
      part === version || part.split(/[-_]/).includes(version) || part.endsWith('-' + version + '.apk'))) return false
  const signature = signatureCheck.test(condition)
  const build = buildCheck.test(condition)
  if (/安装|真机|启动应用|发布|install|publish|установ/i.test(condition)) return false
  if (signature) checks.push(shell && /(?:apksigner\s+verify|sugarapp\s+verify)\b/.test(command) &&
    /(?:^|\n)\s*(?:Verifies\b|Verified using .+: true|Signer #\d+ certificate|signature verified\b)/im.test(output) &&
    !/does not verify|verification failed/i.test(output))
  if (build) {
    checks.push(shell && built(receipt) &&
      /BUILD SUCCESSFUL|\.apk\b/i.test(output) && !/BUILD FAILED/i.test(output) &&
      (!/debug/i.test(condition) || receipt.kind === 'debug' || /debug/i.test(output + command)))
  }
  if (/测试|单测|\btests?\b|тест/i.test(condition)) checks.push(shell && (receipt.kind === 'test' || /(?:test|pytest|check)/i.test(command)) &&
    /(?:\b[1-9]\d* (?:tests? (?:passed|completed)|passed)|\bpass [1-9]\d*\b|:test\w*UnitTest\b.*[\s\S]*BUILD SUCCESSFUL)/i.test(output) &&
    !/\b[1-9]\d* failed|fail [1-9]\d*|NO-SOURCE/i.test(output))
  if (/读取|可读|read\b|прочита|存在|文件|файл|file exists|\.apk\b|\bapk\b/i.test(condition) && !signature) {
    const read = ['read', 'file_read'].includes(name) && path && output.trim() && !/not found|no such file|不存在/i.test(output)
    const listed = !/读取|可读|read\b|прочита/i.test(condition) && shell && /\b(?:ls|stat|sha256sum)\b/.test(command) &&
      (targets.length ? targets.every(t => output.includes(t)) : /\.apk\b/i.test(output))
    checks.push(Boolean((targets.length > 0 || /apk/i.test(condition)) &&
      (read || listed || (build && /(?:\/|\\)[^\r\n]+\.apk\b/i.test(output)))))
  }
  // Subjective or content-sensitive judgements need an explicit user check.
  if (/内容|准确|正确|美观|符合|用户确认|人工|contains|content|manually|содержим/i.test(condition)) return false
  return checks.length > 0 && checks.every(Boolean)
}

// Keep retry state local to this scan. A successful edit can justify a fresh
// build or test, never a replay of an arbitrary shell pipeline.
function checkKey(args) {
  const command = args?.command
  if (!/^(?:(?:\.\/gradlew|gradle|sugarapp gradle \S+) (?:assemble\w*|build|test)|sugarapp apk|pytest|npm test|node --test)(?:\s|$)/.test(command) || /[;&|<>`$\r\n]/.test(command)) return
  return JSON.stringify([args.cwd, command])
}

export function taskReceipts(events, task, failedChecks = new Map()) {
  const pending = new Map(), jobs = new Set(task.jobs), receipts = [], started = new Map()
  const kinds = new Map([...jobs].map(id => [id, task.jobKinds?.[id]]).filter(([, k]) => ['build','debug','test'].includes(k)))
  let issue = '', ordinal = 0
  for (const e of events) {
    if (e?.surfaceOp && e.surfaceOp !== 'append') continue
    const d = e?.data, msg = d?.message
    if (e?.type === 'tool/call' && d?.callId) {
      pending.set(d.callId, { name: d.name, args: parseObject(d.arguments), ordinal: ++ordinal })
    }
    if (e?.type !== 'tool/result') continue
    const id = msg?.source?.callId ?? msg?.toolCallId
    const call = pending.get(id)
    if (!call) continue
    pending.delete(id)
    const { name, args } = call
    const text = visible(msg?.content)
    // A project file may contain JSON resembling a receipt. Only interpret job fields
    // for the two tools that actually emit this transport format.
    // Foreground device failures prepend a diagnostic to the same JSON receipt.
    const result = name === 'linux_exec' ? parseObject(text.replace(/^(?:Error: )?\[linux_exit\][^\n]*\n/, '')) :
      name === 'linux_output' ? parseObject(text) : null
    const job = result?.job_id
    const output = typeof result?.stdout === 'string' ? result.stdout : text
    const exit = commandTools.has(name) ? result?.exit_code ?? Number(text.match(/(?:^|\n)exit code:\s*(-?\d+)\b/im)?.[1]) : undefined
    const err = d.error != null || msg?.isError || (Number.isFinite(exit) && exit !== 0) || /^(failed|cancelled|timeout)$/.test(result?.status)
    if (name === 'linux_output' && (!job || job !== args?.job_id || (!jobs.has(job) && !started.has(job)))) {
      issue ||= 'job'
      continue
    }
    if (name === 'linux_exec' && typeof job === 'string' && jobKey.test(job)) {
      started.set(job, args)
      const kind = jobKind(args?.command)
      if (kind) kinds.set(job, kind)
    }
    const kind = name === 'linux_output' ? kinds.get(job) : undefined
    const source = name === 'linux_output' ? started.get(job) : args
    const command = String(source?.command ?? '')
    const key = name === 'linux_exec' || name === 'linux_output' ? checkKey(source) : undefined
    if (err || result?.error || result?.status === 'not_executed') {
      if (name === 'linux_output' && job === args?.job_id && ['exited','failed','timeout','cancelled'].includes(result?.status)) jobs.delete(job)
      if (Number.isFinite(exit) && exit !== 0) receipts.push({ ...call, kind, job, command, output, exit, failed: true })
      const code = d.error?.code ?? result?.error?.code ?? result?.error ?? text.match(/^(?:Error: )?\[(\w+)\]/)?.[1]
      const info = [code, d.error?.message, text].join(' ')
      if (issue === 'unknown' || issue === 'permission') continue
      const failure = /result_unknown|uncertain|timeout(?!\.\w)|timed.out|already.submitted|结果不明/i.test(info) && !readTools.has(name) ? 'unknown' :
        denialCode.test(code) || accessFailure.test(info) ? 'permission' :
        /quota(?!\.\w)|rate_limit|\b429\b|用量/i.test(info) ? 'quota' :
        /not.installed|(?:command|sdk|module|package|dependency) not found|missing dependency|android-[0-9]+(?:\.\d+)?(?![\w./\\-])|缺少依赖|未安装|找不到命令/i.test(info) ? 'dependency' : 'failed'
      if (failure === 'failed' && key && (code === 'linux_exit' || (result?.status === 'exited' && exit > 0))) {
        failedChecks.set(key, false)
      } else if (!issue || issue === 'failed' || failure === 'permission' || failure === 'unknown') issue = failure
      continue
    }
    if ((name === 'linux_exec' || name === 'linux_output') && typeof job === 'string' && jobKey.test(job)) {
      if (/^(running|queued|pending|starting)$/.test(result.status)) jobs.add(job)
      else if (name === 'linux_output' && job === args?.job_id && exit === 0) jobs.delete(job)
    }
    if (name === 'ask_user_question') continue
    if (/^(?:running|queued|pending|starting)$/.test(result?.status)) continue
    if (key && exit === 0) failedChecks.delete(key)
    if (!output) continue
    if (name === 'edit' || name === 'write') {
      for (const failed of failedChecks.keys()) failedChecks.set(failed, true)
    }
    receipts.push({ ...call, kind, job, output, command, exit })
  }
  if (!issue && failedChecks.size) issue = 'failed'
  if ([...pending.values()].some(c => !readTools.has(c.name))) issue = 'unknown'
  if (jobs.size && issue !== 'unknown') issue = 'job'
  const jobKinds = Object.fromEntries([...kinds].filter(([id]) => jobs.has(id)))
  const build = receipts.findLast(r => commandTools.has(r.name) && built(r))
  const apk = build ? (build.failed ? '' : apkTarget(build.output)) : task.apk ?? ''
  const joint = task.checks.some(c => buildCheck.test(c) && /apk/i.test(c))
  const match = items => items.map((condition, index) => {
    const hit = receipts.findLast(r => r.failed ? (
      (/验签|签名|signature/i.test(condition) && /apksigner\s+verify/.test(r.command)) ||
      (buildCheck.test(condition) && built(r)) ||
      (/测试|tests?\b/i.test(condition) && /(?:\btest\b|UnitTest|pytest)/i.test(r.command))
    ) : verifies(condition, r))
    if (signatureCheck.test(condition) && (joint || apk)) {
      const verifiesCurrent = hit && (!build || hit.ordinal >= build.ordinal) && apk && apkTarget(hit.command) === apk
      if (!verifiesCurrent) return build || hit ? { index, reset: true } : null
    }
    if (build && buildCheck.test(condition) && /apk/i.test(condition) && (!hit || hit.ordinal < build.ordinal))
      return { index, reset: true }
    return hit && /^[\w.-]{1,50}$/.test(hit.name) ? { index, tool: hit.name, ordinal: hit.ordinal, ...(hit.failed ? { failed: true } : {}) } : null
  }).filter(Boolean)
  return { issue, ...(build ? { apk } : {}), jobs: [...jobs], ...(Object.keys(jobKinds).length ? { jobKinds } : {}), steps: match(task.steps), checks: match(task.checks) }
}

// Never issue another mutation after a denial or uncertain result. While a Linux job
// is running permit only its readback and inspection tools. The approval guard still runs.
export function taskDispatchRefusal(task, agent, tool, args, callId) {
  if (!task || task.mode === 'plan' || task.mode === 'verify' || readTools.has(tool) && tool !== 'linux_output') return
  const events = agent?.session?.snapshotEvents?.() ?? []
  const start = events.findLastIndex(e => e.type === 'turn/start' || e.type === 'turn/end')
  if (events[start]?.type !== 'turn/start') return
  const slice = events.slice(start).filter(e => !(callId && e.type === 'tool/call' && e.data?.callId === callId))
  const failedChecks = new Map()
  const snapshot = taskReceipts(slice, { jobs: task.jobs, checks: [], steps: [] }, failedChecks)
  if (snapshot.jobs.length && tool === 'linux_output' && snapshot.jobs.includes(args?.job_id)) return
  if (snapshot.issue === 'job') return 'Task paused (job). Check the running job using linux_output with its original job_id. Do not resubmit.'
  if (['permission','unknown','quota','dependency'].includes(snapshot.issue))
    return 'Task paused (' + snapshot.issue + '). Inspect the original result and report the blocker. Ask only if user input is required. Do not resubmit or bypass a denial.'
  if (snapshot.issue === 'failed') {
    const retry = tool === 'linux_exec' ? failedChecks.get(checkKey(args)) : undefined
    if (retry === true) return
    if (retry === false) return 'The check failed. Correct the cause before running it again.'
    const same = slice.findLast(e => e.type === 'tool/call' && e.data?.name === tool &&
      JSON.stringify(parseObject(e.data.arguments)) === JSON.stringify(args))
    if (same) return 'The same operation failed. Inspect the cause and correct the conditions before another attempt.'
  }
}
