// Offline layout and privacy check. Seed only local history, never emulate a network reply.
const { chromium } = require('playwright');
const assert = require('node:assert/strict');
const { mkdirSync } = require('node:fs');
const { resolve, join } = require('node:path');
const { pathToFileURL } = require('node:url');
(async () => {
  const out = resolve(process.argv[2] || 'test-results');
  mkdirSync(out, { recursive: true });
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH, headless: true });
  try {
    const page = await browser.newPage({ viewport: { width: 360, height: 780 }, isMobile: true, hasTouch: true });
    const errors = [];
    page.setDefaultTimeout(2800);
    page.on('pageerror', e => { errors.push(e.message); console.error(e.stack); });
    await page.route(/^https?:/, route => { errors.push('Unexpected request'); route.abort(); });
    await page.addInitScript(() => {
      const s = { id: 'local', title: '窄屏测试 · 只读查看工作区内的文本文件', mode: 'agent', canvas: [],
        draft: '保留草稿', files: [{ name: 'src/说明.html', text: '<script>throw 1</script>' }],
        messages: [{ role: 'user', content: '查看工作区' }, { role: 'assistant', content: '离线界面检查。',
          trace: { state: 'done', duration: 2000, events: [{ kind: 'model', duration: 2000, input: 800, output: 100 }] } }] };
      localStorage.setItem('sugardot.harmony.v1', JSON.stringify({ privacy: true, sessions: [s], current: s.id }));
    });
    await page.goto(pathToFileURL(resolve('entry/src/main/resources/rawfile/index.html')).href);
    const tap = text => page.getByText(text, { exact: true }).first().click();
    const shot = async name => {
      await page.locator('#sheet').evaluate(node => Promise.all(node.getAnimations().map(anim => anim.finished)));
      assert.deepEqual(errors, []);
      assert(await page.evaluate(() => ['shell','panel','feed'].every(id => {
        const el = document.getElementById(id); return el.scrollWidth <= el.clientWidth + 2;
      })), 'Horizontal overflow on ' + name);
      await page.screenshot({ path: join(out, 'host-' + name + '.png') });
    };
    const before = await page.evaluate(() => JSON.stringify(localStorage));
    assert.deepEqual(await page.locator('header button').evaluateAll(nodes => nodes.map(n => n.id)),
      ['history', 'workspace', 'permission', 'context', 'browser']);
    const metrics = await page.locator('.usageLine strong').allTextContents();
    assert.deepEqual(metrics, ['800', '100', '?', '≈50.0 token/s']);
    await shot('chat');
    await page.click('#workspace'); await shot('workspace');
    await tap('最近回复'); await tap('工作区文件'); await tap('src/'); await tap('说明.html');
    assert.equal(await page.locator('.textPreview').textContent(), '<script>throw 1</script>');
    assert.equal(await page.locator('#panel textarea,#panel input,#panel script').count(), 0);
    await shot('file');
    for (let i = 0; i < 3; i++) await page.click('#panelBack');
    await tap('版本与更新');
    assert.equal(await page.locator('.releaseBox .panelLink').count(), 2);
    await tap('测试版');
    assert.equal(await page.locator('.releaseBox .panelLink').count(), 1);
    assert.doesNotMatch(await page.locator('#panel').innerText(), /AtomGit|\.apk|\.hap/i);
    await page.click('#close'); await page.click('#history'); await shot('history');
    await page.click('#close'); await page.click('#browser');
    await page.locator('#panel input').fill('file:///etc/hosts'); await tap('浏览网页');
    assert.match(await page.locator('#warning').innerText(), /HTTPS/);
    await page.click('#close');
    assert.equal(await page.inputValue('#draft'), '保留草稿');
    assert.equal(await page.evaluate(() => JSON.stringify(localStorage)), before);
    assert.deepEqual(errors, []);
    console.log('PASS offline narrow layout, session metrics, both drawers, text-only preview, channels, URL rejection and unchanged storage. No network.');
  } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
