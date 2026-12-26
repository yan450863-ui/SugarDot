import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';
import '../mobile/agent.js';
const A = globalThis.Sugar;
const session = () => ({
  files: [{ name: 'note.txt', text: '输入' }],
  messages: [{ role: 'user', content: '请测试' }],
  canvas: [],
});
const item = { id: 'reader', url: 'https://mcp.example.org/service', enabled: true };
const desc = (name) => ({
  name,
  description: 'demo',
  inputSchema: { type: 'object', properties: { msg: { type: 'string' } } },
});
const fixture = () => ({
  linux: true,
  plugins: [
    {
      ...A.plugin(readFileSync(new URL('../examples/SKILL.md', import.meta.url), 'utf8')),
      enabled: true,
    },
    {
      ...A.plugin(readFileSync(new URL('../examples/lines.json', import.meta.url), 'utf8')),
      enabled: true,
    },
  ],
  servers: [{ ...item, tools: [desc('hello')] }],
  memory: '',
  appLinks: [{ name: '读书', url: 'https://reading.example.org/books' }],
  handoffs: true,
});
const invoke = {
  ask: async () => true,
  save() {},
  guest: async (language, code, input) => ({ output: language + ':' + input }),
  device: async (m, a) => [m, a],
};
const res = (id, result) => ({ jsonrpc: '2.0', id, result });
const initResult = { protocolVersion: '2025-06-18', capabilities: { tools: {} } };
test('MCP Streamable HTTP: local server, negotiation, auth, paging, streaming notifications, call and DELETE', async (t) => {
  let calls = [],
    headers = [],
    closed = 0;
  const s = createServer(async (req, r) => {
    let data = '';
    for await (const chunk of req) data += chunk;
    if (req.method === 'DELETE') {
      closed++;
      r.writeHead(204);
      r.end();
      return;
    }
    const { method, id, params } = JSON.parse(data);
    calls.push(method);
    headers.push(req.headers);
    if (method === 'notifications/initialized') {
      r.writeHead(202);
      r.end();
      return;
    }
    if (method === 'initialize') {
      r.writeHead(200, { 'Content-Type': 'application/json', 'Mcp-Session-Id': 'demo-session' });
      r.end(JSON.stringify(res(id, initResult)));
      return;
    }
    r.writeHead(200, { 'Content-Type': 'text/event-stream' });
    const result =
      method === 'tools/call'
        ? { content: [{ type: 'text', text: params.arguments.msg }] }
        : params.cursor
          ? { tools: [desc('second')] }
          : { tools: [desc('first')], nextCursor: 'page2' };
    const buf = Buffer.from(
      ': keep-alive\r\n\r\ndata: {"jsonrpc":"2.0","method":"notifications/progress"}\r\n\r\ndata: ' +
        JSON.stringify(res(id, result)) +
        '\r\n\r\n'
    );
    r.write(buf.subarray(0, buf.length - 12));
    setTimeout(() => {
      r.write(buf.subarray(buf.length - 12));
    }, 8);
  });
  await new Promise((r) => s.listen(0, '127.0.0.1', r));
  t.after(() => {
    s.closeAllConnections();
    s.close();
  });
  const opts = {
    transport: (args) => A.mcpFetch({ ...args, url: `http://127.0.0.1:${s.address().port}/mcp` }),
    token: 'DEMO_FAKE',
  };
  assert.deepEqual(
    A.catalog(await A.mcp(item, null, opts)).map((t) => t.name),
    ['first', 'second']
  );
  const tools = A.toolbox(
    session(),
    { servers: [{ ...item, tools: [desc('first')] }] },
    {
      ask: async (title, body) => body.includes('本地测试'),
      transport: opts.transport,
      tokens: new Map([['reader', 'DEMO_FAKE']]),
    }
  );
  const answer = await tools.run('mcp__reader__first', { msg: '本地测试' });
  assert.equal(answer.content[0], '本地测试');
  assert.equal(closed, 2);
  assert.deepEqual(calls, [
    'initialize',
    'notifications/initialized',
    'tools/list',
    'tools/list',
    'initialize',
    'notifications/initialized',
    'tools/call',
  ]);
  for (const [i, h] of headers.entries()) {
    assert.equal(h.authorization, 'Bearer DEMO_FAKE');
    if (calls[i] === 'initialize') assert(!h['mcp-session-id']);
    else {
      assert.equal(h['mcp-session-id'], 'demo-session');
      assert.equal(h['mcp-protocol-version'], '2025-06-18');
    }
  }
});
test('MCP invalid URLs, unsafe configs, invalid response IDs, duplicate tools and cursor loops rejected', async () => {
  for (const url of [
    'file:///abc',
    'http://demo.test/mcp',
    'https://demo.test/mcp?secret=123',
    'https://u:p@mcp.test',
    'https://demo.test/#x',
  ])
    assert.throws(() => A.mcpUrl(url));
  for (const cfg of [
    { command: 'npx', args: [] },
    { url: item.url, headers: { Cookie: 'a' } },
    { servers: { demo: { url: item.url, env: {} } } },
  ])
    assert.throws(() => A.parseServers(JSON.stringify(cfg)));
  assert.equal(
    A.parseServers(
      JSON.stringify({
        mcpServers: { first: { url: item.url, headers: { Authorization: 'Bearer demo' } } },
      })
    )[0].token,
    'demo'
  );
  assert.throws(() => A.mcpResult('{"jsonrpc":"2.0","id":3,"result":{}}', 2));
  assert.throws(() => A.catalog({ tools: [desc('x'), desc('x')] }));
  await assert.rejects(
    A.mcp(item, null, {
      transport: async ({ body }) => {
        let { id, method } = JSON.parse(body);
        return {
          status: id ? 200 : 202,
          body: JSON.stringify(
            res(id, method === 'initialize' ? initResult : { tools: [], nextCursor: 'a' })
          ),
        };
      },
    }),
    /重复分页/
  );
});
test('MCP 404 or cancellation never repeats a tool call; cancel notifications retain the negotiated session', async () => {
  const controller = new AbortController(),
    sequence = [];
  let cancelId;
  const transport = async ({ body, signal, method }) => {
    if (method === 'DELETE') {
      sequence.push('DELETE');
      return { status: 204 };
    }
    const msg = JSON.parse(body);
    sequence.push(msg.method);
    if (msg.method === 'notifications/cancelled') cancelId = msg.params.requestId;
    if (msg.method === 'tools/call') {
      controller.abort();
      signal.throwIfAborted();
    }
    return {
      status: msg.id ? 200 : 202,
      body: JSON.stringify(res(msg.id, initResult)),
      session: 'fake-1',
    };
  };
  await assert.rejects(
    A.mcp(item, { name: 'test', arguments: {} }, { transport, signal: controller.signal }),
    { name: 'AbortError' }
  );
  assert.equal(cancelId, 2);
  assert.deepEqual(sequence.slice(-3), ['tools/call', 'notifications/cancelled', 'DELETE']);
  let requests = 0;
  await assert.rejects(
    A.mcp(item, null, {
      transport: async () => {
        requests++;
        return { status: 404 };
      },
    }),
    /404/
  );
  assert.equal(requests, 1);
});
test('只读、纯对话和安全模式同时隐藏并阻止所有扩展工具，拒绝授权无副作用', async () => {
  const args = {
    linux_run: { language: 'bash', code: 'date' },
    plugin__lines: { input: 'a' },
    'skill__meeting-notes': {},
    mcp__reader__hello: { msg: 'abc' },
    harmony_action: { action: 'share', text: 'abc' },
    harmony_open: { page: '读书' },
  };
  for (const policy of ['readonly', 'chatOnly', 'safeMode', 'deny']) {
    let sideEffects = 0;
    const effect = () => sideEffects++;
    const box = A.toolbox(
      session(),
      { ...fixture(), safeMode: policy === 'safeMode' },
      { [policy]: true, device: effect, guest: effect, transport: effect, ask: async () => false }
    );
    for (const [name, input] of Object.entries(args)) {
      assert.equal(
        box.specs.some((t) => t.function.name === name),
        policy === 'deny'
      );
      await assert.rejects(box.run(name, input), policy === 'deny' ? /用户拒绝/ : /没有此工具/);
    }
    assert.equal(sideEffects, 0);
  }
});
test('安装的技能、脚本、会话输入、系统转交和指定应用均走同一个审批回路', async () => {
  const approvals = [];
  const box = A.toolbox(session(), fixture(), {
    ...invoke,
    ask: async (title, detail) => {
      approvals.push(detail);
      return true;
    },
  });
  assert.match((await box.run('skill__meeting-notes', {})).skill, /决策/);
  assert.equal(
    (await box.run('linux_run', { language: 'bash', code: 'cat input.txt', inputFile: 'note.txt' }))
      .output,
    'bash:输入'
  );
  assert.equal((await box.run('plugin__lines', { input: 'hello' })).output, 'python3:hello');
  assert.deepEqual(await box.run('harmony_open', { page: '读书', url: 'https://fake.test/' }), [
    'handoff',
    ['appLink', 'https://reading.example.org/books', '', 0, 0],
  ]);
  assert.deepEqual(await box.run('harmony_action', { action: 'map', text: '学校' }), [
    'handoff',
    ['map', '学校', '', 0, 0],
  ]);
  assert.equal(approvals.length, 5);
  await assert.rejects(box.run('harmony_open', { page: 'random' }));
  await assert.rejects(box.run('harmony_action', { action: 'pay', text: 'text' }));
  await assert.rejects(
    box.run('harmony_action', {
      action: 'calendar',
      text: '标题',
      start: '2026-01-01',
      end: '2026-01-03',
    })
  );
  assert.equal(approvals.length, 5);
});
test('Agent → 本机工具 → 模型，确认前取消与密钥缺失均不会触发执行', async () => {
  let requests = 0;
  let signal = new AbortController().signal;
  const db = fixture();
  db.servers[0].requiresKey = true;
  const text = await A.turn(session(), db, {
    ...invoke,
    signal,
    privacy: false,
    call: async (payload) => {
      if (++requests === 1) {
        assert(!payload.tools.some((t) => t.function.name.startsWith('mcp__')));
        return {
          role: 'assistant',
          tool_calls: [
            {
              id: 't1',
              type: 'function',
              function: {
                name: 'linux_run',
                arguments: '{"language":"bash","code":"cat input.txt","inputFile":"note.txt"}',
              },
            },
          ],
        };
      }
      return { role: 'assistant', content: JSON.parse(payload.messages.at(-1).content).output };
    },
  });
  assert.equal(text, 'bash:输入');
  const c = new AbortController();
  let ran = false;
  const b = A.toolbox(session(), db, {
    signal: c.signal,
    guest: () => {
      ran = true;
    },
    ask: async () => {
      c.abort();
      return true;
    },
  });
  await assert.rejects(b.run('linux_run', { code: 'date', language: 'sh' }));
  assert(!ran);
});
test('只接受单文件技能和沙箱脚本，禁用的插件不出现在模型工具目录中', () => {
  for (const s of [
    'bad',
    '---\nname: ../bad\ndescription: test\n---\nbody',
    '{"runtime":"node","script":"x","name":"bad"}',
  ])
    assert.throws(() => A.plugin(s));
  let p = A.plugin(readFileSync(new URL('../examples/wordcount.json', import.meta.url), 'utf8'));
  assert.equal(p.kind, 'stdio-python');
  assert.equal(p.enabled, false);
  assert(
    !A.toolbox(session(), { plugins: [p] }, invoke).specs.some((t) =>
      t.function.name.includes('wordcount')
    )
  );
});
