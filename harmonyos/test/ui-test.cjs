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
                text: '思考',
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
          : { content: '文件和画布已经准备好了。' };
      return route.fulfill({
        headers: { 'Content-Type': 'text/event-stream', 'Access-Control-Allow-Origin': '*' },
        body: 'data: ' + JSON.stringify({ choices: [{ delta }] }) + '\n\ndata: [DONE]\n\n',
      });
    });
    await page.goto(pathToFileURL(path.resolve('entry/src/main/resources/rawfile/index.html')).href);
    await check();
    await page.screenshot({ path: 'test-results/nova.png' });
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
    await click('#canvas');
    await loc('.diagram svg').waitFor();
    await page.screenshot({ path: 'test-results/canvas.png' });
    await click('#close');
    await click('#files');
    await page.getByText('提纲.md', { exact: true }).click();
    assert.match(await loc('.editbox').inputValue(), /第一步/);
    await click('#close');
    await click('#new');
    await click('#history');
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
    await click('#new');
    await check();
    await page.screenshot({ path: 'test-results/dark.png' });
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
