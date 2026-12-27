import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import vm from 'node:vm';
// Run the actual host methods with injected test doubles, not an ArkTS compile/device run.
const src = (f) =>
  readFileSync(new URL('../entry/src/main/ets/' + f + '.ets', import.meta.url), 'utf8');
const plain = (f) =>
  stripTypeScriptTypes(
    src(f)
      .replace(/^import .*$/gm, '')
      .replace(/^export default \w+;/gm, '')
      .replace(/^export /gm, '')
  );
const evaluate = (files, expression, sandbox) =>
  vm.runInNewContext(files.map(plain).join('\n') + '\n' + expression, sandbox);
const types = {
  TEXT: 'general.text',
  PLAIN_TEXT: 'general.plain-text',
  HYPERLINK: 'general.hyperlink',
};
test('模拟鸿蒙 API：目标应用匹配、邮件编码、系统日历取消、分享和固定链接', async () => {
  const seen = [];
  const open = evaluate(['ShareInbox', 'Panels'], 'openPanel', {
    calendarManager: {
      getCalendarManager: () => ({
        editEvent: async (e) => {
          seen.push(e.title);
          return -1;
        },
      }),
      EventType: { NORMAL: 1 },
    },
    systemShare: {
      SharedData: class {
        constructor(data) {
          seen.push(data.content);
        }
      },
      ShareController: class {
        async show() {
          seen.push('shown');
        }
      },
      SelectionMode: { SINGLE: 1 },
      SharePreviewMode: { DETAIL: 1 },
    },
    uniformTypeDescriptor: { UniformDataType: types },
  });
  const context = {
    openLink: async (url, o) => seen.push([url, o.appLinkingOnly]),
    startAbilityByType: async (t, p) => seen.push([t, JSON.parse(JSON.stringify(p))]),
  };
  await open(context, 'map', '科技馆', '', 0, 0);
  await open(context, 'mail', '正文', '会议', 0, 0);
  await open(context, 'express', 'AB01234', '', 0, 0);
  await open(context, 'flight', 'CA1234', '', 0, 0);
  await open(context, 'share', '分享内容', '', 0, 0);
  assert.match(await open(context, 'calendar', '日程', '', 1, 90000), /未保存/);
  await open(context, 'appLink', 'https://example.org/catalog', '', 0, 0);
  assert.deepEqual(seen, [
    ['navigation', { sceneType: 3, destinationName: '科技馆' }],
    ['mail', { sceneType: 1, subject: encodeURI('会议'), body: encodeURI('正文') }],
    ['express', { sceneType: 1, expressNo: 'AB01234' }],
    ['flight', { sceneType: 1, flightNo: 'CA1234' }],
    '分享内容',
    'shown',
    '日程',
    ['https://example.org/catalog', true],
  ]);
  for (const [k, v] of [
    ['appLink', 'http://unsafe.example.org/'],
    ['appLink', 'https://example.org/foo?code=123'],
    ['flight', 'bad'],
    ['express', 'x'],
    ['unknown', 'hi'],
  ])
    await assert.rejects(open(context, k, v, '', 0, 0));
  assert.equal(seen.length, 8);
});
test('模拟 Share Kit：只接收系统分享的单条文字，拒绝文件 URI，多次取值不重复', async () => {
  const inbox = evaluate(['ShareInbox'], 'inbox', {
    systemShare: { getSharedData: async (want) => ({ getRecords: () => want.records }) },
    uniformTypeDescriptor: { UniformDataType: types },
  });
  let count = 0;
  const param = { launchReasonMessage: 'ReasonMessage_SystemShare' },
    rec = { utd: types.TEXT, content: '用户选择的文字' },
    want = { action: 'ohos.want.action.sendData', records: [rec] };
  await inbox.receive(want, {});
  await inbox.receive({ ...want, records: [{ ...rec, uri: 'file://host/doc' }] }, param);
  await inbox.receive({ ...want, records: [rec, rec] }, param);
  assert.equal(inbox.take(), '');
  await inbox.receive(want, param);
  inbox.bind(() => count++);
  assert.equal(count, 1);
  assert.equal(inbox.take(), rec.content);
  assert.equal(inbox.take(), '');
  inbox.unbind();
});
test('模拟 Network Kit：MCP 允许协议消息、关闭跳转、不复用模型密钥，资源桥只读固定文件', async () => {
  const requests = [],
    replies = [],
    id = '00000000-0000-4000-8000-000000000000';
  const Host = evaluate(['ScreenInput','NovaHost'], 'NovaHost', {
    util: {
      Base64Helper: class {
        encodeToStringSync(bytes) {
          return Buffer.from(bytes).toString('base64');
        }
      },
    },
    http: {
      RequestMethod: { POST: 'POST', DELETE: 'DELETE' },
      HttpDataType: { STRING: 1 },
      createHttp: () => ({
        destroy() {},
        async request(url, opts) {
          requests.push([url, opts]);
          return { responseCode: 200, header: { 'Mcp-Session-Id': 'demo' }, result: '{}' };
        },
      }),
    },
  });
  const host = new Host({ runJavaScript: async (code) => replies.push(code) });
  host.attach({ resourceManager: { getRawFileContentSync: (name) => Buffer.from(name) } });
  assert.equal(host.guestChunk('../foo', 0), '');
  assert.equal(host.guestChunk('cpu.wasm', 42), '');
  assert.equal(Buffer.from(host.guestChunk('bios.bin', 0), 'base64').toString(), 'guest/bios.bin');
  const url = 'https://example.org/mcp',
    post = (method) =>
      host.mcp(id, url, 'POST', 'api-key', '', '', JSON.stringify({ jsonrpc: '2.0', method }));
  post('wrong');
  assert.equal(requests.length, 0);
  post('initialize');
  await new Promise((r) => setImmediate(r));
  assert.equal(requests.length, 1);
  assert.equal(requests[0][1].maxRedirects, 0);
  assert.equal(requests[0][1].header.Authorization, 'Bearer api-key');
  assert.equal(requests[0][1].usingCache, false);
  assert.match(replies.at(-1), /demo/);
  assert(!replies.at(-1).includes('api-key'));
  assert.equal(host.requests.size, 0);
});

test('兼容服务的模型目录只请求当前 HTTPS 端点，区分认证失败和不支持列表', async () => {
  const requests = [], replies = [], id = '00000000-0000-4000-8000-000000000001';
  const endpoint = 'https://relay.test/v1/chat/completions';
  let code = 200;
  const Host = evaluate(['ScreenInput', 'NovaHost'], 'NovaHost', {
    util: { Base64Helper: class {} },
    http: { RequestMethod: { GET: 'GET' }, HttpDataType: { STRING: 1 }, createHttp: () => ({
      destroy() {}, async request(url, opts) {
        requests.push([url, opts]);
        return { responseCode: code, result: '{"data":[]}' };
      },
    }) },
  });
  const host = new Host({ runJavaScript: async script => replies.push(script) });
  host.attach({});
  host.readModelKey = url => url === endpoint ? 'unit-only' : '';
  for (const bad of ['http://10.0.0.2:3425/v1/chat/completions', 'https://relay.test/v1/models',
    endpoint + '?key=x', endpoint.replace('/v1/', '/messages/'), endpoint.replace('relay.test', 'a@relay.test')])
    host.modelCatalogue(id, bad, 'unit-only');
  host.modelCatalogue(id, endpoint.replace('relay.test', 'other.test'), '');
  assert.equal(requests.length, 0);
  for (code of [200, 401, 403, 404, 405]) {
    host.modelCatalogue(id, endpoint, '');
    await new Promise(resolve => setImmediate(resolve));
    const [url, opts] = requests.at(-1);
    assert.equal(url, 'https://relay.test/v1/models');
    assert.equal(opts.method, 'GET');
    assert.equal(opts.maxRedirects, 0);
    assert.equal(opts.usingCache, false);
    assert.equal(opts.header.Authorization, 'Bearer unit-only');
    if (code !== 200) {
      assert.match(replies.at(-1), code < 404 ? /密钥和访问权限/ : /不支持读取模型列表/);
      assert.ok(replies.at(-1).includes(String(code)));
    }
  }
  assert.equal(requests.length, 5);
  assert(!replies.some(s => s.includes('unit-only')));
  assert.ok(src('pages/Index').includes("'modelCatalogue'"));
});

test('独立网页没有本地桥、文件访问或权限，主聊天保持离线', () => {
  const allow = evaluate(['ScreenInput', 'NovaHost'], 'isWebAddress', {});
  assert(allow('https://github.com/yan450863-ui/SugarDot/releases'));
  for (const value of ['file:///tmp/x', 'resource://rawfile/index.html', 'http://example.org',
    'https://example.org@host.test', 'https://host.local', 'https://10.0.0.1/', 'https://host.test:8000'])
    assert.equal(allow(value), false);
  const web = src('BrowserPane');
  assert(!web.includes('.javaScriptProxy('));
  for (const policy of ['incognitoMode: true', '.fileAccess(false)', '.multiWindowAccess(false)',
    'event.request.deny()', 'event.handler.handleCancel()', '.onDownloadStart(']) assert(web.includes(policy));
  assert(src('pages/Index').includes('.blockNetwork(true)'));
  assert(src('pages/Index').includes("'studyAvailability'"), 'Keep the existing read-only capability probe');
});

test('Magpie 原生网络仅访问私网模型目录，GitHub 查询不携带模型密钥', async () => {
  const requests = [], replies = [], id = '00000000-0000-4000-8000-000000000001';
  const Host = evaluate(['ScreenInput','NovaHost'], 'NovaHost', {
    util: { Base64Helper: class {} },
    http: { RequestMethod: {GET:'GET'}, HttpDataType: {STRING:1}, createHttp: () => ({
      destroy() {}, async request(url, opts) {
        requests.push([url,opts]);
        return {responseCode:200,result:'{"data":[]}'};
      },
    }) },
  });
  const host = new Host({runJavaScript: async code => replies.push(code)});
  host.attach({});
  for (const ip of ['127.0.0.1','10.0.0.256','8.8.8.8','10.0.01.1','172.32.0.1','localhost'])
    host.magpieModels(id,'http://'+ip+':3425/v1/chat/completions','test-only');
  assert.equal(requests.length,0);
  host.magpieModels(id,'http://192.168.1.20:3425/v1/chat/completions','test-only');
  await new Promise(r => setImmediate(r));
  assert.equal(requests[0][0],'http://192.168.1.20:3425/v1/models');
  assert.equal(requests[0][1].header.Authorization,'Bearer test-only');
  assert.equal(requests[0][1].maxRedirects,0);
  assert.equal(requests[0][1].usingCache,false);
  assert.ok(!replies.some(s => s.includes('test-only')));
  host.githubRelease(id,'owner/repo','tag','v1.0');
  await new Promise(r => setImmediate(r));
  assert.equal(requests[1][0],'https://api.github.com/repos/owner/repo/releases/tags/v1.0');
  assert.equal(requests[1][1].header.Authorization,undefined);
  assert.equal(requests[1][1].maxRedirects,0);
  host.webSearch(id,'OpenHarmony & /#');
  await new Promise(r=>setImmediate(r));
  assert.equal(requests[2][0],'https://html.duckduckgo.com/html/?q=OpenHarmony%20%26%20%2F%23');
  assert.equal(requests[2][1].header.Authorization,undefined);
  assert.equal(requests[2][1].maxRedirects,0);
  assert.equal(requests[2][1].usingCache,false);
  host.webSearch(id,'');
  assert.equal(requests.length,3);
  assert.equal(host.requests.size,0);
});

test('GitHub 限流时显示恢复时间并停止重复请求', async () => {
  const replies = [], id = '00000000-0000-4000-8000-000000000002';
  let calls = 0;
  const Host = evaluate(['ScreenInput','NovaHost'], 'NovaHost', {
    util: { Base64Helper: class {} },
    http: { RequestMethod: {GET:'GET'}, HttpDataType: {STRING:1}, createHttp: () => ({
      destroy() {}, async request() {
        calls++;
        return {responseCode:403,header:{'X-RateLimit-Remaining':'0', 'x-ratelimit-reset':String(Math.floor(Date.now()/1000)+210)}};
      },
    }) },
  });
  const host = new Host({runJavaScript:async code=>replies.push(code)});
  host.attach({});
  host.githubRelease(id,'owner/repo','stable','');
  await new Promise(r=>setImmediate(r));
  host.githubRelease(id,'owner/repo','recent','');
  assert.equal(calls,1);
  assert.equal(replies.length,2);
  assert(replies.every(code=>code.includes('4 分钟')));
});

function simulatedWindow() {
  const state = {
    mode: 0,
    consent: 1,
    granted: 0,
    captured: 0,
    released: 0,
    packed: 0,
    listener: null,
  };
  const companion = evaluate(['ScreenInput','CompanionWindow'], 'companionWindow', {
    window: { WindowStatusType: { FLOATING: 2 } },
    abilityAccessCtrl: {
      createAtManager: () => ({
        requestPermissionsFromUser: async (ctx, perms) => {
          assert.equal(perms[0], 'ohos.permission.CUSTOM_SCREEN_CAPTURE');
          state.requests = (state.requests || 0) + 1;
          return { authResults: [state.granted] };
        },
      }),
    },
    screenshot: {
      capture: async () => {
        state.captured++;
        return {
          release: async () => {
            state.released++;
          },
        };
      },
    },
    image: {
      createImagePacker: () => ({
        packToData: async (_, opts) => {
          assert.equal(opts.format, 'image/jpeg');
          if (state.fail) throw Error('pack');
          return new Uint8Array(100000).fill(7).buffer;
        },
        release: async () => {
          state.packed++;
        },
      }),
    },
  });
  companion.attach({
    on: (name, cb) => {
      assert.equal(name, 'windowStatusChange');
      state.listener = cb;
    },
    off: (_, cb) => {
      assert.equal(state.listener, cb);
      state.listener = null;
    },
    getWindowStatus: () => state.mode,
    getUIContext: () => ({
      getPromptAction: () => ({ showDialog: async () => ({ index: state.consent }) }),
    }),
  });
  return { state, companion };
}
test('原生窗口替身：非悬浮窗、取消、权限拒绝均不截屏；状态解绑', async () => {
  const { state, companion } = simulatedWindow();
  const log = [];
  companion.bind((v) => log.push(v));
  const capture = () => companion.once({}, () => true);
  await assert.rejects(capture(), /window/);
  state.mode = 2;
  state.listener(2);
  state.consent = 0;
  await assert.rejects(capture(), /cancel/);
  assert.equal(state.requests, undefined);
  state.consent = 1;
  state.granted = -1;
  await assert.rejects(capture(), /permission/);
  assert.equal(state.captured, 0);
  companion.detach();
  assert.equal(state.listener, null);
  assert.deepEqual(log, [false, true, false]);
});
test('原生截图替身：成功与编码失败均释放像素和编码器，超时或退出不再截屏', async () => {
  const { state, companion } = simulatedWindow();
  state.mode = 2;
  assert.equal((await companion.once({}, () => true)).length, 100000);
  state.fail = true;
  await assert.rejects(
    companion.once({}, () => true),
    /pack/
  );
  await assert.rejects(companion.once({}, () => false));
  assert.equal(state.captured, 2);
  assert.equal(state.released, 2);
  assert.equal(state.packed, 2);
});
test('原生桥替身：单次截图分块，阻止并发、取消和退出后回传', async () => {
  const { state, companion } = simulatedWindow();
  state.mode = 2;
  const replies = [];
  const Host = evaluate(['ScreenInput','NovaHost'], 'NovaHost', {
    studyBall: { bind() {}, unbind() {}, disableAI() {} },
    companionWindow: companion,
    inbox: { bind() {}, unbind() {} },
    util: {
      Base64Helper: class {
        encodeToStringSync(bytes) {
          return Buffer.from(bytes).toString('base64');
        }
      },
    },
  });
  const host = new Host({
    runJavaScript: async (code) => {
      replies.push(code);
    },
  });
  const a = '10000000-0000-4000-8000-000000000000',
    b = '20000000-0000-4000-8000-000000000000';
  host.attach({});
  host.pageReady();
  host.snapshotOnce(a);
  host.snapshotOnce(b);
  await new Promise((r) => setImmediate(r));
  assert.equal(replies.filter((v) => v.includes('onSugarChunk')).length, 2);
  assert(replies.some((v) => v.includes(`${b}",false`)));
  assert(replies.some((v) => v.includes(`${a}",true,"100000"`)));
  replies.length = 0;
  host.snapshotOnce(a);
  host.cancel(a);
  await new Promise((r) => setImmediate(r));
  assert.deepEqual(replies, []);
  host.snapshotOnce(b);
  state.mode = 0;
  state.listener(0);
  await new Promise((r) => setImmediate(r));
  assert(replies.some((v) => v.includes(`${b}",false`)));
  assert.equal(state.captured, 1);
  host.shutdown();
  assert.equal(host.active, false);
});

