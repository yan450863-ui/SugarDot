import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { readRelease, syncRelease, verifyReleaseAssets } from '../release-version.mjs';
const read = (f) => readFileSync(new URL('../' + f, import.meta.url));
test('鸿蒙构建使用当前发行版本和共享模块', () => {
  const release = process.env.SUGARDOT_RELEASE_PROPERTIES
    ? readFileSync(process.env.SUGARDOT_RELEASE_PROPERTIES, 'utf8') : read('../tools/release.properties').toString();
  const app = JSON.parse(read('AppScope/app.json5')).app;
  assert.equal(app.versionName, release.match(/^versionName=(.+)$/m)[1]);
  assert.equal(String(app.versionCode), release.match(/^versionCode=(.+)$/m)[1]);
  const built = read('mobile/agent.js').toString();
  assert.ok(built.includes('const agentBehavior = '));
  assert.ok(built.includes('function registerCanvas('));
  assert.ok(built.includes('function tabular('));
  assert.ok(built.includes('function createVault('));
  const html = read('entry/src/main/resources/rawfile/index.html').toString();
  assert.ok(html.includes("const buildVersion = '" + app.versionName + "';"));
  assert.ok(html.includes('const buildCode = ' + app.versionCode + ';'));
  assert.ok(html.includes("const buildChannel = '" + (release.match(/^releaseChannel=(.+)$/m)?.[1] || 'formal') + "';"));
});
test('发行版本从安卓同步，拒绝重复字段、外部冲突、旧清单和旧页面', async t => {
  const { mkdtempSync, mkdirSync, rmSync, writeFileSync } = await import('node:fs');
  const { join, dirname } = await import('node:path');
  const { tmpdir } = await import('node:os');
  const root = mkdtempSync(join(tmpdir(), 'sugar-version-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const dir = join(root, 'harmonyos'), canonical = join(root, 'tools/release.properties');
  const override = join(root, 'alternate.properties');
  const write = (path, data) => {
    mkdirSync(dirname(path), { recursive: true });
    writeFileSync(path, data);
  };
  const release = 'versionName=8.0.2\nversionCode=300\nreleaseChannel=preview\n';
  const model = { versionName: '8.0.2', versionCode: 300, channel: 'preview' };
  assert.deepEqual(readRelease(release), model);
  for (const bad of [release + 'versionName=8.0.3', release.replace('300', '0'), release.replace('300','2147483648'),
      release.replace('8.0.2', '8.x'), release.replace('preview',''), release.replace('preview','unknown')])
    assert.throws(() => readRelease(bad));
  for (const file of ['AppScope/app.json5', 'oh-package.json5', 'entry/oh-package.json5'])
    write(join(dir, file), read(file));
  assert.throws(() => syncRelease(false, dir, ''), /Missing tools/);
  write(override, release);
  assert.throws(() => syncRelease(false, dir, override), /out of sync/);
  assert.deepEqual(syncRelease(true, dir, override), model);
  write(canonical, release.replace('300', '301'));
  assert.throws(() => syncRelease(true, dir, override), /conflicts/);
  write(canonical, release);
  assert.deepEqual(syncRelease(false, dir, ''), model);
  const web = join(dir, 'entry/src/main/resources/rawfile/index.html');
  const html = "const buildVersion = '8.0.2'; const buildCode = 300; const buildChannel = 'preview';";
  for (const stale of [html.replace('preview', 'formal'), html.replace('8.0.2', '8.0.1'), html.replace('300','299')]) {
    write(web, stale);
    assert.throws(() => verifyReleaseAssets(dir, ''), /Stale/);
  }
  write(web, html);
  assert.deepEqual(verifyReleaseAssets(dir, ''), model);
});
test('官方更新仅指向规定仓库，预览版不能出现 AtomGit', async () => {
  const src=readFileSync(new URL('../mobile/session-data.js',import.meta.url),'utf8').replace(/^import .*$/gm,'').replace(/^export /gm,'');
  const vm=await import('node:vm');
  const context=vm.createContext({URL,Map,Error});
  vm.runInContext(src+';globalThis.release=officialReleases;',context);
  const formal=JSON.parse(JSON.stringify(context.release(false,'v4.1.1')));
  assert.deepEqual(formal.map(x=>x.name),['GitHub','AtomGit']);
  assert.equal(formal[0].url,'https://github.com/yan450863-ui/SugarDot/releases/tag/v4.1.1');
  assert.equal(formal[1].url,'https://atomgit.com/yan450863-ui/sugardot-releases/releases/v4.1.1');
  assert.deepEqual(JSON.parse(JSON.stringify(context.release(true,'v4.1.1'))),[
    {name:'GitHub',url:'https://github.com/yan450863-ui/SugarDot/releases'}]);
  assert.throws(()=>context.release(true,'latest'),/标签/);
});
test('离线资源完整，脚本哈希匹配，不依赖外部 JS', () => {
  const html = read('entry/src/main/resources/rawfile/index.html')
    .toString()
    .replaceAll('\r\n', '\n');
  const script = html.split('<script>')[1].split('</script>')[0];
  assert.equal(html.split('<script>').length, 2);
  assert(html.includes('sha256-' + createHash('sha256').update(script).digest('base64')));
  assert.doesNotMatch(script, /from 'node:|require\(['"]|\beval\(/);
  assert.doesNotMatch(html, /<script src|<iframe|SCRIPT_HASH|BRAND_MARK/);
});
test('鸿蒙清单、入口、页面和资源存在；只声明联网与使用期间的单次截图权限', () => {
  for (const f of [
    'build-profile.json5',
    'entry/build-profile.json5',
    'hvigor/hvigor-config.json5',
    'oh-package.json5',
    'entry/oh-package.json5',
    'AppScope/app.json5',
  ])
    JSON.parse(read(f));
  const m = JSON.parse(read('entry/src/main/module.json5')).module;
  assert.deepEqual(m.requestPermissions, [
    { name: 'ohos.permission.INTERNET' },
    {
      name: 'ohos.permission.CUSTOM_SCREEN_CAPTURE',
      reason: '$string:capture_reason',
      usedScene: { abilities: ['EntryAbility'], when: 'inuse' },
    },
  ]);
  assert.deepEqual(m.abilities[0].supportWindowMode, ['fullscreen', 'floating']);
  assert(
    JSON.parse(read('AppScope/resources/base/element/string.json')).string.some(
      (s) => s.name === 'capture_reason' && s.value.includes('一次')
    )
  );
  assert(m.deviceTypes.includes('phone'));
  assert(read('entry/src/main/' + m.abilities[0].srcEntry).length);
  assert(read('AppScope/resources/base/media/app_icon.png').length > 500);
  for (const page of JSON.parse(read('entry/src/main/resources/base/profile/main_pages.json')).src)
    assert(read('entry/src/main/ets/' + page + '.ets').length);
});

test('受限权限配置只变更单条声明，可重复、可还原，未知参数不改清单', async (t) => {
  const { mkdtempSync, mkdirSync, writeFileSync, rmSync } = await import('node:fs');
  const { join } = await import('node:path');
  const { tmpdir } = await import('node:os');
  const { spawnSync } = await import('node:child_process');
  const dir = mkdtempSync(join(tmpdir(), 'sugar-profile-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  mkdirSync(join(dir, 'entry/src/main'), { recursive: true });
  const f = join(dir, 'entry/src/main/module.json5');
  const base = JSON.parse(read('entry/src/main/module.json5'));
  writeFileSync(f, JSON.stringify(base));
  writeFileSync(join(dir, 'ball-profile.mjs'), read('ball-profile.mjs'));
  const run = (arg) =>
    spawnSync(process.execPath, ['ball-profile.mjs', arg], { cwd: dir, encoding: 'utf8' });
  assert.notEqual(run('invalid').status, 0);
  assert.deepEqual(JSON.parse(readFileSync(f)), base);
  assert.match(run('local-ball').stdout, /不会授予权限/);
  assert.equal(
    JSON.parse(readFileSync(f)).module.requestPermissions.at(-1).name,
    'ohos.permission.USE_FLOAT_BALL'
  );
  for (let i = 0; i < 2; i++) assert.match(run('approved-ball').stdout, /仍需华为审批/);
  const approved = JSON.parse(readFileSync(f));
  assert.deepEqual(approved.module.requestPermissions.pop(), {
    name: 'ohos.permission.USE_FLOAT_BALL',
  });
  assert.deepEqual(approved, base);
  assert.equal(run('standard').status, 0);
  assert.deepEqual(JSON.parse(readFileSync(f)), base);
});

test('OCR 三个固定资源哈希与 Worker 入口；原生页不重复嵌入模型', () => {
  const map = JSON.parse(read('ocr/sha256.json'));
  const host = read('entry/src/main/resources/rawfile/index.html').toString();
  for (const [name, digest] of Object.entries(map)) {
    const data = read(
      (name.endsWith('.js') ? 'ocr/' : 'entry/src/main/resources/rawfile/guest/') + name
    );
    assert.equal(createHash('sha256').update(data).digest('hex'), digest);
    if (!name.endsWith('.js')) assert(!host.includes(data.toString('base64').slice(0, 1000)));
  }
  assert.match(host, /null\/\*ocr-images\*\//);
  assert.doesNotMatch(host, /OCR_(LENGTHS|WORKER|SAMPLE|EMBED)/);
  assert.match(read('entry/src/main/ets/pages/Index.ets').toString(), /'studyBackend'/);
});

test('OpenHarmony 独立编译配置保留桌面入口，移除 ShareKit，不修改或覆盖华为工程', async (t) => {
  const { mkdtempSync, rmSync } = await import('node:fs');
  const { join } = await import('node:path');
  const { tmpdir } = await import('node:os');
  const { spawnSync } = await import('node:child_process');
  const { fileURLToPath } = await import('node:url');
  const tmp = mkdtempSync(join(tmpdir(), 'sugar-oh-'));
  t.after(() => rmSync(tmp, { recursive: true, force: true }));
  const mod = 'entry/src/main/module.json5',
    before = read(mod),
    script = fileURLToPath(new URL('../prepare-openharmony.mjs', import.meta.url));
  for (const profile of ['standard', 'local-ball', 'sdk23']) {
    const out = join(tmp, profile);
    const run = () => spawnSync(process.execPath, [script, out, profile], { encoding: 'utf8' });
    const result = run();
    assert.equal(result.status, 0, result.stderr);
    assert.notEqual(run().status, 0);
    const m = JSON.parse(readFileSync(join(out, mod))).module;
    const p = JSON.parse(readFileSync(join(out, 'build-profile.json5')));
    assert.deepEqual(p.app.signingConfigs, []);
    assert.equal(p.app.products[0].runtimeOS, 'OpenHarmony');
    assert.equal(p.app.products[0].compileSdkVersion, profile === 'sdk23' ? 23 : '26.0.0');
    if (profile === 'sdk23') {
      assert.deepEqual(m.abilities[0].supportWindowMode, ['fullscreen']);
      assert.match(readFileSync(join(out, 'entry/src/main/ets/pages/Index.ets'), 'utf8'), /RenderMode.SYNC_RENDER/);
      const sdkPage = readFileSync(join(out, 'entry/src/main/ets/pages/Index.ets'), 'utf8');
      assert.match(sdkPage, /KeyboardAvoidMode.RESIZE/);
      assert.match(sdkPage, /fitSurface\(area.height\)/);
      assert.doesNotMatch(read('entry/src/main/ets/pages/Index.ets').toString(), /fitSurface/);
      assert.equal(p.app.products[0].compatibleSdkVersion, 23);
      assert.match(readFileSync(join(out, 'entry/src/main/ets/StudyBall.ets'), 'utf8'), /return 'unsupported'/);
    }
    assert.deepEqual(m.deviceTypes, ['default']);
    assert.deepEqual(
      m.abilities[0].skills.map((s) => s.actions),
      [['ohos.want.action.home']]
    );
    assert.equal(
      m.requestPermissions.some((v) => v.name.endsWith('USE_FLOAT_BALL')),
      profile === 'local-ball'
    );
    assert.match(
      readFileSync(join(out, 'entry/src/main/ets/StudyReader.ets'), 'utf8'),
      /webOCR: boolean = true/
    );
  }
  assert.deepEqual(read(mod), before);
  assert.equal(JSON.parse(read('build-profile.json5')).app.products[0].runtimeOS, 'HarmonyOS');
  assert.equal(
    JSON.parse(read('build-profile.json5')).app.products[0].compileSdkVersion,
    undefined
  );
});

test('直读专版：独立生成，清单及原生代码都不带截屏，保留模型和闪控球', async t => {
  const {mkdtempSync,rmSync,readdirSync,existsSync}=await import('node:fs');
  const {join,dirname,resolve}=await import('node:path');const {tmpdir}=await import('node:os');
  const {spawnSync}=await import('node:child_process');const {fileURLToPath}=await import('node:url');
  const base=mkdtempSync(join(tmpdir(),'dot-direct-')),out=join(base,'project');
  t.after(()=>{if(dirname(resolve(base))===resolve(tmpdir()))rmSync(base,{recursive:true,force:true});});
  const before=read('entry/src/main/module.json5'),script=fileURLToPath(new URL('../prepare-direct.mjs',import.meta.url));
  const run=()=>spawnSync(process.execPath,[script,out],{encoding:'utf8'});
  const r=run();assert.equal(r.status,0,r.stderr);assert.notEqual(run().status,0);
  const text=f=>readFileSync(join(out,f),'utf8');
  const m=JSON.parse(text('entry/src/main/module.json5')).module;
  assert.deepEqual(m.requestPermissions.map(x=>x.name).sort(),['ohos.permission.INTERNET','ohos.permission.USE_FLOAT_BALL']);
  assert.deepEqual(m.extensionAbilities.map(x=>x.name),['StudyAccess']);
  assert.deepEqual(JSON.parse(text('build-profile.json5')).app.signingConfigs,[]);
  const root='entry/src/main/ets';
  for(const name of readdirSync(join(out,root),{recursive:true}).filter(n=>n.endsWith('.ets')))
    assert.doesNotMatch(text(join(root,name)), /\bscreenshot\s*[,}.]|\bscreenshot\.capture|CUSTOM_SCREEN_CAPTURE|requestPermissionsFromUser|AVScreenCapture|\.startScreenCapture\(/);
  for(const name of ['StudySolver','StudyAccess','StudyNodes','StudyDirect','StudyGate','StudyBall'])assert(existsSync(join(out,root,name+'.ets')));
  assert(!existsSync(join(out,root,'StudyShare.ets')));
  assert.match(text(root+'/ScreenInput.ets'),/directOnly: boolean = true/);
  assert.deepEqual(read('entry/src/main/module.json5'),before);
});
