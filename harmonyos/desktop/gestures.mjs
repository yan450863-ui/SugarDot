// Desktop-only, locally approved UI-test gestures. No web endpoint or model-controlled shell.
import { execFile } from 'node:child_process';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { promisify } from 'node:util';
import { createInterface } from 'node:readline/promises';
import { setTimeout as wait } from 'node:timers/promises';

export function target(text) {
  const connected = text
    .split(/\r?\n/)
    .map((s) => s.trim().split(/\s+/))
    .filter((row) => row[2] === 'Connected');
  if (
    connected.length !== 1 ||
    connected[0][1] !== 'USB' ||
    !/^[A-Za-z0-9][\w.-]{2,99}$/.test(connected[0][0])
  )
    throw Error('未找到唯一已授权的 USB 手机。请检查 HDC；不接受网络调试或多设备。');
  return connected[0][0];
}

// Parse only the documented WindowManagerService format; stop on unknown or ambiguous output.
export function focus(dump) {
  const active = [...dump.matchAll(/^\s*Focus window:\s*(\d+)\s*$/gim)];
  const header = dump
    .split(/\r?\n/)
    .find((s) => /^\s*WindowName\s+DisplayId\s+Pid\s+WinId\s+Type\s+Mode\s+/i.test(s));
  if (!header || active.length !== 1) throw Error('无法核实当前焦点窗口，不执行。');
  const names = header.trim().toLowerCase().split(/\s+/);
  const rows = [];
  for (const line of dump.split(/\r?\n/)) {
    const match = line.match(
      /^\s*(\S+(?:\s+[-\w.]+)+)\s+\[\s*(-?\d+)\s+(-?\d+)\s+(\d+)\s+(\d+)\s*\]/u
    );
    if (!match) continue;
    const [name, display, pid, id, type, mode, ...others] = match[1].split(/\s+/);
    if (display !== '0') continue;
    const z = Number(others[names.indexOf('zord') - 6]);
    if (!Number.isInteger(z)) throw Error('无法核对窗口层级。');
    const [x, y, w, h] = match.slice(2).map(Number);
    rows.push({ name, pid, id, type, mode, z, x, y, w, h });
  }
  const candidates = rows.filter((r) => r.id === active[0][1]);
  const f = candidates[0];
  if (
    candidates.length !== 1 ||
    f.type !== '1' ||
    f.mode !== '1' ||
    f.z < 0 ||
    !/^[1-9]\d*$/.test(f.pid) ||
    !/^[\p{L}\d_.-]{1,128}$/u.test(f.name) ||
    /^(SystemUi|ScreenLock|EntryView|RecentView|imeWindow)|permission|launcher|password|wallet|bank|payment/i.test(
      f.name
    ) ||
    f.x < 0 ||
    f.y < 0 ||
    f.w < 300 ||
    f.h < 300 ||
    f.w + f.x > 8192 ||
    f.h + f.y > 8192
  )
    throw Error('需要主屏上已聚焦的普通全屏应用。锁屏、系统窗口或不明格式不操作。');
  if (
    rows.some(
      (r) =>
        r.z > f.z &&
        r.w > 0 &&
        r.h > 0 &&
        !/^SystemUi_(NavigationBar|StatusBar)$/i.test(r.name) &&
        r.x < f.x + f.w &&
        r.y < f.y + f.h &&
        r.x + r.w > f.x &&
        r.y + r.h > f.y
    )
  )
    throw Error('目标窗口上方有其他界面，请先核对并收起悬浮窗。');
  return f;
}
const directions = {
  上: [50, 72, 50, 28],
  下: [50, 28, 50, 72],
  左: [74, 50, 26, 50],
  右: [26, 50, 74, 50],
};
export function plan(sentence, frame) {
  const text = sentence
    .trim()
    .replace(/\s+/g, ' ')
    .replace(/^下一个视频$/, '上滑')
    .replace(/^上一个视频$/, '下滑');
  const swipe = text.match(/^向?([上下左右])滑(?:动)?(?: ?([1-3])次)?$/);
  const tap = text.match(/^点(?:击)? (\d{1,2})%? (\d{1,2})%?$/);
  if (!tap && !swipe) throw Error('仅支持：上滑、向下滑动2次、左滑、右滑、点击 50 60（百分比）。');
  const values = swipe ? directions[swipe[1]] : tap.slice(1).map(Number);
  if (values.some((v) => v < 5 || v > 95)) throw Error('点击位置须在窗口宽高的 5% 至 95% 之间。');
  const coords = values.map((v, i) =>
    String(Math.round(i % 2 ? frame.y + (v * frame.h) / 100 : frame.x + (v * frame.w) / 100))
  );
  const args = swipe ? ['swipe', ...coords, '1800'] : ['click', ...coords];
  return { args, times: Number(swipe?.[2] || 1) };
}
export async function perform(sentence, run, approve, signal, delay = wait) {
  const device = target(await run(['list', 'targets', '-v']));
  const call = (...args) => run(['-t', device, 'shell', ...args]);
  const inspect = async () =>
    focus(await call('hidumper', '-s', 'WindowManagerService', '-a', "'-a'"));
  const frame = await inspect();
  const { args, times } = plan(sentence, frame);
  const before = JSON.stringify(frame);
  const summary = `${frame.name} · 窗口 ${frame.id} · ${frame.w}×${frame.h}\n${args.join(' ')}，共 ${times} 次`;
  if ((await approve(summary)) !== true) return 0;
  const start = Date.now();
  for (let i = 0; i < times; i++) {
    if (i) await delay(1200, undefined, { signal });
    signal.throwIfAborted();
    if (
      target(await run(['list', 'targets', '-v'])) !== device ||
      JSON.stringify(await inspect()) !== before ||
      Date.now() - start > 16000
    )
      throw Error('设备、焦点、窗口位置发生变化或请求超时，已停止剩余操作。');
    signal.throwIfAborted();
    const reply = (await call('uitest', 'uiInput', ...args)).trim();
    if (
      reply &&
      !/^(?:success(?:ful(?:ly)?)?|ok|(?:uiinput|uitest|input|click|swipe)(?:\s+\w+){0,3}\s+success(?:ful(?:ly)?)?)[!.]?$/i.test(
        reply
      )
    )
      throw Error('手机已收到命令，但无法确认返回状态。停止后续手势，请核对页面。');
  }
  return times;
}
async function main() {
  const hdc =
    [
      process.env.HDC_PATH,
      process.env.DEVECO_SDK_HOME &&
        join(process.env.DEVECO_SDK_HOME, 'default/openharmony/toolchains/hdc.exe'),
    ].find((p) => p && existsSync(p)) || 'hdc.exe';
  const abort = new AbortController();
  const { signal } = abort;
  const run = async (args) => {
    const { stdout, stderr } = await promisify(execFile)(hdc, args, {
      signal,
      timeout: 6500,
      maxBuffer: 2097152,
      windowsHide: true,
      encoding: 'utf8',
    });
    if (stderr.trim()) throw Error('HDC 有错误输出，停止操作。');
    return stdout;
  };
  target(await run(['list', 'targets', '-v']));
  if (!process.stdin.isTTY || !process.stdout.isTTY)
    throw Error('只支持本地交互式终端，不能从脚本或远端接收任务。');
  const rl = createInterface({ input: process.stdin, output: process.stdout });
  rl.on('SIGINT', () => {
    abort.abort();
    rl.close();
  });
  console.log(
    '小点 · USB 手势测试（电脑执行，非手机独立功能）\n只在自己的设备上使用。先进入目标应用，收起其他窗口。点按可能触发实际操作。\n请避开付款、账号、授权、考试和对战页面。Ctrl+C 停止后续动作；已执行的动作不会撤销。\n示例：上滑、下一个视频、左滑2次、点击 50 60（从窗口左上起，横纵百分比）。q 退出。'
  );
  try {
    while (!signal.aborted) {
      const cmd = (await rl.question('\n手势 > ', { signal })).trim();
      if (cmd === 'q') return;
      if (!cmd) continue;
      try {
        const count = await perform(
          cmd,
          run,
          async (preview) => {
            console.log(preview);
            return (
              (
                await rl.question('请核对手机页面与坐标。输入 OK 执行本次，其他输入取消 > ', {
                  signal,
                })
              ).trim() === 'OK'
            );
          },
          signal
        );
        console.log(count ? `已发出 ${count} 个 UI 测试手势。请在手机核实结果。` : '已取消。');
      } catch (e) {
        if (signal.aborted) return;
        console.error(e.code || e.killed ? '设备命令未完成，已停止。' : e.message);
      }
    }
  } finally {
    rl.close();
  }
}
if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url)
  main().catch((e) => {
    if (e.name !== 'AbortError') {
      console.error(e.code ? 'HDC 不可用，请检查 HDC_PATH 和 USB 授权。' : e.message);
      process.exitCode = 1;
    }
  });