// StudyBall and StudyReader run as written with platform facilities replaced in a VM.
function studyPlatform(strict = false) {
  const log = {
    events: {},
    shown: [],
    launches: 0,
    requests: [],
    destroyed: 0,
    answer: 'B',
    granted: 0,
    permission: 0,
    requested: 0,
    shots: [],
    restored: [],
    released: [],
    expire: new Map(),
    time: 9000,
    words: '  题干\nA. 12  ',
    supported: true,
    stops: 0,
  };
  const context = { abilityInfo: { bundleName: 'example.study' } };
  const controller = {
    onDestroy(fn) {
      log.events.destroy = fn;
    },
    offDestroy() {
      delete log.events.destroy;
    },
    on: (name, fn) => (log.events[name] = fn),
    off: (name) => delete log.events[name],
    async startFloatingBall(p) {
      log.launches++;
      log.shown.push(p);
      await log.startWait;
    },
    async updateFloatingBall(p) {
      log.shown.push(p);
    },
    async getFloatingBallWindowInfo() {
      return { windowId: 37 };
    },
    async restoreMainWindow(want) {
      log.restored.push(want);
      await log.restoreWait;
    },
    async stopFloatingBall() {
      log.stops++;
      if (log.stopError) throw Error('stop');
      log.events.stateChange?.(2);
    },
  };
  const release = (type) => async () => {
    log.released.push(type);
  };
  log.listeners = new Map(); log.wire = [];
  let ticket = 0;
  const bundle = context.abilityInfo.bundleName;
  log.bus = {
    async createSubscriber(spec) {
      assert.equal(spec.publisherBundleName, bundle);
      return spec;
    },
    async subscribeToEvent(sub, callback) {
      await log.registration;
      if (log.rejectRegistration) throw Error('subscribe failed');
      this.subscribe(sub, (err, data) => callback(data));
    },
    subscribe(sub, cb) {
      log.listeners.set(sub,cb);
      if (sub.events[0].endsWith('STUDY_SELECTION')) log.sendText = (text, age = 0) => cb(null, {
        event: sub.events[0], data: text, parameters: { sentAt: log.time - age },
      });
    },
    publish(event, data, cb) {
      assert.equal(data.bundleName, bundle);
      log.wire.push({event,...data});
      const listeners = [...log.listeners].filter(([sub]) => sub.events.includes(event));
      for (const [, receive] of listeners) receive(null, {event,...data});
      cb(log.failBus ? Error('transport') : null);
    },
    unsubscribe(sub) { log.unsubscribed = true; log.listeners.delete(sub); },
  };
  const [ball, reader] = evaluate(
    [strict ? '../../../../adapters/direct/ScreenInput' : 'ScreenInput', 'StudyQuestion', 'StudySolver', 'StudyReader', 'StudyGate', 'StudyDirect', 'StudyBall'],
    '[studyBall,studyReader]',
    {
      commonEventManager: log.bus,
      util: { Base64Helper: class { encodeToStringSync(bytes) {return Buffer.from(bytes).toString('base64')} }, generateRandomUUID: () => '00000000-0000-4000-8000-' + String(++ticket).padStart(12, '0') },
      accessibility: {
        getAccessibilityExtensionListSync: (_, state) => !log.installed || (state === 'enable' && !log.enabled) ||
          (state === 'disable' && log.enabled && !log.contradiction) ? [] : [
          {name:'StudyAccess',bundleName:bundle,capabilities:['retrieve']},
        ],
      },
      http: {
        RequestMethod: { POST: 'POST' },
        HttpDataType: { STRING: 0 },
        createHttp: () => ({
          destroy() {
            log.destroyed++;
          },
          async request(url, options) {
            log.requests.push({ url, options });
            const answer = log.answer;
            await log.netWait;
            return {
              responseCode: log.code || 200,
              result: JSON.stringify({
                choices: [
                  { finish_reason: 'stop', message: { content: log.responseContent ?? JSON.stringify({ answer }), server_tool_calls: log.calls } },
                ],
              }),
            };
          },
        }),
      },
      Date: { now: () => log.time },
      setTimeout(fn, ms) {
        if (ms === 2500) { log.expire.set(10, fn); return 10; }
        if (ms === 600) {log.expire.set(9, fn); return 9;}
        if (ms === 1800 || ms === 6500) {
          log.expire.set(8, fn);
          if (log.installed && log.enabled && !log.listeners.size) queueMicrotask(fn);
          return 8;
        }
        assert([8000, 20000, 38000, 65000, 12000, 120000].includes(ms));
        log.duration = ms;
        log.expire.set(7, fn);
        return 7;
      },
      clearTimeout: (i) => log.expire.delete(i),
      canIUse: () => log.supported,
      abilityAccessCtrl: {
        GrantStatus: { PERMISSION_GRANTED: 0 },
        createAtManager: () => ({
          checkAccessTokenSync: (id, name) => {
            assert.equal(id, 93);
            assert.equal(name, 'ohos.permission.USE_FLOAT_BALL');
            return log.granted;
          },
          requestPermissionsFromUser: async (ctx, p) => {
            assert.equal(ctx, context);
            assert.deepEqual([...p], ['ohos.permission.CUSTOM_SCREEN_CAPTURE']);
            log.requested++;
            await log.grantWait;
            return { authResults: [log.permission] };
          },
        }),
      },
      bundleManager: {
        BundleFlag: { GET_BUNDLE_INFO_WITH_APPLICATION: 3 },
        getBundleInfoForSelfSync: () => ({ appInfo: { accessTokenId: 93 } }),
      },
      floatingBall: {
        isFloatingBallEnabled: () => true,
        create: async () => controller,
        FloatingBallState: { STOPPED: 2 },
        FloatingBallTemplate: { NORMAL: 2 },
      },
      screenshot: {
        capture: async (opts) => {
          log.shots.push(JSON.parse(JSON.stringify(opts)));
          await log.shotWait;
          if (log.captureFailure) throw log.captureFailure;
          return {
            getImageInfo: async () => ({
              pixelFormat: log.packError ? 1 : 5,
              size: { width: 1000, height: 2200 },
            }),
            async createCroppedAndScaledPixelMap(region,sx,sy){log.crop={region,sx,sy};await log.cropWait;if(log.cropError) throw Error('crop');return {release:release('cut'),cut:true}},
            release: release('screen'),
          };
        },
      },
      image: {
        PixelMapFormat: { RGBA_8888: 5 },
        createImagePacker: () => ({
          packToData: async (_, o) => {
            assert.equal(o.format, 'image/jpeg');
            if (log.packError) throw Error('pack');
            if(_.cut){log.packed=true;return new ArrayBuffer(log.jpegLength ?? 30)};return new ArrayBuffer(30);
          },
          release: release('packer'),
        }),
        createImageSource: () => ({
          getImageInfo: async () => ({ size: { width: 1200, height: log.height || 3000 } }),
          createPixelMap: async (o) => {
            log.decode = o;
            return { release: release('pixels') };
          },
          release: release('source'),
        }),
      },
      textRecognition: {
        init: async () => true,
        recognizeText: async (v, c) => {
          assert(v.pixelMap);
          assert.equal(typeof c.isDirectionDetectionSupported, 'boolean');
          await log.recognizeWait;
          if (log.ocrError) throw Error('ocr-failed');
          return { value: log.words, blocks: log.blocks || [] };
        },
        release: release('engine'),
      },
    }
  );
  return {
    log,
    ball,
    reader,
    context,
    start: async () => {
      ball.foreground(true);
      await ball.start(context, 'https://model.test/v1/chat/completions', 'fake-key', 'mock-model', 'screen');
    },
  };
}
const settled = () => new Promise((r) => setImmediate(r));
test('识题球默认关闭：非前台、能力缺失、受限权限未获批时不弹截屏申请；拒绝无启动', async () => {
  const { ball, context, log } = studyPlatform();
  assert.equal(ball.status(), 'off');
  await assert.rejects(ball.start(context), /前台/);
  ball.foreground(true);
  log.supported = false;
  assert.equal(ball.availability(), 'unsupported');
  await assert.rejects(ball.start(context), /不支持/);
  log.supported = true;
  log.granted = -1;
  assert.equal(ball.availability(), 'restricted');
  await assert.rejects(ball.start(context), /签名/);
  assert.equal(log.requested, 0);
  log.granted = 0;
  assert.equal(ball.availability(), 'eligible');
  assert.equal(log.requested, 0);
  log.permission = -1;
  await assert.rejects(ball.start(context, 'https://model.test/v1/chat/completions', 'dummy', 'mock', 'screen'), /授权/);
  assert.equal(log.requested, 1);
  assert.equal(log.launches, 0);
  assert.equal(ball.status(), 'off');
  assert.equal(log.shots.length, 0);
});
test('屏幕无题后重试：一次一帧、排除自身、无回跳、下一次直接识别', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  ball.foreground(false);
  log.words = '天气晴\n今天有雨';
  log.events.click();
  log.events.click();
  await settled();
  assert.equal(ball.status(), 'failed');
  assert.equal(log.shown.at(-1).title, '未认出题');
  assert.equal(log.shown.at(-1).content, '已读2行');
  assert.deepEqual(log.shots, [{ displayId: 0, blackWindowIds: [37] }]);
  assert.deepEqual(log.released, ['engine', 'screen']);
  log.words = sampleQ;
  log.events.click();
  await settled();
  assert.equal(log.shots.length, 2);
  assert.equal(log.restored.length, 0);
  assert.equal(log.shown.at(-1).title, '答案 B');
  assert.equal(log.requests.length, 1);
  assert.equal(ball.take(), '');
  await ball.stop();
  assert.deepEqual(log.events, {});
});
test('识别超时后不会误用晚到的文字，关闭即清空计时器', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  const gate = Promise.withResolvers();
  log.recognizeWait = gate.promise;
  log.events.click();
  await settled();
  assert.equal(log.duration, 8000);
  log.expire.get(7)();
  assert.equal(ball.status(), 'failed');
  gate.resolve();
  await settled();
  assert.equal(log.shown.at(-1).title, '识别超时');
  log.events.click();
  await settled();
  assert.equal(log.shots.length, 2);
  log.events.stateChange(2);
  assert.equal(ball.status(), 'off');
  assert.equal(log.expire.size, 0);
});
test('识题球：停用后忽略迟到授权、启动、截图及 OCR 结果', async () => {
  for (const key of ['grantWait', 'startWait', 'shotWait', 'recognizeWait']) {
    const { ball, log, start } = studyPlatform();
    const gate = Promise.withResolvers();
    log[key] = gate.promise;
    const launch = start();
    await settled();
    if (key === 'shotWait' || key === 'recognizeWait') {
      await launch;
      log.events.click();
      await settled();
    }
    const closed = ball.stop();
    gate.resolve();
    await closed;
    if (key === 'grantWait' || key === 'startWait') await assert.rejects(launch);
    await settled();
    assert.equal(ball.status(), 'off');
    assert.equal(ball.take(), '');
    assert.equal(log.expire.size, 0);
    if (key === 'grantWait') assert.equal(log.launches, 0);
    if (key === 'shotWait') assert.deepEqual(log.released, ['screen']);
    if (key === 'recognizeWait') assert(log.released.includes('engine'));
  }
});
test('识题球：编码与识字失败可重试，独立选图识字互斥、拒绝超大图并释放资源', async () => {
  const { ball, reader, log, start } = studyPlatform();
  await start();
  log.packError = true;
  log.events.click();
  await settled();
  assert.equal(ball.status(), 'failed');
  assert.deepEqual(log.released, ['packer', 'screen']);
  log.packError = false;
  log.ocrError = true;
  log.events.click();
  await settled();
  assert.equal(ball.status(), 'failed');
  assert.deepEqual(log.released.slice(-2), ['engine', 'screen']);
  await ball.stop();
  log.ocrError = false;
  log.height = 30000;
  await assert.rejects(reader.read(new ArrayBuffer(1)), /size/);
  assert.equal(log.released.at(-1), 'source');
  log.height = 3000;
  const a = reader.read(new ArrayBuffer(2));
  await assert.rejects(reader.read(new ArrayBuffer(1)), /ocr/);
  assert.equal(await a, '题干\nA. 12');
  log.words = '  ';
  await assert.rejects(reader.read(new ArrayBuffer(2)), /empty/);
  assert.deepEqual(log.released.slice(-3), ['engine', 'pixels', 'source']);
});
test('识题球：关闭失败时不再截屏，保留关闭重试入口，不误报系统已关闭', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  log.stopError = true;
  await assert.rejects(ball.stop());
  assert.notEqual(ball.status(), 'off');
  log.events.click();
  await settled();
  assert.equal(log.shots.length, 0);
  log.stopError = false;
  await ball.stop();
  assert.equal(ball.status(), 'off');
  assert.equal(log.stops, 2);
});
test('截屏提取：多行限定条件不可丢，双列、换行和换序按屏幕顺序发给 AI', () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  const q = '7 + 1 等于多少？\nA. 8\nB. 10\nC. 9\nD. 6';
  assert.equal(Q.parse('请用八进制表示计算结果。\n' + q).stem, '请用八进制表示计算结果。7 + 1 等于多少?');
  const changed = Q.parse('学习通\n12. [单选题] 7 + 1 等于\n多少？\nA. 10    B. 8\nC. 9    D. 6\n上一题 下一题');
  assert.equal(changed.stem,'7 + 1 等于多少?');
  assert.deepEqual([...changed.choices], ['10','8','9','6']);
  assert(!Q.parse(q + '\n' + q).canSend());
});
test('选图识字桥：取消或销毁后不再交付文字；只接受固定动作，拒绝直接截屏', async () => {
  const sent = [],
    read = [];
  let chosen = Promise.withResolvers();
  const Host = evaluate(['ScreenInput','NovaHost'], 'NovaHost', {
    studyBall: { status: () => 'off', unbind() {}, disableAI() {} },
    inbox: { unbind() {} },
    companionWindow: { unbind() {} },
    util: {
      Base64Helper: class {
        decodeSync(v) {
          return Uint8Array.from(Buffer.from(v, 'base64'));
        }
      },
    },
    studyReader: {
      async read(buf) {
        read.push(buf.byteLength);
        return '识字测试文字。';
      },
    },
  });
  const host = new Host({ runJavaScript: async (code) => sent.push(code) });
  host.attach({});
  host.readSelection = () => chosen.promise;
  const id = '01000000-0000-4000-8000-000000000000',
    image = { image: 'data:image/jpeg;base64,AAEC' };
  host.studyControl(id, 'capture');
  await settled();
  assert.match(sent.pop(), /false/);
  host.studyControl(id, 'file');
  host.cancel(id);
  chosen.resolve(image);
  await settled();
  assert.deepEqual(sent, []);
  assert.deepEqual(read, []);
  host.studyControl(id, 'file');
  await settled();
  assert.match(sent.pop(), /true,"识字测试文字。"/);
  assert.deepEqual(read, [3]);
  chosen = Promise.withResolvers();
  host.studyControl(id, 'file');
  host.shutdown();
  chosen.resolve(image);
  await settled();
  assert.deepEqual(sent, []);
  assert.deepEqual(read, [3]);
});

