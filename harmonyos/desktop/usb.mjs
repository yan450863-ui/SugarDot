// Local USB forwarding only. No privileged service, no network listener on the LAN.
import { execFileSync } from 'node:child_process';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { randomInt } from 'node:crypto';
import { makeServer } from './server.mjs';
import { findSdk } from './sdk.mjs';
const hdc =
  [
    process.env.HDC_PATH,
    process.env.DEVECO_SDK_HOME &&
      join(process.env.DEVECO_SDK_HOME, 'default/openharmony/toolchains/hdc.exe'),
  ].find((p) => p && existsSync(p)) || 'hdc.exe';
const run = (...args) =>
  execFileSync(hdc, args, {
    windowsHide: true,
    timeout: 12000,
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe'],
  }).trim();
const port = 39617,
  slot = 'tcp:' + port;
let device,
  owned = false;
function clean() {
  if (!owned) return;
  owned = false;
  try {
    run('-t', device, 'fport', 'rm', slot, slot);
  } catch {
    console.warn('请在断开后检查 hdc fport ls。');
  }
}
function start() {
  if (!findSdk()) throw Error('未找到 DeepSeek Harness。可设置 SUGARDOT_DSH_DIR 指向其安装目录。');
  const devices = run('list', 'targets')
    .split(/\r?\n/)
    .map((s) => s.trim())
    .filter((s) => s && !s.startsWith('['));
  if (devices.length !== 1 || !/^[-\w.]+$/.test(devices[0]))
    throw Error('请用 USB 数据线连接一台手机，打开开发者模式和 USB 调试，并在手机上允许连接。');
  device = devices[0];
  const cmd = (...args) => run('-t', device, ...args);
  const token = String(randomInt(1e9, 1e10));
  const server = makeServer({ token });
  server.on('error', () => {
    console.error('电脑端口 39617 已占用，请先关闭旧窗口。');
    process.exitCode = 1;
  });
  server.listen(port, '127.0.0.1', () => {
    try {
      const rules = cmd('fport', 'ls');
      if (rules.includes(slot))
        throw Error(
          '此端口已有转发。先运行 hdc fport ls 核实是否为上次的 SugarDot 通道，再按说明移除。'
        );
      const result = cmd('rport', slot, slot);
      if (!/result:\s*OK/i.test(result)) throw Error('手机端口转发失败：' + result.slice(0, 180));
      owned = true;
      console.log(
        `\n  SugarDot 已就绪 · USB 电脑引擎\n\n  1. 手机浏览器打开 http://127.0.0.1:${port}/\n  2. 点击顶部 SugarDot，输入配对码 ${token} 和自己的 DeepSeek API 密钥。\n  3. 轻触“验证配对并保存”，即可发消息。\n\n  仅限本人使用。键入 q 后按回车可关闭并清理通道。\n`
      );
      const stop = () => {
        clean();
        server.closeAllConnections();
        server.close();
        process.exit(0);
      };
      process.on('SIGINT', stop);
      process.on('SIGTERM', stop);
      process.on('SIGHUP', stop);
      process.on('exit', clean);
      process.stdin.setEncoding('utf8');
      process.stdin.on('data', (s) => {
        if (s.trim().toLowerCase() === 'q') stop();
      });
    } catch (e) {
      clean();
      server.close();
      console.error(e.message);
      process.exitCode = 1;
    }
  });
}
try {
  start();
} catch (e) {
  console.error(e.code === 'ENOENT' ? '找不到 hdc.exe，请设置 HDC_PATH。' : e.message);
  process.exitCode = 1;
}
