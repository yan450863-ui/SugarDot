import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
const context = vm.createContext({
  crypto,
  TextEncoder,
  TextDecoder,
  URL,
  AbortController,
  console,
  setTimeout,
  clearTimeout,
  structuredClone,
  DOMException,
});
vm.runInContext(readFileSync(new URL('../mobile/agent.js', import.meta.url), 'utf8'), context);
const A = context.Sugar;
const sess = () => ({ files: [], messages: [], canvas: [] });
test('仅 HTTPS 模型地址，自动补全路径', () => {
  assert.equal(
    A.endpoint('https://api.deepseek.com/v1/'),
    'https://api.deepseek.com/v1/chat/completions'
  );
  for (const url of ['http://a.com', 'https://u:p@a.cn', 'https://test.cn/?secret=1', 'data:,x'])
    assert.throws(() => A.endpoint(url));
});
test('Magpie 仅允许明确的私网 IPv4 地址，兼容接口仍禁止 HTTP', () => {
  assert.equal(A.magpieEndpoint('192.168.1.5'), 'http://192.168.1.5:3425/v1/chat/completions');
  assert.equal(A.magpieEndpoint('https://172.31.2.1:3443/v1/'), 'https://172.31.2.1:3443/v1/chat/completions');
  const url = 'http://10.1.2.3:3425/v1/chat/completions';
  assert.equal(A.magpieEndpoint(url), url);
  assert.throws(() => A.endpoint(url));
  for (const host of ['127.0.0.1','172.15.1.1','172.32.1.1','192.169.1.1','10.256.1.1',
    '10.01.1.1','10.0.1.1:65536','10.0.1.1:0','10.0.1.1/v2','10.0.1.1?token=test',
    'http://10.0.1.1@evil.com','10.0.1.1.example.org','https://example.org','169.254.169.254'])
    assert.throws(() => A.magpieEndpoint(host));
});
test('Magpie 去重并保留完整路由，忽略错误的模型项', () => {
  const id = 'auto/deepseek-v4.1-flash';
  assert.deepEqual([...A.modelIds({ data: [{id},{id},{id:'bad\nid'},null,{id:' group '},{id:1},{id:'x'.repeat(241)}] })], [id]);
  assert.throws(() => A.modelIds({data:'invalid'}));
});
test('GitHub 分开正式版、预发布和草稿，附件仅使用原仓库地址', () => {
  const repo = 'owner/repo', url = 'https://github.com/owner/repo/releases/download/v1/app.hap';
  const asset = {name:'app.hap', state:'uploaded', size:100, digest:'sha256:'+'a'.repeat(64),browser_download_url:url};
  const one = {tag_name:'v1',draft:false,prerelease:true,assets:[asset,{...asset,browser_download_url:url.replace('owner','fake')}]};
  assert.throws(() => A.releaseSummary({repo}, one));
  assert.equal(A.releaseSummary({repo,channel:'recent'}, [one,{...one,draft:true}]).recent.length,1);
  const result = A.releaseSummary({repo,tag:'v1'}, one);
  assert.equal(result.matches,1);
  assert.equal(result.assets[0].sha256,'a'.repeat(64));
  assert.equal(result.assets[0].url,url);
  for (const args of [{repo:'abc/..'},{repo,tag:'a/../foo'},{repo,token:'abc'},{repo,page:-1},{repo,channel:'recent',tag:'v1'}])
    assert.throws(() => A.releaseParameters(args));
});
test('UTF-8 按字节切开、跨行和工具参数增量', async () => {
  const frames = [
    {
      content: '你🌱',
      tool_calls: [{ index: 0, id: 'a', function: { name: 'file_', arguments: '{"na' } }],
    },
    { tool_calls: [{ index: 0, function: { name: 'read', arguments: 'me":"资料.md"}' } }] },
  ];
  const data =
    frames.map((d) => 'data: ' + JSON.stringify({ choices: [{ delta: d }] }) + '\r\n\r\n').join('') +
    'data: [DONE]\n\n';
  const enc = new TextEncoder().encode(data);
  const stream = new ReadableStream({
    start(c) {
      for (const byte of enc) c.enqueue(Uint8Array.of(byte));
      c.close();
    },
  });
  const m = await A.stream(stream, () => {});
  assert.equal(m.content, '你🌱');
  assert.equal(m.tool_calls[0].function.name, 'file_read');
  assert.equal(JSON.parse(m.tool_calls[0].function.arguments).name, '资料.md');
});
test('断流不得执行残缺的工具调用', async () => {
  const bytes = new TextEncoder().encode('data: {"choices":[{"delta":{"content":"半句"}}]}\n\n');
  await assert.rejects(
    A.stream(
      new ReadableStream({
        start(c) {
          c.enqueue(bytes);
          c.close();
        },
      }),
      () => {}
    ),
    /中断/
  );
});
test('只读和拒绝写入时，不得产生新文件或记忆', async () => {
  const s = sess(),
    db = { memory: '' };
  for (const readonly of [true, false]) {
    const t = A.toolbox(s, db, {
      readonly,
      ask: async () => {
        assert.equal(readonly, false);
        return false;
      },
      save: () => {},
    });
    for (const [name, args] of [
      ['file_write', { name: 'a.txt', text: 'x' }],
      ['memory_add', { text: 'x' }],
    ])
      await assert.rejects(t.run(name, args), /拒绝|只读/);
  }
  assert.equal(s.files.length, 0);
  assert.equal(db.memory, '');
  assert.throws(() => A.validName('../a.txt'));
});
test('原版画布：创建、按修订更新、阻止过期修改、重启后读取', async () => {
  const s = sess();
  const make = () => A.toolbox(s, { memory: '' }, { ask: async () => true, save: () => {} });
  const t = make();
  let r = await t.run('canvas_update', {
    fallback: '计划',
    elements: [
      { id: 'a', type: 'shape', shape: 'rounded', x: 10, y: 10, width: 150, height: 60, text: '开始' },
    ],
  });
  await make().run('canvas_update', {
    region: r.region,
    revision: 1,
    elements: [{ id: 'a', text: '完成' }],
  });
  await assert.rejects(
    make().run('canvas_update', { region: r.region, revision: 1, elements: [] }),
    /revision|changed/
  );
  assert.equal((await make().run('canvas_read', { region: r.region })).elements[0].text, '完成');
});
test('多轮工具调用按顺序返回，同时脱敏文件与正文', async () => {
  const s = sess(),
    db = { memory: '' };
  s.files.push({ name: 'a.txt', text: 'password=Fictional_Secret_9531' });
  s.messages.push({ role: 'user', content: '读取文件' });
  let n = 0;
  const result = await A.turn(s, db, {
    ask: async () => true,
    save: () => {},
    signal: new AbortController().signal,
    model: 'demo',
    call: async (req) => {
      if (n++ === 0)
        return {
          role: 'assistant',
          content: '',
          tool_calls: [
            {
              id: 'c1',
              type: 'function',
              function: { name: 'file_read', arguments: '{"name":"a.txt"}' },
            },
          ],
        };
      assert.equal(req.messages.at(-1).tool_call_id, 'c1');
      assert.doesNotMatch(JSON.stringify(req), /Fictional_Secret/);
      return { role: 'assistant', content: '完成' };
    },
  });
  assert.equal(result, '完成');
  assert.equal(n, 2);
});
test('工具循环有硬上限，停止后不能继续操作', async () => {
  const ctrl = new AbortController();
  ctrl.abort();
  let n = 0;
  const opts = {
    signal: ctrl.signal,
    save: () => {},
    ask: async () => true,
    call: async () => {
      n++;
      return {
        role: 'assistant',
        tool_calls: [{ id: 'a', type: 'function', function: { name: 'file_list', arguments: '{}' } }],
      };
    },
  };
  await assert.rejects(A.turn(sess(), { memory: '' }, opts));
  assert.equal(n, 0);
  opts.signal = new AbortController().signal;
  await assert.rejects(A.turn(sess(), { memory: '' }, opts), /上限/);
  assert.ok(n <= 12);
});
test('上游图表聚合：带引号的 CSV、负值、审批与无效饼图', async () => {
  const s = sess();
  s.files.push({ name: '项目.csv', text: '组,金额\r\n"甲,乙",3\r\n"甲,乙",2\r\n丙,-3\r\n' });
  let prompts = 0;
  const t = A.toolbox(
    s,
    { memory: '' },
    {
      ask: async () => {
        prompts++;
        return true;
      },
      save: () => {},
    }
  );
  const cols = await t.run('inspect_data_table', { source: '项目.csv' });
  assert.equal(cols.columns[1].kind, 'number');
  assert.equal(cols.rowCount, 3);
  const result = await t.run('generate_data_chart', {
    source: '项目.csv',
    template: 'bar',
    title: '项目支出',
    value: 'c2',
    group: 'c1',
    aggregate: 'sum',
  });
  assert.equal(prompts, 2);
  assert.equal(result.shown, 2);
  assert.equal(s.charts[0].rows[0][1], 5);
  assert.equal(s.charts[0].rows[1][1], -3);
  await assert.rejects(
    t.run('generate_data_chart', {
      source: '项目.csv',
      template: 'pie',
      title: '项目支出',
      value: 'c2',
      group: 'c1',
      aggregate: 'sum',
    })
  );
  assert.equal(s.charts.length, 1);
});

