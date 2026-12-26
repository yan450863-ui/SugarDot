// Produce a NEW isolated, unsigned OpenHarmony API 26 compile target. Never edit the phone project.
import { mkdirSync, readFileSync, writeFileSync, existsSync, copyFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
const root = fileURLToPath(new URL('.', import.meta.url));
const [, , dest, profile = 'standard'] = process.argv;
if (!dest || !['standard', 'local-ball'].includes(profile))
  throw Error('Usage: node prepare-openharmony.mjs <new-directory> [standard|local-ball]');
const out = resolve(dest);
if (existsSync(out))
  throw Error('Choose a NEW directory; existing projects are never overwritten.');
const read = (name) => JSON.parse(readFileSync(join(root, name), 'utf8'));
const build = read('build-profile.json5');
const product = build.app.products[0];
if (build.app.signingConfigs.length || product.signingConfig || build.app.products.length !== 1)
  throw Error('Use the original unsigned profile, not an IDE signing configuration.');
product.runtimeOS = 'OpenHarmony';
product.compileSdkVersion = '26.0.0';
const manifest = read('entry/src/main/module.json5');
const mod = manifest.module;
mod.deviceTypes = ['default'];
delete mod.extensionAbilities; // Huawei Share Kit is unavailable on generic OpenHarmony.
const ability = mod.abilities[0];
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
for (const name of ['StudyReader.ets', 'ShareInbox.ets'])
  copyFileSync(join(root, 'adapters/openharmony', name), join(out, 'entry/src/main/ets', name));
for (const [name, data] of [
  ['build-profile.json5', build],
  ['entry/src/main/module.json5', manifest],
])
  writeFileSync(join(out, name), JSON.stringify(data, null, 2) + '\n');
console.log(
  'OpenHarmony / default / ' + profile + ' (no signing, no Huawei ShareKit; offline OCR). ' + out
);
