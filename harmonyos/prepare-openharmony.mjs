// Produce a NEW isolated, unsigned OpenHarmony compile target. Never edit the phone project.
import { mkdirSync, readFileSync, writeFileSync, existsSync, copyFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { verifyReleaseAssets } from './release-version.mjs';
const root = fileURLToPath(new URL('.', import.meta.url));
const [, , dest, profile = 'standard'] = process.argv;
if (!dest || !['standard', 'local-ball', 'sdk23'].includes(profile))
  throw Error('Usage: node prepare-openharmony.mjs <new-directory> [standard|local-ball|sdk23]');
const out = resolve(dest);
if (existsSync(out))
  throw Error('Choose a NEW directory; existing projects are never overwritten.');
const read = (name) => JSON.parse(readFileSync(join(root, name), 'utf8'));
verifyReleaseAssets();
const build = read('build-profile.json5');
const product = build.app.products[0];
if (build.app.signingConfigs.length || product.signingConfig || build.app.products.length !== 1)
  throw Error('Use the original unsigned profile, not an IDE signing configuration.');
product.runtimeOS = 'OpenHarmony';
product.compileSdkVersion = '26.0.0';
// Public SDK 23 can run on API 26. It has no floating ball lifecycle callbacks.
if (profile === 'sdk23') {
  product.compileSdkVersion = 23;
  product.compatibleSdkVersion = 23;
  product.targetSdkVersion = 23;
}
const manifest = read('entry/src/main/module.json5');
const mod = manifest.module;
mod.deviceTypes = ['default'];
delete mod.extensionAbilities; // Huawei Share Kit is unavailable on generic OpenHarmony.
const ability = mod.abilities[0];
// Generic OpenHarmony displays may put a floating window caption under the system clock.
// This is a single-window phone app. Do not change the Huawei phone project's modes.
if (profile === 'sdk23') ability.supportWindowMode = ['fullscreen'];
ability.skills = ability.skills.filter((s) => s.actions.includes('ohos.want.action.home'));
if (ability.skills.length !== 1) throw Error('Missing launcher intent');
const ball = 'ohos.permission.USE_FLOAT_BALL';
mod.requestPermissions = mod.requestPermissions.filter((p) => p.name !== ball);
if (profile === 'local-ball') mod.requestPermissions.push({ name: ball });
const files = [
  'AppScope/app.json5',
  'AppScope/resources/base/element/string.json',
  'AppScope/resources/base/media/app_icon.png',
  'hvigor/hvigor-config.json5',
  'hvigorfile.ts',
  'oh-package.json5',
  'entry/hvigorfile.ts',
  'entry/oh-package.json5',
  'entry/build-profile.json5',
  ...[
    'ScreenInput',
    'CompanionWindow',
    'NovaHost',
    'BrowserPane',
    'Panels',
    'StudyBall',
    'StudyGate',
    'StudyDirect',
    'StudyQuestion',
    'StudySolver',
    'entryability/EntryAbility',
    'pages/Index',
  ].map((v) => `entry/src/main/ets/${v}.ets`),
  ...[
    'base/element/color.json',
    'base/profile/main_pages.json',
    'dark/element/color.json',
    'rawfile/index.html',
    ...[
      'bios.bin',
      'vga.bin',
      'cpu.wasm',
      'initrd.gz',
      'kernel.bin',
      'reader.wasm',
      'chi_sim.traineddata',
    ].map((n) => 'rawfile/guest/' + n),
  ].map((v) => 'entry/src/main/resources/' + v),
];
mkdirSync(out);
for (const name of files) {
  mkdirSync(dirname(join(out, name)), { recursive: true });
  copyFileSync(join(root, name), join(out, name));
}
const indexPath = join(out, 'entry/src/main/ets/pages/Index.ets');
const indexText = readFileSync(indexPath, 'utf8');
if (!indexText.includes("bindBrowser('HarmonyOS'")) throw Error('Missing phone platform label');
writeFileSync(indexPath, indexText.replace("bindBrowser('HarmonyOS'", "bindBrowser('OpenHarmony'"));
if (profile === 'sdk23') {
  // Composite the Web view with ArkUI on the x86 software renderer. Keep the phone default.
  const page = join(out, 'entry/src/main/ets/pages/Index.ets');
  const original = readFileSync(page, 'utf8');
  // Let ArkUI size the outer Column above the IME. Offsetting the entire view
  // moves its title behind the system status bar in short landscape windows.
  const adapted = "import { KeyboardAvoidMode } from '@kit.ArkUI';\n" + original
    .replace('Web({ src:', 'Web({ renderMode: RenderMode.SYNC_RENDER, src:')
    .replace('aboutToAppear(): void {', 'aboutToAppear(): void {\n    this.getUIContext().setKeyboardAvoidMode(KeyboardAvoidMode.RESIZE);')
    // Align the x86 raster surface to complete 16px tiles. The standard 800x500
    // window has 438 usable pixels after accounting for both system bars.
    .replace('struct Index {', [
      'struct Index {',
      "  @State private viewWidth: string = '100%';",
      "  @State private viewHeight: string = '100%';",
      '  private fitSurface(value: Length): string {',
      '    const px = this.getUIContext().vp2px(Number(value));',
      "    return px >= 16 ? String(Math.floor(px / 16) * 16) + 'px' : '100%';",
      '  }',
    ].join('\n'))
    .replace(".width('100%')", '.width(this.viewWidth)')
    .replace('closePage: () => this.closePage() })', 'closePage: () => this.closePage() }).width(this.viewWidth).height(this.viewHeight)')
    .replace(".height('100%')", '.height(this.viewHeight)')
    .replace("}.height('100%')", [
      '}.onAreaChange((oldArea: Area, area: Area) => {',
      '      this.viewWidth = this.fitSurface(area.width);',
      '      this.viewHeight = this.fitSurface(area.height);',
      "    }).height('100%')",
    ].join('\n'));
  if (!['KeyboardAvoidMode.RESIZE','RenderMode.SYNC_RENDER','fitSurface(area.height)','width(this.viewWidth)',
    'height(this.viewHeight)'].every(part => adapted.includes(part)))
    throw Error('Review the SDK 23 Web render mode adapter');
  writeFileSync(page, adapted);
}
for (const name of ['StudyReader.ets', 'ShareInbox.ets', ...(profile === 'sdk23' ? ['StudyBall.ets'] : [])])
  copyFileSync(join(root, 'adapters/openharmony', name), join(out, 'entry/src/main/ets', name));
for (const [name, data] of [
  ['build-profile.json5', build],
  ['entry/src/main/module.json5', manifest],
])
  writeFileSync(join(out, name), JSON.stringify(data, null, 2) + '\n');
console.log(
  'OpenHarmony / default / ' + profile + ' (no signing, no Huawei ShareKit; offline OCR). ' + out
);