test('不配置 API 也可以在本地预览 CSV；最多展示 100 行', () => {
  const r = A.previewCSV(
    '日期,收入\n' + Array.from({ length: 130 }, (_, i) => '2026-12-18,' + i).join('\n')
  );
  assert.equal(r.shown, 100);
  assert.equal(r.available, 130);
  assert.equal(r.rows[99][1], '99');
});

test('4.1 画布样式与锁定状态持久化，删除锁定图元会失败', async () => {
  const session = sess();
  const tool = () => A.toolbox(session, {memory:''}, { ask: async () => true, save() {} });
  const element = { id:'a', type:'shape', shape:'rounded', x:8, y:8, width:110, height:50,
    text:'保留', locked:true, layer:2, opacity:80, stroke:3, fill:'none', dashed:true };
  const {region} = await tool().run('canvas_update', {fallback:'计划',elements:[element]});
  await assert.rejects(tool().run('canvas_update', {region, revision:1, remove:['a']}), /Unlock/);
  const restored = await tool().run('canvas_read', {region});
  assert.equal(JSON.stringify(restored.elements[0]), JSON.stringify(element));
  const guide = await tool().run('read_visual_guide', {name:'sugardot-canvas'});
  assert.match(guide.content, /Never unlock/);
  await assert.rejects(tool().run('read_visual_guide', {name:'constructor'}));
});

