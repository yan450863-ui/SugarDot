const { chromium } = require('playwright');
const assert = require('node:assert/strict'),
  path = require('path');
const { pathToFileURL } = require('url');
(async () => {
  require('node:fs').mkdirSync('test-results', { recursive: true });
  const browser = await chromium.launch({
    executablePath: process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe',
    headless: true,
    args: ['--disable-background-networking', '--no-first-run'],
  });
  try {
    const page = await browser.newPage({
      viewport: { width: 390, height: 844 },
      isMobile: true,
      hasTouch: true,
      deviceScaleFactor: 1.25,
    });
    page.setDefaultTimeout(3500);
    let errors = [];
    page.on('pageerror', (e) => {
      errors.push(e);
      console.log(e);
    });
    page.on('console', (m) => {
      if (m.type() === 'error') console.log('browser:', m.text().slice(0, 340));
    });
    const loc = (s) => page.locator(s),
      click = async (s) => loc(s).click(),
      fill = async (s, v) => loc(s).fill(v);
    const check = async () => {
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
      assert.equal(errors.length, 0);
    };
    let count = 0;
    await page.route('https://mock.test/**', (route) => {
      const req = route.request();
      if (req.method() === 'OPTIONS')
        return route.fulfill({
          status: 204,
          headers: { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': '*' },
        });
      const data = req.postDataJSON();
      count++;
      assert(!JSON.stringify(data).includes('LOCAL_NOTE_NEVER_SEND'));
      assert.match(data.messages[0].content, /Delivering and verifying/);
      assert(data.tools.some(t => t.function.name === 'read_visual_guide'));
      assert.equal(req.headers()['authorization'], 'Bearer DEMO_FAKE_123');
      const fileCall = {
        id: 'call_f',
        type: 'function',
        function: {
          name: 'file_write',
          arguments: JSON.stringify({ name: '提纲.md', text: '第一步：制定一个计划。' }),
        },
      };
      const canvasCall = {
        id: 'call_c',
        type: 'function',
        function: {
          name: 'canvas_update',
          arguments: JSON.stringify({
            fallback: '计划流程',
            elements: [
              {
                id: 'a',
                type: 'shape',
                shape: 'rounded',
                x: 10,
                y: 20,
                width: 130,
                height: 55,
                text: '思考', stroke: 3, dashed: true, layer: 1, opacity: 90, fill: 'none', locked: true,
              },
              {
                id: 'b',
                type: 'shape',
                shape: 'rounded',
                x: 210,
                y: 20,
                width: 130,
                height: 55,
                text: '行动',
                color: 'success',
              },
              { id: 'c', type: 'arrow', from: 'a', to: 'b' },
            ],
          }),
        },
      };
      const delta =
        count === 1
          ? {
              tool_calls: [
                { ...fileCall, index: 0 },
                { ...canvasCall, index: 1 },
              ],
            }
          : { content: ['文件和画布已经准备好了。',
              '## 完成情况', '| 内容 | 数量 | 备注 |', '| :--- | ---: | :---: |',
              '| **说明** | 1 | A\\|B |', '| 图表 | 2 | \x60a|b\x60 |',
              '- 第一项', '- 第二项', '<img src=x onerror=alert(1)>',
              '\x60\x60\x60sugardot-visual', JSON.stringify({ type:'bars', version:1, title:'任务',
                items:[{label:'准备',value:4},{label:'检查',value:2}],fallback:'准备 4 项，检查 2 项。' }), '\x60\x60\x60',
              '\x60\x60\x60sugardot-visual', JSON.stringify({type:'canvas',region:JSON.parse(data.messages.at(-1).content).region,fallback:'计划流程'}), '\x60\x60\x60',
              '\x60\x60\x60diff', '+ 成功', '\x60\x60\x60'].join('\n') };
      const usage = count === 1 ? { prompt_tokens: 2000, completion_tokens: 120, prompt_cache_hit_tokens: 1000 } :
        { prompt_tokens: 3000, completion_tokens: 30, prompt_tokens_details: {cached_tokens: 2750} };
      return route.fulfill({
        headers: { 'Content-Type': 'text/event-stream', 'Access-Control-Allow-Origin': '*' },
        body: 'data: ' + JSON.stringify({ choices: [{ delta }], usage }) + '\n\ndata: [DONE]\n\n',
      });
    });
    await page.goto(pathToFileURL(path.resolve('entry/src/main/resources/rawfile/index.html')).href);
    await check();
    await page.screenshot({ path: 'test-results/nova.png' });
    await page.setViewportSize({ width: 800, height: 414 });
    await check();
    assert(await loc('#main').evaluate(m => m.scrollHeight <= m.clientHeight + 1));
    await page.screenshot({ path: 'test-results/landscape.png' });
    await page.setViewportSize({ width: 390, height: 844 });
    await click('#workspace');
    await loc('#sheet').evaluate(el => Promise.all(el.getAnimations().map(a => a.finished)));
    await page.screenshot({ path: 'test-results/workspace.png' });
    const drawerWidth = await loc('#sheet').evaluate(el => el.offsetWidth);
    assert(!await loc('#panel').innerText().then(t => t.includes('执行轨迹')));
    assert.equal(await page.getByText('GitHub 版本',{exact:true}).count(), 0);
    await page.getByText('会话笔记',{exact:true}).click();
    assert.equal(await loc('#sheet').evaluate(el => el.offsetWidth), drawerWidth);
    await fill('.notebook','LOCAL_NOTE_NEVER_SEND');
    await click('#panel>.primary');
    await page.getByText('工作区文件', {exact:true}).click();
    assert.equal(await loc('#sheet').evaluate(el => el.offsetWidth), drawerWidth);
    assert.equal(await loc('#panel textarea').count(),0);
    await click('#close'); await click('#files');
    await page.getByText('新建文本文件', {exact:true}).click();
    await fill('#panel .editbox','local only');
    await click('#panel>.primary');
    await page.getByText('笔记.md', {exact:true}).waitFor();
    await click('#close'); await click('#workspace');
    assert.equal(await loc('#title').innerText(), '工作台');
    await page.getByText('夜间',{exact:true}).click();
    assert.equal(await loc('html').getAttribute('data-palette'),'dark');
    await page.getByText('跟随系统',{exact:true}).click();
    await click('#close');
    await fill('#draft','本地草稿测试');
    await page.reload();
    assert.equal(await loc('#draft').inputValue(), '本地草稿测试');
    await click('#model');
    await page.getByLabel('兼容 Chat Completions').fill('https://mock.test/v1');
    await fill('#panel input[type=password]', 'DEMO_FAKE_123');
    await click('#panel>.primary');
    await fill('#draft', '帮我做一份提纲，并画出流程图。');
    await click('#send');
    await click('#accept');
    await click('#accept');
    await loc('.turn.assistant').waitFor();
    assert.equal(count, 2);
    assert.equal(await loc('.visualCard').count(), 2);
    assert.equal(await loc('.visualCard .meter div').last().evaluate(el=>el.style.width), '50%');
    assert.equal(await loc('.visualCard rect[stroke-width="3"]').count(), 1);
    assert.equal(await loc('.fileChanges').getAttribute('open'), null);
    assert.equal(await loc('.replyTable tbody tr').count(), 2);
    assert.equal(await loc('.replyTable td').nth(2).innerText(), 'A|B');
    assert.equal(await loc('.replyTable code').innerText(), 'a|b');
    assert.equal(await loc('.replyList li').count(), 2);
    assert.equal(await loc('.turn.assistant img').count(), 0);
    await loc('.replyTable td').first().click();
    assert.equal(await loc('dialog[open]').count(), 0);
    await page.screenshot({ path: 'test-results/markdown.png' });
    assert.match(await loc('.turn .usageLine').innerText(), /5K.*150.*75%/);
    await click('.progressButton');
    assert.equal(await loc('.progressSteps li').count(), 4);
    assert.equal(await loc('#sheet').isVisible(), false);
    await page.screenshot({ path: 'test-results/expanded.png' });
    await click('.progressButton');
    assert.equal(await loc('.progressSteps').isVisible(), false);
    await click('#workspace');
    assert.match(await loc('.usageGrid').innerText(), /5,?000[\s\S]*150[\s\S]*75%/);
    await click('#close');
    await click('#canvas');
    await loc('#panel .diagram svg').waitFor();
    await page.screenshot({ path: 'test-results/canvas.png' });
    await click('#close');
    await click('#files');
    await page.getByText('提纲.md', { exact: true }).click();
    assert.match(await loc('.editbox').inputValue(), /第一步/);
    await click('#close');
    await click('#history'); await click('#new');
    await click('#history');
    await fill('.searchBox input','提纲');
    assert.equal(await loc('.sessionRow').count(),1);
    await loc('#panel .row').last().locator('button').first().click();
    await loc('.turn.assistant').waitFor();
    assert.equal(
      await page.evaluate(() => JSON.stringify(localStorage).includes('DEMO_FAKE_123')),
      false
    );
    await page.reload();
    await loc('.turn.assistant').waitFor();
    await check();
    await page.setViewportSize({ width: 340, height: 640 });
    await page.emulateMedia({ colorScheme: 'dark' });
    await click('#history'); await click('#new');
    await check();
    await page.waitForFunction(() => document.documentElement.dataset.palette === 'dark');
    await page.screenshot({ path: 'test-results/dark.png' });
    const storage = 'sugardot.harmony.v1';
    await page.evaluate(store => {
      const db = JSON.parse(localStorage.getItem(store));
      const current = db.sessions.find(item => item.id === db.current);
      current.messages.push({role:'user',content:'测试中断'});
      current.pending = {state:'running', events:[{kind:'model', state:'running',name:'模型请求'}]};
      localStorage.setItem(store,JSON.stringify(db));
    }, storage);
    await page.reload();
    await loc('.progressButton[data-state=interrupted]').waitFor();
    assert.equal(count, 2);
    await page.evaluate(store => localStorage.setItem(store,'{broken'),storage);
    await page.reload();
    await fill('#draft','不会覆盖已损坏的数据');
    await click('#history'); await click('#new');
    assert.equal(await page.evaluate(store=>localStorage.getItem(store),storage),'{broken');
    await check();
    // Exercise the native-only settings UI with test doubles, separate from real device tests.
    await page.evaluate(() => localStorage.clear());
    await page.addInitScript(() => {
      const reply = (id, result) => queueMicrotask(() => window.onSugarReply(id, true, JSON.stringify(result)));
      window.NovaHost = {
        modelKey(action,url,value) {
          if (action === 'clear') { sessionStorage.removeItem(url); return 'empty'; }
          if (action === 'save' && value === 'test-key-only') sessionStorage.setItem(url, 'ready');
          return sessionStorage.getItem(url) || 'empty';
        },
        cancel() {}, takeSharedText() { return ''; },
        magpieModels(id,url,value) {
          if (url !== 'http://192.168.20.10:3425/v1/chat/completions' || value !== 'test-key-only') throw Error('unexpected route');
          reply(id,{data:[{id:'auto/deepseek-v4.1-flash'},{id:'other'}]});
        },
        githubRelease(id,repo,channel) {
          if (repo !== 'yan450863-ui/SugarDot' || channel !== 'stable') throw Error('unexpected repo');
          reply(id,{tag_name:'v1',draft:false,prerelease:false,assets:[]});
        },
      };
    });
    await page.reload();
    const byText = text => page.getByText(text,{exact:true});
    await click('#model');
    await byText('Magpie 局域网').click();
    await page.getByLabel('喜鹊局域网地址').fill('192.168.20.10');
    await page.getByLabel('喜鹊网关密钥').fill('test-key-only');
    await page.setViewportSize({width:800,height:240});
    await page.waitForFunction(() => {
      const input = document.activeElement.getBoundingClientRect();
      const frame = document.getElementById('panel').getBoundingClientRect();
      return input.top >= frame.top && input.bottom <= frame.bottom;
    });
    await page.setViewportSize({width:340,height:640});
    await byText('读取喜鹊模型').click();
    await page.getByLabel('搜索喜鹊模型').fill('DeepSeek');
    assert.equal(await loc('.modelChoice').count(),1);
    await loc('.modelChoice').click();
    await byText('保存设置').click();
    await page.reload();
    assert.equal(await loc('#route').innerText(),'auto/deepseek-v4.1-flash');
    assert(!await page.evaluate(() => JSON.stringify(localStorage).includes('test-key-only')));
    await click('#model'); await click('#manageModels');
    await byText('兼容接口').click();
    assert.equal(await loc('#panel input[type=url]').inputValue(),'https://api.deepseek.com/v1');
    await byText('Magpie 局域网').click();
    assert.equal(await page.getByLabel('喜鹊网关密钥').inputValue(),'');
    await page.getByLabel('喜鹊局域网地址').fill('192.168.20.11');
    await byText('读取喜鹊模型').click();
    assert.match(await loc('#warning').innerText(),/先填写喜鹊网关密钥/);
    await click('#close');
    await click('#workspace');
    await byText('GitHub 版本').click();
    await byText('查正式版').click();
    await page.getByText(/v1 · 正式版/).waitFor();
    await check();
    console.log('PASS Magpie selection, scoped credential reuse, GitHub workbench (mock native bridge).');
    console.log(
      'PASS mock stream, tools, file/diagram, session persistence, no key in storage, phone layout.'
    );
  } finally {
    await browser.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
