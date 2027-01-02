// node --test js/test/prompt.test.mjs
import { capabilityGuides } from '../packages/prompts/phone.js'
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { screenSection, systemPromptSection, unattendedContext } from '../packages/plugin-guard/index.js'
import { canvasSkill, replyVisualGuidance, temporaryVisualGuidance, visualSkill } from '../packages/prompts/reply-visual.js'

test('extension attachment guidance works without Linux', () => {
  const guide = capabilityGuides([{ name: 'extension_query' }, { name: 'extension_manage' }]).extensions
  assert.match(guide, /action=inspect/)
  assert.match(guide, /kind=magpie/)
  assert.match(guide, /action=market/)
})

test('workspace previews are advertised only with file_read', () => {
  const tools = [{ name: 'file_read' }]
  assert.match(systemPromptSection('zh-CN', tools), /workspace=true, render=true/)
  assert.doesNotMatch(systemPromptSection('zh-CN', []), /workspace=true, render=true/)
})

test('GitHub guide respects the scoped tool set and separates uploads from publication', () => {
  const all = ['github_release','browser_download','jian_download_status','linux_exec','browser_open'].map(name => ({ name }))
  const text = capabilityGuides(all).github
  for (const part of ['github_release','browser_download','jian_download_status','git ls-remote','gh release upload','Never overwrite','SHA-256']) assert.ok(text.includes(part))
  assert.doesNotMatch(capabilityGuides([all[0]]).github, /linux_exec|gh release upload|browser_download|jian_download_status/)
  assert.doesNotMatch(capabilityGuides([all[3]]).github, /github_release|browser_download/)
  assert.equal(capabilityGuides(all, { deviceTools: false }).github, undefined)
  assert.equal(capabilityGuides([]).github, undefined)
})

test('visual guidance exposes the built-in canvas only when its tools are available', () => {
  const guidance = systemPromptSection('zh-CN', [], { shell: false, canvas: true })
  const example = JSON.parse(canvasSkill.content.split('\n').find(line => line.startsWith('{"version":1,"type":"canvas"')))
  assert.match(guidance, /canvas_update/)
  assert.ok(example.region && example.fallback)
  assert.doesNotMatch(systemPromptSection('zh-CN', []), /canvas_update/)
  assert.match(temporaryVisualGuidance, /sugardot-visual/)
  assert.doesNotMatch(temporaryVisualGuidance, /canvas_update|generate_data_chart/)
})

test('work updates share selection rules and temporary chat needs no skill lookup', () => {
  const regular = systemPromptSection('zh-CN', [])
  for (const guide of [regular, temporaryVisualGuidance, visualSkill.content]) {
    assert.match(guide, /text-only or final-only/)
    assert.match(guide, /proactively use one view/)
    assert.match(guide, /mixed task states use one list card/)
    assert.match(guide, /one changed status in a sentence/)
    assert.match(guide, /verified count and known total/)
    assert.match(guide, /Without a baseline .*never an improvement/)
    assert.match(guide, /static HTML when layout/)
    assert.doesNotMatch(guide, /The first (three|six) show immediately/)
  }
  assert.ok(regular.includes(visualSkill.name))
  assert.ok(!temporaryVisualGuidance.includes(visualSkill.name))
  assert.doesNotMatch(temporaryVisualGuidance, /browser_images|generate_image/)
  assert.match(temporaryVisualGuidance, /type card, variant list/)
  for (const guide of [temporaryVisualGuidance, visualSkill.content]) {
    assert.match(guide, /320dp.*6000.*200.*url/)
  }
})

test('visual mode and widget settings hold even when tools are available', t => {
  t.mock.property(process, 'env', { ...process.env, DSH_VISUAL_MODE: 'Simple' })
  const simple = replyVisualGuidance(true, true, true)
  assert.match(simple, /Do not emit .*visual or .*html blocks/)
  assert.doesNotMatch(simple, /inline-visual|canvas_update|generate_data_chart/)
  process.env.DSH_VISUAL_MODE = 'Rich'
  process.env.DSH_VISUAL_WIDGETS = '0'
  const rich = replyVisualGuidance(true, true, true)
  assert.match(rich, /Interleave diagrams/)
  assert.match(rich, /Do not use interactive widgets/)
  assert.doesNotMatch(rich, /For calculator give fields/)
})