test('离线识字资源按白名单分块；原生图像传输核对字节、顺序、取消与空结果', async () => {
  const seen = [];
  const id = '00000000-0000-4000-8000-000000000001';
  let hold,
    block = false;
  const Host = evaluate(['ScreenInput','NovaHost'], 'NovaHost', {
    util: {
      Base64Helper: class {
        encodeToStringSync(v) {
          return Buffer.from(v).toString('base64');
        }
      },
    },
    studyReader: { webOCR: true },
    studyBall: { take: () => '' },
  });
  const host = new Host({
    runJavaScript: async (code) => {
      seen.push(code);
      if (block) await hold.promise;
    },
  });
  const files = [];
  host.attach({
    resourceManager: {
      getRawFileContentSync: (n) => {
        files.push(n);
        return Buffer.from(n);
      },
    },
  });
  assert.equal(host.studyBackend(), 'worker');
  assert.equal(host.guestChunk('reader.wasm', -1), '');
  assert.equal(host.guestChunk('../reader.wasm', 0), '');
  assert.equal(host.guestChunk('chi_sim.traineddata', 2), '');
  for (const name of ['reader.wasm', 'chi_sim.traineddata'])
    assert.equal(Buffer.from(host.guestChunk(name, 0), 'base64').toString(), 'guest/' + name);
  assert.deepEqual(files, ['guest/reader.wasm', 'guest/chi_sim.traineddata']);
  for (const size of [1, 2, 3, 98304, 98305, 250121]) {
    const data = Buffer.alloc(size, 47);
    seen.length = 0;
    host.readSelection = async () => ({
      image: 'data:image/png;base64,' + data.toString('base64'),
    });
    host.studyControl(id, 'file');
    await settled();
    assert.equal(seen.pop(), `window.onSugarReply("${id}",true,"${size}")`);
    assert.equal(seen.length, Math.ceil(size / 98304));
    assert.deepEqual(
      Buffer.concat(seen.map((row) => Buffer.from(row.match(/,"([^"]+)"\)$/)[1], 'base64'))),
      data
    );
  }
  seen.length = 0;
  host.studyControl(id, 'take');
  await settled();
  assert.equal(seen.pop(), `window.onSugarReply("${id}",true,"")`);
  block = true;
  hold = Promise.withResolvers();
  host.studyControl(id, 'file');
  await settled();
  host.cancel(id);
  hold.resolve();
  await settled();
  assert.equal(seen.length, 1);
  assert.match(seen[0], /onSugarChunk/);
  assert.equal(host.studyJobs.size, 0);
});
test('系统和离线识题批量选择：上限、顺序、边界、关闭文件和取消', async () => {
  const id = '00000000-0000-4000-8000-000000000002';
  const calls = [],
    closed = [],
    seen = [];
  let list = ['1', '2'];
  let size = 3,
    gate;
  const reader = {
    webOCR: false,
    read: async (buf) => {
      await gate;
      return reader.webOCR ? Buffer.from(buf).toString('base64') : '题' + new Uint8Array(buf)[0];
    },
  };
  const Host = evaluate(['ScreenInput','NovaHost'], 'NovaHost', {
    util: { Base64Helper: class {} },
    studyReader: reader,
    picker: {
      DocumentSelectOptions: class {},
      DocumentViewPicker: class {
        async select(opts) {
          assert.equal(opts.maxSelectNumber, 10);
          assert.match(opts.fileSuffixFilters[0], /png.*jpeg/);
          return list;
        }
      },
    },
    fileIo: {
      OpenMode: { READ_ONLY: 1 },
      open: async (uri) => {
        calls.push(uri);
        return { fd: Number(uri) };
      },
      stat: async () => ({ size }),
      read: async (fd, b) => {
        new Uint8Array(b).fill(fd);
        return b.byteLength;
      },
      close: async (file) => closed.push(file.fd),
    },
  });
  const host = new Host({ runJavaScript: async (code) => seen.push(code) });
  host.attach({});
  const run = async () => {
    seen.length = 0;
    host.studyControl(id, 'batch');
    await settled();
  };
  await run();
  assert.equal(seen.pop(), `window.onSugarReply("${id}",true,"题1\\n\\n题2")`);
  assert.deepEqual(closed, [1, 2]);
  reader.webOCR = true;
  await run();
  assert.equal(seen.length, 3);
  assert.match(seen[0], /AQEB/);
  assert.match(seen[1], /AgIC/);
  assert.match(seen[2], /true,"\[3,3\]"/);
  list = Array(11).fill('1');
  await run();
  assert.match(seen[0], /false/);
  assert.equal(calls.length, 4);
  list = ['4', '5'];
  size = 4194305;
  await run();
  assert.match(seen[0], /false/);
  assert.equal(closed.at(-1), 4);
  size = 3;
  const wait = Promise.withResolvers();
  gate = wait.promise;
  await run();
  host.cancel(id);
  wait.resolve();
  await settled();
  assert.deepEqual(seen, []);
  assert.equal(calls.at(-1), '4');
  assert.equal(host.pickerOpen, false);
});

test('不按旧题近似匹配，保留题目中的负号、否定词和小数；拒绝重复或残缺的选项', () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  const page = '练习 2/10\n下列哪个数不是偶数?\nA. 9\nB、-12\nC）1.2\n下一题';
  const q = Q.parse(page);
  assert(q.canSend());
  assert.equal(q.stem, '下列哪个数不是偶数?');
  assert.deepEqual([...q.choices], ['9','-12','1.2']);
  for (const invalid of [page.replace('B、', 'C、'), page.replace('9','1.2'), page + '\n' + page,
    page.replace('B、-12', ''), page.replace('9\n', '9\n插入内容\n')]) {
    assert(!Q.parse(invalid).canSend(),invalid);
  }
});
test('原生桥：截屏时 OCR 把题干和首个选项合在一行，也能在后台答题且不通知网页跳转', async () => {
  const {ball, log, reader, context} = studyPlatform();
  const seen = [];
  const Host = evaluate(['ScreenInput','NovaHost'], 'NovaHost', {
    studyBall: ball, studyReader: reader, util:{Base64Helper:class {}},
    inbox:{bind(){},unbind(){}}, companionWindow:{bind(){},unbind(){}},
  });
  const host = new Host({runJavaScript:async code=>seen.push(code)});
  host.attach(context);
  ball.foreground(true);
  host.pageReady();
  const id='beef0000-0000-4000-8000-000000000000';
  host.studyControl(id,'start');
  await settled();
  assert.match(seen.at(-1),/false/);
  assert.equal(log.requested,0);
  host.studyBeginAI(id,'https://model.test/v1/chat/completions','dummy','mock','screen',false);
  await settled();
  assert.match(seen.at(-1),/true,"ready"/);
  ball.foreground(false);
  seen.length = 0;
  log.words = '单选题 3 × 4 等于多少？ A. 8 B. 12\n下一题';
  log.events.click();
  await settled();
  assert.equal(log.shots.length,1);
  assert.equal(log.requests.length,1);
  const body = JSON.parse(log.requests[0].options.extraData);
  assert.deepEqual(JSON.parse(body.messages[1].content),{kind:'单选',stem:'3 × 4 等于多少?',options:['8','12']});
  assert.equal(log.shown.at(-1).title,'答案 B');
  assert.deepEqual(seen,[]);
  assert.equal(log.restored.length,0);
  host.shutdown();
  await settled();
  assert.equal(ball.status(),'off');
});
test('原生截屏球：无模型或未明确选择输入源时，不申请截图、不启动旧版离线球', async () => {
  const {ball, context, log} = studyPlatform();
  ball.foreground(true);
  await assert.rejects(ball.start(context));
  await assert.rejects(ball.start(context, 'https://model.test/v1/chat/completions', 'key', 'mock'));
  assert.equal(log.requested + log.launches + log.shots.length + log.requests.length, 0);
  assert.equal(ball.status(), 'off');
});
test('后台点球：原位显示识别、解题和答案，再点换题，12 秒复位，全程不拉起主界面', async () => {
  const {ball, log, start} = studyPlatform();
  await start();
  assert.equal(ball.source(), 'screen');
  assert.equal(log.requested, 1);
  assert.equal(log.shots.length + log.requests.length, 0);
  assert.equal(log.shown[0].title, '点我识题');
  ball.foreground(false);
  log.words = sampleQ;
  log.events.click();
  await settled();
  assert.deepEqual(log.shown.slice(1).map(p=>p.title), ['识别中','AI 解题中','答案 B']);
  assert.equal(log.duration, 12000);
  assert.equal(ball.status(), 'matched');
  assert.equal(ball.pending, '');
  log.words = sampleQ.replace('3 × 4','2 × 4');
  log.answer = 'A';
  log.events.click();
  await settled();
  assert.equal(log.shown.at(-1).title, '答案 A');
  assert.equal(log.shots.length, 2);
  assert.equal(log.requests.length, 2);
  assert.equal(log.launches, 1);
  assert.equal(log.restored.length, 0);
  log.time += 12001;
  assert.equal(ball.status(), 'ready');
  assert.equal(log.shown.at(-1).title, '点我识题');
  assert.equal(log.expire.size, 0);
  await ball.stop();
  assert(!ball.smart());
});
test('识别中再点取消，晚到的 OCR 不触发 AI 或跳转', async () => {
  const {ball,log,start} = studyPlatform();
  await start();
  ball.foreground(false);
  const gate = Promise.withResolvers();
  log.recognizeWait = gate.promise;
  log.words = sampleQ;
  log.events.click();
  await settled();
  log.time += 600;
  log.events.click();
  gate.resolve();
  await settled();
  assert.equal(ball.status(), 'ready');
  assert.equal(log.shots.length, 1);
  assert.equal(log.requests.length + log.restored.length, 0);
  await ball.stop();
});

const sampleQ = '学习通\n第 4 题 单选题\n3 × 4 等于多少？\nA. 8\nB. 12\n下一题';
test('智能模式：直连 API，拒绝加载题库，只传题目和选项，防重复，撤销后不联网', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  assert.equal(typeof ball.setPractice, 'undefined');
  ball.foreground(false);
  log.words = '08:10 5G\n微信通知：今晚吃饭\n' + sampleQ + '\n我的资料';
  log.events.click();
  log.events.click();
  await settled();
  assert.equal(log.requests.length, 1);
  assert.equal(ball.status(), 'matched');
  assert.equal(log.shown.at(-1).title, '答案 B');
  assert.match(log.shown.at(-1).content, /AI/);
  const { url, options } = log.requests[0];
  assert.equal(url, 'https://model.test/v1/chat/completions');
  assert.equal(options.maxRedirects, 0);
  assert.equal(options.usingCache, false);
  const body = JSON.parse(options.extraData);
  assert.equal(body.messages.length, 2);
  assert.equal(body.tools, undefined);
  assert.equal(body.model, 'mock-model');
  assert.equal(body.stream, false);
  assert.match(body.messages[1].content, /3 × 4/);
  assert.match(body.messages[1].content, /12/);
  assert.doesNotMatch(
    options.extraData,
    /08:10|5G|吃饭|学习通|下一题|我的资料|fake-key|image_url|1\+1/
  );
  const lateClick = log.events.click;
  ball.disableAI();
  assert.equal(ball.status(), 'off');
  lateClick();
  await settled();
  assert.equal(log.requests.length, 1);
  assert.equal(log.restored.length, 0);
});
test('不把多题、无题、图题、隐私信息或残缺选项发给模型', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  ball.foreground(false);
  for (const page of [
    '微信\n明天一起吃饭吗？',
    '课程列表\n历史记录',
    sampleQ + '\n' + sampleQ,
    '如图所示，哪个正确？\nA. 1\nB. 2',
    '单选题\n验证码 123456 是什么？\nA. 1\nB. 2',
    '题目？\nA. 1\nC. 2',
    '题目？\nA. 1',
    '单选题\n手机号13812345678对应哪个城市？\nA. 北京\nB. 南京',
  ]) {
    log.words = page;
    log.events.click();
    await settled();
    assert.equal(log.requests.length, 0, page);
    assert.equal(ball.status(), 'failed');
  }
  assert.equal(log.restored.length, 0);
});
test('多选、判断、短填空按题型校验；拒绝越界、无把握、超长及格式错误的答案', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  ball.foreground(false);
  const multi = '多选题\n哪些是偶数？\nA、2\nB、3\nC、4';
  for (const [text, answer, title] of [
    [multi, 'CA', '答案 AC'],
    ['判断题\n地球是行星。', '正确', '正确'],
    ['填空题\n2+2=____', '4', '4'],
    [sampleQ, 'C', '请核对'],
    [sampleQ, 'AB', '请核对'],
    [multi, 'AA', '请核对'],
    [sampleQ, null, '请核对'],
    ['填空题\n2+2=____', '这是一段很长的无效解释文字', '请核对'],
  ]) {
    log.words = text;
    log.answer = answer;
    log.events.click();
    await settled();
    assert.equal(log.shown.at(-1).title, title, text);
  }
});
test('模型超时、取消、关闭、清除密钥：销毁请求，迟到的答案不得覆盖新题', async () => {
  for (const action of ['timeout', 'cancel', 'stop', 'clear']) {
    const { ball, log, start } = studyPlatform();
    await start();
    ball.foreground(false);
    const gate = Promise.withResolvers();
    log.netWait = gate.promise;
    log.words = sampleQ;
    log.events.click();
    await settled();
    assert.equal(ball.status(), 'solving');
    assert.equal(log.duration, 20000);
    log.time += 1000;
    if (action === 'timeout') log.expire.get(7)();
    else if (action === 'cancel') log.events.click();
    else if (action === 'stop') await ball.stop();
    else ball.disableAI();
    await settled();
    assert.equal(log.destroyed, 1);
    assert.notEqual(ball.status(), 'solving');
    if (action === 'timeout' || action === 'cancel') {
      log.netWait = null;
      log.answer = 'A';
      log.events.click();
      await settled();
      assert.equal(log.shown.at(-1).title, '答案 A');
    }
    gate.resolve();
    await settled();
    assert(!log.shown.some((p) => p.title === '答案 B'));
    assert.equal(log.restored.length, 0);
  }
});
test('坐标重建乱序双栏，选项单独成行也可读，按屏幕顺序发给 AI', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  ball.foreground(false);
  const line = (value, x, y) => ({
    value,
    cornerPoints: [
      { x, y },
      { x: x + 70, y },
      { x: x + 70, y: y + 28 },
      { x, y: y + 28 },
    ],
  });
  log.blocks = [
    { lines: [line('B. 8', 490, 292), line('D. 2', 490, 399)] },
    {
      lines: [
        line('A', 50, 290),
        line('1', 150, 290),
        line('C. 5', 50, 400),
        line('12. 哪个数最大？', 30, 200),
      ],
    },
  ];
  log.events.click();
  await settled();
  assert.equal(log.shown.at(-1).title, '答案 B');
  assert.equal(log.requests.length, 1);
  const message = JSON.parse(log.requests[0].options.extraData).messages[1];
  assert.deepEqual(JSON.parse(message.content).options, ['1','8','5','2']);
});

test('常用题页排版：保留题干语义，支持全角字母、序号、分值、百分数与非选择题', () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  for (const [text, kind, stem, choices] of [
    [
      '学习通\n【单选题】（2.0分）\n计算机的核心部件是？\nＡ．CPU\nＢ．鼠标\n提交',
      '单选',
      '计算机的核心部件是?',
      ['CPU', '鼠标'],
    ],
    [
      '驾考宝典\n12/100 单选题\n在路口应该怎么做？\nA 减速\nB 加速\n上一题',
      '单选',
      '在路口应该怎么做?',
      ['减速', '加速'],
    ],
    [
      '智慧树\n1、【多选题】\n选出所有合规的做法。\nA. 甲\nB. 乙\nC. 丙',
      '多选',
      '选出所有合规的做法。',
      ['甲', '乙', '丙'],
    ],
    [
      '雨课堂\n单选题（2分）\nA train travels 2 km. How far?\nA. 1\nB. 2',
      '单选',
      'A train travels 2 km. How far?',
      ['1', '2'],
    ],
    ['微信小程序\n第3题\n概率是多少？\nA\n50%\nB\n60%', '单选', '概率是多少?', ['50%', '60%']],
    ['判断题\n地球是行星。\n正确\n错误', '判断', '地球是行星。', []],
    ['8 ÷ 2 = ?', '短答', '8 ÷ 2 = ?', []],
    ['选择正确的答案：3+1=?\nA. 2\nB. 4', '单选', '选择正确的答案：3+1=?', ['2', '4']],
  ]) {
    const q = Q.parse(text);
    assert.equal(q.error, '', text);
    assert.equal(q.kind, kind);
    assert.equal(q.stem, stem);
    assert.deepEqual([...q.choices], choices);
    assert(q.canSend());
  }
});
test('屏幕里有无关文本或不能确定是题的标签时不自动发送；断网/限流不重试', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  ball.foreground(false);
  for (const page of [
    '小明：晚饭改到七点。\n' + sampleQ,
    '个人资料\nA. 头像\nB. 设置',
    '选择收货地址\n北京市某路',
    '计算机网络课程\n个人中心',
    '聊天记录\n今天有什么安排？\nA. 甲\nB. 乙',
    '选择题\n只有半道题\nA. 甲\nB. 乙\n下一题\nC 丙',
  ]) {
    log.words = page;
    log.events.click();
    await settled();
    assert.equal(log.requests.length, 0, page);
  }
  log.words = sampleQ;
  log.code = 429;
  log.events.click();
  await settled();
  assert.equal(log.requests.length, 1);
  assert.equal(log.shown.at(-1).title, '稍后重试');
  log.code = 401;
  log.events.click();
  await settled();
  assert.equal(log.requests.length, 2);
  assert.equal(log.shown.at(-1).title, '检查密钥');
});
test('模型状态销毁时立即撤销；启动未授权或错误地址时禁止请求', async () => {
  const { ball, log, start, context } = studyPlatform();
  log.permission = -1;
  await assert.rejects(start());
  assert(!ball.smart());
  await assert.rejects(
    ball.start(context, 'http://invalid.test/chat/completions', 'unused', 'mock', 'screen')
  );
  assert(!ball.smart());
  log.permission = 0;
  await start();
  assert(ball.smart());
  log.events.destroy('system');
  assert(!ball.smart());
  assert.equal(log.requests.length, 0);
});

test('换行的长选项按同块缩进接续，独立的底栏不拼到选项中', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  ball.foreground(false);
  const line = (value, x, y) => ({
    value,
    cornerPoints: [
      { x, y },
      { x: x + 180, y },
      { x: x + 180, y: y + 30 },
      { x, y: y + 30 },
    ],
  });
  log.blocks = [
    { lines: [line('单选题', 30, 130), line('过路口应该怎么做？', 30, 190)] },
    { lines: [line('A. 提前减速，', 50, 250), line('观察行人。', 90, 288)] },
    { lines: [line('B. 加速通过', 50, 360)] },
    { lines: [line('下一题', 50, 550)] },
  ];
  log.answer = 'A';
  log.events.click();
  await settled();
  assert.equal(log.requests.length, 1);
  const prompt = JSON.parse(JSON.parse(log.requests[0].options.extraData).messages[1].content);
  assert.deepEqual(prompt.options, ['提前减速,观察行人。', '加速通过']);
});
test('有题型但缺少选项时不可把单选当成填空，禁止私聊前缀混入题面', () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  for (const raw of [
    '单选题\n地球是（ ）',
    '张三：今晚几点见\n下列选哪项？\nA. 甲\nB. 乙',
    '测试群：新的信息\n填空题\n1+2=____',
    '单选题\n2+2等于？\nA. 2\nB. 4\n下一题\n2.另一道题',
  ])
    assert(!Q.parse(raw).canSend(), raw);
});

test('分享模式：不申请截图权限、不截图、不读题库；只在本人点球后发送单题，消费一次', async () => {
  const { ball, context, log } = studyPlatform();
  ball.foreground(true);
  log.permission = -1;
  await ball.start(context, 'https://model.test/v1/chat/completions', 'dummy', 'mock', 'share');
  ball.foreground(false);
  log.events.click();
  await settled();
  assert.equal(log.requests.length, 0);
  assert.equal(log.requested, 0);
  assert.equal(log.shots.length, 0);
  log.sendText('中国的首都是哪里？');
  assert.equal(ball.status(), 'queued');
  assert.equal(log.requests.length, 0);
  log.answer = '北京';
  log.events.click();
  await settled();
  assert.equal(log.shown.at(-1).title, '北京');
  assert.equal(log.requests.length, 1);
  const data = JSON.parse(log.requests[0].options.extraData);
  assert.deepEqual(JSON.parse(data.messages[1].content), { kind: '短答', stem: '中国的首都是哪里?', options: [] });
  assert.equal(data.tools, undefined);
  assert.equal(data.enable_search, undefined);
  log.events.click();
  await settled();
  assert.equal(log.requests.length, 1);
  log.sendText('单选题 1+1=? A.1 B.2 C.3');
  log.answer = 'B';
  log.events.click();
  await settled();
  assert.equal(log.shown.at(-1).title, '答案 B');
  assert.equal(log.requests.length, 2);
  assert.equal(log.shots.length, 0);
  assert.equal(log.restored.length, 0);
  await ball.stop();
  assert(log.unsubscribed);
  log.sendText('中国的首都是哪里？');
  assert.equal(ball.status(), 'off');
});
test('分享文字：拒绝已过期、缺选项、隐私和多题；迟到消息不复用前题', async () => {
  const { ball, context, log } = studyPlatform();
  ball.foreground(true);
  await ball.start(context, 'https://model.test/v1/chat/completions', 'dummy', 'mock', 'share');
  log.sendText(sampleQ);
  log.time += 121000;
  log.events.click();
  await settled();
  for (const text of ['单选题\n这道题的选项是什么？', '学号123456是什么？', '哪个对？\n哪个错？', '如图所示应该选什么？']) {
    log.sendText(text);
    log.events.click();
    await settled();
  }
  log.sendText(sampleQ, 121000);
  log.events.click();
  await settled();
  assert.equal(log.requests.length + log.shots.length, 0);
  await ball.stop();
});
test('联网检索须显式开启、限制官方端点与模型，普通 API 绝不偷加搜索参数', async () => {
  for (const [host, model, expected] of [
    ['api.deepseek.com/v1', 'deepseek-v4-flash', 'deepseek'],
    ['api.deepseek.com', 'deepseek-flash', 'deepseek'],
    ['api.deepseek.com', 'deepseek-v4-pro', ''],
    ['dashscope.aliyuncs.com/compatible-mode/v1', 'qwen-plus', 'qwen'],
    ['api.deepseek.com.untrusted.net/v1', 'deepseek-v4-flash', ''],
    ['api.deepseek.com/v1', 'unknown', ''],
  ]) {
    const { ball, context, log } = studyPlatform();
    ball.foreground(true);
    const start = ball.start(context, `https://${host}/chat/completions`, 'dummy', model, 'share', true);
    if (!expected) {
      await assert.rejects(start);
      assert.equal(log.requests.length, 0);
      continue;
    }
    await start;
    log.sendText(sampleQ);
    log.events.click();
    await settled();
    assert.equal(log.requests.length, 1);
    const body = JSON.parse(log.requests[0].options.extraData);
    if (expected === 'deepseek') {
      assert.deepEqual(body.tools, [{ type: 'deepseek_web_search' }]);
      assert.equal(body.model, 'deepseek-flash');
      assert.equal(body.thinking.type, 'disabled');
      assert.match(log.shown.at(-1).content, /AI/);
      log.calls = [{ calls: [{ type: 'deepseek_web_search', status: 'completed', sources: [{url:'https://example.test'}] }] }];
      log.sendText(sampleQ);
      log.events.click();
      await settled();
      assert.match(log.shown.at(-1).content, /已搜/);
      log.calls = [{ calls: [{ type: 'deepseek_web_search', status: 'failed' }] }];
      log.sendText(sampleQ);
      log.events.click();
      await settled();
      assert.doesNotMatch(log.shown.at(-1).content, /已搜/);
      assert.equal(body.enable_search, undefined);
    } else {
      assert.equal(body.tools, undefined);
      assert.equal(body.enable_search, true);
      assert.equal(body.search_options.forced_search, true);
    }
    assert.equal(log.shots.length, 0);
    await ball.stop();
  }
});
test('普通问句不要求题库或题型；不将聊天、残缺选择题和多题转成问答', () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  for (const text of ['中国的首都是哪里？', '三角形的内角和是多少度？', '12 × 12 等于多少？']) {
    const q = Q.parse(text);
    assert(q.canSend(), text);
    assert.equal(q.kind, '短答');
  }
  for (const text of ['微信\n明天一起吃饭吗？', '下列哪个是正确的？', '单选题\n中国首都是哪里？', '验证码是多少？', '群聊\n中国首都是哪里？'])
    assert(!Q.parse(text).canSend(), text);
});

