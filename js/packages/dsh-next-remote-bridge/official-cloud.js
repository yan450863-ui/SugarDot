import { executable } from './codex.js'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import path from 'node:path'
import { pathToFileURL } from 'node:url'

export async function inspectCloud(resolve = executable, run = promisify(execFile)) {
  const binary = await resolve()
  if (!path.isAbsolute(binary) || path.basename(binary).toLowerCase() !== 'codex.exe') throw Error('unavailable')
  const probe = async (...args) => {
    try {
      const {stdout, stderr} = await run(binary, args, {cwd:process.env.USERPROFILE, windowsHide:true, timeout:6000, maxBuffer:128*1024})
      return stdout + '\n' + stderr
    } catch { return '' }
  }
  const [version, agents, resume, login] = await Promise.all([
    probe('--version'), probe('agents','--cloud','--help'), probe('exec','resume','--cloud','--help'), probe('login','status')
  ])
  return {binary, version:version.match(/codex-cli ([\w.+-]+)/)?.[1] ?? '',
    browse:/--cloud\b/.test(agents), follow:/--cloud\b/.test(resume) && /--json\b/.test(resume),
    signedIn:/Logged in using ChatGPT\b/i.test(login)}
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  inspectCloud().then(result => console.log(JSON.stringify(result)), () => { process.exitCode=1 })
}