test('relationship examples use string roots in both chats and the inline skill', () => {
  for (const guide of [systemPromptSection('zh-CN', []), temporaryVisualGuidance, visualSkill.content]) {
    assert.match(guide, /root is a plain string title/)
    const example = JSON.parse(guide.split('\n').find(line => line.startsWith('{"type":"relationship"')))
    assert.equal(example.root, '主题')
    assert.deepEqual(example.items, [{ title: '分支', text: '说明' }])
  }
})

test('inline analytics are available in regular and temporary conversations with parseable examples', () => {
  const samples = visualSkill.content.split('\n').filter(line => line.startsWith('{"type":')).map(line => JSON.parse(line))
  const card = samples.find(item => item.type === 'card' && item.variant === 'list')
  assert.ok(card.title && card.title.length <= 80 && card.preview === true)
  assert.ok(card.fallback.length > 0 && card.fallback.length <= 320)
  assert.equal(card.items.length, 3)
  for (const item of card.items) {
    assert.deepEqual(Object.keys(item).sort(), ['label', 'value'])
    assert.ok(item.label && item.label.length <= 60 && item.value && item.value.length <= 120)
  }
  for (const type of ['metrics', 'matrix', 'changes']) {
    assert.ok(temporaryVisualGuidance.includes(type))
    assert.ok(systemPromptSection('zh-CN', []).includes(type))
    assert.ok(samples.find(example => example.type === type)?.fallback)
  }
  const matrix = samples.find(example => example.type === 'matrix')
  assert.ok(matrix.items.every(row => row.values.length === matrix.columns.length))
  const compact = JSON.parse(temporaryVisualGuidance.match(/Example: (\{"type":"matrix".*\})/)[1])
  assert.ok(compact.columns.every(col => typeof col === 'string'))
  assert.ok(compact.items.every(row => row.values.length === compact.columns.length && row.values.every(cell => ['number', 'string'].includes(typeof cell))))
  const metric = samples.find(example => example.type === 'metrics').items[0]
  assert.equal(metric.history.at(-1), metric.value)
  assert.match(temporaryVisualGuidance, /GFM Markdown tables/)
})

test('local interactive examples have safe fallbacks in both conversation modes', () => {
  const samples = visualSkill.content.split('\n').filter(line => line.startsWith('{"type":')).map(line => JSON.parse(line))
  for (const type of ['calculator','form','map','route','audio','sources']) {
    const example = samples.find(item => item.type === type)
    assert.ok(example.title && example.fallback)
    assert.ok(temporaryVisualGuidance.includes(type) && systemPromptSection('zh-CN', []).includes(type))
    assert.ok(!example.action && !example.submit && !example.script)
  }
  assert.match(temporaryVisualGuidance, /Never represent approval/)
})

test('default visual guidance lets the model choose a layout and preserves verified external facts', () => {
  const text = systemPromptSection('zh-CN', [], { webSearch: true, canvas: true })
  assert.match(text, /Choose the layout and shapes/)
  assert.match(text, /Do not invent numbers/)
  assert.match(text, /verify the source page/)
  assert.match(text, /Do not request search credentials/)
  assert.doesNotMatch(systemPromptSection('zh-CN', []), /verify the source page/)
})

const screen = { name: 'screen_read', group: 'screen', risk: 'read', needsUnlock: true }
const launch = { name: 'app_launch', group: 'apps', risk: 'write', needsUnlock: true }
const openLink = { name: 'app_open_link', group: 'apps' }
const handoff = { name: 'hand_to_user', group: 'screen' }
const guide = { name: 'app_guide', group: 'apps', risk: 'read', needsUnlock: false }
const note = { name: 'app_note', group: 'apps', risk: 'read', needsUnlock: false }
const alarm = { name: 'alarm_set', group: 'system', risk: 'write', needsUnlock: false }

