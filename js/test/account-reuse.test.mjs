import test from 'node:test'
import assert from 'node:assert/strict'
import { capabilityGuides } from '../packages/prompts/phone.js'
import { readFileSync } from 'node:fs'
const guide = (...names) => capabilityGuides(names.map(name => ({ name, group: 'browser' })), { shell: false })
const src = path => readFileSync(new URL('../../app/src/main/java/io/github/jackwener/dsh/' + path + '.kt',import.meta.url),'utf8')
test('only advertise login where available; verify after handoff', () => {
  assert.doesNotMatch(guide('browser_open').browser, /browser_login/)
  const text = guide('browser_open','browser_login').browser
  for (const part of ['browser_login','browser_read to verify','source=jian_browser','Login is not permission']) assert.ok(text.includes(part))
})
test('repository grant is separate from release and feedback', () => {
  assert.doesNotMatch(guide('github_release').github, /github_account/)
  assert.match(guide('github_account').github, /separate from feedback/)
})
test('private repository development follows tool availability and recovers a pushed branch', () => {
  assert.doesNotMatch(guide('github_account').github, /github_work/)
  const text = guide('github_account', 'github_work').github
  for (const term of ['Manage repository access', 'commit_pr', 'already pushed', 'Never merge',
    'empty=true', 'action init', 'action tag', 'action release', 'Zero assets is valid']) assert.ok(text.includes(term))
  assert.doesNotMatch(guide('github_account').github, /action init|action tag|action release/)
  assert.doesNotMatch(text, /git_status_update/)
  assert.match(guide('linux_exec', 'git_status_update').github, /git_status_update.*unknown/)
  const skills = JSON.parse(readFileSync(new URL('../packages/prompts/data/software-skills.json', import.meta.url)))
  assert.match(skills['git-management'], /github_work init/)
  assert.ok(['git-management', 'github-releases'].every(key => skills[key].includes('git_status_update')))
  assert.match(skills['github-releases'], /404.*action tag.*action release.*No attachment is required/)
})
test('the shared account takes precedence over shell authentication and release uploads', () => {
  const text = guide('github_account','github_release_upload','service_cli','linux_exec','browser_open').github
  assert.match(text, /service_cli/)
  assert.match(text, /github_release_upload once/)
  assert.doesNotMatch(text, /command -v gh|gh release upload TAG/)
  assert.doesNotMatch(guide('github_release','browser_open').github, /service_cli|github_release_upload/)
})
test('source contract: handoff requires stable owner and explicit return', () => {
  const code = src('core/browser/BrowserController')
  for (const part of ['origin() != target','page.web !== web','page.controlEpoch != expected','tab.login?.complete(true)','tab.login?.complete(false)','epoch != dataEpoch']) assert.ok(code.includes(part))
  assert.match(src('core/ecosystem/JianBrowserClient'), /c.existing \|\| space != task.currentChoice/)
})
test('source contract: repository adapter is bounded and does not spawn a shell', () => {
  const code = src('core/feedback/RepositoryAccess')
  assert.doesNotMatch(code, /ProcessBuilder|\.exec\(|readGitHubFeedback|KeychainStore|GH_TOKEN/)
  assert.match(code, /call.unattended/)
  assert.match(code, /changed.value != rev/)
  assert.match(code, /!active\(\)/)
  assert.match(src('core/data/SecretStore'), /repository-grant.enc/)
})
