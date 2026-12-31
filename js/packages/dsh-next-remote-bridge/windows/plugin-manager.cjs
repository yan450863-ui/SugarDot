// DSH NEXT owns the profile. Only replace the assistant's own local bundle.
const fs = require('node:fs')
const path = require('node:path')
const { spawnSync } = require('node:child_process')
const [exe, profile, action] = process.argv.slice(2)
const source = path.join(__dirname, 'plugin')
const read = dir => JSON.parse(fs.readFileSync(path.join(dir, 'package.json'), 'utf8'))
const { name, version } = read(source)
const target = path.join(process.env.LOCALAPPDATA, 'SugarDot', 'BridgeMarketplace', 'plugins', name)
const installed = path.join(profile, 'node_modules', name)

function state() {
  const config = read(profile)
  const enabled = config.dsh.profile.bundles.includes(name)
  const current = fs.existsSync(path.join(installed, 'package.json')) ? read(installed).version : ''
  const newer = current && current.localeCompare(version, 'en', { numeric: true }) > 0
  const button = !current ? '一键安装' : newer ? '已是更新版本' : !enabled ? '一键启用' : current === version ? '已是最新版' : '一键更新'
  return { current, button, enabled, available: !newer && (!enabled || current !== version) }
}

function install() {
  const before = state()
  if (!before.available) return
  const staged = target + '.new-' + process.pid
  const backup = target + '.backup-' + Date.now()
  const previous = fs.existsSync(target)
  fs.cpSync(source, staged, { recursive: true })
  if (previous) fs.renameSync(target, backup)
  try {
    fs.renameSync(staged, target)
    if (!before.enabled || !before.current || fs.realpathSync(installed) !== target) {
      const cli = path.join(path.dirname(exe), 'resources', 'app.asar', 'lib', 'plugin-cli.js')
      const result = spawnSync(exe, ['--expose-internals', cli, path.basename(profile), 'add', '--offline', '--ignore-scripts', 'link:' + target.replaceAll('\\', '/')], {
        cwd: profile, windowsHide: true, env: { ...process.env, ELECTRON_RUN_AS_NODE: '1', DSH_HOME: path.dirname(path.dirname(profile)), DSH_DESKTOP_NODE_EXECUTABLE: exe }
      })
      if (result.status !== 0) throw Error('DSH NEXT 注册失败，请检查插件管理日志')
    }
    const after = state()
    if (!after.enabled || after.current !== version) throw Error('DSH NEXT 未启用配套插件')
  } catch (error) {
    if (fs.existsSync(target)) fs.renameSync(target, staged)
    if (previous) fs.renameSync(backup, target)
    throw error
  }
}

try {
  if (action === 'install') install()
  console.log(JSON.stringify(state()))
} catch (error) {
  console.log(JSON.stringify({ error: error.code ? '无法读写插件目录，请检查文件占用和权限' : error.message }))
}
