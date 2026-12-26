const { chromium } = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const url = (name) => pathToFileURL(path.resolve(name)).href;
const testUrl = url(process.argv[2] || 'study.html');
const hostUrl = url('entry/src/main/resources/rawfile/index.html');
require('node:fs').mkdirSync('test-results', { recursive: true });
const sizes = {
  viewport: { width: 390, height: 844 },
  isMobile: true,
  hasTouch: true,
  deviceScaleFactor: 1.5,
};
const click = (p, name) => p.getByRole('button', { name, exact: true }).click();
async function fit(p) {
  assert(
    await p.locator('#sheet').evaluate((d) => d.scrollWidth <= d.clientWidth + 1),
    'sheet wider than screen'
  );
}
(async () => {
  const b = await chromium.launch({
    executablePath:
      process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe',
    args: ['--disable-background-networking', '--no-first-run'],
  });
  try {
    const errors = [],
      network = [];
    async function open() {
      const p = await b.newPage(sizes);
      p.setDefaultTimeout(4500);
      p.on('pageerror', (e) => {
        errors.push(e);
        console.error(e);
      });
      p.on('request', (r) => {
        if (/^https?:/.test(r.url())) network.push(r.url());
      });
      await p.route('https://**/*', (r) => r.abort());
      return p;
    }
    const p = await open();
    await p.clock.install();
    await p.goto(testUrl);
    await p.locator('.studyDot').waitFor();
    assert.equal(await p.locator('#title').textContent(), '小点识题');
    const count = () => p.locator('.studyHead span').innerText();
    assert.equal(await count(), '01 / 06');
    await fit(p);
    const dot = await p.locator('.studyDot').boundingBox();
    await p.mouse.move(dot.x + 23, dot.y + 20);
    await p.mouse.down();
    await p.mouse.move(44, dot.y + 20, { steps: 4 });
    await p.mouse.up();
    assert.equal(await p.locator('.studyDock').getAttribute('data-side'), 'left');
    assert.equal(await p.locator('.studyExplain').count(), 0);
    await p.mouse.move(44, dot.y + 20);
    await p.mouse.down();
    await p.mouse.move(302, dot.y + 20, { steps: 3 });
    await p.mouse.up();
    assert.equal(await p.locator('.studyDock').getAttribute('data-side'), 'right');
    await p.clock.fastForward(500);
    await p.locator('.studyDot').tap();
    assert.match(await p.locator('.studyExplain').innerText(), /参考答案 · B[\s\S]+0\.75/);
    assert.equal(await p.locator('.yes b').innerText(), '45 千米');
    await p.screenshot({ path: 'test-results/study.png' });
    await p.locator('.studyDot').tap();
    assert.equal(await count(), '02 / 06');
    await p.locator('.studyOption').nth(1).tap();
    assert.equal(await p.locator('.no').count(), 1);
    await click(p, '下一题');
    await click(p, '自动演示');
    await p.clock.fastForward(2100);
    assert.match(await p.locator('.studyExplain').innerText(), /参考答案 · C/);
    await click(p, '暂停演示');
    await p.clock.fastForward(8000);
    assert.equal(await count(), '03 / 06');
    await click(p, '自动演示');
    await p.clock.fastForward(6000);
    assert.equal(await count(), '04 / 06');
    await p.clock.fastForward(2000);
    await p.clock.fastForward(6000);
    assert.equal(await count(), '05 / 06');
    await click(p, '暂停演示');
    await p.locator('.studyOption').nth(1).click();
    await click(p, '下一题');
    await click(p, '查看小结');
    assert.match(await p.locator('.studyEnd').innerText(), /自己作答 2 题 · 答对 1 题/);
    await click(p, '只练错题');
    assert.equal(await count(), '01 / 01');
    assert.match(await p.locator('.studyQuestion h3').innerText(), /火车/);
    await click(p, '导入题库');
    await click(p, '开始练习');
    await p.getByText('请粘贴题目', { exact: false }).waitFor();
    await click(p, '填入格式示例');
    const input = p.locator('.studyBody textarea');
    const sample = await input.inputValue();
    await input.fill(sample.replace('答案：B', '答案：F'));
    await click(p, '开始练习');
    await p.getByText('第 1 题格式不完整', { exact: false }).waitFor();
    await input.fill(sample + '\n\n' + sample.replace('下列', '<b>下列</b>'));
    await click(p, '开始练习');
    assert.equal(await count(), '01 / 02');
    await click(p, '自动演示');
    await p.clock.fastForward(2000);
    await p.clock.fastForward(6000);
    assert.equal(await count(), '02 / 02');
    assert.equal(await p.locator('.studyQuestion h3 b').count(), 0);
    await p.clock.fastForward(2000);
    await p.clock.fastForward(6000);
    assert.match(await p.locator('.studyEnd').innerText(), /自己作答 0 题/);
    await click(p, '从头再来');
    await click(p, '自动演示');
    await click(p, '识别我的题');
    await p.clock.fastForward(6000);
    assert.match(await p.locator('.studyBody').innerText(), /网页不能悬浮/);
    assert.equal(await p.getByText('开启闪控球').count(), 0);
    await p.emulateMedia({ colorScheme: 'dark' });
    await p.setViewportSize({ width: 568, height: 320 });
    await fit(p);
    await click(p, '随堂练习');
    assert.equal(await count(), '01 / 02');
    assert.equal(await p.locator('.studyExplain').count(), 0);
    await fit(p);
    await click(p, '识别我的题');
    await click(p, '图片讲题');
    assert.equal(await p.locator('#title').innerText(), '图片讲题');
    assert(!(await p.locator('.compTabs').isVisible()));
    await p.click('#close');
    await p.click('#studyStart');
    await click(p, '自动演示');
    await click(p, '返回智能体');
    await p.clock.fastForward(9000);
    assert(!(await p.locator('#sheet').isVisible()));
    await p.click('#studyStart');
    assert.equal(await count(), '01 / 06');
    await p.setViewportSize({ width: 320, height: 580 });
    await fit(p);
    const n = await open();
    const hostSetup = (directOnly) => {
      window.calls = [];
      window.sent = [];
      window.loadedDeck = '';
      let state = 'off',
        denied = true;
      window.NovaHost = {
        studyBackend() { return directOnly === 'partner' ? 'partner' : directOnly ? 'direct' : 'system'; },
        studyDirectStatus() { window.directChecks = (window.directChecks || 0) + 1; return window.directState || 'missing'; },
        studyAISession(action) {
          if (action === 'vision') return ['vision','visionFast'].includes(window.aiStart?.[3]);
          if (action === 'visionFast') return window.aiStart?.[3] === 'visionFast';
          if (action === 'direct') return window.aiStart?.[3] === 'direct';
          if (action === 'disable') window.enabledAI = false;
          if (action === 'shared') return window.aiStart?.[3] === 'share';
          if (action === 'search') return !!window.aiStart?.[4];
          return !!window.enabledAI;
        },
        studyBeginAI(id, url, key, model, source, search) {
          if (window.rejectScreen && source === 'screen') {
            window.rejectScreen = false;
            return setTimeout(() => onSugarReply(id, false, '请检查截屏授权。'), 0);
          }
          window.enabledAI = true;
          window.aiStart = [url, key === 'unit-test-only', model, source, search];
          state = 'ready';
          setTimeout(() => onSugarReply(id, true, state), 0);
        },
        studyDeck(raw) {
          window.loadedDeck = raw;
          return this.studyDeckSize();
        },
        studyDeckSize() {
          return window.loadedDeck ? window.loadedDeck.split('\n').length : 0;
        },
        studyControl(id, action) {
          calls.push(action);
          setTimeout(() => {
            if (action === 'start' && denied) {
              denied = false;
              return onSugarReply(id, false, '此签名没有华为闪控球授权');
            }
            if (action === 'start') state = 'ready';
            if (action === 'stop') {
              state = 'off';
              window.enabledAI = false;
              window.loadedDeck = '';
            }
            if (action === 'take') {
              state = 'ready';
              onStudyState('ready');
              return onSugarReply(id, true, '本机截题文字');
            }
            if (action === 'file') return onSugarReply(id, true, '本机图片文字');
            onSugarReply(id, true, state);
          }, 0);
        },
        complete(id, url, key, data) {
          sent.push(JSON.parse(data));
          setTimeout(() => {
            const msg = {
              choices: [
                {
                  message: {
                    role: 'assistant',
                    content: window.testContent || '解释：这是模拟的内容。',
                  },
                },
              ],
            };
            onSugarChunk(
              id,
              btoa(String.fromCharCode(...new TextEncoder().encode(JSON.stringify(msg))))
            );
            onSugarReply(id, true, '');
          }, 0);
        },
        cancel() {},
      };
    };
    const strict = await open();
    await strict.addInitScript(hostSetup,true);
    await strict.goto(hostUrl);
    await strict.click('#studyStart');
    await strict.getByText('闪控球 · 直读不可用').waitFor();
    assert.equal(await strict.locator('.ballBadge').innerText(),'不截图');
    assert.doesNotMatch(await strict.locator('#sheet').innerText(), /导入题库|分享文字|本机题库|截屏识字|手动讲题/);
    await strict.evaluate(()=>{window.directState='enabled';onStudyState('off');});
    await click(strict,'设置识题模型');
    await strict.getByLabel('API 密钥',{exact:true}).fill('unit-test-only');
    await click(strict,'保存设置');
    await click(strict,'开启闪控球');
    assert.match(await strict.locator('#details').innerText(),/不截图/);
    await strict.click('#accept');
    await strict.getByText('智能识题 · 已就绪').waitFor();
    assert.deepEqual(await strict.evaluate(()=>window.aiStart.slice(3)),['direct',false]);
    await strict.evaluate(()=>onStudyState('reading'));
    assert.match(await strict.locator('.ballPanel').innerText(),/直读中/);
    await click(strict,'关闭闪控球');
    assert(!await strict.evaluate(()=>window.calls.includes('start')));
    await strict.close();
    const pair = await open();
    await pair.addInitScript(hostSetup,'partner');
    await pair.addInitScript(()=>{window.directState='enabled';});
    await pair.goto(hostUrl);await pair.click('#studyStart');
    await pair.getByText(/仅限原生练习·联调/).waitFor();
    assert.doesNotMatch(await pair.locator('#sheet').innerText(),/导入题库|分享文字|截屏识字|手动讲题|直读已连接/);
    await click(pair,'设置识题模型');await pair.getByLabel('API 密钥',{exact:true}).fill('unit-test-only');
    await click(pair,'保存设置');await click(pair,'开启闪控球');
    assert.match(await pair.locator('#details').innerText(),/服务域名和搜索状态，不会收到密钥/);
    assert.match(await pair.locator('#details').innerText(),/驾考宝典和学习通尚未接入/);
    await pair.click('#accept');await pair.getByText('智能识题 · 已就绪').waitFor();
    assert.deepEqual(await pair.evaluate(()=>window.aiStart.slice(3)),['direct',false]);
    await fit(pair);await click(pair,'关闭闪控球');await pair.close();
    await n.addInitScript(hostSetup,false);
    await n.addInitScript(() => localStorage.setItem('sugardot.ballDeck.v1', 'B\t旧练习\t1\t2'));
    await n.goto(hostUrl);
    assert(!(await n.locator('#sheet').isVisible()));
    await n.click('#studyStart');
    const selectedMode = () => n.locator('.ballInput [aria-pressed=true]').innerText();
    assert.equal(await selectedMode(), '截屏问 AI');
    assert.equal(await n.evaluate(() => window.directChecks || 0), 0);
    assert.doesNotMatch(await n.locator('#sheet').innerText(), /题库|本机识题|在球上查/);
    assert.match(await n.locator('.ballBadge').innerText(), /截屏/);
    await n.getByRole('button', { name: '设置识题模型' }).waitFor();
    await fit(n);
    await n.screenshot({ path: 'test-results/ball11-start.png' });
    await click(n, '点球直读');
    await n.getByText('闪控球 · 直读不可用').waitFor();
    await n.getByRole('button', { name: '重新检测' }).waitFor();
    assert.equal(await n.locator('textarea.editbox:visible').count(), 0);
    assert.equal(await n.locator('.ballInput [aria-pressed=true]').innerText(), '点球直读');
    assert.match(await n.locator('.ballPanel').innerText(), /未列出/);
    await n.evaluate(() => window.directState = 'disabled');
    await click(n, '重新检测');
    assert.match(await n.locator('.ballPanel').innerText(), /没有开关|无开关/);
    assert.doesNotMatch(await n.locator('.ballPanel').innerText(), /按需自行开启|请在系统设置/);
    assert.equal(await n.getByRole('button',{name:'开启闪控球'}).count(),0);
    assert.equal(await n.getByRole('button',{name:'重新检测'}).count(),0);
    for (const [status, hint] of [['hidden',/隐藏/],['unconfigured',/未登记读取能力/],['unknown',/无法确认/]]) {
      await n.evaluate((s) => {window.directState = s; onStudyState('off');}, status);
      assert.match(await n.locator('.ballPanel').innerText(),hint);
      assert.equal(await n.locator('.ballBadge').innerText(),'不截图');
      assert.deepEqual(await n.evaluate(() => calls), ['status']);
      await fit(n);
    }
    await n.evaluate(() => {window.directState = 'enabled'; onStudyState('off');});
    assert.match(await n.locator('.ballPanel').innerText(), /点一次球/);
    await fit(n);
    await click(n, '随堂练习');
    assert.doesNotMatch(await n.locator('#sheet').innerText(), /在球上查|记住本组题库/);
    await click(n, '闪控球');
    assert.equal(await selectedMode(), '截屏问 AI');
    await n.locator('.manualStudy summary').click();
    const text = n.getByLabel('核对题目和选项');
    await text.fill('原来的输入');
    await click(n, '本机选图识字');
    await n.click('#deny');
    assert.equal(await text.inputValue(), '原来的输入');
    await click(n, '本机选图识字');
    await n.click('#accept');
    await n.waitForFunction(() => document.querySelector('.studyBody textarea').value === '本机图片文字');
    await text.fill('请讲解 7 × 12 的简便算法。');
    await click(n, '设置 AI 模型');
    await n.getByLabel('API 密钥', { exact: true }).fill('unit-test-only');
    await click(n, '保存设置');
    assert.equal(await text.inputValue(), '请讲解 7 × 12 的简便算法。');
    await click(n, '开启闪控球');
    assert.match(await n.locator('#details').innerText(), /api.deepseek.com/);
    assert.match(await n.locator('#details').innerText(), /系统截图/);
    assert.match(await n.locator('#details').innerText(), /图片不上传/);
    assert.doesNotMatch(await n.locator('#details').innerText(), /取一次整屏|载入题库/);
    assert.doesNotMatch(await n.locator('#details').innerText(), /unit-test-only/);
    await n.click('#deny');
    assert.equal(await n.evaluate(() => window.aiStart), undefined);
    await n.evaluate(() => window.rejectScreen = true);
    await click(n, '开启闪控球');
    await n.click('#accept');
    await n.locator('#warning', {hasText:'截屏授权'}).waitFor();
    assert.equal(await selectedMode(), '截屏问 AI');
    assert.equal(await n.evaluate(() => window.aiStart), undefined);
    await click(n, '开启闪控球');
    await n.click('#accept');
    await n.getByText('智能识题 · 已就绪').waitFor();
    assert.deepEqual(await n.evaluate(() => window.aiStart), [
      'https://api.deepseek.com/v1/chat/completions',
      true,
      'deepseek-v4-flash', 'screen', false,
    ]);
    assert.match(await n.locator('.ballBadge').innerText(), /截屏/);
    assert.equal(await n.evaluate(() => window.loadedDeck), '');
    assert(!await n.evaluate(() => calls.includes('start')));
    await n.evaluate(() => onStudyState('matched'));
    await n.getByText('智能识题 · 已显示答案').waitFor();
    assert.equal(n.url(), hostUrl);
    await click(n, '关闭闪控球');
    await n.getByText('闪控球 · 未开启').waitFor();
    await click(n, '点球直读');
    await click(n, '开启闪控球');
    assert.match(await n.locator('#details').innerText(), /不截图/);
    await n.click('#accept');
    await n.getByText('智能识题 · 已就绪').waitFor();
    assert.deepEqual(await n.evaluate(() => window.aiStart.slice(3)), ['direct', false]);
    await click(n, '关闭闪控球');
    await n.getByText('闪控球 · 未开启').waitFor();
    assert.equal(await selectedMode(), '截屏问 AI');
    await n.evaluate(() => window.directState = 'limited');
    await click(n, '点球直读');
    await click(n, '重新检测');
    assert.match(await n.locator('.ballPanel').innerText(), /没有读取权限/);
    assert.equal(await n.evaluate(() => window.enabledAI), false);
    await click(n, '分享文字');
    await click(n, '开启闪控球');
    await n.click('#accept');
    await n.getByText('智能识题 · 已就绪').waitFor();
    assert.deepEqual(await n.evaluate(() => window.aiStart.slice(3)), ['share', false]);
    await n.evaluate(() => window.directState = 'enabled');
    await n.evaluate(() => onStudyState('queued'));
    await n.getByText('智能识题 · 已收题，点球解答').waitFor();
    await click(n, '关闭闪控球');
    await n.getByText('闪控球 · 未开启').waitFor();
    await n.locator('.manualStudy').evaluate((e) => e.open = false);
    await n.locator('#sheet').evaluate((e) => e.scrollTop = 0);
    assert.equal(await selectedMode(), '截屏问 AI');
    for (const [width,height] of [[320,580],[844,390],[390,844]]) {
      await n.setViewportSize({width,height});
      await fit(n);
    }
    const vision=n.getByLabel('AI 看图 · 发送截图');
    assert(!(await vision.isChecked()));await vision.check();await fit(n);
    assert(!(await n.getByLabel('联网搜索').isVisible()));
    const precheck=n.getByLabel('发图前先在本机识字预检');
    assert(await precheck.isVisible());assert(!(await precheck.isChecked()));
    assert.match(await n.locator('.ballPanel').innerText(),/极速直发/);
    await n.screenshot({path:'test-results/ball18-vision.png'});
    await click(n,'开启闪控球');let detail=await n.locator('#details').innerText();
    assert.match(detail,/deepseek-flash/);assert.match(detail,/api.deepseek.com/);assert.match(detail,/94%/);
    assert.doesNotMatch(detail,/仅发送提取|图片不上传|unit-test-only/);
    assert.match(detail,/不做本机识字和隐私预检/);
    const before=await n.evaluate(()=>window.aiStart);await n.click('#deny');assert.deepEqual(await n.evaluate(()=>window.aiStart),before);
    await click(n,'开启闪控球');await n.click('#accept');await n.getByText('智能识题 · 已就绪').waitFor();
    assert.deepEqual(await n.evaluate(()=>window.aiStart.slice(2)),['deepseek-flash','visionFast',false]);
    assert.match(await n.locator('.ballBadge').innerText(),/极速看图/);
    await click(n,'关闭闪控球');await n.getByText('闪控球 · 未开启').waitFor();
    assert(!(await vision.isChecked()));assert(!(await precheck.isVisible()));
    await vision.check();await precheck.check();await fit(n);
    await click(n,'开启闪控球');assert.match(await n.locator('#details').innerText(),/先在本机识字预检/);
    await n.click('#accept');await n.getByText('智能识题 · 已就绪').waitFor();
    assert.deepEqual(await n.evaluate(()=>window.aiStart.slice(2)),['deepseek-flash','vision',false]);
    assert.match(await n.locator('.ballBadge').innerText(),/看图/);await click(n,'关闭闪控球');
    await n.getByText('闪控球 · 未开启').waitFor();assert(!(await vision.isChecked()));
    await n.screenshot({path:'test-results/ball11-smart.png'});
    await n.getByLabel('联网搜索').check();
    await click(n, '开启闪控球');
    assert.match(await n.locator('#details').innerText(), /系统截图/);
    assert.match(await n.locator('#details').innerText(), /联网搜索/);
    assert.match(await n.locator('#details').innerText(), /deepseek-flash/);
    await n.click('#accept');
    await n.getByText('智能识题 · 已就绪').waitFor();
    assert.deepEqual(await n.evaluate(() => window.aiStart.slice(3)), ['screen', true]);
    await n.evaluate(() => onStudyState('solving'));
    await n.getByText('智能识题 · AI 解题中').waitFor();
    await n.evaluate(() => onStudyState('matched'));
    await fit(n);
    await click(n, '关闭闪控球');
    await n.getByText('闪控球 · 未开启').waitFor();
    await n.locator('.manualStudy summary').click();
    await click(n, '让 AI 讲解');
    await n.click('#deny');
    assert.deepEqual(await n.evaluate(() => sent), []);
    await click(n, '让 AI 讲解');
    await n.click('#accept');
    await n.locator('.studyResult', { hasText: '解释：' }).waitFor();
    const [req] = await n.evaluate(() => sent);
    assert.equal(req.messages.length, 2);
    assert.equal(req.tools, undefined);
    assert.match(req.messages[1].content, /7 × 12/);
    assert.doesNotMatch(JSON.stringify(req), /本机图片文字|本机截题文字|image_url|unit-test-only/);
    assert.doesNotMatch(
      await n.evaluate(() => JSON.stringify(localStorage)),
      /本机图片文字|本机截题文字|7 × 12|unit-test-only/
    );
    await click(n, '清空');
    assert.equal(await text.inputValue(), '');
    await fit(n);
    await click(n, '填入两道样题');
    const auto = 'AI 连练 · 自动讲解并翻页';
    await click(n, auto);
    await n.click('#deny');
    assert.equal(await n.evaluate(() => sent.length), 1);
    await click(n, auto);
    await n.click('#accept');
    await n.locator('#warning', { hasText: '已停止播放' }).waitFor();
    assert.match(await text.inputValue(), /三角形/);
    await n.evaluate(() => {
      window.testContent = JSON.stringify([
        { id: 2, answer: 'A', reason: '两个直角。' },
        { id: 1, answer: 'B', reason: '4 乘以 9 是 36。' },
      ]);
    });
    await n.clock.install();
    await click(n, auto);
    await n.click('#accept');
    await n.locator('.studyHead', { hasText: 'AI 连练' }).waitFor();
    await n.clock.fastForward(2100);
    assert.match(await n.locator('.studyExplain').innerText(), /参考答案 · B[\s\S]*4 乘以 9/);
    assert.equal(await n.locator('.yes b').innerText(), '9');
    await n.clock.fastForward(6000);
    await n.clock.fastForward(2100);
    assert.match(await n.locator('.studyExplain').innerText(), /参考答案 · A/);
    await n.clock.fastForward(6000);
    await click(n, '再播一次');
    await n.clock.fastForward(2000);
    assert.equal(await n.evaluate(() => sent.length), 3);
    const batch = await n.evaluate(() => sent[2]);
    assert.equal(batch.messages.length, 2);
    assert.equal(batch.tools, undefined);
    assert.doesNotMatch(JSON.stringify(batch), /7 × 12|本机截题文字|本机图片文字/);
    await click(n, '返回智能体');
    await n.clock.fastForward(7000);
    assert.doesNotMatch(
      await n.evaluate(() => JSON.stringify(localStorage)),
      /三角形|unit-test-only/
    );
    assert.deepEqual(errors, []);
    assert.deepEqual(network, []);
    // Verify the downloadable HTML uses one explicit browser fetch, not just the bridge double.
    const web = await open();
    const payloads = [];
    await web.route('https://mock.test/**', (route) => {
      const request = route.request();
      const headers = {
        'Access-Control-Allow-Origin': '*',
        'Access-Control-Allow-Headers': 'content-type,authorization',
        'Access-Control-Allow-Methods': 'POST, OPTIONS',
      };
      if (request.method() === 'OPTIONS') return route.fulfill({ status: 204, headers });
      payloads.push(request.postDataJSON());
      return route.fulfill({
        headers,
        json: {
          choices: [
            {
              message: {
                role: 'assistant',
                content: JSON.stringify([
                  { id: 1, answer: 'B', reason: '9 × 4 = 36。' },
                  { id: 2, answer: 'A', reason: '两个直角。' },
                ]),
              },
            },
          ],
        },
      });
    });
    await web.clock.install();
    await web.goto(testUrl);
    await click(web, '识别我的题');
    await click(web, '填入两道样题');
    await click(web, '设置 AI 模型');
    await web.getByLabel('兼容 Chat Completions 的 HTTPS 地址').fill('https://mock.test/v1');
    await web.getByLabel('API 密钥', { exact: true }).fill('demo-key');
    await click(web, '保存设置');
    await click(web, auto);
    await web.click('#deny');
    assert.equal(payloads.length, 0);
    await click(web, auto);
    await web.click('#accept');
    await web.locator('.studyHead', { hasText: 'AI 连练' }).waitFor();
    await web.clock.fastForward(2200);
    assert.equal(await web.locator('.yes b').innerText(), '9');
    assert.equal(payloads.length, 1);
    assert.equal(payloads[0].tools, undefined);
    assert(network.every((url) => url.startsWith('https://mock.test/')));
    assert.deepEqual(errors, []);
    console.log(
      'PASS 小点识题：手机视口与横屏、拖动、演示与暂停、错题、导入、图片入口、返回智能体；模拟授权/拒绝、取题/选图、设置返回、只发送确认的题组、AI 连练异常阻断/自动播放/重播不重发、不落盘。'
    );
  } finally {
    await b.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
