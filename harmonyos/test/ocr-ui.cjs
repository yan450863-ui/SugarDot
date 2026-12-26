const { chromium } = require('playwright');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const url = (name) => pathToFileURL(path.resolve(name)).href;
const root = 'entry/src/main/resources/rawfile/';
const sample = fs.readFileSync('ocr/sample.png');
const btn = (p, name) => p.getByRole('button', { name, exact: true });
const input = (p) => p.getByLabel('核对题目和选项');
const click = (p, name) => btn(p, name).click();
const done = (p) => btn(p, '停止').waitFor({ state: 'hidden' });
const choose = async (p, files, replace = false) => {
  const pending = p.waitForEvent('filechooser');
  await click(p, '本机选图识字');
  if (replace) await p.click('#accept');
  const chooser = await pending;
  assert(chooser.isMultiple());
  await chooser.setFiles(files);
  await done(p);
};
const checkText = (value) => {
  assert.match(value, /正方形的边长是\s*6\s*厘米.*面积是多少/);
  assert.deepEqual(
    value
      .split('\n')
      .slice(1)
      .map((item) => item.replace(/\s/g, '')),
    ['A.12平方厘米', 'B.24平方厘米', 'C.36平方厘米', 'D.48平方厘米']
  );
};
(async () => {
  const browser = await chromium.launch({
    executablePath:
      process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe',
    args: ['--disable-background-networking', '--no-first-run'],
  });
  const errors = [],
    network = [];
  const open = async () => {
    const p = await browser.newPage({
      viewport: { width: 390, height: 844 },
      isMobile: true,
      hasTouch: true,
      deviceScaleFactor: 1.5,
    });
    p.setDefaultTimeout(18000);
    p.on('pageerror', (e) => errors.push(e.message));
    p.on('request', (r) => {
      if (/^https?:/i.test(r.url())) network.push(r.url());
    });
    await p.route(/^https?:/, (r) => r.abort());
    return p;
  };
  try {
    fs.mkdirSync('test-results', { recursive: true });
    const p = await open();
    await p.goto(url(process.argv[2] || 'ocr.html'));
    assert.equal(await input(p).inputValue(), '');
    await p.locator('.studyReader summary').click();
    assert(await p.locator('.studyReader img').isVisible());
    await p.locator('.studyReader summary').click();
    await click(p, '用样图试识字');
    await done(p);
    const first = await input(p).inputValue();
    checkText(first);
    await p.screenshot({ path: 'test-results/ocr.png' });
    await click(p, '用样图试识字');
    await p.click('#deny');
    assert.equal(await input(p).inputValue(), first);
    await click(p, '用样图试识字');
    await p.click('#accept');
    await click(p, '停止');
    await done(p);
    assert.equal(await input(p).inputValue(), first);
    assert.match(await p.locator('#warning').innerText(), /已停止/);
    await choose(
      p,
      [{ name: 'bad.png', mimeType: 'image/png', buffer: Buffer.from('not an image') }],
      true
    );
    assert.equal(await input(p).inputValue(), first);
    assert.match(await p.locator('#warning').innerText(), /仅支持/);
    await choose(
      p,
      Array.from({ length: 11 }, (_, i) => ({
        name: `${i}.png`,
        mimeType: 'image/png',
        buffer: sample,
      })),
      true
    );
    assert.match(await p.locator('#warning').innerText(), /最多选 10 张/);
    assert.equal(await input(p).inputValue(), first);
    await click(p, '清空');
    await choose(p, ['ocr/sample.png']);
    assert.equal(await input(p).inputValue(), first);
    await choose(
      p,
      [
        { name: '1.png', mimeType: 'image/png', buffer: sample },
        { name: '2.png', mimeType: 'image/png', buffer: sample },
      ],
      true
    );
    assert.equal(await input(p).inputValue(), first + '\n\n' + first);
    await click(p, '设置 AI 模型');
    await p.getByLabel('API 密钥', { exact: true }).fill('example-for-test');
    await click(p, '保存设置');
    await click(p, 'AI 连练 · 自动讲解并翻页');
    await p.click('#deny');
    assert.equal(await input(p).inputValue(), first + '\n\n' + first);
    assert.doesNotMatch(
      await p.evaluate(() => JSON.stringify(localStorage) + JSON.stringify(sessionStorage)),
      /正方形|平方厘米|example-for-test/
    );
    await p.setViewportSize({ width: 320, height: 590 });
    await p.emulateMedia({ colorScheme: 'dark' });
    assert(await p.locator('#sheet').evaluate((d) => d.scrollWidth <= d.clientWidth + 1));
    await click(p, '返回智能体');
    await p.click('#studyStart');
    await click(p, '识别我的题');
    assert.equal(await input(p).inputValue(), '');
    console.log(
      'OCR: real Chinese sample + chooser, batch limit, stop, rejection, no retained text, compact layout OK'
    );
    const n = await open();
    const files = ['reader.wasm', 'chi_sim.traineddata'];
    await n.addInitScript(
      ({ assets, image, size }) => {
        window.resources = new Set();
        window.sends = 0;
        window.NovaHost = {
          studyBackend: () => 'worker',
          guestChunk(name, offset) {
            resources.add(name);
            return assets[name].slice((offset / 3) * 4, ((offset + 98304) / 3) * 4);
          },
          studyControl(id, action) {
            if (action === 'status') return onSugarReply(id, true, 'review');
            if (['take', 'file', 'batch'].includes(action)) {
              const count = action === 'batch' ? 2 : 1;
              for (let i = 0; i < count; i++)
                for (let j = 0; j < image.length; j += 16384)
                  onSugarChunk(id, image.slice(j, j + 16384));
              onSugarReply(
                id,
                true,
                window.truncate
                  ? String(size + 1)
                  : count === 2
                    ? JSON.stringify([size, size])
                    : String(size)
              );
              if (action === 'take') onStudyState('ready');
              return;
            }
            throw Error('unknown');
          },
          complete() {
            sends++;
          },
          cancel() {},
        };
      },
      {
        assets: Object.fromEntries(
          files.map((f) => [f, fs.readFileSync(root + 'guest/' + f).toString('base64')])
        ),
        image: sample.toString('base64'),
        size: sample.length,
      }
    );
    await n.goto(url(root + 'index.html'));
    await n.click('#studyStart');
    await click(n, '识别我的题');
    await click(n, '取图本机识字');
    await done(n);
    assert.equal(await input(n).inputValue(), first);
    assert.deepEqual(await n.evaluate(() => [...resources]), files);
    await click(n, '清空');
    await click(n, '多张识字');
    await done(n);
    assert.equal(await input(n).inputValue(), first + '\n\n' + first);
    await n.evaluate(() => (window.truncate = true));
    await click(n, '本机选图识字');
    await n.click('#accept');
    await done(n);
    assert.match(await n.locator('#warning').innerText(), /传输不完整/);
    assert.equal(await input(n).inputValue(), first + '\n\n' + first);
    assert.equal(await n.evaluate(() => sends), 0);
    await click(n, '返回智能体');
    await n.evaluate(() => {
      NovaHost.studyAvailability = () => 'restricted';
      NovaHost.studyControl = (id, action) => onSugarReply(id, true, 'off');
      onStudyState('off');
    });
    await n.click('#studyStart');
    await click(n, '识别我的题');
    await n.getByText('当前签名没有闪控球授权', { exact: true }).waitFor();
    assert.equal(await btn(n, '开启闪控球').isVisible(), false);
    assert(await btn(n, '本机选图识字').isVisible());
    assert.deepEqual(network, []);
    assert.deepEqual(errors, []);
    console.log(
      'OCR: native adapter mock + real WASM and images, segmented transfer, batch boundaries, corrupt length, zero HTTP OK'
    );
  } finally {
    await browser.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