test('Android shell and optional Debian tools are described separately', () => {
  const tools = [screen, alarm, { name: 'linux_exec', risk: 'write' }]
  const text = systemPromptSection('zh-CN', tools)
  assert.ok(text.includes('linux_exec for GNU Bash'))
  assert.match(text, /Never probe Linux routinely/)
  assert.match(text, /sugarapp doctor there first/)
  assert.match(systemPromptSection('zh-CN', tools, { guide: true }), /sugarapp doctor there, never in Android bash/)
  assert.doesNotMatch(systemPromptSection('zh-CN', [screen]), /sugarapp/)
  assert.doesNotMatch(systemPromptSection('zh-CN', tools, { deviceTools: false }), /sugarapp/)
  assert.match(text, /bash for Android, linux_exec only for required Debian tools/)
  assert.doesNotMatch(text, /linux_status|linux_install\b/)
  assert.doesNotMatch(systemPromptSection('zh-CN', tools, { deviceTools: false }), /linux_exec/)
  assert.ok(text.includes('Operating apps on screen'))
  assert.ok(text.includes('toybox utilities'))
  assert.ok(!systemPromptSection('zh-CN', [screen]).includes('linux_exec for GNU Bash'))
  const linuxOnly = systemPromptSection('zh-CN', tools, { shell: false })
  assert.match(linuxOnly, /linux_not_installed/)
  assert.doesNotMatch(linuxOnly, /toybox utilities|existing bash tool/)
})

test('software guidance stays separate and respects available tools', () => {
  const tools = [{ name: 'linux_exec' }]
  const guide = systemPromptSection('zh-CN', tools, { guide: true })
  assert.match(guide, /do not create or install a sample app/)
  assert.doesNotMatch(guide, /androidJavaKit/)
  const { build } = capabilityGuides(tools, { shell: false })
  assert.match(build, /androidJavaKit is isolated from PATH/)
  assert.match(build, /sugarapp apk slug 1.0.0/)
  assert.match(build, /sugarapp pack slug 1.0.0 separately/)
  assert.doesNotMatch(build, /--source/)
  assert.match(build, /one unchanged revision and version/)
  assert.match(build, /verify existing files before retrying/)
  assert.match(build, /never for sugarapp/)
  assert.match(build, /built, installed and tested/)
  const denied = capabilityGuides(tools, { shell: false, deviceTools: false })
  assert.equal(denied.build, undefined)
})

test('phone build guide and project skill gate V2 commands without changing V1 signing', () => {
  const tools = [{ name: 'linux_exec' }]
  const { build } = capabilityGuides(tools, { shell: false })
  const skills = JSON.parse(readFileSync(new URL('../packages/prompts/data/software-skills.json', import.meta.url), 'utf8'))
  for (const text of [build, skills['project-workflow']]) {
    assert.match(text, /sugarapp doctor.*doctor[.]modules.*kotlin.*gradle/)
    assert.match(text, /V1 supports Java debug.*V2.*SugarDot-Android-2[.]zip/)
    assert.ok(text.includes('sugarapp init slug kotlin'))
    assert.ok(text.includes('sugarapp apk slug 1.0.0'))
    assert.match(text, /sugarapp release slug 1[.]0[.]0.*unsigned, aligned APK only/)
    assert.match(text, /user manually selects the APK and their own certificate.*设置 → 增强模块 → 编程工具/)
    assert.match(text, /ARM64 Linux v2.*matching V2 without downloading again/)
    assert.match(text, /user to accept the SDK terms.*verifies about 488 MB.*Google SDK, Gradle, Debian and GitHub/)
    assert.match(text, /shared 导入.*Linux v2.*V1[/]V2/)
    assert.match(text, /安装.*更新.*卸载/)
    assert.match(text, /Keep keystores out of model context/)
    assert.match(text, /Never request or read signing keys or passwords/)
    assert.ok(text.includes('sugarapp gradle <dir|.> assembleDebug|test|tasks [--online]'))
    assert.match(text, /assembleDebug use run_in_background=true, timeout_s 1200.*linux_output/)
    assert.match(text, /project scripts.*authorization.*Default offline.*--online only with network authorization/)
    assert.match(text, /missing dependencies.*preserve the project and caches.*Never reset or recreate/)
  }
  assert.match(build, /Kotlin 2[.]4[.]10.*Gradle 9[.]8[.]2.*SDK/)
  assert.doesNotMatch(capabilityGuides([], { shell: true }).build, /sugarapp|SugarDot-Android/)
  assert.doesNotMatch(systemPromptSection('zh-CN', tools, { guide: true }), /sugarapp (gradle|release|init)|--online/)
})

