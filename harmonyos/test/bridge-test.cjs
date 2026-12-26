const { chromium } = require('playwright'),
  assert = require('node:assert/strict'),
  path = require('path');
const { pathToFileURL } = require('url');
(async () => {
  require('node:fs').mkdirSync('test-results', { recursive: true });
  const { makeServer } = await import('../desktop/server.mjs');
  let checked = false;
  const server = makeServer({
    token: '1234567891',
    runner: async (p, { ask, emit }) => {
      assert.equal(p.text, '开始电脑任务');
      emit({ type: 'accepted' });
      const val = await ask({ type: 'approve', title: 'write', detail: '保存笔记' });
      assert.equal(val, true);
      checked = true;
      emit({ type: 'text', text: '电脑任务完成。' });
    },
  });
  await new Promise((r, j) => server.on('error', j).listen(39617, '127.0.0.1', r));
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
    page.setDefaultTimeout(4500);
    const errors = [];
    page.on('pageerror', (e) => {
      errors.push(e);
      console.log(e);
    });
    page.on('console', (m) => {
      if (m.type() === 'error') console.log('browser:', m.text().slice(0, 300));
    });
    const loc = (s) => page.locator(s),
      click = async (s) => loc(s).click(),
      fill = async (s, v) => loc(s).fill(v);
    await page.goto('http://127.0.0.1:39617/');
    await page.screenshot({ path: 'test-results/pc.png' });
    await click('#enginePair');
    await page.getByLabel('电脑窗口中的').fill('1234567891');
    await page.getByLabel('DeepSeek API 密钥').fill('demo-only');
    await click('#panel>.primary');
    await fill('#draft', '开始电脑任务');
    await click('#send');
    await click('#accept');
    await page.getByText('允许电脑执行 write？').waitFor();
    await click('#accept');
    await page.getByText('电脑任务完成。', { exact: false }).waitFor();
    assert(checked);
    assert.equal(errors.length, 0);
    console.log('PASS 真实回环服务 + 浏览器：配对 / 首次告知 / 逐次审批 / 响应展示');
    const phone = await browser.newPage({ viewport: { width: 390, height: 844 }, isMobile: true });
    phone.setDefaultTimeout(4500);
    phone.on('pageerror', (e) => errors.push(e));
    await phone.addInitScript(() => {
      let n = 0;
      globalThis.NovaHost = {
        complete(id, url, key, body) {
          const json = JSON.parse(body);
          if (!json.stream) throw Error('expected stream');
          const enc = new TextEncoder();
          const frames =
            n++ === 0
              ? 'data: {"choices":[{"delta":{"content":"你好，鸿蒙"}}]}\n\ndata: [DONE]\n\n'
              : JSON.stringify({
                  choices: [{ message: { role: 'assistant', content: '兼容 JSON 回复' } }],
                });
          setTimeout(() => {
            for (const b of enc.encode(frames)) onSugarChunk(id, btoa(String.fromCharCode(b)));
            onSugarReply(id, true, '');
          }, 5);
        },
        cancel(id) {},
        pickFile(id) {
          setTimeout(
            () => onSugarReply(id, true, JSON.stringify({ name: '文档.md', text: '一二三' })),
            5
          );
        },
      };
    });
    await phone.goto(pathToFileURL(path.resolve('entry/src/main/resources/rawfile/index.html')).href);
    await phone.click('#model');
    await phone.fill('#panel input[type=password]', 'DEMO');
    await phone.click('#panel>.primary');
    await phone.click('#files');
    await phone.getByText('＋ 导入文本文件或图片').click();
    await phone.locator('#attachment').waitFor();
    await phone.fill('#draft', '第一次');
    await phone.click('#send');
    await phone.getByText('你好，鸿蒙').waitFor();
    await phone.fill('#draft', '第二次');
    await phone.click('#send');
    await phone.getByText('兼容 JSON 回复').waitFor();
    assert.equal(errors.length, 0);
    console.log('PASS 模拟 NovaHost：选文件 + 单字节切分 SSE + JSON 返回');
  } finally {
    await browser.close();
    server.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
