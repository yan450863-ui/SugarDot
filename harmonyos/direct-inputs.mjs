// Create an isolated HarmonyOS phone project from the checked inputs, without signing or installing.
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';
import { verifyReleaseAssets } from './release-version.mjs';
const root = fileURLToPath(new URL('.', import.meta.url));

export function directInputs() {
  verifyReleaseAssets();
  const files = new Map();
  const pins = JSON.parse(readFileSync(join(root,'desktop/phone-inputs.json'),'utf8'));
  for (const [name,digest] of Object.entries(pins)) {
    if (!/^(AppScope\/|entry\/|hvigor\/|hvigorfile\.ts$|oh-package\.json5$|build-profile\.json5$|ball-profile\.mjs$)/.test(name) ||
        name.includes('..') || /[\\:]/.test(name)) throw Error('Unexpected input');
    const data = readFileSync(join(root,name));
    if (createHash('sha256').update(data).digest('hex') !== digest) throw Error(`Changed build input: ${name}`);
    if (name !== 'ball-profile.mjs' && name !== 'entry/src/main/ets/StudyShare.ets') files.set(name,data);
  }
  const json = name => JSON.parse(files.get(name).toString('utf8'));
  const put = (name,data) => files.set(name,JSON.stringify(data,null,2)+'\n');
  const config = json('build-profile.json5');
  if (config.app.signingConfigs.length || config.app.products.some(p=>p.signingConfig)) throw Error('Unsigned inputs required');
  const manifest = 'entry/src/main/module.json5';
  const {module:mod} = json(manifest);
  mod.extensionAbilities = mod.extensionAbilities.filter(e=>e.name === 'StudyAccess' && e.type === 'accessibility');
  if (mod.extensionAbilities.length !== 1) throw Error('Missing direct extension');
  mod.requestPermissions = [{name:'ohos.permission.INTERNET'},{name:'ohos.permission.USE_FLOAT_BALL'}];
  put(manifest,{module:mod});
  const strings = 'AppScope/resources/base/element/string.json';
  const labels = json(strings).string.filter(x=>x.name !== 'capture_reason');
  put(strings,{string:labels});
  const adapter = readFileSync(join(root,'adapters/direct/ScreenInput.ets'),'utf8');
  if (!adapter.includes('directOnly: boolean = true')) throw Error('Missing direct-only policy');
  files.set('entry/src/main/ets/ScreenInput.ets',adapter);
  for (const [name,data] of files) {
    if (name.endsWith('.ets') && /\bscreenshot\b|CUSTOM_SCREEN_CAPTURE|requestPermissionsFromUser|AVScreenCapture|startScreenCapture/i.test(data.toString('utf8')))
      throw Error(`Unexpected screen access in ${name}`);
  }
  if (!files.get('entry/src/main/resources/rawfile/index.html').includes("studyEdition === 'direct'"))
    throw Error('Rebuild UI first');
  for (const name of ['NOTICE','LICENSE']) files.set(name,readFileSync(join(root,name)));
  return files;
}

export function emitProject(out, files) {
  mkdirSync(out);
  for (const [name,data] of files) {
    const dest = join(out,name);
    mkdirSync(dirname(dest),{recursive:true});
    writeFileSync(dest,data,{flag:'wx'});
  }
}
