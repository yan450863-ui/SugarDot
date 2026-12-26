const { chromium } = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
(async () => {
  const browser = await chromium.launch({
    executablePath:
      process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe',
    headless: true,
    args: ['--disable-background-networking', '--no-first-run'],
  });
  try {
    const url = pathToFileURL(path.resolve('entry/src/main/resources/rawfile/index.html')).href;
    const page = await browser.newPage({
      viewport: { width: 328, height: 512 },
      isMobile: true,
      hasTouch: true,
      deviceScaleFactor: 1.5,
    });
    const errors = [];
    page.on('pageerror', (e) => {
      errors.push(e);
      console.error(e);
    });
    page.setDefaultTimeout(5000);
    await page.addInitScript(() => {
      window.sent = [];
      window.shots = 0;
      window.transfers = [];
      window.NovaHost = {
        snapshotOnce(id) {
          window.shots++;
          const source = document.createElement('canvas');
          source.width = 320;
          source.height = 460;
          const g = source.getContext('2d');
          g.fillStyle = '#ff1234';
          g.fillRect(0, 0, 320, 460);
          g.fillStyle = '#0c98af';
          g.fillRect(50, 50, 220, 360);
          const bytes = source.toDataURL('image/jpeg').split(',')[1];
          setTimeout(() => {
            onSugarChunk(id, bytes);
            onSugarReply(id, true, String(atob(bytes).length));
          }, 0);
        },
        complete(id, url, key, body) {
          window.sent.push(JSON.parse(body));
          const message = { role: 'assistant', content: '这是练习讲解。' };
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
          }, 0);
        },
        handoff(id, ...args) {
          window.transfers.push(args);
          setTimeout(() => onSugarReply(id, true, '已请求面板'), 0);
        },
        cancel() {},
      };
    });
    await page.goto(url);
    const click = (t) => page.getByRole('button', { name: t, exact: true }).click();
    const result = page.locator('.compAnswer');
    const enter = (value) => page.fill('#compText', value);
    const fit = async () =>
      assert(
        await page.evaluate(() => document.querySelector('#sheet').scrollWidth <= innerWidth + 1)
      );
    await page.click('#model');
    await page.getByLabel('API 密钥', { exact: true }).fill('test-key-only');
    await click('保存设置');
    await page.click('#companion');
    assert.equal(await page.getByRole('button', { name: '截一次' }).count(), 0);
    await page.click('#close');
    await page.evaluate(() => {
      onCompanionMode(true);
    });
    await page.locator('.compBadge', { hasText: '系统悬浮窗' }).waitFor();
    await fit();
    assert.equal(await page.evaluate(() => shots), 0);
    await enter('定义\n定义\n举例');
    await click('整理笔记');
    assert.equal(await result.innerText(), '□ 定义\n□ 举例');
    await click('驾考宝典');
    await enter('标识易混\n注意形状和颜色');
    await click('错题卡');
    assert.match(await result.innerText(), /明天复习/);
    await click('安排复习');
    await page.click('#deny');
    assert.equal(await page.evaluate(() => transfers.length), 0);
    await click('安排复习');
    await page.click('#accept');
    await page.getByText('已请求面板').waitFor();
    const event = await page.evaluate(() => transfers[0]);
    assert.equal(event[0], 'calendar');
    assert.equal(event[4] - event[3], 900000);
    await click('我的世界');
    await enter('128 -81');
    await click('坐标换算');
    assert.match(await result.innerText(), /X 16 +Z -11/);
    await fit();
    await page.screenshot({ path: 'test-results/companion.png' });
    await click('抖音');
    await enter('分享 https://v.douyin.com/abc_X/?a=123');
    await click('提取链接');
    assert.equal(await result.innerText(), 'https://v.douyin.com/abc_X/');
    assert.equal(await page.evaluate(() => transfers.length), 1);
    await click('尝试打开视频');
    await page.click('#accept');
    await page.waitForFunction(() => window.transfers.length === 2);
    assert.deepEqual(await page.evaluate(() => transfers[1]), [
      'appLink',
      'https://v.douyin.com/abc_X/',
      '',
      0,
      0,
    ]);
    await click('学习通');
    await enter('整理这一段');
    await click('截一次');
    const canvas = page.locator('.compShot');
    await canvas.waitFor();
    await click('问小点');
    assert.equal(await page.evaluate(() => sent.length), 0);
    await canvas.scrollIntoViewIfNeeded();
    const box = await canvas.boundingBox();
    await page.mouse.move(box.x + box.width * 0.25, box.y + box.height * 0.25);
    await page.mouse.down();
    await page.mouse.move(box.x + box.width * 0.75, box.y + box.height * 0.75, { steps: 6 });
    await page.mouse.up();
    await click('问小点');
    await page.waitForSelector('.compConfirm');
    await page.click('#deny');
    assert.equal(await page.evaluate(() => sent.length), 0);
    await click('问小点');
    await page.click('#accept');
    await page.getByText('这是练习讲解。', { exact: true }).waitFor();
    const message = await page.evaluate(() => sent[0]);
    assert.equal(message.tools, undefined);
    assert.equal(message.messages.length, 2);
    assert(!JSON.stringify(message).includes('标识易混'));
    assert(!JSON.stringify(message).includes('abc_X'));
    const im = message.messages[1].content[1].image_url.url;
    const [width, height, red, green] = await page.evaluate(async (data) => {
      const img = new Image();
      img.src = data;
      await img.decode();
      const c = document.createElement('canvas');
      const ctx = c.getContext('2d');
      ctx.drawImage(img, 0, 0);
      const [r, g] = ctx.getImageData(1, 1, 1, 1).data;
      return [img.width, img.height, r, g];
    }, im);
    assert(Math.abs(width - 160) < 6 && Math.abs(height - 230) < 6 && red < 40 && green > 120);
    assert.equal(await canvas.count(), 0);
    assert(
      !(await page.evaluate(() =>
        /data:image|整理这一段|test-key-only/.test(JSON.stringify(localStorage))
      ))
    );
    await click('随屏阅读');
    await click('大字');
    assert.equal(await page.locator('.compReading').innerText(), '这是练习讲解。');
    assert.equal(await page.locator('#compText').count(), 0);
    assert.equal(await page.evaluate(() => sent.length), 1);
    await page.click('#close');
    await page.click('#quickCompanion');
    await click('截一次');
    await canvas.waitFor();
    await page.evaluate(() => onCompanionMode(false));
    assert.equal(await canvas.count(), 0);
    await page.setViewportSize({ width: 520, height: 296 });
    await fit();
    await page.click('#close');
    const standalone = await browser.newPage({
      viewport: { width: 390, height: 844 },
      isMobile: true,
    });
    await standalone.goto(url);
    await standalone.click('#companion');
    assert.equal(await standalone.locator('.compBadge').innerText(), '网页模式');
    assert.equal(await standalone.getByRole('button', { name: '截一次' }).count(), 0);
    assert.deepEqual(errors, []);
    console.log(
      'PASS 随屏助手：四个快捷工具、小窗切换、移动布局、单次截取替身、框选像素核对、拒绝、确认、无历史与工具、离开清图、网页降级'
    );
  } finally {
    await browser.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