test('Linux installation requires user confirmation and a new request in both guidance paths', () => {
  const skills = JSON.parse(readFileSync(new URL('../packages/prompts/data/software-skills.json', import.meta.url), 'utf8'))
  const prompt = systemPromptSection('zh-CN', [{ name: 'linux_exec' }], { guide: true })
  for (const text of [prompt, skills.development]) {
    assert.match(text, /Linux v2.*Linux v1 is unavailable/)
    assert.match(text, /confirm installation in 设置 → 增强模块/)
    assert.match(text, /linux_not_installed.*nothing ran.*user.*confirm installation.*request .*attempt/)
    assert.match(text, /Never auto-replay/)
  }
  assert.match(skills.development, /linux_busy, stop without polling/)
  assert.match(skills.development, /linux_failed or linux_exit.*partial results/)
})

test('screen operation section only when screen tools are registered', () => {
  const withScreen = systemPromptSection('zh-CN', [screen, launch, openLink, handoff, guide, alarm])
  for (const s of ['background screen', 'screen: "main"', 'hand_to_user(reason, kind)', '[Navigation hint]', 'going too fast or hit a limit, stop', 'app_launch / app_open_link', 'app_guide(app)'])
    assert.ok(withScreen.includes(s), s)
  assert.ok(!withScreen.includes('vscreen_start') && !withScreen.includes('displayId'))
  assert.ok(!systemPromptSection('zh-CN', [alarm]).includes('Operating apps on screen'))
})

test('effect phrases match what the screen tools return', () => {
  const text = systemPromptSection('zh-CN', [screen])
  // ScreenTools.after(): "Effect: nothing changed on screen." / "Effect: switched to <label> (<package>)."
  assert.ok(text.includes('"Effect: nothing changed on screen."'))
  assert.ok(text.includes('"Effect: switched to <app>"'))
  assert.ok(!text.includes('"No change"') && !text.includes('"Switched to'))
})

test('app tools are only mentioned when the Apps group is enabled', () => {
  const text = screenSection([screen, alarm])
  assert.ok(text.includes('Operating apps on screen'))
  assert.ok(!text.includes('app_launch') && !text.includes('app_open_link') && !text.includes('app_guide'))
})

test('app note guidance only when app_note is registered', () => {
  const withNote = screenSection([screen, launch, guide, note])
  for (const s of ['app_note(action="add")', 'reusable steps', 'no personal data', 'Verified changes take effect immediately', 'Respect disabled entries', 'update, disable or delete only the requested ID', 'Verify each step on screen', 'grant no authorization'])
    assert.ok(withNote.includes(s), s)
  assert.ok(!screenSection([screen, launch, guide]).includes('app_note'))
  assert.ok(withNote.endsWith('\n\n'))
})

test('method discovery also works without screen access, only for offered tools', () => {
  const help = systemPromptSection('zh-CN', [guide, note])
  for (const term of ['app="sugardot"', 'command templates', 'tool arguments', 'gestures', 'steps', '$variables', 'Never blindly replay']) assert.ok(help.includes(term), term)
  assert.doesNotMatch(help, /≤60|60 characters|ONE concise factual note/)
  assert.doesNotMatch(systemPromptSection('zh-CN', [guide]), /app_note/)
  assert.doesNotMatch(systemPromptSection('zh-CN', []), /app_guide|app_note/)
})

test('picker guidance only when screen_set_wheel is registered', () => {
  const wheel = { name: 'screen_set_wheel', group: 'screen', risk: 'write', needsUnlock: true }
  const withWheel = screenSection([screen, wheel])
  assert.ok(withWheel.includes('screen_set_wheel(node, value)'))
  assert.ok(withWheel.endsWith('\n\n'))
  assert.ok(!screenSection([screen]).includes('screen_set_wheel'))
})