test('4.1 请求只选完整轮次，不回放笔记、草稿、文件或轨迹', () => {
  const session = sess();
  const omitted = 'not-in-the-prompt';
  session.notebook = session.draft = omitted;
  session.files.push({name:'a.txt',text:omitted});
  for (let i=0;i<35;i++) {
    session.messages.push({role:'user',content:String(i)}, {role:'assistant',content:'完成',trace:omitted});
  }
  session.messages.push({role:'info',content:omitted}, {role:'user',content:'继续'});
  const history = A.conversationHistory(session);
  assert.equal(history[0].role,'user');
  assert.equal(history.at(-1).content,'继续');
  assert.equal(history.length,63);
  assert(!JSON.stringify(history).includes(omitted));
  session.messages.at(-2).role='assistant';
  session.messages.at(-2).content='大'.repeat(96000);
  assert.equal(A.conversationHistory(session).length, 1);
});

test('用量尾帧和普通 JSON 均可读，缺失时不补数字', async () => {
  const usages = [];
  const text = 'data: {"choices":[{"delta":{"content":"好"},"finish_reason":"stop"}]}\n\n' +
    'data: {"choices":[],"usage":{"completion_tokens":8}}\n\ndata: [DONE]\n\n';
  await A.stream(new Response(text).body, () => {}, usage => usages.push(usage));
  const message = {content:'好'};
  A.response({choices:[{message}]}, usage => usages.push(usage));
  A.response({choices:[{message}],usage:{completion_tokens:9}}, usage => usages.push(usage));
  assert.deepEqual(usages.map(u => u.completion_tokens),[8,9]);
});