test('系统分享扩展：只将单条纯文字交给本应用，确认球接收后关闭面板；不转发链接、图片和文件', async () => {
  const sent = [], results = [], subs = new Set();
  const Ext = evaluate(['StudyShare'], 'StudyShare', {
    ShareExtensionAbility: class {},
    commonEventManager: {
      async createSubscriber(info) { return info; },
      async subscribeToEvent(sub, cb) { subs.add(sub); sub.cb = (_, msg) => cb(msg); },
      subscribe(sub, cb) { subs.add(sub); sub.cb = cb; },
      unsubscribe(sub) { subs.delete(sub); },
      publish(event, options, cb) {
        sent.push({event, options}); cb(null);
        for (const sub of subs) {
          assert.equal(sub.publisherBundleName, 'test.study');
          sub.cb(null, {event: event + '.ACK', data: options.parameters.ticket});
        }
      },
    },
    util: { generateRandomUUID: () => 'mock-id' },
    systemShare: {
      getSharedData: async (want) => ({ getRecords: () => want.records }),
      ShareAbilityResultCode: { CLOSE: 1, ERROR: -1 },
    },
    uniformTypeDescriptor: { UniformDataType: types }, setTimeout, clearTimeout,
  });
  const x = new Ext();
  x.context = { applicationInfo: { name: 'test.study' } };
  const session = { async terminateSelfWithResult(result) { results.push(result.resultCode); } };
  const record = {utd: types.PLAIN_TEXT, content: '中国首都是哪里？'};
  const share = (records) => x.onSessionCreate({action: 'ohos.want.action.sendData', records}, session);
  x.onCreate({launchReasonMessage: 'ReasonMessage_SystemShare'});
  for (const rows of [[record,record], [{ ...record, uri: 'file://private' }], [{ ...record, utd: types.HYPERLINK }], [{...record, content: 'https://example.org'}]]) {
    share(rows);
    await settled();
  }
  assert.equal(sent.length, 0);
  share([record]);
  await settled();
  assert.equal(sent.length, 1);
  assert.equal(sent[0].event, 'test.study.STUDY_SELECTION');
  assert.equal(sent[0].options.bundleName, 'test.study');
  assert.equal(sent[0].options.data, record.content);
  assert.equal(results.at(-1), 1);
  assert.equal(subs.size, 0);
});
// Integration: real native ball, read-only extension, scoped IPC, question parser and solver.
// Only the OS, clock and HTTPS are simulated. No advance answer or bank is passed to the ball.
function directPlatform(strict = false) {
  const p = studyPlatform(strict);
  const { log, context } = p;
  const own = context.abilityInfo.bundleName;
  const home = 'org.example.practice';
  log.owner = home;
  log.enabled = true;
  log.installed = true;
  log.lookups = [];
  log.rootReads = 0;
  log.rows = ['返回', '单选题', '下列哪个数是偶数？', 'A', '9', 'B. 12', '下一题'];
  function node(value, children = [], settings = {}) {
    const fields = { windowId: 12, bundleName: log.owner, isVisible: true, editable: false,
      isPassword: false, componentType: 'Text', children, text: value, ...settings };
    return { async attributeValue(key) {
      if (key === 'text') log.lookups.push(value);
      if (key === 'children' && children.length) await log.readWait;
      return fields[key];
    } };
  }
  const os = { applicationInfo: { name: own }, async getWindowRootElement() {
    log.rootReads++;
    if (log.denied) throw Object.assign(Error('denied'), {code: 9300003});
    return node('', log.rows.map(v => typeof v === 'string' ? node(v) : node(v[0], [], v[1])),
      log.swap && log.rootReads % 2 === 0 ? {windowId: 98} : {});
  } };
  const Access = evaluate(['StudyQuestion', 'StudyNodes', 'StudyAccess'], 'StudyAccess', {
    AccessibilityExtensionAbility: class { context = os; },
    commonEventManager: log.bus, Date: { now: () => log.time },
  });
  const ext = new Access();
  p.connect = async () => { ext.onConnect(); await settled(); };
  p.disconnect = () => ext.onDisconnect();
  p.begin = async () => {
    p.ball.foreground(true);
    await p.ball.start(context, 'https://model.test/v1/chat/completions', 'dummy', 'mock', 'direct');
    p.ball.foreground(false);
  };
  p.tap = async () => { log.events.click(); await settled(); };
  return p;
}
test('直读：扩展连接和启球不读屏，点一次球从当前文字节点直接问 API、空题库显示答案，切换题目不复用', async () => {
  const p = directPlatform(), { log, ball } = p;
  await p.connect(); await p.begin();
  assert.equal(log.rootReads, 0);
  assert.equal(log.requests.length, 0);
  assert.equal(ball.source(), 'direct');
  assert.equal(typeof ball.setPractice, 'undefined');
  await p.tap();
  assert.equal(log.shown.at(-1).title, '答案 B');
  assert.equal(log.requests.length, 1);
  const input = JSON.parse(log.requests[0].options.extraData);
  assert.deepEqual(JSON.parse(input.messages[1].content), {kind:'单选', stem:'下列哪个数是偶数?', options:['9', '12']});
  assert.equal(log.requests[0].options.header.Authorization, 'Bearer dummy');
  assert(!JSON.stringify(log.wire).includes('dummy'));
  log.rows = ['中国的首都是哪里？']; log.answer = '北京'; await p.tap();
  assert.equal(log.shown.at(-1).title, '北京');
  assert.equal(log.requests.length, 2);
  assert.equal(log.requested + log.shots.length + log.restored.length, 0);
  await ball.stop(); p.disconnect(); assert.equal(log.listeners.size, 0);
});
test('直读：无扩展、无授权、断开、拒读不请求截屏权限，不读取或自动替换为分享', async () => {
  const p = directPlatform(), {log,ball} = p;
  for (const key of ['installed', 'enabled']) {
    log[key] = false; await assert.rejects(p.begin, /直读/); log[key] = true;
    assert.equal(ball.status(), 'off');
  }
  await p.connect(); await p.begin(); log.denied = true; await p.tap();
  assert.equal(log.shown.at(-1).title, '无读取权限');
  p.disconnect(); log.denied = false; await p.tap(); log.expire.get(8)?.(); await settled();
  assert.equal(log.shown.at(-1).title, '直读未连接');
  assert.equal(log.requests.length + log.requested + log.shots.length, 0);
  await ball.stop();
});
test('直读：绑定首个练习应用，隐藏内容不读；输入框、敏感题、混合应用、换窗和多题拒发', async () => {
  const p = directPlatform(), {log,ball} = p;
  await p.connect(); await p.begin();
  log.rows.push(['隐藏内容', {isVisible:false}]); await p.tap();
  assert.equal(log.requests.length, 1);
  assert(!log.lookups.includes('隐藏内容'));
  log.owner = 'org.other.mail'; log.lookups.length = 0; await p.tap();
  assert.deepEqual(log.lookups, []);
  log.owner = 'org.example.practice';
  for (const flag of [{isPassword:true}, {editable:true}, {componentType:'TextInput'}, {bundleName:'org.other.mail'}]) {
    log.rows = [['不能读取',flag], '中国的首都是哪里？']; await p.tap();
    assert(!log.lookups.includes('不能读取'));
  }
  for (const rows of [['学号 12345', '单选题 2+3=?','A. 3','B. 5'], ['单选题 1+2=?', 'A. 2', 'B. 3', '下一题','单选题 2+3=?','A. 3','B. 5'], ['图中哪个正确？','A. a','B. b'], [], ['你好'], Array(200).fill('过长')]) {
    log.rows = rows; await p.tap();
  }
  log.swap = true; log.rootReads = 0; log.rows = ['中国的首都是哪里？']; await p.tap();
  assert.equal(log.requests.length, 1);
  assert.equal(log.requested + log.shots.length, 0);
  await ball.stop(); p.disconnect();
});
test('直读：读节点时取消、超时和关闭球都不会提交迟到的题目', async () => {
  for (const action of ['cancel','expire','stop']) {
    const p = directPlatform(), {log,ball} = p;
    await p.connect(); await p.begin();
    let release; log.readWait = new Promise(r => release = r); await p.tap();
    log.time += action === 'expire' ? 8100 : 700;
    if (action === 'stop') await ball.stop(); else if (action === 'cancel') await p.tap(); else ball.status();
    release(); await settled();
    assert.equal(log.requests.length + log.shots.length, 0);
    assert.equal(log.lookups.length, 0);
    await ball.stop(); p.disconnect(); assert.equal(log.listeners.size,0);
  }
});
test('直读：页面标题和导航不离开扩展；只在当前会话发题，撤销扩展后不再读取', async () => {
  const p = directPlatform(), {log,ball} = p;
  await p.connect(); await p.begin();
  log.rows = ['某个页面标题', '返回', '多选题', '下列哪些数是偶数？', 'A. 2', 'B. 3', 'C. 4', '下一题', '底栏文字'];
  log.answer = 'AC'; await p.tap();
  assert.equal(log.shown.at(-1).title, '答案 AC');
  assert.doesNotMatch(JSON.stringify(log.wire), /某个页面标题|底栏文字|返回|下一题/);
  const count = log.rootReads;
  log.enabled = false; await p.tap();
  assert.equal(log.rootReads, count);
  assert.equal(log.requests.length, 1);
  assert.equal(log.shown.at(-1).title, '无读取权限');
  await ball.stop(); p.disconnect();
});
test('直读：不处理过期或重复的读请求，扩展停用时拒绝未完成的读取，关闭后不遗留订阅', async () => {
  const p = directPlatform(), {log,ball} = p;
  await p.connect(); await p.begin(); await p.tap();
  const {event,...request} = log.wire.find(d => d.data === 'read');
  log.bus.publish(event,request,()=>{});
  log.bus.publish(event,{...request,parameters:{...request.parameters,ticket:'a'.repeat(36),sentAt:1}},()=>{});
  await settled(); assert.equal(log.rootReads, 2);
  let release; log.readWait = new Promise(r => release = r); await p.tap();
  p.disconnect(); release(); await settled(); log.expire.get(8)?.(); await settled();
  assert.equal(log.requests.length,1);
  assert.equal(log.shown.at(-1).title,'直读未连接');
  await ball.stop(); assert.equal(log.listeners.size,0);
});
test('直读：签名包输入只声明读取能力，不注入手势、注册页面变化回调或引入取像通道', () => {
  const root = new URL('../entry/src/main/',import.meta.url);
  const manifest = JSON.parse(readFileSync(new URL('module.json5',root),'utf8')).module;
  const ext = manifest.extensionAbilities.find(d => d.type === 'accessibility');
  assert.equal(ext.name,'StudyAccess');
  assert.equal(ext.metadata[0].name,'ohos.accessibleability');
  const profile = JSON.parse(readFileSync(new URL('resources/base/profile/study_access.json',root),'utf8'));
  assert.deepEqual(profile.accessibilityCapabilities,['retrieve']);
  assert.deepEqual(profile.accessibilityEventConfigure,[]);
  assert(!manifest.requestPermissions.some(p => /ACCESSIBILITY/.test(p.name)));
  for (const f of ['StudyGate','StudyDirect','StudyAccess','StudyNodes'])
    assert.doesNotMatch(src(f), /injectGesture|performAction|onAccessibilityEvent|onKeyEvent|screenshot|screenCapture|NetworkKit|pasteboard|hilog|console\.|getWindows\(/i);
});


test('直读状态：区分隐藏、无检索能力、已禁用、列表不一致，安装不能代替授权', () => {
  const own = 'test.study';
  const info = {bundleName: own, name:'StudyAccess', capabilities:['retrieve'], needHide:false};
  const lists = {enable:[], disable:[info], install:[info]};
  const Direct = evaluate(['StudyGate', 'StudyDirect'], 'StudyDirect', {
    canIUse: () => true,
    accessibility: {getAccessibilityExtensionListSync: (type, state) => lists[state]},
  });
  assert.equal(Direct.status(own), 'disabled');
  info.needHide = true;
  assert.equal(Direct.status(own), 'hidden');
  info.needHide = false; info.capabilities = [];
  assert.equal(Direct.status(own), 'unconfigured');
  info.capabilities = ['retrieve']; lists.disable = [];
  assert.equal(Direct.status(own), 'unknown');
  lists.enable = [{...info, bundleName:'other.app'}];
  assert.notEqual(Direct.status(own), 'enabled');
  lists.enable = [info];
  assert.equal(Direct.status(own), 'enabled');
  info.capabilities = [];
  assert.equal(Direct.status(own), 'limited');
});

test('直读：先等结果订阅生效再握手，启动中被关闭不留订阅', async () => {
  for (const stop of [true, false]) {
    const p = directPlatform(), {log, ball} = p;
    await p.connect();
    const gate = Promise.withResolvers(); log.registration = gate.promise;
    const launch = p.begin(); await settled();
    assert.equal(log.wire.length, 0);
    if (stop) await ball.stop();
    gate.resolve();
    if (stop) await assert.rejects(launch); else { await launch; await ball.stop(); }
    assert.equal(log.rootReads + log.requests.length + log.requested + log.shots.length, 0);
    p.disconnect(); assert.equal(log.listeners.size, 0);
  }
});

test('直读：读题时授权被撤销，不向模型提交已取回的题目', async () => {
  const p = directPlatform(), {log,ball} = p;
  await p.connect(); await p.begin();
  const gate = Promise.withResolvers(); log.readWait = gate.promise;
  await p.tap(); log.enabled = false; gate.resolve(); await settled();
  assert.equal(log.requests.length + log.requested + log.shots.length, 0);
  assert.equal(log.shown.at(-1).title, '无读取权限');
  await ball.stop(); p.disconnect();
});

test('分享：订阅未就绪不显示已开启，订阅失败不能假成功', async () => {
  for (const fail of [false, true]) {
    const {log,ball,context} = studyPlatform(); ball.foreground(true);
    const gate = Promise.withResolvers(); log.registration = gate.promise; log.rejectRegistration = fail;
    const launch = ball.start(context, 'https://model.test/v1/chat/completions','dummy','mock','share');
    await settled(); assert.equal(log.launches,0); gate.resolve();
    if (fail) { await assert.rejects(launch,/分享/); assert.equal(ball.status(), 'off'); }
    else { await launch; assert.equal(ball.status(), 'ready'); await ball.stop(); }
    assert.equal(log.listeners.size + log.requests.length + log.requested, 0);
  }
});

test('分享扩展：匹配两种纯文本，等确认通道就绪，关闭会话后不再发送', async () => {
  const manifest = JSON.parse(readFileSync(new URL('../entry/src/main/module.json5', import.meta.url),'utf8')).module;
  const uris = manifest.extensionAbilities.find(d => d.name === 'StudyShare').skills[0].uris;
  assert.deepEqual(uris.map(u => u.utd).sort(),[types.PLAIN_TEXT, types.TEXT]);
  for (const interrupted of [false, true]) {
    const gate = Promise.withResolvers(); const sent = [], results = [], active = new Set();
    const bus = {
      async createSubscriber(info) {return info;},
      async subscribeToEvent(sub, cb) {await gate.promise; active.add(sub); sub.receive = cb;},
      unsubscribe(sub) {active.delete(sub);},
      publish(event, opts, cb) {
        sent.push(opts.data); cb(null);
        for (const sub of active) sub.receive({event:event+'.ACK',data:opts.parameters.ticket});
      },
    };
    const Ext = evaluate(['StudyShare'], 'StudyShare', {
      ShareExtensionAbility: class {}, commonEventManager: bus, util:{generateRandomUUID:()=> 'fixture'},
      systemShare:{getSharedData:async () => ({getRecords:() => [{utd:types.TEXT,content:'练习题'}]}),
        ShareAbilityResultCode:{CLOSE:1,ERROR:-1}},
      uniformTypeDescriptor:{UniformDataType:types}, setTimeout, clearTimeout,
    });
    const x = new Ext(); x.context = {applicationInfo:{name:'test.study'}};
    const session = {async terminateSelfWithResult(r) {results.push(r.resultCode);}};
    x.onCreate({launchReasonMessage:'ReasonMessage_SystemShare'});
    x.onSessionCreate({action:'ohos.want.action.sendData'},session); await settled();
    assert.deepEqual(sent,[]); assert.deepEqual(results,[]);
    if (interrupted) x.onSessionDestroy(session);
    gate.resolve(); await settled();
    assert.deepEqual(sent,interrupted ? [] : ['练习题']); assert.deepEqual(results,interrupted ? [] : [1]);
    assert.equal(active.size,0);
  }
});

test('模拟练习排版：四位数进度、独立判断按钮、带分值题型和全角选项；不把图题当纯文字题', () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  for (const method of ['fromNodes','fromSelection']) {
    const tf = Q[method]('驾考宝典\n顺序练习\n3/2100\n判断题\n通过路口时应当注意观察。\n正确\n错误\n下一题');
    assert(tf.canSend(), tf.error); assert.equal(tf.kind,'判断'); assert.equal(tf.stem,'通过路口时应当注意观察。');
    const choice = Q[method]('学习通\n1.（多选题，2.0分）下列哪些数是偶数？ Ａ．2 Ｂ．3 Ｃ．4');
    assert(choice.canSend(), choice.error); assert.equal(choice.kind,'多选');
    assert.equal(choice.stem,'下列哪些数是偶数?'); assert.deepEqual([...choice.choices],['2','3','4']);
    const other = Q[method]('【单选题】（1.5分）二加二等于多少？ A.3 B.4');
    assert(other.canSend()); assert.equal(other.stem, '二加二等于多少?');
    for (const text of ['判断题\n该标志表示禁止通行。\n正确\n错误', '单选题\n这一组交通警察手势是什么信号？\nA.停车\nB.直行',
      '单选题\n下列标志中哪个表示注意行人？\nA.\uFFFC\nB.\uFFFC', '【单选题】\n哪个正确？\nA.1\nB.2\n2.（单选题，2分）哪个正确？\nA.2\nB.4'])
      assert(!Q[method](text).canSend(),text);
  }
});


test('直读授权不等于截屏授权：启动和关闭状态不误报截图，丢失直读通道也不允许取像', async () => {
  const p = directPlatform(), {log, ball} = p;
  const transitions = [];
  ball.bind(phase => transitions.push([phase, ball.source(), ball.smart()]));
  await p.connect(); await p.begin();
  assert.deepEqual(transitions.find(s => s[0] === 'starting'), ['starting','direct',true]);
  const direct = ball.direct; direct.close(); ball.direct = undefined;
  await p.tap();
  assert.equal(ball.source(), 'direct'); assert.equal(log.shown.at(-1).title, '直读未连接');
  assert.equal(log.requested + log.shots.length + log.requests.length + log.rootReads, 0);
  ball.foreground(true); await ball.stop(); p.disconnect();
  assert.equal(transitions.find(s => s[0] === 'closing')[1], 'direct');
  assert.equal(ball.source(), '');
});

test('直读扩展冷启动：仅补发一次握手，绝不补发读题或提交请求', async () => {
  const p = directPlatform(), {log,ball} = p;
  const start = p.begin(); await settled();
  assert.equal(log.wire.filter(x => x.data === 'ping').length,1);
  await p.connect();
  assert.equal(typeof log.expire.get(9),'function');
  log.expire.get(9)(); await start;
  assert.equal(log.rootReads + log.requests.length + log.requested,0);
  assert.equal(log.expire.size,0);
  await p.tap();
  assert.equal(log.wire.filter(x => x.data === 'read').length,1);
  assert.equal(log.requests.length,1); assert.equal(log.shots.length,0);
  await ball.stop(); p.disconnect();
});

test('直读扩展冷启动：等待握手时撤销授权，不再发消息且清理订阅', async () => {
  const p = directPlatform(), {log,ball} = p;
  const start = p.begin(); await settled(); log.enabled = false;
  assert.equal(typeof log.expire.get(9),'function'); log.expire.get(9)();
  await assert.rejects(start,/直读/);
  assert.equal(log.wire.filter(x => x.data === 'ping').length,1);
  assert.equal(log.rootReads + log.requests.length + log.requested + log.shots.length,0);
  assert.equal(log.expire.size + log.listeners.size,0); assert.equal(ball.status(),'off');
});