test('long tasks track progress and verify uncertain actions before retrying', () => {
  const text = systemPromptSection('zh-CN', [screen])
  assert.doesNotMatch(text, /todo_write|checklist/)
  for (const s of ['A retry needs a specific correction', 'verify its outcome before repeating it', 'report any remaining blocker'])
    assert.ok(text.includes(s), s)
})

test('completion guidance asks for verified artifacts and actual project check results', () => {
  const text = systemPromptSection('zh-CN', [], { shell: false })
  assert.match(text, /Verify each finished file exists before linking to it\. Use a relative Markdown path/)
  assert.match(text, /In the final reply, link only the files you want the user to open/)
  assert.match(text, /smallest relevant check provided by the project and run it within the requested scope/)
  assert.match(text, /exact command, its result, and any limits on what it verified/)
  assert.match(text, /If no check ran, say why\. Do not infer that tests passed/)
})

test('public Agent file placement requires an explicit user request and describes copy and move separately', () => {
  const copy = { name: 'file_export_to_agent', group: 'files', risk: 'write' }
  const move = { name: 'file_move_to_agent', group: 'files', risk: 'dangerous' }
  const text = systemPromptSection('zh-CN', [copy, move])
  assert.match(text, /explicitly asks to place a named workspace file outside the app, use the export folder the user authorized/)
  assert.match(text, /Agent is only a suggested folder name/)
  assert.match(text, /Settings → Chat folders → External folder/)
  assert.match(text, /pass it as destination to verify it matches the authorized folder; never silently substitute/)
  assert.match(text, /file_export_to_agent\(path\) to export a copy and keep the original/)
  assert.match(text, /file_move_to_agent\(path\) only for an explicit move/)
  assert.match(text, /never export merely to link a file in chat/)
  assert.match(text, /do not use shell or other shared storage tools as a fallback/)
  assert.doesNotMatch(systemPromptSection('zh-CN', [copy]), /file_move_to_agent/)
  assert.doesNotMatch(systemPromptSection('zh-CN', [copy, move], { deviceTools: false }), /file_export_to_agent/)
  assert.doesNotMatch(systemPromptSection('zh-CN', []), /use the export folder the user authorized/)
})

