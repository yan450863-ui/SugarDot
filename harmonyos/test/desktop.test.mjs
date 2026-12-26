import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { mkdtempSync, rmSync, writeFileSync, mkdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { makeServer, checkInput } from '../desktop/server.mjs';
import { runSdk, findSdk, approval } from '../desktop/sdk.mjs';
const listen = (s) =>
  new Promise((r) => s.listen(0, '127.0.0.1', () => r('http://127.0.0.1:' + s.address().port)));
const valid = {
  sessionId: crypto.randomUUID(),
  model: 'deepseek-flash',
  text: '测试',
  key: 'sk-test-fixture',
  resume: false,
};
test('禁止任意目录、转发地址和控制字符', () => {
  assert.doesNotThrow(() => checkInput(valid));
  for (const bad of [
    { sessionId: '../user' },
    { model: 'x\ny' },
    { key: 'a\nb' },
    { cwd: 'D:/' },
    { url: 'http://evil' },
    { text: '' },
  ])
    assert.throws(() => checkInput({ ...valid, ...bad }));
});
test('SDK 审批默认拒绝；只允许单次许可，支持回答追问', async () => {
  assert.deepEqual(await approval('approval/request', { toolName: 'write' }, async () => null), {
    outcome: 'rejected',
  });
  assert.deepEqual(await approval('approval/request', { toolName: 'write' }, async () => true), {
    outcome: 'allowed-once',
  });
  assert.deepEqual(
    await approval('user-question/ask', { questions: [{ id: 'q', question: '什么颜色' }] }, async () => [
      '蓝',
    ]),
    { answers: [{ id: 'q', selected: [], custom: '蓝' }] }
  );
  await assert.rejects(approval('other', {}, async () => true));
});
test('回环配对、来源限制与移动端审批往返', async (t) => {
  const token = 'fixture-code';
  const server = makeServer({
    token,
    runner: async (params, { ask, emit }) => {
      assert.equal(await ask({ type: 'approve', title: 'write' }), true);
      emit({ type: 'text', text: '回复' });
    },
  });
  const origin = await listen(server);
  t.after(() => server.close());
  const req = (path, data, headers = {}) =>
    fetch(origin + path, {
      method: 'POST',
      headers: { origin, 'Content-Type': 'application/json', 'X-Sugar-Pair': token, ...headers },
      body: JSON.stringify(data),
    });
  assert.equal((await req('/turn', valid, { origin: 'https://bad.example' })).status, 403);
  assert.equal((await req('/turn', valid, { 'X-Sugar-Pair': 'bad' })).status, 403);
  assert.equal((await fetch(origin + '/desktop/sdk.mjs')).status, 404);
  const r = await req('/turn', valid);
  assert.equal(r.status, 200);
  let lines = [];
  let buffer = '';
  for await (const chunk of r.body) {
    buffer += new TextDecoder().decode(chunk);
    let rows = buffer.split('\n');
    buffer = rows.pop();
    for (const row of rows) {
      let e = JSON.parse(row);
      lines.push(e.type);
      if (e.type === 'approve')
        assert.equal((await req('/answer', { id: e.id, value: true })).status, 200);
    }
  }
  assert.deepEqual(lines, ['start', 'approve', 'text', 'done']);
});
test(
  '真机之外：本机原装 DSH SDK + 回环模拟 Messages API，真实 read 工具 + 连续两轮恢复同一会话',
  { skip: !findSdk() },
  async (t) => {
    const root = mkdtempSync(join(tmpdir(), 'sugardot-test-'));
    t.after(() => rmSync(root, { force: true, recursive: true }));
    let calls = 0;
    const example = join(root, valid.sessionId, 'project');
    mkdirSync(example, { recursive: true });
    writeFileSync(join(example, 'example.txt'), 'NOVA13_TEST_DATA_7051');
    const mock = createServer(async (req, res) => {
      let b = '';
      for await (const c of req) b += c;
      const payload = JSON.parse(b);
      if (req.url !== '/v1/messages') {
        res.writeHead(404);
        res.end();
        return;
      }
      calls++;
      assert.ok(payload.messages);
      if (calls === 2) assert.match(b, /NOVA13_TEST_DATA_7051/);
      if (calls === 3) assert.match(b, /第一轮测试/);
      res.writeHead(200, { 'Content-Type': 'text/event-stream' });
      function send(type, data) {
        res.write('event: ' + type + '\ndata: ' + JSON.stringify({ type, ...data }) + '\n\n');
      }
      send('message_start', {
        message: {
          id: 'msg_one',
          type: 'message',
          role: 'assistant',
          model: 'deepseek-flash',
          content: [],
          stop_reason: null,
          stop_sequence: null,
          usage: { input_tokens: 10, output_tokens: 0 },
        },
      });
      if (calls === 1) {
        send('content_block_start', {
          index: 0,
          content_block: { type: 'tool_use', id: 'tool_1', name: 'read', input: {} },
        });
        send('content_block_delta', {
          index: 0,
          delta: {
            type: 'input_json_delta',
            partial_json: JSON.stringify({ file_path: 'example.txt' }),
          },
        });
        send('content_block_stop', { index: 0 });
        send('message_delta', {
          delta: { stop_reason: 'tool_use', stop_sequence: null },
          usage: { output_tokens: 4 },
        });
        send('message_stop', {});
        res.end();
        return;
      }
      send('content_block_start', { index: 0, content_block: { type: 'text', text: '' } });
      send('content_block_delta', { index: 0, delta: { type: 'text_delta', text: '你好，nova 13' } });
      send('content_block_stop', { index: 0 });
      send('message_delta', {
        delta: { stop_reason: 'end_turn', stop_sequence: null },
        usage: { output_tokens: 4 },
      });
      send('message_stop', {});
      res.end();
    });
    const upstream = await listen(mock);
    t.after(() => mock.close());
    for (const resume of [false, true]) {
      let parts = [];
      await runSdk(
        { ...valid, resume, text: resume ? '第二轮测试' : '第一轮测试', model: 'deepseek-flash' },
        {
          root,
          upstream,
          signal: AbortSignal.timeout(40000),
          ask: async () => null,
          emit: (e) => parts.push(e),
        }
      );
      assert.equal(
        parts
          .filter((e) => e.type === 'text')
          .map((e) => e.text)
          .join(''),
        '你好，nova 13'
      );
    }
    assert.equal(calls, 3);
  }
);
