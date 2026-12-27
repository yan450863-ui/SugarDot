// Exercise the bundled ArkWeb UI across a real page reload, with a presence-only native test double.
const { chromium } = require('playwright');
const { pathToFileURL } = require('node:url');
const assert = require('node:assert/strict');
const url = pathToFileURL(
  require('node:path').resolve('entry/src/main/resources/rawfile/index.html')
).href;
(async () => {
  const browser = await chromium.launch({
    executablePath: process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe',
  });
  try {
    const p = await browser.newPage({
      viewport: { width: 360, height: 780 },
      isMobile: true,
      hasTouch: true,
    });
    const errors = [];
    p.on('pageerror', (e) => errors.push(e.message));
    p.setDefaultTimeout(4500);
    await p.route(/^https?:/, (r) => {
      errors.push('unexpected network request');
      return r.abort();
    });
    await p.addInitScript(() => {
      let phase = 'off';
      window.NovaHost = {
        studyBackend: () => 'system',
        studyAvailability: () => 'available',
        studyAISession: () => phase !== 'off',
        studyControl(id, cmd) {
          if (cmd === 'stop') phase = 'off';
          setTimeout(() => onSugarReply(id, true, phase), 0);
        },
        studyBeginAI(id, url, key, model, source) {
          window.check = [url === sessionStorage.mockAddress, key === '', model, source];
          phase = 'ready';
          setTimeout(() => onSugarReply(id, true, phase), 0);
        },
        modelKey(op, url, value) {
          if (op === 'clear') {
            sessionStorage.removeItem('mockAddress');
            return 'empty';
          }
          if (op === 'save') {
            if (value !== 'temporary-synthetic-only') return 'error';
            sessionStorage.mockAddress = url;
          }
          return sessionStorage.mockAddress === url ? 'ready' : 'empty';
        },
      };
    });
    const click = (name) => p.getByRole('button', { name, exact: true }).click();
    const key = p.getByLabel('API 密钥', { exact: true });
    await p.goto(url);
    await p.click('#studyStart');
    await click('设置识题模型');
    assert(await p.getByLabel('在本机安全保存密钥').isChecked());
    await key.fill('save-error');
    await click('保存设置');
    await p.locator('#warning', { hasText: '未能保存' }).waitFor();
    await key.fill('temporary-synthetic-only');
    await click('保存设置');
    await p.getByText('开启闪控球', { exact: true }).waitFor();
    assert(
      !(await p.evaluate(() => JSON.stringify(localStorage) + JSON.stringify(sessionStorage))).includes(
        'temporary-synthetic-only'
      )
    );
    await p.reload();
    await p.click('#studyStart');
    assert.match(await p.locator('.ballPanel').innerText(), /密钥已在本机保存/);
    await click('更换模型');
    assert.equal(await key.inputValue(), '');
    assert.match(await key.getAttribute('placeholder'), /已安全保存/);
    await p.getByLabel('模型名称', { exact: true }).fill('new-model');
    await click('保存设置');
    await click('开启闪控球');
    await p.click('#accept');
    await p.getByText('智能识题 · 已就绪').waitFor();
    assert.deepEqual(await p.evaluate(() => window.check), [true, true, 'new-model', 'screen']);
    await click('关闭闪控球');
    await click('更换模型');
    await p.getByLabel(/兼容 Chat Completions/).fill('https://different.test/v1');
    await click('保存设置');
    await p.locator('#warning', { hasText: '请填写模型名和 API 密钥' }).waitFor();
    await click('清除已保存密钥');
    await p.reload();
    await p.click('#studyStart');
    await click('设置识题模型');
    assert.equal(await key.inputValue(), '');
    assert.doesNotMatch(await key.getAttribute('placeholder'), /已安全保存/);
    await key.fill('temporary-synthetic-only');
    await p.getByLabel('在本机安全保存密钥').uncheck();
    await click('保存设置');
    await p.getByText('开启闪控球', { exact: true }).waitFor();
    await p.reload();
    await p.click('#studyStart');
    await click('设置识题模型');
    assert.equal(await key.inputValue(), '');
    assert(!(await p.getByLabel('在本机安全保存密钥').isChecked()));
    assert.deepEqual(errors, []);
    const address = p.getByLabel(/兼容 Chat Completions/);
    await address.fill('https://relay.test/v1/responses');
    await key.fill('temporary-synthetic-only');
    await click('保存设置');
    await p.locator('#warning', { hasText: 'Chat Completions' }).waitFor();
    await address.fill('https://relay.test');
    assert.equal(await key.inputValue(), '');
    await p.getByText('请求地址：https://relay.test/v1/chat/completions', { exact: true }).waitFor();
    await p.getByLabel('模型名称', { exact: true }).fill('gpt-vision-alias');
    await key.fill('temporary-synthetic-only');
    await p.getByLabel('在本机安全保存密钥').check();
    await click('保存设置');
    const vision = p.getByLabel('AI 看图 · 发送截图');
    await vision.check();
    const precheck = p.getByLabel('发图前先在本机识字预检');
    await precheck.check();
    assert.match(await p.locator('.ballPanel').innerText(), /填空/);
    await click('更换模型');
    assert.equal(await address.inputValue(), 'https://relay.test/v1');
    await address.fill('https://relay.test/v1/chat/completions/');
    await click('保存设置');
    assert(await vision.isChecked());
    assert(await precheck.isChecked());
    await click('开启闪控球');
    const details = await p.locator('#details').innerText();
    assert.match(details, /relay.test/);
    assert.match(details, /gpt-vision-alias/);
    assert.match(details, /94%/);
    assert.match(details, /多题/);
    assert.match(details, /翻页/);
    assert.doesNotMatch(details, /temporary-synthetic-only|图片及识别文字/);
    await p.click('#accept');
    await p.getByText('智能识题 · 已就绪').waitFor();
    assert.deepEqual(await p.evaluate(() => window.check), [true, true, 'gpt-vision-alias', 'vision']);
    await click('关闭闪控球');
    await p.getByText('闪控球 · 未开启').waitFor();
    assert(!(await vision.isChecked()));
    assert.deepEqual(errors, []);
    console.log(
      'PASS 模拟安全存储：保存失败、保存成功、重启、留空更改模型、原生启球不回传、切换地址、清除、仅本次使用、OpenAI 中转地址补全、确认看图与关闭复位。'
    );
  } finally {
    await browser.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