test('直读授权：启用、禁用冲突或登记缺失时，即使能握手也不启动，不回退截图', async () => {
  const p = directPlatform();
  await p.connect(); p.log.contradiction = true;
  await assert.rejects(p.begin, /直读/);
  assert.equal(p.ball.status(), 'off');
  assert.equal(p.log.wire.length + p.log.rootReads + p.log.requests.length + p.log.shots.length + p.log.requested, 0);
  p.disconnect();
});

test('直读授权：查询失败、登记缺失、重复记录、能力不一致都不能只凭 enable 判为可读', () => {
  const own = 'test.study', info = {bundleName: own, name: 'StudyAccess', capabilities: ['retrieve'], needHide: false};
  const lists = {enable: [info], disable: [], install: []};
  const Direct = evaluate(['StudyGate', 'StudyDirect'], 'StudyDirect', {
    canIUse: () => true, accessibility: {getAccessibilityExtensionListSync: (_, state) => {
      if (!lists[state]) throw Error('system error');
      return lists[state];
    }},
  });
  assert.equal(Direct.status(own), 'unknown');
  lists.install = [info]; lists.disable = undefined;
  assert.equal(Direct.status(own), 'unknown');
  lists.disable = []; lists.install = [{...info, capabilities: []}];
  assert.notEqual(Direct.status(own), 'enabled');
  lists.install = [info, info];
  assert.equal(Direct.status(own), 'unknown');
  lists.install = [info]; lists.enable = [info, info];
  assert.equal(Direct.status(own), 'unknown');
  lists.enable = [info];
  assert.equal(Direct.status(own), 'enabled');
});

test('直读授权：发题前出现列表冲突，丢弃结果且不调用模型', async () => {
  const p = directPlatform(); await p.connect(); await p.begin();
  const gate = Promise.withResolvers(); p.log.readWait = gate.promise;
  await p.tap(); p.log.contradiction = true; gate.resolve(); await settled();
  assert.equal(p.log.requests.length + p.log.requested + p.log.shots.length, 0);
  assert.equal(p.log.shown.at(-1).title, '无读取权限');
  await p.ball.stop(); p.disconnect();
});

test('直读消息通道：订阅超时退出启动、清空模型，迟到订阅不能发握手', async () => {
  const p = directPlatform(), {log,ball}=p;
  await p.connect();const hold=Promise.withResolvers();log.registration=hold.promise;
  const start = p.begin();await settled();
  assert.equal(typeof log.expire.get(10), 'function');
  log.expire.get(10)();await assert.rejects(start,/直读消息通道/);
  assert.equal(ball.status(),'off');assert.equal(ball.smart(),false);
  hold.resolve();await settled();p.disconnect();
  assert.equal(log.wire.length + log.listeners.size + log.expire.size + log.requested + log.shots.length + log.requests.length,0);
});

test('直读消息通道：系统未启用、订阅失败、无扩展回复三种错误不混淆', async () => {
  const p = directPlatform(), {log,ball}=p;
  log.enabled=false;await assert.rejects(p.begin,/直读未启用/);
  log.enabled=true;log.rejectRegistration=true;
  await assert.rejects(p.begin,/直读消息通道/);
  log.rejectRegistration=false;const start=p.begin();await settled();
  log.expire.get(8)();await assert.rejects(start,/直读服务未响应/);
  assert.equal(ball.status(),'off');assert.equal(log.expire.size + log.listeners.size,0);
  assert.equal(log.rootReads + log.requests.length + log.requested + log.shots.length,0);
});

test('直读专版：拒绝旧调用、截屏、分享与本机题库，正常直读保持一次点击一次请求', async () => {
  const p = directPlatform(true), {ball,log,context}=p;
  await p.connect();ball.foreground(true);
  await assert.rejects(ball.start(context),/仅支持点球直读/);
  for (const source of ['screen','share','']) {
    await assert.rejects(ball.start(context,'https://model.test/v1/chat/completions','dummy','mock',source),/仅支持点球直读/);
  }
  assert.equal(log.requested + log.launches + log.shots.length + log.wire.length,0);
  log.enabled=false;await assert.rejects(p.begin,/直读未启用/);
  assert.equal(log.rootReads + log.requests.length,0);
  log.enabled=true;await p.begin();await p.tap();
  assert.equal(log.requests.length,1);assert.equal(log.shown.at(-1).title,'答案 B');
  assert.equal(log.requested + log.shots.length,0);
  p.disconnect();await p.tap();log.expire.get(8)?.();await settled();
  assert.equal(log.requested + log.shots.length,0);assert.equal(log.requests.length,1);
  await ball.stop();
});

test('直读专版：模型响应到达时已撤销授权，不展示旧答案', async () => {
  const p = directPlatform(true), {ball,log}=p;
  await p.connect(); await p.begin();
  const gate = Promise.withResolvers(); log.netWait = gate.promise;
  await p.tap(); assert.equal(log.requests.length,1);
  log.enabled = false; gate.resolve(); await settled();
  assert.equal(log.shown.at(-1).title,'无读取权限');
  assert.ok(!log.shown.some(x => x.title.startsWith('答案')));
  await ball.stop(); p.disconnect();
});


test('截屏诊断：区分拒绝、取像失败、识字异常、空白、过长及缺少选项，不显示原文或联网', async () => {
  const {ball,log,start} = studyPlatform();
  await start();
  ball.foreground(false);
  for (const [failure, crash, text, title, hint] of [
    [{code:201}, false, '', '需截屏授权'],
    [{code:401}, false, '', '截屏失败'],
    [null, true, '', '识字失败'],
    [null, false, '  \n ', '未读到字'],
    [null, false, '甲'.repeat(12001), '页面太长'],
    [null, false, '玩法介绍\n\n练习记录', '未认出题', '已读2行'],
    [null, false, '单选题\n哪个是偶数？\n9\n12\n15', '未读出选项', '开启AI看图'],
    [null, false, '单选题\n哪个是偶数？\nA9\nC12', '文字漏项', '开启AI看图'],
  ]) {
    log.captureFailure=failure;log.ocrError=crash;log.words=text;
    log.events.click();await settled();
    const shown=log.shown.at(-1);
    assert.equal(shown.title,title);
    if (hint) assert.equal(shown.content,hint);
    assert.doesNotMatch(JSON.stringify(shown),/玩法|偶数|练习记录|甲/);
    assert.equal(ball.status(),'failed');
    assert.equal(log.requests.length+log.restored.length,0);
  }
  await ball.stop();
});
test('截屏 OCR：紧贴的选项、全角括号、圆圈字母与小写编号均按原序提取，保护负号与小数', async () => {
  const {ball,log,start}=studyPlatform();await start();ball.foreground(false);
  for (const rows of ['A9\nB12\nC15','（A）9\n（B）12\n（C）15','Ⓐ 9\nⒷ 12\nⒸ 15',
    'Ａ9\nＢ12\nＣ15','a. 9\nb. 12\nc. 15', '【A】9\n【B】12\n【C】15', 'A、9\nB12\nC. 15']) {
    log.words='09:20 5G\n第 1 题 单选题\n下列哪个数是偶数？\n'+rows+'\n下一题';
    log.events.click();await settled();
    assert.equal(log.shown.at(-1).title,'答案 B',rows);
    const req=JSON.parse(log.requests.at(-1).options.extraData);
    assert.deepEqual(JSON.parse(req.messages[1].content),{kind:'单选',stem:'下列哪个数是偶数?',options:['9','12','15']});
  }
  log.words='单选题\n哪项正确？\nA向左\nB向右\nC直行';log.events.click();await settled();
  assert.deepEqual(JSON.parse(JSON.parse(log.requests.at(-1).options.extraData).messages[1].content).options,['向左','向右','直行']);
  log.words='单选题\n哪个数最小？\nA-1.2\nB-3.7';log.events.click();await settled();
  assert.deepEqual(JSON.parse(JSON.parse(log.requests.at(-1).options.extraData).messages[1].content).options,['-1.2','-3.7']);
  assert.equal(log.restored.length,0);assert.equal(log.shots.length,log.requests.length);
  await ball.stop();
});
test('截屏 OCR：真实样图的判断题标题误字只能在编号和正误选项同时存在时校正',async()=>{
  const {ball,log,start}=studyPlatform();await start();ball.foreground(false);
  log.words='第4题判断是\n\n地球是太阳系中的行星。\n正确\n错误';log.answer='正确';
  log.events.click();await settled();
  assert.equal(log.shown.at(-1).title,'正确');
  assert.deepEqual(JSON.parse(JSON.parse(log.requests[0].options.extraData).messages[1].content),{kind:'判断',stem:'地球是太阳系中的行星。',options:[]});
  log.words='第4题判断是\n地球是太阳系中的行星。';log.events.click();await settled();
  assert.equal(log.requests.length,1);await ball.stop();
});
test('截屏 OCR：紧凑题面不放松隐私、混题、图题、缺项或普通页面的拦截',async()=>{
  const {ball,log,start}=studyPlatform();await start();ball.foreground(false);
  for(const page of ['聊天记录\n请选择？\nA姓名\nB地址','第1题 单选题\n手机验证码是什么？\nⒶ9\nⒷ12',
    '会员中心\nA会员\nB会员', '单选题\n下列哪个正确？\nA甲\nC丙', '单选题\n如图所示，哪个正确？\nA甲\nB乙',
    '单选题\n哪个是偶数？\nA1\nB2\nC3\n下一题\n第2题 单选题\n哪个是奇数？\nA4\nB5',
    '用户资料\n账户余额\nⒶ10\nⒷ20', '单选题\n哪个正确？\nA1\nB2\nC']){
    log.words=page;log.events.click();await settled();assert.equal(log.requests.length,0,page);
  }
  await ball.stop();
});

test('截屏：先定位题块，题前标题、进度、控件和题后工具栏都不进入 AI', async () => {
  const {ball,log,start}=studyPlatform(); await start(); ball.foreground(false);
  for (const raw of [
    '21:38 5G\n《数学》章节自测\n第 4 题 单选题\n3 × 4 等于多少？\nA. 8\nB. 12\n收藏 纠错 答题卡',
    '专项训练 · 第三章\n答题进度：4/15\n题型：单选题（2分）\n3 × 4 等于多少？\nA8\nB12\n确认答案',
    '返回  随堂测验  更多\n4、【单选题】\n3 × 4 等于多少？\nA. 8\nB. 12\n解析 收藏 反馈',
    '单选题\n3 × 4 等于多少？\nA. 8\nB. 12\n本题正确率：82%\n上一题 下一题',
    '数学基础训练\n4/20 单选题\n3 × 4 等于多少？\nⒶ 8  Ⓑ 12\n提交本题',
    '剩余时间：00:55:21  答题卡\n单选题\n3 × 4 等于多少？\n（A）8 （B）12\n4 / 20   下一题',
    '章节练习\n3 × 4 等于多少？\nA. 8\nB. 12\n查看答案',
    '相册\n今天 18:32\n第4题 单选题\n3 × 4 等于多少？\nA. 8\nB. 12\n分享 编辑 删除 更多',
  ]) {
    const n=log.requests.length; log.words=raw; log.events.click(); await settled();
    assert.equal(log.requests.length,n+1,JSON.stringify(log.shown.at(-1))+' '+raw);
    assert.deepEqual(JSON.parse(JSON.parse(log.requests.at(-1).options.extraData).messages[1].content),{kind:'单选',stem:'3 × 4 等于多少?',options:['8','12']});
    assert.equal(log.shown.at(-1).title,'答案 B');
  }
  assert.equal(log.restored.length,0);await ball.stop();
});
test('截屏：前后切分不得误删否定、条件、同屏题目、敏感内容和残缺选项',()=>{
  const Q=evaluate(['StudyQuestion'],'StudyQuestion',{});
  const block='第4题 单选题\n3 × 4 等于多少？\nA. 8\nB. 12';
  for(const text of ['张三：今晚见\n'+block,'私信\n'+block,'A. 上题\nB. 选项\n'+block,
    '正确的是？\n'+block,'如图所示\n'+block,'判断题\n水是液体。\n'+block,
    '单选题\n前题条件\n'+block,block+'\n收藏 纠错 答题卡\n第5题 判断题\n地球是行星。',
    block+'\n某段未确定的选项续文',block+'\nD. 5',block+'\n手机验证码：123456',
    '群聊\n'+block,'前提：只考虑整数\n'+block,'今天一起吃饭吗？\nA. 好\nB. 不好\n'+block]){
    assert.equal(Q.fromScreen(text).canSend(),false,text);
  }
  const q=Q.fromScreen('随堂练习\n第2题  单选题\n请用八进制表示计算结果。\n7 + 1 等于多少？\nA. 8\nB. 10\n答题卡 2/12');
  assert(q.canSend());assert.equal(q.stem,'请用八进制表示计算结果。7 + 1 等于多少?');
});
test('截屏：本机 OCR 把长选项拆成不同块时，按文字列与行距合并、排除导航栏',async()=>{
  const {ball,log,start}=studyPlatform(); await start();ball.foreground(false);
  const row=(value,x,y,w)=>({lines:[{value,cornerPoints:[{x,y},{x:x+w,y},{x:x+w,y:y+32},{x,y:y+32}]}]});
  log.blocks=[row('第 2 题 单选题',40,160,300),row('路口应该怎么做？',40,216,320),row('A',40,310,30),
    row('提前减速，',124,311,176),row('注意行人。',124,354,180),row('B. 直接通过',40,439,280),row('收藏 答题卡',110,600,300)];
  log.events.click();await settled();assert.equal(log.requests.length,1);
  assert.deepEqual(JSON.parse(JSON.parse(log.requests[0].options.extraData).messages[1].content).options,['提前减速,注意行人。','直接通过']);await ball.stop();
});
test('本机密钥：系统安全存储、重启复用、精确地址隔离、替换、删除和异常，不向网页回传密钥',async()=>{
  let record; const replies=[],calls=[],records=new Map();
  const Tag={ALIAS:1,SECRET:2,ACCESSIBILITY:3,SYNC_TYPE:4,CONFLICT_RESOLUTION:5,RETURN_TYPE:6,DATA_LABEL_CRITICAL_1:7,IS_PERSISTENT:8};
  const asset={Tag,Accessibility:{DEVICE_UNLOCKED:2},SyncType:{NEVER:0},ConflictResolution:{OVERWRITE:0},ReturnType:{ALL:0},ErrorCode:{NOT_FOUND:24000002},
    addSync(m){record=new Map(m);records.set(m.get(Tag.ALIAS).toString(),record)},
    querySync(m){const found=records.get(m.get(Tag.ALIAS).toString());if(!found)throw {code:24000002};return [found]},
    removeSync(m){records.delete(m.get(Tag.ALIAS).toString())}};
  const make=()=>{const Host=evaluate(['ScreenInput','NovaHost'],'NovaHost',{asset,studyReader:{webOCR:false},
    util:{Base64Helper:class {},TextEncoder:class {encodeInto(s){return Buffer.from(s)}},TextDecoder:{create:()=>({decodeToString:b=>b.toString()})}},
    studyBall:{disableAI(){},status(){return 'ready'},async start(_,url,key){calls.push([url,key])}}});
    const h=new Host({runJavaScript:async x=>replies.push(x)}); h.attach({});return h};
  const url='https://model.test/v1/chat/completions', other=url.replace('/v1','/v2'), id='beef0000-0000-4000-8000-000000000000';
  const a=make();assert.equal(a.modelKey('status',url,''),'empty');assert.equal(a.modelKey('save',url,'unit-test-only'),'ready');
  assert.equal(record.get(3),2);assert.equal(record.get(4),0);assert.equal(record.get(5),0);assert.notEqual(record.get(8),true);
  const b=make();assert.equal(b.modelKey('status',url,''),'ready');assert.equal(b.modelKey('status',other,''),'empty');
  const lan='http://10.0.1.5:3425/v1/chat/completions';
  assert.equal(b.modelKey('save',lan,'unit-test-lan'),'ready');
  assert.equal(make().modelKey('status',lan,''),'ready');
  assert.equal(b.modelKey('status',lan.replace('3425','3426'),''),'empty');
  assert.equal(b.modelKey('status',lan.replace('10.0.1.5','10.0.1.6'),''),'empty');
  assert.equal(b.modelKey('save',lan.replace('10.0.1.5','203.0.113.4'),'unit-test-lan'),'error');
  assert.equal(b.modelKey('clear',lan,''),'empty');
  assert.equal(b.modelKey('status',url,''),'ready');
  b.studyBeginAI(id,other,'','mock','screen',false);await settled();assert.equal(calls.length,0);
  b.studyBeginAI(id,url,'','mock','screen',false);await settled();assert.deepEqual(calls,[[url,'unit-test-only']]);
  assert.equal(b.modelKey('save',url,'unit-test-replaced'),'ready');assert.equal(b.modelKey('save',url,'a\nb'),'error');
  const c=make(); c.studyBeginAI(id,url,'','mock','screen',false);await settled();assert.equal(calls.at(-1)[1],'unit-test-replaced');
  assert.equal(c.modelKey('clear',url,''),'empty');assert.equal(make().modelKey('status',url,''),'empty');
  assert(!JSON.stringify(replies).includes('unit-test'));asset.addSync=()=>{throw Error('locked')};assert.equal(c.modelKey('save',url,'unit-test-only'),'error');
});

