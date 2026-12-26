const { chromium } = require('playwright'),
  assert = require('node:assert/strict'),
  path = require('node:path'),
  fs = require('node:fs'),
  { pathToFileURL } = require('node:url');
(async () => {
  const browser = await chromium.launch({
    executablePath:
      process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe',
    headless: true,
  });
  try {
    const page = await browser.newPage({
      viewport: { width: 390, height: 844 },
      isMobile: true,
      hasTouch: true,
      deviceScaleFactor: 1.25,
    });
    page.setDefaultTimeout(5500);
    const errors = [];
    page.on('pageerror', (e) => {
      console.log(e);
      errors.push(e.message);
    });
    page.on('console', (m) => {
      if (m.type() === 'error') errors.push(m.text().slice(0, 100));
    });
    const text = (label, exact = true) => page.getByText(label, { exact });
    const click = (name, exact) => text(name, exact).click();
    const field = (name) => page.getByLabel(name, { exact: true });
    const visible = async () => {
      assert.equal(
        await page.evaluate(
          () => document.querySelector('dialog[open]').scrollWidth <= innerWidth + 1
        ),
        true
      );
    };
    const folder = path.resolve('entry/src/main/resources/rawfile');
    const assets = Object.fromEntries(
      fs
        .readdirSync(folder + '/guest')
        .map((f) => [f, fs.readFileSync(folder + '/guest/' + f).toString('base64')])
    );
    await page.addInitScript((data) => {
      window.calls = [];
      window.NovaHost = {
        cancel() {},
        guestChunk(name, pos) {
          return data[name].slice((pos * 4) / 3, ((pos + 98304) * 4) / 3);
        },
        handoff(id, ...args) {
          window.calls.push(args);
          setTimeout(() => onSugarReply(id, true, '模拟系统面板'), 0);
        },
        mcp(id, url, method, key, session, protocol, body) {
          if (key !== 'demo-transport-key' || url !== 'https://demo.test/mcp')
            throw Error('wrong token or target');
          let req = body ? JSON.parse(body) : {};
          const methodName = req.method || method;
          window.calls.push(methodName);
          if (methodName !== 'initialize' && (protocol !== '2025-11-25' || session !== 'fake'))
            throw Error('session mismatch');
          const result =
            req.method === 'initialize'
              ? { protocolVersion: '2025-11-25', capabilities: { tools: {} } }
              : req.method === 'tools/list'
                ? {
                    tools: [
                      {
                        name: 'repeat',
                        description: '回显',
                        inputSchema: { type: 'object', properties: { text: { type: 'string' } } },
                      },
                    ],
                  }
                : { content: [{ type: 'text', text: req.params?.arguments?.text }] };
          setTimeout(
            () =>
              onSugarReply(
                id,
                true,
                JSON.stringify({
                  status: req.id ? 200 : 202,
                  session: 'fake',
                  body: JSON.stringify({ jsonrpc: '2.0', id: req.id, result }),
                })
              ),
            5
          );
        },
        complete(id, url, key, payload) {
          const req = JSON.parse(payload);
          if (key !== 'demo-model-key' || payload.includes('demo-transport-key'))
            throw Error('credential isolation');
          if (!req.tools.some((t) => t.function.name === 'mcp__local__repeat'))
            throw Error('not in catalog');
          const tail = req.messages.at(-1);
          const message =
            tail.role === 'tool'
              ? { role: 'assistant', content: JSON.parse(tail.content).content[0] }
              : {
                  role: 'assistant',
                  content: '',
                  tool_calls: [
                    {
                      id: 't1',
                      type: 'function',
                      function: {
                        name: 'mcp__local__repeat',
                        arguments: '{"text":"真实工具回路"}',
                      },
                    },
                  ],
                };
          setTimeout(() => {
            onSugarChunk(
              id,
              btoa(
                String.fromCharCode(
                  ...new TextEncoder().encode(JSON.stringify({ choices: [{ message }] }))
                )
              )
            );
            onSugarReply(id, true, '');
          }, 5);
        },
      };
    }, assets);
    await page.goto(pathToFileURL(folder + '/index.html').href);
    await page.evaluate(() => {
      NovaHost.takeSharedText = () => '<b>模拟跨应用文字</b>';
      onSharedTextReady();
    });
    await page.click('#deny');
    assert(!(await page.evaluate(() => JSON.stringify(localStorage).includes('模拟跨应用文字'))));
    await page.evaluate(() => onSharedTextReady());
    await page.click('#accept');
    assert(await page.evaluate(() => JSON.stringify(localStorage).includes('模拟跨应用文字')));
    assert.equal(await page.inputValue('#draft'), '');
    await page.click('#startExtensions');
    await visible();
    await page.screenshot({ path: 'test-results/extensions.png' });
    await click('本机 Linux');
    await page.click('#runLocal');
    await page.locator('#guestOutput').filter({ hasText: '3628800' }).waitFor({ timeout: 150000 });
    await visible();
    await page.screenshot({ path: 'test-results/linux.png' });
    console.log('PASS 模拟分块资源桥，真实离线 Linux 和 Python 输出');
    await click('‹  工具与扩展');
    await click('跨应用协作');
    await click('在地图搜索');
    await field('地点名称').fill('城市公园');
    await click('打开系统面板');
    await text('模拟系统面板').waitFor();
    assert.deepEqual((await page.evaluate(() => window.calls))[0], ['map', '城市公园', '', 0, 0]);
    await page.click('#close');
    await page.click('#startExtensions');
    await click('插件与技能');
    await click('查看 SKILL.md');
    await click('检查并安装');
    await page.click('#accept');
    await field('允许智能体申请使用').check();
    await click('‹  插件与技能');
    await click('meeting-notes · skill · 已启用');
    await click('卸载');
    await page.click('#accept');
    assert.equal(
      (await page.evaluate(() => JSON.parse(localStorage.getItem('sugardot.harmony.v1')).plugins))
        .length,
      0
    );
    await click('‹  工具与扩展');
    await click('MCP 服务');
    await click('＋ 连接新服务');
    await field('服务标识').fill('local');
    await field('HTTPS 地址').fill('https://demo.test/mcp');
    await field('Bearer 令牌 · 可留空').fill('demo-transport-key');
    await click('测试并保存');
    await page.click('#accept');
    await text('repeat').waitFor();
    await field('允许智能体申请调用').check();
    await visible();
    await page.click('#close');
    await page.click('#model');
    await field('API 密钥').fill('demo-model-key');
    await click('保存设置');
    await page.fill('#draft', '测试');
    await page.click('#send');
    await text('调用 local / repeat？').waitFor();
    assert(!(await page.evaluate(() => window.calls)).includes('tools/call'));
    await page.click('#accept');
    await page.locator('.turn.assistant').filter({ hasText: '真实工具回路' }).waitFor();
    assert((await page.evaluate(() => window.calls)).includes('tools/call'));
    assert(
      !(await page.evaluate(() => /demo-(model|transport)-key/.test(JSON.stringify(localStorage))))
    );
    await page.reload();
    await page.click('#files');
    await page.locator('#panel').getByText('工具与扩展').click();
    await click('MCP 服务');
    await text('待输入令牌', false).waitFor();
    await click('待输入令牌', false);
    await click('删除连接');
    await page.click('#accept');
    assert.equal(
      (await page.evaluate(() => JSON.parse(localStorage.getItem('sugardot.harmony.v1')).servers))
        .length,
      0
    );
    assert.deepEqual(errors, []);
    console.log(
      'PASS 面板转交、技能安装启用与卸载、MCP 发现、实际工具回路审批、令牌隔离与重启、删除。'
    );
  } finally {
    await browser.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