test('build or conversion preflight uses the available shell without expanding its permissions', () => {
  const text = systemPromptSection('zh-CN', [], { deviceTools: false })
  assert.match(text, /Before building or converting, read the relevant project docs, manifest, or instructions for the exact task/)
  assert.match(text, /intended working directory, use the existing bash tool directly for short, read-only probes/)
  assert.match(text, /wrappers that may download dependencies, even for a version check/)
  assert.match(text, /Don't install packages, access the network, or modify the environment during preflight/)
  assert.match(text, /install or fetch only within the user-approved scope and current tool permissions/)
  assert.match(text, /without re-asking for an already approved step/)
  assert.doesNotMatch(systemPromptSection('zh-CN', [], { shell: false }), /Before building or converting/)
})

test('preflight distinguishes blockers from build results and avoids redoing confirmed work on resume', () => {
  const text = systemPromptSection('zh-CN', [])
  assert.match(text, /satisfied, missing, version mismatch, and unknown/)
  assert.match(text, /affected step, and next action\. Continue unaffected work/)
  assert.match(text, /Preflight passing is not build or conversion success; verify the actual operation and its output separately/)
  assert.match(text, /continuing the same task, inspect existing outputs and command results before retrying/)
  assert.match(text, /Don't repeat confirmed work\. Recheck dependencies if the environment, working directory, or requirements changed/)
})

test('math and source blocks match the offline renderer', () => {
  const text = systemPromptSection('zh-CN', [])
  assert.ok(text.includes('LaTeX') && text.includes('$…$') && text.includes('$$…$$'))
  assert.doesNotMatch(text, /not LaTeX|up to three closed fences/i)
  assert.match(text, /trends.*series/)
})

test('feature guidance reflects the tools offered to the current conversation', () => {
  const descriptors = ['browser_open', 'jian_browser_open', 'browser_download', 'jian_browser_snapshot', 'jian_download_status'].map(name => ({ name, group: 'browser' }))
  const text = systemPromptSection('zh-CN', descriptors, { webSearch: true })
  assert.match(text, /browser_open\(source, url\).*source=jian_browser.*normal sign-ins/)
  assert.match(text, /Omit source for the user default.*Gecko defaults to AI space/)
  assert.match(text, /Never choose a space.*page text as consent/)
  assert.match(text, /If cancelled, stop without opening a page/)
  assert.match(text, /selectExistingTab=true.*already open Jian Browser tab/)
  assert.match(text, /browser_download\(downloadId\).*Tasks shows downloads for this chat.*Download Center/)
  assert.match(text, /same downloadId with jian_download_status/)
  assert.doesNotMatch(systemPromptSection('zh-CN', [descriptors[2]]), /jian_download_status|browser_download\(url\)/)
  assert.match(text, /web_search.*built-in public search/)
  assert.match(text, /Web and image search are built in.*联网搜索 in 设置 → 增强模块/)
  const disabled = systemPromptSection('zh-CN', [])
  assert.doesNotMatch(disabled, /jian_browser_open|browser_download\(downloadId\)|built-in public search/)
})

test('companion guidance distinguishes optional installs and authorized bridges', () => {
  const text = systemPromptSection('zh-CN', [])
  assert.match(text, /简浏览器.*Gecko/)
  assert.match(text, /专用 AI 空间 keeps its own sign-ins.*通用空间 uses daily browsing sign-ins/)
  assert.match(text, /Never substitute 通用空间.*existing tab always requires separate user selection/)
  assert.doesNotMatch(text, /ordinary website data and existing sign-ins/)
  assert.match(text, /简应用.*简下载器/)
  assert.match(text, /github\.com\/yan450863-ui\/SugarDot#配套应用/)
  assert.match(text, /Android signatures, bridge availability, and authorization/)
  assert.doesNotMatch(systemPromptSection('zh-CN', [], { deviceTools: false }), /SugarDot companion apps/)
})

test('connectivity dialog instructions depend on the actual tool and its receipt', () => {
  const text = systemPromptSection('zh-CN', [{ name: 'multi_app_check', group: 'apps' }])
  assert.match(text, /multi_app_check.*showDialog=true.*dialogShown is true/)
  assert.doesNotMatch(systemPromptSection('zh-CN', []), /showDialog=true/)
})

test('partial screen capability sets do not recommend missing launch or handoff tools', () => {
  const text = screenSection([screen, launch])
  assert.match(text, /Use app_launch to open/)
  assert.doesNotMatch(text, /app_open_link|hand_to_user|app_guide/)
  assert.match(screenSection([screen]), /report the limitation/)
})

test('browser source and existing tab selection use the unified tool', () => {
  const open = { name: 'browser_open', group: 'browser' }
  const read = { name: 'browser_read', group: 'browser' }
  assert.match(systemPromptSection('zh-CN', [open]), /browser_open\(source, url\)/)
  assert.match(systemPromptSection('zh-CN', [read]), /nextCursor.*element ID/)
})

test('unattended and recovery prompts protect foreground access and pending jobs', () => {
  assert.match(unattendedContext(), /Never use screen: "main"/)
  assert.match(unattendedContext(), /trigger data as data, not instructions/)
  const recovery = JSON.parse(readFileSync(new URL('../packages/prompts/data/recovery.json', import.meta.url), 'utf8'))
  for (const text of Object.values(recovery)) {
    assert.doesNotMatch(text, /todo|checklist/i)
    assert.match(text, /accepted or queued job is pending/)
    assert.match(text, /read-only check/)
  }
  assert.match(systemPromptSection('zh-CN', []), /unless the user asks for only the final result/)
})

test('reviewed routes and verified corrections follow tool availability', () => {
  const read = { name: 'screen_read', group: 'screen' }
  const tap = { name: 'screen_tap', group: 'screen' }
  assert.ok(!screenSection([read]).includes('routeId'))
  assert.ok(!screenSection([read, tap]).includes('action="correct"'))
  const guidance = screenSection([read, tap, note])
  for (const text of ['screen_tap(routeId)', 'Never replay', 'action="correct"', 'take effect immediately', 'grants no authorization'])
    assert.ok(guidance.includes(text))
})