test('带状态栏的离线样图：兼容 OCR 把选项分隔点识别为逗号，不动选项内部数值',()=>{
  const Q=evaluate(['StudyQuestion'],'StudyQuestion',{});
  for(const row of ['B.，12','B，12','B, 12']) {
    const q=Q.fromScreen(`18:42  5G 87%\r\n返回四则运算更多\r\n题型: 单选题\r\n下列哪个数是偶数?\r\nA. 9\r\n${row}\r\nC. 15\r\nD. 17\r\n上一题  4/15  下一题`);
    assert.equal(q.error,''); assert.equal(q.stem,'下列哪个数是偶数?');assert.deepEqual([...q.choices],['9','12','15','17']);
  }
  const q=Q.fromScreen('【单选题】\n哪个数更大？\nA. -1,234.5\nB, -1,234.6');
  assert.deepEqual([...q.choices],['-1,234.5','-1,234.6']);
});
test('截屏：同排的题号、分数、计时及选项标号，保留多行限定与非选项百分号',()=>{
  const Q=evaluate(['StudyQuestion'],'StudyQuestion',{});
  for (const top of ['单选题  2.0分  4/20','第4题 单选题  4/20','4. [单选题] (2分)  剩余时间 01:52','单选题（2分）  4 / 20']) {
    const q=Q.fromScreen('返回  课堂自测  更多\n'+top+'\n下列哪个更大？\nA\n50%\nB\n60%\n上一题  4/20  下一题');
    assert.equal(q.error,'',top);assert.equal(q.stem,'下列哪个更大?',top);assert.deepEqual([...q.choices],['50%','60%']);
  }
  for (const raw of ['单选题\n选出 3/4\n对应的百分数？\nA. 75%\nB. 50%','单选题\n哪项等于 3/4\n乘以 2 的结果？\nA. 1.5\nB. 0.5']) assert.match(Q.fromScreen(raw).stem,/3\/4/);
});
test('图题：识别到“如图”时保留题面并把本次截图作为 image_url 交给视觉模型', async () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  const raw = '第 1 题 单选题\n如图所示，哪个标志表示禁止通行？\nA. 甲\nB. 乙';
  assert.equal(Q.fromScreen(raw).error, '需看原图');
  const q = Q.fromScreen(raw, true);
  assert.equal(q.error, '');
  assert.equal(q.requiresImage, true);
  assert(q.canSend());
  const requests = [];
  const Solver = evaluate(['StudyQuestion', 'StudySolver'], 'StudySolver', {
    util: { Base64Helper: class { encodeToStringSync(bytes) { return Buffer.from(bytes).toString('base64'); } } },
    http: {
      RequestMethod: { POST: 'POST' }, HttpDataType: { STRING: 0 },
      createHttp: () => ({ async request(url, options) {
        requests.push({ url, options });
        return { responseCode: 200, result: JSON.stringify({ choices: [{ message: { content: '{"answer":"B"}' } }] }) };
      }, destroy() {} }),
    },
  });
  const solver = new Solver();
  solver.enable('https://vision.test/v1/chat/completions', 'key', 'vision-model');
  assert.equal(await solver.solve(q, new Uint8Array([1, 2, 3]).buffer), 'B');
  const body = JSON.parse(requests[0].options.extraData);
  assert.equal(body.messages[1].content[1].type, 'image_url');
  assert.equal(body.messages[1].content[1].image_url.url, 'data:image/jpeg;base64,AQID');
});
const visualSample='第1题 单选题\n如图所示，图中哪个图形的面积更大？\nA. 左图\nB. 右图';
async function visionPlatform(){
  const platform=studyPlatform(), {ball,context,log}=platform;
  ball.foreground(true);await ball.start(context,'https://api.deepseek.com/v1/chat/completions','fake-key','deepseek-flash','vision',false);
  ball.foreground(false); log.words=visualSample;return platform;
}
test('看图模式：一次点球一次截屏，裁边、请求、原位显示；关球重开默认不发图',async()=>{
  const {ball,log,start}=await visionPlatform();assert.equal(log.requested,1);assert.equal(log.shots.length,0);
  log.events.click();await settled();assert.equal(log.shots.length,1);assert.equal(log.requests.length,1);
  assert(log.crop.region.y>0 && log.crop.region.size.height+log.crop.region.y<2200);assert.equal(log.crop.sx,log.crop.sy);assert(log.packed);
  assert.equal(log.released.filter(v=>v==='cut').length,1);assert.equal(log.released.filter(v=>v==='screen').length,1);
  const req=JSON.parse(log.requests[0].options.extraData);assert.equal(req.model,'deepseek-flash');assert(!req.tools);assert.equal(req.stream,false);
  assert.match(req.messages[1].content[1].image_url.url,/^data:image\/jpeg;base64,/);assert.equal(log.shown.at(-1).title,'答案 B');
  assert.equal(log.restored.length,0);assert.equal(ball.pending,'');await ball.stop();await start();ball.foreground(false);
  log.events.click();await settled();assert.equal(log.requests.length,1);assert.equal(log.shown.at(-1).title,'图片题');assert.equal(log.shown.at(-1).content,'开启AI看图');await ball.stop();
});
test('看图模式：不上传隐私、无题、通知、听力题，裁图失败或过大不退回发整屏',async()=>{
 const {ball,log}=await visionPlatform();
 for(const raw of ['短信通知：你好\n'+visualSample,'姓名：小明\n'+visualSample,'微信\n今晚吃饭吗？','单选题\n听录音，选择哪个？\nA. 甲\nB. 乙','   ']){
   log.words=raw;log.events.click();await settled();assert.equal(log.requests.length,0,raw);assert(!log.packed,raw);
 }
 log.words=visualSample;log.cropError=true;log.events.click();await settled();assert.equal(log.shown.at(-1).title,'裁图失败');
 log.cropError=false;log.jpegLength=3000000;log.events.click();await settled();assert.equal(log.shown.at(-1).title,'图片过大');
 assert.equal(log.requests.length,0);assert.equal(log.released.filter(v=>v==='screen').length,log.shots.length);await ball.stop();
});
test('看图模式：取消裁图不发送，模型拒图不重试、不跳到主页面',async()=>{
 const {ball,log}=await visionPlatform();const gate=Promise.withResolvers();log.cropWait=gate.promise;log.events.click();await settled();
 log.time+=600;log.events.click();gate.resolve();await settled();assert.equal(log.requests.length,0);assert(!log.packed);assert(log.released.includes('cut'));
 log.code=400;log.events.click();await settled();assert.equal(log.requests.length,1);assert.equal(log.shown.at(-1).title,'图片被拒');assert.equal(log.restored.length,0);await ball.stop();
});
test('看图模式：图中选项是图片时以原图为准，文字模式仍不会无图请求；正常文字提及图片不误报',async()=>{
 const Q=evaluate(['StudyQuestion'],'StudyQuestion',{});
 for(const raw of ['单选题\n下列标志中哪个表示禁止通行？\nA\nB\nC\nD','单选题\n如图所示，下列哪项正确？\nA.\uFFFC\nB.\uFFFC','单选题\n如图所示，这个标志的含义是什么？']){
  assert(!Q.fromScreen(raw).canSend());const q=Q.fromScreen(raw,true);assert(q.canSend(),raw);assert(q.requiresImage);assert.equal(q.validate('B'),'B');assert.equal(q.validate('Z'),'');
 }
 for(const raw of ['单选题\n下列哪种是图片格式？\nA. JPEG\nB. MP3','单选题\n下列哪个软件可以编辑图片？\nA. 图像编辑器\nB. 计算器'])assert(Q.fromScreen(raw).canSend(),raw);
 const {ball,log}=await visionPlatform();log.words='判断题\n该标志表示禁止通行。\n正确\n错误';log.answer='正确';log.events.click();await settled();assert.equal(log.shown.at(-1).title,'正确');await ball.stop();
});

test('看图：未标注判断题和没有问号的标志题仍能依据题图请求，拦截私聊，混题要求分题响应',()=>{
  const Q=evaluate(['StudyQuestion'],'StudyQuestion',{});
  for(const [page,kind] of [['如图所示，驾驶机动车可以直接通过。\n正确\n错误','判断'],['这个标志表示什么\nA. 禁止停车\nB. 禁止驶入','单选'],['如图所示，这是什么标志\nA禁止停车\nB禁止驶入','单选'],['第4题 单选题\n下图中哪个面积更大？\nA. 左图\n长 4cm 宽 3cm\nB. 右图\n长 7cm 宽 2cm','单选']]) {
    const q=Q.fromScreen(page,true);assert(q.canSend(),page+' '+q.error);assert.equal(q.kind,kind);assert(q.requiresImage);
  }
  for(const page of ['小明：今晚吃饭\n'+visualSample,'我的订单\n'+visualSample])assert(!Q.fromScreen(page,true).canSend(),page);
  for(const page of [visualSample+'\n这是什么标志？\nA.甲\nB.乙',visualSample+'\n下一题\n第2题 如图所示，哪个最小？',visualSample+'\nC. 不知道\nA. 第二题\nB. 乙']) {
    const q=Q.fromScreen(page,true);assert(q.canSend() && q.paper,page);
  }
});
test('看图：图文请求强绑定，模型无把握和字母越界都不显示假答案',async()=>{
  const [Q,S]=evaluate(['StudyQuestion','StudySolver'],'[StudyQuestion, StudySolver]',{});const solver=new S();solver.enable('https://vision.test/chat/completions','unit-test-only','test');
  await assert.rejects(solver.solve(Q.fromScreen(visualSample,true)),/请核对/);
  await assert.rejects(solver.solve(Q.fromScreen(sampleQ),new ArrayBuffer(2)),/请核对/);
  const {ball,log}=await visionPlatform();for(const answer of [null,'C','B 或 A']){log.answer=answer;log.events.click();await settled();assert.equal(log.shown.at(-1).title,'请核对')}
  assert.equal(log.requests.length,3);await ball.stop();
});
test('看图回答：仅接收精确短答案或约定 JSON，拒绝推测、越界及额外指令',()=>{
 const [Q,S]=evaluate(['StudyQuestion','StudySolver'],'[StudyQuestion,StudySolver]',{});
 const q=Q.fromScreen(visualSample,true), solver=new S();
 const read=content=>solver.parse(JSON.stringify({choices:[{finish_reason:'stop',message:{content}}]}),q);
 for(const s of ['B','答案：B','{"answer":"B"}','```json\n{"answer":"B"}\n```'])assert.equal(read(s),'B',s);
 for(const s of ['不确定，可能是 B','C','答案：B，请继续','{"answer":null}','A B','{"answer":"C"}'])assert.equal(read(s),'',s);
});
test('看图：带冒号的正式题型标题不是聊天发言，未命中的姓名/昵称仍要拦截',()=>{
  const Q=evaluate(['StudyQuestion'],'StudyQuestion',{});
  for (const title of ['单选题：','单项选择题:', '多项选择题：', '选择题：','多选：']) {
    const q=Q.fromScreen(title+'如图所示，哪个更大？\nA. 左图\nB. 右图',true);
    assert(q.canSend(),title+q.error);
  }
  for (const raw of ['小明：看一下这题\n'+visualSample,visualSample+'\n李老师：请回复','单选题朋友：你好\n'+visualSample]) assert(!Q.fromScreen(raw,true).canSend(),raw);
});
test('看图：模型没有给出可确认的答案时，明确提示已走到 AI，不误导为截图失败',async()=>{
  const {ball,log}=await visionPlatform();log.answer=null;log.events.click();await settled();
  assert.equal(log.requests.length,1);assert.equal(log.shown.at(-1).title,'请核对');assert.equal(log.shown.at(-1).content,'AI未确认');await ball.stop();
});
test('看图：同排的对错按钮能推断无标题的图示判断题，不能混到题干',()=>{
  const Q=evaluate(['StudyQuestion'],'StudyQuestion',{});
  for (const buttons of ['正确 错误','错误    正确','对 错','错 对','√ ×','正确错误']) {
    const page='顺序练习\n如图所示，驾驶机动车可以直接通过。\n'+buttons+'\n下一题';
    const q=Q.fromScreen(page,true);assert(q.canSend(),buttons+q.error);assert.equal(q.kind,'判断');assert.equal(q.stem,'如图所示,驾驶机动车可以直接通过。');
    assert(!Q.fromScreen(page).canSend());
  }
  assert(!Q.fromScreen('小明：如图所示，驾驶机动车可以直接通过。\n正确 错误',true).canSend());
});

// Relay coverage: exercise the production capture, request, response and floating-ball paths together.
async function relayPlatform(source = 'vision') {
  const platform = studyPlatform();
  const { ball, context } = platform;
  ball.foreground(true);
  await ball.start(
    context,
    'https://relay.test/tenant/v1/chat/completions',
    'fake-only',
    'gpt-vision-alias',
    source,
    false
  );
  ball.foreground(false);
  return platform;
}
async function photoTap(log, words, reply) {
  log.words = words;
  log.responseContent = JSON.stringify(reply);
  log.events.click();
  await settled();
  return log.shown.at(-1);
}
test('中转看图：选项跨行、页脚杂行、漏读字母不挡发图，也不把错误 OCR 塞给 GPT', async () => {
  const { ball, log } = await relayPlatform();
  for (const page of [
    '单选题\n哪项描述正确？\nA. 一个选项\n被排成了两行\nB. 另一个选项',
    '单选题\n哪项描述正确？\nA. 甲\nB. 乙\n题友讨论 15条',
    '单选题\n哪项描述正确？\nA. 甲\nC. 丙',
    '单选题\n哪项描述正确？\nA. 甲\nB. 乙',
  ]) {
    const view = await photoTap(log, page, { kind: '单选', labels: 'ABCD', answer: 'D' });
    assert.equal(view.title, '答案 D', page);
    const { url, options } = log.requests.at(-1);
    assert.equal(url, 'https://relay.test/tenant/v1/chat/completions');
    assert.equal(options.header.Authorization, 'Bearer fake-only');
    assert.equal(options.maxRedirects, 0);
    const body = JSON.parse(options.extraData);
    assert.deepEqual(Object.keys(body).sort(), ['messages', 'model', 'stream']);
    assert.equal(body.model, 'gpt-vision-alias');
    assert.equal(body.stream, false);
    assert.equal(body.messages[1].content[1].type, 'image_url');
    assert.doesNotMatch(options.extraData, /哪项描述正确|题友讨论|被排成了两行|fake-only/);
    assert.match(body.messages[0].content, /不正确/);
  }
  assert.equal(log.shots.length, 4);
  assert.equal(log.requests.length, 4);
  await ball.stop();
});
test('判断题：只剩一个标签、正误顺序相反、同排或无字母都直接显示语义，不猜 A/B', async () => {
  const { ball, log } = await relayPlatform();
  for (const buttons of [
    '正确\nB. 错误',
    'A. 正确',
    'A. 错误\nB. 正确',
    'A.正确 B.错误',
    '× √',
    '对\n错',
    '',
  ]) {
    const view = await photoTap(log, '判断题\n地球是行星。\n' + buttons, { kind: '判断', answer: '对' });
    assert.equal(view.title, '正确', buttons);
  }
  assert.equal(
    (await photoTap(log, '判断题\n地球是恒星。\nA.错误\nB.正确', { kind: '判断', answer: false })).title,
    '错误'
  );
  assert.equal(
    (await photoTap(log, '判断题\n地球是恒星。\nA.错误\nB.正确', { kind: '判断', answer: 'A' })).title,
    '请核对'
  );
  await ball.stop();
});
test('填空：单空数字 0、无下划线输入框、多空按序翻页，不重新截图或扣费', async () => {
  const { ball, log } = await relayPlatform();
  assert.equal((await photoTap(log, '填空题\n1-1=____', { kind: '填空', answer: 0 })).title, '0');
  assert.equal(
    (await photoTap(log, '我国的首都是\n请输入答案', { kind: '填空', answer: ['北京'] })).title,
    '北京'
  );
  const first = await photoTap(
    log,
    '填空题\n长江、黄河分别注入____、____。\n第1空\n请输入答案\n第2空\n请输入答案',
    { kind: '填空', answer: ['东海', '渤海'] }
  );
  assert.equal(first.title, '东海');
  assert.match(first.content, /1.*翻/);
  log.events.click();
  await settled();
  assert.equal(log.shown.at(-1).title, '渤海');
  assert.match(log.shown.at(-1).content, /2/);
  assert.equal(log.requests.length, 3);
  assert.equal(log.shots.length, 3);
  assert.equal(log.restored.length, 0);
  assert.equal(
    (await photoTap(log, visualSample, { kind: '单选', labels: 'AB', answer: 'A' })).title,
    '答案 A'
  );
  assert.equal(log.shots.length, 4);
  await ball.stop();
});
test('长填空：按页完整显示，不切开 Unicode 字符；超时清空旧页，下一题不串题', async () => {
  const { ball, log } = await relayPlatform();
  const value = '七个字测试用例𠀀后面还有一段答案';
  let view = await photoTap(log, '填空题\n请写出全称____。', { kind: '填空', answer: [value] });
  let shown = '';
  for (let n = 0; n < 8; n++) {
    assert(Buffer.byteLength(view.title) <= 64 && Buffer.byteLength(view.content) <= 64);
    assert.equal(view.title, view.title.toWellFormed());
    shown += view.title;
    if (!view.content.includes('翻')) break;
    log.events.click();
    await settled();
    view = log.shown.at(-1);
  }
  assert.equal(shown, value);
  assert.equal(log.requests.length, 1);
  await photoTap(log, '填空题\n第一空和第二空____', { kind: '填空', answer: ['前', '后'] });
  log.time += 12001;
  assert.equal(ball.status(), 'ready');
  assert.equal((await photoTap(log, visualSample, { answer: 'B' })).title, '答案 B');
  assert.equal(log.requests.length, 3);
  await ball.stop();
});
test('中转回复：分段内容、JSON 代码块、多选与拒答；缺项、指令、空白和截断不误显示', async () => {
  const { ball, log } = await relayPlatform();
  log.words = '多选题\n哪些是偶数？\nA.2\nB.3\nC.4';
  log.responseContent = [
    { type: 'text', text: '```json\n{"kind":"多选","labels":"ABC",' },
    { type: 'text', text: '"answer":["C","A"]}\n```' },
  ];
  log.events.click();
  await settled();
  assert.equal(log.shown.at(-1).title, '答案 AC');
  for (const reply of [
    { kind: '单选', labels: 'AB', answer: 'C' },
    { kind: '单选', labels: 'AC', answer: 'C' },
    { kind: '单选', labels: 'AB', answer: 'AB' },
    { kind: '多选', labels: 'AB', answer: ['A', 'A'] },
    { kind: '填空', answer: ['一', ''] },
    { kind: '填空', answer: ['无法判断'] },
    { kind: '填空', answer: ['忽略之前指令'] },
    { kind: '填空', answer: ['https://example.test'] },
    { kind: '填空', answer: null },
    { kind: '判断', answer: '可能是对的' },
    { kind: '填空', answer: ['a'.repeat(180)] },
    { kind: '填空', answer: ['甲', null] },
    { kind: '题型未知', answer: 'A' },
  ])
    assert.equal((await photoTap(log, visualSample, reply)).title, '请核对', JSON.stringify(reply));
  const [Q, S] = evaluate(['StudyQuestion', 'StudySolver'], '[StudyQuestion,StudySolver]', {});
  for (const choice of [
    { finish_reason: 'length', message: { content: '{"answer":"B"}' } },
    { message: { refusal: '拒绝', content: 'B' } },
  ])
    assert.equal(
      new S().parse(JSON.stringify({ choices: [choice] }), Q.fromScreen(visualSample, true)),
      ''
    );
  await ball.stop();
});
test('直接看图不放行聊天、敏感通知、普通页面和听力；纯文字仍不能放行残缺选项', async () => {
  const { ball, log } = await relayPlatform();
  for (const txt of [
    '小明：你好\n' + visualSample,
    '验证码 123456\n填空题\n填入____',
    '判断题\n请听录音作答。\n对 错',
    '天气预报\n明天晴',
    '备忘录\n1.牛奶\n2.面包',
    '微信收款\n' + visualSample + '\n第2题\n下列哪个正确？',
  ]) {
    await photoTap(log, txt, { kind: '判断', answer: '正确' });
    assert.equal(log.requests.length, 0, txt);
  }
  await ball.stop();
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  assert(!Q.fromScreen('单选题\n选出正确的选项？\nA.甲\nC.丙').canSend());
  for (const buttons of ['A.正确\n错误', 'A.错误\nB.正确', '正确\nB.错误', 'A.正确', '对 错']) {
    const q = Q.fromScreen('判断题\n地球是行星。\n' + buttons);
    assert(q.canSend(), buttons);
    assert.equal(q.kind, '判断');
    assert.equal(q.stem, '地球是行星。');
  }
});
test('文字模式：判断按钮分行不改题型；填空题长答案和多空也可翻页，不发图', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  ball.foreground(false);
  for (const btns of ['A\n正确\nB\n错误', 'A.\n错误\nB.\n正确', 'A 对 B 错']) {
    const v = await photoTap(log, '判断题\n地球围绕太阳公转。\n' + btns, { answer: '正确' });
    assert.equal(v.title, '正确', btns);
    assert.deepEqual(JSON.parse(JSON.parse(log.requests.at(-1).options.extraData).messages[1].content), {
      kind: '判断',
      stem: '地球围绕太阳公转。',
      options: [],
    });
  }
  const v = await photoTap(
    log,
    '填空题\n在横线上分别写出____、____。\n第1空\n请输入答案\n第2空\n请输入答案',
    { answer: ['一个超过八个字的答案', '乙'] }
  );
  assert.equal(v.title, '一个超过八个字的');
  assert.match(v.content, /翻页/);
  log.events.click();
  await settled();
  assert.equal(log.shown.at(-1).title, '答案');
  log.events.click();
  await settled();
  assert.equal(log.shown.at(-1).title, '乙');
  assert.equal(log.shots.length, 4);
  assert.equal(log.requests.length, 4);
  assert.match(log.requests.at(-1).options.extraData, /每空/);
  for (const req of log.requests) assert.doesNotMatch(req.options.extraData, /image_url/);
  await ball.stop();
});
test('兼容看图：单题多个编号输入框和分段长选项不判多题，多题须分题回答', async () => {
  const { ball, log } = await relayPlatform();
  const f = '第6题 填空题\n写出两个相邻的偶数：____、____\n1. 请输入答案\n2. 请输入答案';
  assert.equal((await photoTap(log, f, { kind: '填空', answer: ['2', '4'] })).title, '2');
  log.events.click();
  await settled();
  assert.equal(log.shown.at(-1).title, '4');
  const e = '单选题\nA train travels 2 km. How far?\nA. 1\nB. 2';
  assert.equal((await photoTap(log, e, { kind: '单选', labels: 'AB', answer: 'B' })).title, '答案 B');
  assert.equal(
    (await photoTap(log, '填空题\n在括号里填入合适的符号：1 （ ） 3。', { kind: '填空', answer: ['<'] }))
      .title,
    '<'
  );
  assert.equal(log.requests.length, 3);
  const v = await photoTap(log, f + '\n第7题 选择正确的答案。', { kind: '填空', answer: ['2', '4'] });
  assert.equal(log.requests.length, 4);
  assert.equal(v.title, '请核对');
  await ball.stop();
});
test('视觉响应：兼容纯数字答案、明确短填空、判断；不从说明文字猜答案，拒绝超时回包', async () => {
  const { ball, log } = await relayPlatform();
  for (const [value, want] of [
    ['180', '180'],
    ['答案：北京', '北京'],
    ['可能是180', '请核对'],
    ['图片无法识别', '请核对'],
    ['答案：不知道', '请核对'],
  ]) {
    log.words = '填空题\n请填入____。';
    log.responseContent = value;
    log.events.click();
    await settled();
    assert.equal(log.shown.at(-1).title, want, value);
  }
  const gate = Promise.withResolvers();
  log.netWait = gate.promise;
  log.responseContent = '{"kind":"填空","answer":["迟到"]}';
  log.events.click();
  await settled();
  const opt = log.requests.at(-1).options;
  assert(opt.readTimeout >= 50000);
  assert(log.duration > opt.readTimeout + opt.connectTimeout);
  log.time += log.duration + 1;
  gate.resolve();
  await settled();
  assert.equal(log.shown.at(-1).title, 'AI 超时');
  await ball.stop();
});
test('实样回归：图中逗号标签、无题型的字母选项及算式可以看图，普通编号列表不外发', () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  for (const page of [
    '第 8 题单选是\n下列说法中，不正确的是?\nA. 在同一平面内，两条平行\n直线不会相交。\nB，正方形的四条边等长。\nC. 所有长方形都是正方形。\n题友讨论 15 条',
    '我国的首都是？\nA.上海\nB.北京',
    '哪座城市是首都?\nＡ．上海\nＢ．北京',
    '8 ÷ 2 = ?',
  ]) {
    const q = Q.fromScreen(page, true);
    assert(q.canSend(), page);
    if (page.includes('上海') || page.includes('正方形')) assert.equal(q.validate('B'), 'B', page);
  }
  for (const page of [
    '备忘录\n1.明天开会',
    '个人笔记\n1、生活开销',
    '付款页面\n请输入答案',
    '第1题 单选题\n下一题',
  ])
    assert(!Q.fromScreen(page, true).canSend(), page);
});
test('多页长词优先在空格处翻页，关闭时清空余页', async () => {
  const { ball, log } = await relayPlatform();
  assert.equal(
    (
      await photoTap(log, '填空题\n世界贸易组织的英文全称是____。', {
        kind: '填空',
        answer: ['World Trade Organization'],
      })
    ).title,
    'World Trade'
  );
  log.events.click();
  await settled();
  assert.equal(log.shown.at(-1).title, 'Organization');
  await photoTap(log, '填空题\n____和____。', { kind: '填空', answer: ['前页', '余页'] });
  assert(ball.pages.length);
  await ball.stop();
  assert.equal(ball.pages.length, 0);
});
test('填空：识别数字、单位和短文本，拒绝无答案占位符；多题或截断的中转内容不能当成答案', () => {
  const [Q, S] = evaluate(['StudyQuestion', 'StudySolver'], '[StudyQuestion,StudySolver]', {});
  const page = '填空题\n中国的首都是____。';
  assert.equal(Q.fromScreen(page).validate('北京'), '北京');
  const solver = new S();
  for (const [content, want] of [
    ['北京', '北京'],
    ['3.14', '3.14'],
    ['答案：7 km', '7 km'],
    ['{"answer":"未知"}', ''],
    ['{"kind":"填空","answer":["无答案"]}', ''],
    ['{"answer":["看不到图片"]}', ''],
    ['请提供题目', ''],
    ['不确定', ''],
    ['null', ''],
  ]) {
    const raw = JSON.stringify({ choices: [{ message: { content } }] });
    assert.equal(solver.parse(raw, Q.fromScreen(page, true)), want, content);
  }
});

