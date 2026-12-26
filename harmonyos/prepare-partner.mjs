// Generate a self-contained, unsigned, mutually addressed pair, never the production app or its updater.
import { readFileSync, mkdirSync, existsSync } from 'node:fs';
import { resolve } from 'node:path';
import { directInputs, emitProject } from './direct-inputs.mjs';
if (process.argv.length!==3 || !process.argv[2]) throw Error('Usage: node prepare-partner.mjs <new-directory>');
const out = resolve(process.argv[2]);
if (existsSync(out)) throw Error('Output exists; use a new directory.');
const inputs = directInputs();
const adapter = n => readFileSync(new URL(`./adapters/partner/${n}.ets`,import.meta.url));
const root = 'entry/src/main/ets/';
const protocol = adapter('PracticeProtocol');
function create(app, label) {
  const reader = app==='reader';
  const files = new Map([...inputs].filter(([n]) => {
    if (n.startsWith('entry/src/main/resources/rawfile/')) return reader && n.endsWith('/index.html');
    if (n.endsWith('study_access.json')) return false;
    if (!n.startsWith(root)) return true;
    return n===root+'StudyQuestion.ets' || (reader && !/\/(StudyAccess|StudyNodes|StudyGate)\.ets$/.test(n));
  }));
  const get = n => JSON.parse(files.get(n).toString('utf8'));
  const put = (n,obj) => files.set(n,JSON.stringify(obj,null,2)+'\n');
  const appConfig = 'AppScope/app.json5';
  const config = get(appConfig);
  config.app.bundleName = `org.sugardot.lab.${app}`;
  if(!protocol.includes(`'${config.app.bundleName}'`)) throw Error('Mismatched practice protocol');
  put(appConfig,config);
  put('AppScope/resources/base/element/string.json',{string:[{name:'app_name',value:label}]});
  const manifest = 'entry/src/main/module.json5';
  const {module:m} = get(manifest);
  delete m.extensionAbilities;
  m.abilities[0].skills=m.abilities[0].skills.filter(s=>s.actions.includes('ohos.want.action.home'));
  if (!reader) delete m.requestPermissions;
  put(manifest,{module:m});
  files.set(root+'PracticeProtocol.ets',protocol);
  if (reader) {
    for (const file of ['StudyDirect','StudyReader']) files.set(root+file+'.ets',adapter(file));
    if (!files.get('entry/src/main/resources/rawfile/index.html').includes("studyEdition === 'partner'")) throw Error('Build UI first');
  } else {
    files.set(root+'PracticeSource.ets',adapter('PracticeSource'));
    files.set(root+'entryability/EntryAbility.ets',adapter('EntryAbility'));
    files.set(root+'pages/Index.ets',adapter('Index'));
  }
  for (const [n,data] of files) {
    if (n.endsWith('.ets') && /AccessibilityKit|CoreVisionKit|pasteboard|\bscreenshot\b|CUSTOM_SCREEN_CAPTURE|AVScreenCapture|startScreenCapture/i.test(data.toString('utf8')))
      throw Error('Disallowed input: '+n);
  }
  return files;
}
const reader=create('reader','小点·直读联调');
const practice=create('practice','原生练习·联调');
mkdirSync(out);
emitProject(resolve(out,'reader'),reader);
emitProject(resolve(out,'practice'),practice);
console.log('已生成两份原生联调源码。仅适用于已接入的示例练习端，未签名、未安装。');
