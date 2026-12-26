import { test } from 'node:test';
import assert from 'node:assert/strict';
import { target, focus, plan, perform } from '../desktop/gestures.mjs';
const devices = 'abc123\tUSB\tConnected\tlocalhost\thdc';
const dump = `WindowName DisplayId Pid WinId Type Mode Flag ZOrd Orientation [ x y w h ]
SystemUi_StatusBar 0 1274 4 2108 102 1 2 0 [ 0 0 720 72 ]
Reader 0 10733 11 1 1 1 1 0 [ 0 72 720 1136 ]
EntryView 0 1546 8 2001 1 0 0 8 [ 0 0 720 1280 ]
Focus window: 11
total window num: 3`;
const frame = focus(dump);
test('手势只接受唯一授权 USB，禁止网络调试、未知窗口、锁屏或遮挡', () => {
  assert.equal(target(devices), 'abc123');
  for (const s of [
    '[Empty]',
    devices + '\n' + devices,
    devices.replace('USB', 'TCP'),
    devices.replace('Connected', 'Offline'),
    devices.replace('abc', 'a;'),
  ])
    assert.throws(() => target(s));
  for (const s of [
    '',
    dump.replace('window: 11', 'window: 8'),
    dump.replace('Reader', 'ScreenLockWindow'),
    dump.replace('1 1 1 1 0', '1 102 1 1 0'),
    dump + '\nDialog 0 232 20 2109 1 1 3 0 [ 0 20 700 300 ]',
    dump + '\nFocus window: 11',
  ])
    assert.throws(() => focus(s));
});
test('横纵坐标按当前窗口计算；只允许短滑动或单击，不接收 shell 和任意输入', () => {
  assert.deepEqual(plan('点击 50 50', frame), { args: ['click', '360', '640'], times: 1 });
  assert.deepEqual(plan('下一个视频', frame), {
    args: ['swipe', '360', '890', '360', '390', '1800'],
    times: 1,
  });
  assert.equal(plan('向左滑动3次', frame).times, 3);
  for (const cmd of [
    '点击 0 10',
    '上滑99次',
    '下滑; ls',
    '输入 test',
    '点击 50 50 2次',
    'keyEvent Home',
    '点击 36 96',
  ])
    assert.throws(() => plan(cmd, frame));
});
test('USB 运行链：预览拒绝零动作；确认后复核焦点；页面窗口改变立即停止', async () => {
  const log = [];
  let changed = false;
  const run = async (a) => {
    if (a[0] === 'list') return devices;
    assert.deepEqual(a.slice(0, 3), ['-t', 'abc123', 'shell']);
    if (a[3] === 'hidumper') return changed ? dump.replace('Reader', 'Other') : dump;
    log.push(a.slice(3));
    return '';
  };
  const signal = new AbortController().signal;
  assert.equal(await perform('上滑', run, () => false, signal), 0);
  assert.equal(log.length, 0);
  assert.equal(await perform('点击 50 50', run, (p) => p.includes('Reader'), signal), 1);
  assert.deepEqual(log, [['uitest', 'uiInput', 'click', '360', '640']]);
  await assert.rejects(
    perform(
      '上滑3次',
      run,
      () => true,
      signal,
      async () => {
        changed = true;
      }
    ),
    /焦点/
  );
  assert.equal(log.length, 2);
});
test('USB 中止、设备掉线或未知响应不会重试手势', async () => {
  for (const reason of ['abort', 'disconnect', 'error']) {
    const ctl = new AbortController();
    let sent = 0;
    const run = async (a) => {
      if (a[0] === 'list') return sent && reason === 'disconnect' ? '[Empty]' : devices;
      if (a[3] === 'hidumper') return dump;
      sent++;
      if (reason === 'abort') ctl.abort();
      return reason === 'error' ? 'not supported' : '';
    };
    await assert.rejects(
      perform(
        '左滑2次',
        run,
        () => true,
        ctl.signal,
        async () => {}
      )
    );
    assert.equal(sent, 1);
  }
});