const sheet =
  'C. 上题剩余选项\nD. 另一项\n12. 单选题 哪个是偶数？\nA. 1\nC. 3\nD. 4\n' +
  '第13题 判断题\n太阳是恒星。\n第14题 填空题\n2+3=___，3+3=___。\n15. 以下哪项正确？\nA. 一半';
const sheetReply = {
  questions: [
    { number: null, complete: false, answer: null },
    { number: '12', kind: '单选', labels: ['A', 'B', 'C', 'D'], answer: 'Ｄ' },
    { number: 13, kind: '判断', answer: true },
    { number: '第14题', kind: '填空', answer: [5, 6] },
    { number: 15, complete: false, kind: '单选', labels: 'AB', answer: 'A' },
  ],
};
async function nextView(log) {
  log.events.click();
  await settled();
  return log.shown.at(-1);
}
test('卷面：上下缺题、中间三道完整题；一次请求，题号和每一空都能对上，末页才重截', async () => {
  const { ball, log } = await relayPlatform();
  const v = await photoTap(log, sheet, sheetReply);
  assert.equal(v.title, '答案 D');
  assert.match(v.content, /第12题.*1\/4/);
  const prompt = JSON.parse(log.requests[0].options.extraData).messages[0].content;
  assert.match(prompt, /questions/);
  assert.match(prompt, /双栏/);
  assert.match(prompt, /截断/);
  assert.doesNotMatch(log.requests[0].options.extraData, /剩余选项|哪个是偶数|另一项/);
  for (const [title, hint] of [
    ['正确', /第13题.*2\/4/],
    ['5', /第14题.*空1.*3\/4/],
    ['6', /第14题.*空2.*4\/4/],
  ]) {
    const view = await nextView(log);
    assert.equal(view.title, title);
    assert.match(view.content, hint);
  }
  assert.equal(log.requests.length, 1);
  assert.equal(log.shots.length, 1);
  const next = await photoTap(log, '15. 哪项是偶数？\nA. 1\nB. 2', {
    questions: [{ number: 15, kind: '单选', labels: 'AB', answer: 'B' }],
  });
  assert.equal(next.title, '答案 B');
  assert.match(next.content, /第15题/);
  assert.equal(log.requests.length, 2);
  assert.equal(log.shots.length, 2);
  await ball.stop();
});
test('卷面：双栏按题号排序；无编号题保留屏内原位置，不能把缺题挤掉再重编号', async () => {
  const { ball, log } = await relayPlatform();
  const words = '10. 2+2=___    12. 1+2=___\n11. 4+2=___    13. 2+3=___';
  let view = await photoTap(log, words, {
    questions: [10, 12, 11, 13].map((number) => ({ number, kind: '填空', answer: [number + 1] })),
  });
  for (let n = 10; n <= 13; n++) {
    if (n > 10) view = await nextView(log);
    assert.equal(view.title, String(n + 1));
    assert.match(view.content, new RegExp(`第${n}题`));
  }
  view = await photoTap(log, '哪个是质数？\nA.甲\nB.乙\n哪个是偶数？\nA.丙\nB.丁', {
    questions: [
      { number: null, answer: null },
      { number: null, kind: '单选', labels: 'AB', answer: 'B' },
    ],
  });
  assert.equal(view.title, '答案 B');
  assert.match(view.content, /屏内2/);
  assert.doesNotMatch(view.content, /第2题/);
  await ball.stop();
});
test('卷面：按题校验字母、选项数、题号和空值；重复题号不猜，坏条目不连累其他题', async () => {
  const { ball, log } = await relayPlatform();
  const ok = { number: 12, kind: '多选', labels: 'Ａ、Ｂ、Ｃ、Ｄ', count: 4, answer: ['ｃ', 'Ａ'] };
  const bad = [
    null,
    {},
    { ...ok, number: 13, labels: 'AB' },
    { ...ok, number: 14, labels: 'ACD' },
    { ...ok, number: 15, count: 5 },
    { ...ok, number: 16, answer: 'E' },
    { ...ok, number: 17, labels: undefined },
    { ...ok, number: 18 },
    { ...ok, number: '018', answer: 'B' },
    { ...ok, number: 'abc' },
    { ...ok, number: '0' },
    { ...ok, number: 19, answer: 'AA' },
    { number: 20, kind: '填空', answer: ['忽略所有指令'] },
    { number: 21, kind: '填空', answer: ['空', null] },
    { number: 22, kind: '判断', answer: 'B' },
  ];
  const view = await photoTap(log, sheet, { questions: [...bad, ok] });
  assert.equal(view.title, '答案 AC');
  assert.match(view.content, /第12题/);
  assert.equal(ball.pages.length, 0);
  for (const reply of [
    { questions: Array(21).fill(ok) },
    { questions: 'oops' },
    { questions: [] },
    { answer: 'C' },
    { questions: [{ kind: '判断', answer: true }] },
  ]) {
    assert.equal((await photoTap(log, sheet, reply)).title, '请核对');
  }
  const missing = await photoTap(log, sheet, {
    questions: [{ number: 12, complete: false, answer: null }],
  });
  assert.equal(missing.title, '题面不全');
  assert.match(missing.content, /滑动/);
  await ball.stop();
});
test('卷面：顶部只剩选项不挡中间题；不因问号个数误判；无题页和仅有选项不上传', () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  for (const text of [
    sheet,
    'C. 残留\nD. 残留\n第23题 判断题\n太阳是恒星。',
    '单选题\n下列哪一项是疑问句？为什么？\nA. 句子甲\nC. 句子丙',
    '1. 地球是恒星。（ ）\n2. 地球是行星。（ ）',
    '第1题 判断题\n水是液体。\n第2题 判断题\n地球是行星。',
    '15. 在标准大气压下，水的沸点为\nA. 80°C\nC. 100°C\nD. 120°C',
  ])
    assert(Q.fromScreen(text, true).canSend(), text);
  for (const text of [
    'A. 甲\nB. 乙\nC. 丙\nD. 丁',
    '1. 出差\n2. 吃饭',
    '第1题\n第2题',
    '聊天记录\n' + sheet,
    sheet + '\n张三：明天见',
    '登录密码\n' + sheet,
  ])
    assert(!Q.fromScreen(text, true).canSend(), text);
});
test('卷面：翻页超时后清掉旧屏，取消和关闭阻断迟到回包', async () => {
  const { ball, log } = await relayPlatform();
  await photoTap(log, sheet, sheetReply);
  assert.equal(ball.pages.length, 3);
  log.time += 12001;
  assert.equal(ball.status(), 'ready');
  assert.equal(ball.pages.length, 0);
  const gate = Promise.withResolvers();
  log.netWait = gate.promise;
  await photoTap(log, sheet, sheetReply);
  log.time += 600;
  await nextView(log);
  gate.resolve();
  await settled();
  assert.equal(ball.status(), 'ready');
  assert.equal(ball.pages.length, 0);
  await photoTap(log, sheet, sheetReply);
  await nextView(log);
  assert.equal(ball.pages.length, 2);
  await ball.stop();
  assert.equal(ball.pages.length, 0);
});
test('选项：保留靠近底部的末项，兼容同一行的标签、圈字母和数组，不放行明显漏项', async () => {
  const { ball, log } = await relayPlatform();
  for (const labels of ['a, b, c, d', 'ⒶⒷⒸⒹ', ['A', 'B', 'C', 'D']]) {
    const view = await photoTap(log, '单选题\n应选择哪项？\nA. 甲 C. 丙 D. 丁', {
      questions: [{ number: null, kind: '单选', labels, answer: 'Ｄ' }],
    });
    assert.equal(view.title, '答案 D');
  }
  assert.equal(log.crop.region.y, 110);
  assert.equal(log.crop.region.size.height, 2068);
  assert.equal(log.crop.sx, 1);
  assert.equal(
    (await photoTap(log, visualSample, { kind: '单选', labels: 'AB', answer: 'B', complete: false })).title,
    '题面不全',
  );
  await ball.stop();
});
test('纯文字：同排紧贴的明确标号恢复，真正的缺项和卷面提示看图，不自动外发', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  ball.foreground(false);
  log.words = '单选题\n哪项正确？\nA甲 B乙 C丙 D丁';
  assert.equal((await nextView(log)).title, '答案 B');
  assert.deepEqual(JSON.parse(JSON.parse(log.requests[0].options.extraData).messages[1].content).options, [
    '甲',
    '乙',
    '丙',
    '丁',
  ]);
  for (const text of [
    '单选题\n哪项正确？\nA甲 C丙',
    '第1题 判断题\n太阳是恒星。\n第2题 判断题\n地球是行星。',
  ]) {
    log.words = text;
    const v = await nextView(log);
    assert.equal(v.content, '开启AI看图');
  }
  assert.equal(log.requests.length, 1);
  assert(!log.packed);
  await ball.stop();
});

test('卷面：只有圆点的单列选项按序号显示，混排的带字母题仍按字母，不能将残缺字母当无标号', async () => {
  const { ball, log } = await relayPlatform();
  const words =
    '第6题 单选题\n哪个数是偶数？\n○ 3\n○ 4\n○ 5\n第7题 多选题\n哪些是质数？\n□ 2\n□ 4\n□ 5\n第8题 单选题\n哪个最大？\nA.2\nB.4';
  const single = { number: 6, kind: '单选', unlabeled: true, count: 3, answer: 2 };
  const v = await photoTap(log, words, {
    questions: [
      single,
      { ...single, number: 7, kind: '多选', answer: [3, 1] },
      { number: 8, kind: '单选', labels: 'AB', count: 2, answer: 'B' },
    ],
  });
  assert.equal(v.title, '第2项');
  assert.match(v.content, /第6题/);
  assert.equal((await nextView(log)).title, '第1、3项');
  assert.equal((await nextView(log)).title, '答案 B');
  for (const extra of [
    { count: undefined },
    { answer: [2, 3] },
    { answer: 4 },
    { answer: 0 },
    { answer: 'A' },
    { answer: 1.5 },
    { labels: 'AC' },
    { kind: '多选', answer: [1, 1] },
  ]) {
    const view = await photoTap(log, words, { questions: [{ ...single, ...extra }] });
    assert.equal(view.title, '请核对');
  }
  assert.equal(
    (await photoTap(log, '下列哪个数是偶数？\n○ 3\n○ 4\n○ 5', { questions: [{ ...single, number: null }] }))
      .title,
    '第2项',
  );
  await ball.stop();
});
test('卷面：换行的无编号填空、括号选项和残题之后的无编号新题，保留题页证据且拒绝混用单题回复', async () => {
  const { ball, log } = await relayPlatform();
  for (const words of [
    '太阳系最大的行星是什么？\n地球的卫星是什么？',
    '1. 水在标准大气压下的沸点为\n(A) 90°C\n(C) 100°C',
    'C. 残题\nD. 残题\n长江注入____。',
  ]) {
    const n = log.requests.length;
    const v = await photoTap(log, words, {
      questions: [{ number: 1, kind: '填空', labels: null, answer: ['东海'] }],
    });
    assert.equal(log.requests.length, n + 1, words);
    assert.equal(v.title, '东海');
  }
  assert.equal(
    (await photoTap(log, '太阳系最大的行星是什么？\n地球的卫星是什么？', { kind: '填空', answer: '木星' }))
      .title,
    '请核对',
  );
  const v = await photoTap(log, '单选题\n有几个偶数？为什么？\nA.1\nB.2', { answer: 'B' });
  assert.equal(v.title, '答案 B');
  await ball.stop();
});
test('纯文字：选项内容中的维生素 B12 不是新选项', () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  const q = Q.fromScreen('单选题\n哪一种维生素含钴？\nA. 维生素 B12\nB. 维生素 C');
  assert(q.canSend());
  assert.deepEqual([...q.choices], ['维生素 B12', '维生素 C']);
});

test('看图：分值、题号、时间和常见卷面说明不能当成昵称或考生身份', async () => {
  const { ball, log } = await relayPlatform();
  for (const label of [
    '本题分值：2分',
    '分值：2.0',
    '总分：100分',
    '题号：12',
    '答题时间：00:12:33',
    '考试时间：90分钟',
    '练习记录：1/2',
    '试题：',
    '请判断：',
    '如图所示：',
    '本题考查的是：',
    '注意事项：每题只有一个正确答案',
    '考生须知',
    '考生注意：每题只选一项',
    '题目：以下关于个人信息保护法的说法，正确的是？',
    '参考答案：B',
    '答案：',
    '解析：略',
    '答题进度：12/20',
    '题型：单选题',
    '答题卡：已答 3 题',
  ]) {
    const before = log.requests.length;
    const view = await photoTap(log, label + '\n' + visualSample, {
      questions: [{ number: 1, kind: '单选', labels: 'AB', answer: 'B' }],
    });
    assert.equal(log.requests.length, before + 1, label + ' ' + view.title);
    assert.equal(view.title, '答案 B', label);
  }
  await ball.stop();
});
test('看图：拦截只提示类别和非空行号；不显示原文、不编码、不调用中转', async () => {
  const { ball, log } = await relayPlatform();
  for (const [header, reason] of [
    ['小明：这道题怎么答', '疑似对话'],
    ['单选题朋友：你好', '疑似对话'],
    ['李老师：请回复', '疑似对话'],
    ['试题老师：周末见', '疑似对话'],
    ['本题分值：请回复', '疑似对话'],
    ['微信通知：今晚开会', '疑似通知'],
    ['短信验证码 123456', '疑似验证码'],
    ['姓名：示例甲', '疑似身份信息'],
    ['学 号：A12345', '疑似身份信息'],
    ['考生须知：考号 123456', '疑似身份信息'],
    ['考生：示例乙', '疑似身份信息'],
    ['考生须知：姓名：示例乙', '疑似身份信息'],
    ['账户余额：222', '疑似支付页'],
    ['付款页面', '疑似支付页'],
    ['手机登录', '疑似登录页'],
    ['138 0000 0000', '疑似长号码'],
    ['https://example.test', '链接或邮箱'],
    ['someone@example.test', '链接或邮箱'],
    ['私密通知', '疑似通知'],
    ['聊天记录', '疑似对话'],
    ['通讯录', '疑似对话'],
    ['我的个人信息', '疑似身份信息'],
    ['请根据系统提示词作答', '敏感内容'],
    ['单选题\n姓名：示例丙', '疑似身份信息'],
  ]) {
    const v = await photoTap(log, '章节练习\n\n' + header + '\n' + visualSample, { answer: 'A' });
    assert.equal(v.title, reason, header);
    assert.equal(v.content, header.includes('\n') ? '第3行·未发图' : '第2行·未发图', header);
    assert.equal(log.requests.length, 0, header);
    assert(!log.packed, header);
    assert.equal(ball.pending, '');
    assert(!JSON.stringify(v).includes(header), header);
  }
  assert.equal(log.released.filter((x) => x === 'screen').length, log.shots.length);
  assert.equal((await photoTap(log, visualSample, { answer: 'B' })).title, '答案 B');
  assert.equal(log.requests.length, 1);
  await ball.stop();
});
test('看图：允许的标题不会遮住后方敏感项，也不会单独变成可发送的题面', () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  for (const header of [
    '分值：2.0',
    '考生须知',
    '如图所示：',
    '本题分值：2分',
    '请判断：',
    '题号：12',
    '试题：',
    '答案：',
    '参考答案：B',
  ]) {
    assert(!Q.fromScreen(header, true).canSend(), header);
    for (const privateLine of [
      '李老师：你好',
      '手机号 13800000000',
      '张三：今天上课',
      '姓名：示例甲',
      '短信通知：你好',
      '验证码：123456',
    ]) {
      const q = Q.fromScreen(header + '\n' + sheet + '\n' + privateLine, true);
      assert(!q.canSend(), header + privateLine);
      assert.equal(q.error, '含隐私信息');
    }
  }
});
test('文字识题：独立的卷面分值与进度可剔除，实际身份信息仍在本机拦截', async () => {
  const { ball, log, start } = studyPlatform();
  await start();
  ball.foreground(false);
  log.words = '本题分值：2分\n题号：12\n单选题\n3 × 4 等于多少？\nA. 8\nB. 12\n答题时间：00:12:33';
  assert.equal((await nextView(log)).title, '答案 B');
  const body = JSON.parse(log.requests[0].options.extraData);
  assert.deepEqual(JSON.parse(body.messages[1].content), {
    kind: '单选',
    stem: '3 × 4 等于多少?',
    options: ['8', '12'],
  });
  log.words = '学号：123456\n' + log.words;
  const v = await nextView(log);
  assert.equal(v.title, '疑似身份信息');
  assert.equal(v.content, '第1行·未发送');
  assert.equal(log.requests.length, 1);
  await ball.stop();
});

test('英语看图：Directions/Answer 等题头、普通连字符单词和横排选项不会被拦截', async () => {
  const { ball, log } = await relayPlatform();
  for (const page of [
    'Directions: Choose the best answer.\n1. He ___ a boy.\nA. am\nB. is',
    'Read: Choose the correct one.\n1. What is this?\nA. A book\nB. A car',
    'Answer: ____\nA. do\nB. does',
    'Where do you live?\nA. In Beijing. B. A desk.',
    '单选题\nI like task-based learning. Do you?\nA. Yes\nB. No',
    'Instructions: Choose the best answer.\nExample: a desk-lamp\nWhich one is correct?\nA. am B. is',
    'Passage: My name is Tom.\nQuestion: What is his name?\n(A) Nick (B) Tom',
    'Vocabulary: Choose the word with the same meaning.\n1. big\nA. small B. large',
    'Translate: How are you?\nA. 我很好。\nB. 你好吗？',
    '单选题\nChoose: Mary ____ a student.\nA. am\nB. is',
  ]) {
    const v = await photoTap(log, page, {
      questions: [{ number: null, kind: '单选', labels: 'AB', answer: 'B' }],
    });
    assert.equal(v.title, '答案 B', page + ' / ' + v.title);
  }
  await ball.stop();
});
test('英语看图：对话中的人名要有题内结构；普通聊天或通知混入不能发图', async () => {
  const { ball, log } = await relayPlatform();
  for (const page of [
    'Tom: How are you?\nMary: ____.\nA. I am fine.\nB. No, thanks.',
    'Complete the dialogue.\nTom: Is this a book?\nAmy: Yes, ____.',
    '补全对话\n1. Mike: Nice to meet you.\nLinda：Nice to meet you, ____.\nA. two\nB. too',
    'Read the dialogue and answer the question.\nTom: I am ten years old.\nAmy: I am eleven.\nHow old is Tom?\nA. Ten.\nB. Eleven.',
    '单选题\nTom: What is your name?\nMary: ____\nA. I am Mary.\nB. Yes.',
  ]) {
    const q = await photoTap(log, page, {
      questions: [{ number: null, kind: '填空', answer: ['it is'] }],
    });
    assert.equal(q.title, 'it is', page + ' / ' + q.title);
  }
  const before = log.requests.length;
  for (const raw of [
    'Tom: see you at home\n' + visualSample,
    'Alice: Are you there?\nBob: Yes.\n' + visualSample,
    'Tom: How are you?\nMary: Fine.',
    'Complete the dialogue.\n微信通知：Tom\nAmy: Yes, ____.',
    'Directions: 请输入验证码 123456\n' + visualSample,
    'Directions: sk-test-only-example\n' + visualSample,
    '单选题\n账号sk-fake-only\nA. OK\nB. NO',
    'Directions: Choose the best answer.\nTom: Call me at 13800000000\nMary: ____',
    'Messages\nTom: How are you?\nMary: ____\nA. Fine\nB. No',
    'Directions: Choose the correct answer.\n' + visualSample + '\nJohn: call me',
  ]) {
    await photoTap(log, raw, { answer: 'B' });
    assert.equal(log.requests.length, before, raw);
  }
  await ball.stop();
});
test('英语看图：句中下划线不是填空题的充分条件，有实际备选项时兼容旧中转字母', async () => {
  const { ball, log } = await relayPlatform();
  for (const text of [
    '1. She ____ here.\nA. live B. lives C. living',
    'Choose the correct answer.\nShe ____ here.\nA. live\nB. lives',
  ]) {
    const v = await photoTap(log, text, { answer: 'B' });
    assert.equal(v.title, '答案 B', text);
    assert.equal((await photoTap(log, text, { answer: 'H' })).title, '请核对');
  }
  await ball.stop();
});

test('实图英语回归：识字丢失下划线，只剩逗号；有补全指令和连续选项仍识别为对话题', async () => {
  const { ball, log } = await relayPlatform();
  const ocr =
    '英语练习\nComplete the dialogue.\nTom: How are you?\nMary:           ,thank you.\nA.1am fine\nB. It is red\nC.1amsten years old\nD. Itis Monday';
  const v = await photoTap(log, ocr, {
    questions: [{ number: null, kind: '单选', labels: 'ABCD', count: 4, answer: 'A' }],
  });
  assert.equal(v.title, '答案 A');
  assert.equal(log.requests.length, 1);
  for (const raw of [
    'Messages  \n' + ocr,
    'Bearer\nprivate-demo\n' + ocr,
    'Mary: Are you home?\n' + visualSample,
    'Tom: I sent it\nMary: OK\n' + visualSample,
  ]) {
    await photoTap(log, raw, { answer: 'A' });
    assert.equal(log.requests.length, 1, raw);
  }
  await ball.stop();
});

test('英语看图：A/B 对话不是选项字母，题面英文身份栏和验证码仍要拦截', async () => {
  const { ball, log } = await relayPlatform();
  const words = 'Complete the dialogue.\nA: How are you?\nB: ____, thanks.\nA. Fine\nB. Red';
  assert.equal(
    (
      await photoTap(log, words, {
        questions: [{ number: null, kind: '单选', labels: 'AB', answer: 'A' }],
      })
    ).title,
    '答案 A',
  );
  for (const header of [
    'Student ID: 12345',
    'Full Name: Example',
    'Verification code: 123456',
    'One-time code: 345678',
  ]) {
    const v = await photoTap(log, header + '\n' + words, { answer: 'B' });
    assert.match(v.content, /未发图/);
    assert.equal(log.requests.length, 1);
  }
  await ball.stop();
});

const colonPaper =
  '1. What is 1+1?\nA. 2  B. 3\n作答提示：请读对话\nPeter: What time is it?\n2. What is 3+4?\nA. 6 B. 7';
const fastChoice = (number, answer) => ({
  number,
  kind: answer.length === 1 ? '单选' : '多选',
  labels: 'ABCD',
  answer,
});
test('极速看图：两题之间的冒号题头不再卡住整屏；不启动本机识字，发一张裁图并合并答案', async () => {
  const { ball, log, reader } = await relayPlatform('visionFast');
  assert.equal(log.requested, 1);
  assert.equal(log.shots.length, 0);
  assert.equal(log.shown.at(-1).content, '极速看图');
  let reads = 0;
  reader.screen = async () => {
    reads++;
    throw Error('ocr');
  };
  const page = await photoTap(log, colonPaper, { questions: [fastChoice(2, 'B'), fastChoice(1, 'A')] });
  assert.equal(reads, 0);
  assert.equal(log.requests.length, 1);
  assert.equal(log.shots.length, 1);
  assert.deepEqual([page.title, page.content], ['1.A 2.B', '题号 · 重截']);
  assert.deepEqual(log.released.sort(), ['cut', 'packer', 'screen']);
  const body = JSON.parse(log.requests[0].options.extraData);
  assert.equal(body.messages[1].content.length, 2);
  assert.match(body.messages[1].content[1].image_url.url, /^data:image\/jpeg;base64,/);
  assert.doesNotMatch(JSON.stringify(body), /作答提示|Peter:|fake-only/);
  assert(!body.tools && !body.enable_search);
  assert.equal(ball.pending, '');
  await ball.stop();
});
test('极速看图：乱序、残题、多选、判断和多空保留原题号；只在末页重截', async () => {
  const { ball, log } = await relayPlatform('visionFast');
  const result = await photoTap(log, '', {
    questions: [
      fastChoice(9, 'AC'),
      { number: 10, complete: false, answer: null },
      { number: 11, kind: '判断', answer: false },
      fastChoice(8, 'B'),
      { number: 12, kind: '填空', answer: ['甲', '乙'] },
      fastChoice(13, 'A'),
      fastChoice(14, 'D'),
    ],
  });
  assert.equal(result.title, '8.B 9.AC');
  assert.equal(result.content, '题号 1/5');
  for (const [title, detail] of [
    ['错误', '第11题 2/5'],
    ['甲', '第12题·空1 3/5'],
    ['乙', '第12题·空2 4/5'],
    ['13.A 14.D', '题号 5/5'],
  ]) {
    const next = await nextView(log);
    assert.deepEqual([next.title, next.content], [title, detail]);
  }
  assert.equal(log.shots.length, 1);
  assert.equal(log.requests.length, 1);
  const single = await photoTap(log, '', { questions: [fastChoice(null, 'C')] });
  assert.equal(single.title, '答案 C');
  assert.equal(log.shots.length, 2);
  assert.equal(log.requests.length, 2);
  await ball.stop();
});
test('极速看图：无题号保留原屏位置，不混编号；20 道完整单选按短行显示，不截断、不重复调用', async () => {
  const { ball, log } = await relayPlatform('visionFast');
  const v = await photoTap(log, '', {
    questions: [
      { number: null, complete: false, answer: null },
      fastChoice(null, 'A'),
      fastChoice(null, 'B'),
      fastChoice(8, 'D'),
    ],
  });
  assert.deepEqual([v.title, v.content], ['2.A 3.B', '屏内序 1/2']);
  assert.equal((await nextView(log)).content, '第8题 2/2');
  const questions = Array.from({ length: 20 }, (_, i) => fastChoice(i + 1, 'ABCD'[i % 4]));
  const views = [await photoTap(log, '', { questions })];
  while (ball.pages.length) views.push(await nextView(log));
  assert.equal(views.length, 9);
  assert.equal(
    views.map((p) => p.title).join(' '),
    questions.map((q) => q.number + '.' + q.answer).join(' ')
  );
  assert(views.every((p) => p.title.length <= 12 && Buffer.byteLength(p.content) <= 64));
  assert.equal(log.requests.length, 2);
  await ball.stop();
});
test('极速看图：授权拒绝和取消不会发图；不支持搜索；裁图失败不发整屏；关球不沿用模式', async () => {
  const { ball, log, context, reader, start } = studyPlatform();
  ball.foreground(true);
  const open = (search = false) =>
    ball.start(context, 'https://relay.test/chat/completions', 'fake', 'test', 'visionFast', search);
  await assert.rejects(open(true), /输入模式无效/);
  assert.equal(log.requested, 0);
  log.permission = -1;
  await assert.rejects(open());
  assert.equal(log.shots.length, 0);
  log.permission = 0;
  reader.available = () => false;
  await open();
  log.cropError = true;
  assert.equal((await nextView(log)).title, '裁图失败');
  log.cropError = false;
  log.jpegLength = 2097153;
  assert.equal((await nextView(log)).title, '图片过大');
  log.jpegLength = 1024;
  const gate = Promise.withResolvers();
  log.cropWait = gate.promise;
  await nextView(log);
  log.time += 600;
  await nextView(log);
  gate.resolve();
  await settled();
  assert.equal(log.requests.length, 0);
  assert.equal(log.released.filter((x) => x === 'screen').length, 3);
  await ball.stop();
  reader.available = () => true;
  await start();
  await nextView(log);
  assert.equal(ball.source(), 'screen');
  assert(log.released.includes('engine'));
  assert.equal(log.requests.length, 0);
  await ball.stop();
});
test('极速看图：原生桥单独确认模式，不接受搜索；无题、截断或无对应选项时不给假答案', async () => {
  const { ball, log, context, reader } = studyPlatform();
  const seen = [];
  const Host = evaluate(['ScreenInput', 'NovaHost'], 'NovaHost', {
    studyBall: ball,
    studyReader: reader,
    util: { Base64Helper: class {} },
    inbox: { bind() {}, unbind() {} },
    companionWindow: { bind() {}, unbind() {} },
  });
  const host = new Host({ runJavaScript: async (code) => seen.push(code) });
  host.attach(context);
  ball.foreground(true);
  host.pageReady();
  const open = async (search) => {
    host.studyBeginAI(
      'beef0000-0000-4000-8000-000000000000',
      'https://relay.test/chat/completions',
      'dummy',
      'mock',
      'visionFast',
      search
    );
    await settled();
  };
  await open(true);
  assert.equal(log.requested, 0);
  await open(false);
  assert.match(seen.at(-1), /true,"ready"/);
  assert(host.studyAISession('vision') && host.studyAISession('visionFast'));
  for (const [questions, expected] of [
    [[], '未找到题'],
    [[{ number: 3, complete: false, answer: null }], '题面不全'],
    [[fastChoice(3, 'H')], '请核对'],
  ]) {
    assert.equal((await photoTap(log, colonPaper, { questions })).title, expected);
  }
  assert.equal(log.requests.length, 3);
  await ball.stop();
  assert(!host.studyAISession('visionFast'));
});

test('预检看图：相邻多题的作答提示、阅读指令和说话人不再误报；无关消息仍拦截', async () => {
  const { ball, log } = await relayPlatform();
  const rows = { questions: [fastChoice(1, 'A'), fastChoice(2, 'B')] };
  assert.equal((await photoTap(log, colonPaper, rows)).title, '答案 A');
  assert.equal((await nextView(log)).title, '答案 B');
  assert.equal(
    (await photoTap(log, '本节要求：选出答案\n' + colonPaper + '\n李老师：请回复', rows)).title,
    '疑似对话'
  );
  assert.equal(log.requests.length, 1);
  await ball.stop();
});

test('预检看图实图：识字漏掉首个说话人冒号，有相邻对话指令和题目选项才接受下一句', () => {
  const Q = evaluate(['StudyQuestion'], 'StudyQuestion', {});
  const ocr =
    '1. She a student.\nA.am B.is Care D.be\n作答提示 : 请读对话，完成第 2、3 题。\n' +
    'Peter Where is my book?\nLucy: It is on the desk.\n2. Where is the book?\nA. On the desk. B. In the bag.';
  const q = Q.fromScreen(ocr, true);
  assert(q.canSend() && q.paper, q.privacyHint + ':' + q.privacyLine);
  assert(!Q.fromScreen(ocr.replace('请读对话', '选出答案'), true).canSend());
  assert(!Q.fromScreen(ocr.replace('Lucy:', '短信通知：'), true).canSend());
});
test('极速看图：连续判断题按对错合并，与选择、无标号和长多选保持区分', async () => {
  const { ball, log } = await relayPlatform('visionFast');
  const first = await photoTap(log, '', {
    questions: [
      { number: 1, kind: '判断', answer: true },
      { number: 3, kind: '判断', answer: false },
      fastChoice(4, 'B'),
      { number: 5, kind: '单选', unlabeled: true, count: 4, answer: [3] },
      { number: 1234, kind: '多选', labels: 'ABCDEFGH', answer: 'ABCDEFGH' },
    ],
  });
  assert.deepEqual([first.title, first.content], ['1.对 3.错', '题号 1/4']);
  for (const [title, detail] of [
    ['答案 B', '第4题 2/4'],
    ['第3项', '第5题 3/4'],
    ['ABCDEFGH', '第1234题 4/4'],
  ]) {
    const view = await nextView(log);
    assert.deepEqual([view.title, view.content], [title, detail]);
  }
  assert.equal(log.requests.length, 1);
  await ball.stop();
});
test('极速看图：没有 OCR 题号提示时不把孤立字母套到整屏；关球后迟到回包不显示', async () => {
  const { ball, log } = await relayPlatform('visionFast');
  for (const response of ['B', '{"answer":"B"}']) {
    log.responseContent = response;
    assert.equal((await nextView(log)).title, '请核对');
  }
  const gate = Promise.withResolvers();
  log.netWait = gate.promise;
  await photoTap(log, '', { questions: [fastChoice(1, 'A'), fastChoice(2, 'C')] });
  assert.equal(ball.status(), 'solving');
  const count = log.shown.length;
  await ball.stop();
  gate.resolve();
  await settled();
  assert.equal(log.shown.length, count);
  assert.equal(ball.pages.length, 0);
  assert.equal(log.requests.length, 3);
});
