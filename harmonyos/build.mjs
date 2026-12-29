// Local ArkWeb build. No package install, remote script, eval or code loading at run time.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { join, resolve } from 'node:path';
import { createHash } from 'node:crypto';
import { syncRelease, verifyReleaseAssets } from './release-version.mjs';
const root = fileURLToPath(new URL('.', import.meta.url));
const read = (f) => readFileSync(join(root, f), 'utf8').replaceAll('\r\n', '\n');
const upstream = resolve(process.env.SUGARDOT_SHARED_ROOT || join(root, '..'));
const shared = (file) => readFileSync(join(upstream,'js/packages',file),'utf8').replaceAll('\r\n','\n');
const prompt = name => import(pathToFileURL(join(upstream,'js/packages/prompts',name + '.js')).href);
syncRelease(true);
const version = syncRelease(), channel = version.channel;
console.log('HarmonyOS v' + version.versionName + ' (' + version.versionCode + ') · ' + channel);
const behavior = (await prompt('behavior')).agentBehavior.replaceAll('Android', 'HarmonyOS');
const { canvasSkill, visualSkill } = await prompt('reply-visual');
const { githubGuide } = await prompt('github');
const releaseGuide = githubGuide({ release: true }) + '\n本机只能查询公开发布信息。工作台的 GitHub 版本入口可复制原始附件地址和 SHA-256。不要声称已经下载、推送或发布。';
// Offer only the supported portion of the platform-independent visual contract.
const visualIntro = visualSkill.content.split('For bars, progress and trend')[0];
if (!visualIntro.includes('sugardot-visual') || visualIntro.length === visualSkill.content.length)
  throw Error('Review the changed inline visual contract.');
const guides = {
  [canvasSkill.name]: canvasSkill.content,
  [visualSkill.name]: visualIntro + 'Use bars (1–12), progress (1–8 values 0 to 100), trend (2–24), metrics (1–6) or steps (2–6 items with title and optional text). Use label and numeric value per data item. Never invent missing values. Other types must use plain text. Limit JSON to 8192 characters.',
};
const write = (f, s) => writeFileSync(join(root, f), s);
const project = ['project','versions','project-tools','search','session-data'].map(name=>read('mobile/'+name+'.js')).join('\n');
const mobile = (src) => src.replace(/^import .*$/gm, '').replace(/^export /gm, '');
// Reuse the Android public-source filters, never its API provider or key transport.
const freeSearch = ['public-sources','query','results'].map(name=>mobile(shared('plugin-search/'+name+'.js'))).join('\n');
if (/\b(?:process|fetch|require|Buffer)\b/.test(freeSearch)) throw Error('Public search adapters must stay transport-free.');
const privacy = mobile(shared('bundle-android/privacy-core.mjs'))
  .replace('Buffer.byteLength(value)', 'new TextEncoder().encode(value).length')
  .replace(
    "createHmac('sha256', seed).update(value).digest('hex').slice(0, 24)",
    "Array.from(crypto.getRandomValues(new Uint8Array(12)), b=>b.toString(16).padStart(2,'0')).join('')"
  );
const canvas = mobile(shared('plugin-workspace/canvas.js'))
  .replace(/let defaultWriter[\s\S]*?function registerCanvas/, 'function registerCanvas')
  .replace('writer ?? await loadWriter()', 'writer')
  .replace(/  ctx.inject\(\['skills'\].*\n/, '')
  .replace('randomUUID()', 'uid()');
const source = shared('plugin-workspace/data-chart.js');
const chart =
  source.slice(source.indexOf('const MAX_SOURCE'), source.indexOf('async function readSource')) +
  source.slice(
    source.indexOf('function tabular('),
    source.indexOf('export function registerDataCharts')
  );
if (!canvas.includes('function restorePatch') || !canvas.includes('function registerCanvas') || !chart.includes('const planSchema') ||
    /\b(?:require|import)\s*\(|\b(?:Buffer|process)\./.test(privacy + canvas + chart))
  throw Error('Shared workspace adapters need review before packaging for ArkWeb.');
const guestFiles = ['bios.bin', 'vga.bin', 'cpu.wasm', 'initrd.gz', 'kernel.bin'];
const assets = Object.fromEntries(
  guestFiles.map((n) => [n, readFileSync(join(root, 'entry/src/main/resources/rawfile/guest', n))])
);

const manifest = JSON.parse(read('linux/guest-sha256.json'));
for (const [name, data] of Object.entries(assets)) {
  if (createHash('sha256').update(data).digest('hex') !== manifest[name])
    throw Error('Guest integrity check failed: ' + name);
}
const guest = read('mobile/guest.js')
  .replace(
    'GUEST_WORKER',
    Buffer.from(read('linux/libv86.js') + ';\n' + read('linux/worker.js')).toString('base64')
  )
  .replace(
    'GUEST_LENGTHS',
    JSON.stringify(Object.fromEntries(guestFiles.map((n) => [n, assets[n].length])))
  )
  .replace('EMBEDDED_GUEST', 'null/*guest-images*/');
const agent = `// Generated from upstream Apache-2.0 files + mobile/core.js by build.mjs. See NOTICE.\n(()=>{\n'use strict';\nconst createVault=(()=>{${privacy}\nreturn createVault})()\nconst canvasPlugin=(()=>{${canvas}\nreturn {registerCanvas,connectorPoints,inspectLayout,restorePatch,canvasEvent}})()\nconst chartEngine=(()=>{${chart}\n delete planSchema.properties.sheet;delete planSchema.properties.source_type;planSchema.properties.source.description='A CSV file in this session.';return {schema:planSchema,tabular,result}})()\n${read('mobile/data.js')}\n${guest}\n${read('mobile/extensions.js')}\nconst agentBehavior = ${JSON.stringify(behavior)};\nconst guides = ${JSON.stringify(guides)};\nconst releaseGuide = ${JSON.stringify(releaseGuide)};\n${read('mobile/github.js')}\nconst publicPlugin=(()=>{class SearchError extends Error{}\n${freeSearch}\nreturn {parseQuery,rankSearchResults,publicSearchRoutes,publicSearchUrl,duckResults,ianaHelpResults,catalogueResults};})();\n${project}\n${read('mobile/core.js')}\n})();`;
write('mobile/agent.js', agent);

const ocrFiles = ['reader.wasm', 'chi_sim.traineddata'];
const ocrDigests = JSON.parse(read('ocr/sha256.json'));
const ocrAssets = Object.fromEntries(
  [...ocrFiles, 'tesseract-core-lstm.js'].map((name) => {
    const data = readFileSync(
      join(root, name.endsWith('.js') ? 'ocr' : 'entry/src/main/resources/rawfile/guest', name)
    );
    if (createHash('sha256').update(data).digest('hex') !== ocrDigests[name])
      throw Error('OCR integrity check failed: ' + name);
    return [name, data];
  })
);
const ocr = read('mobile/ocr.js')
  .replace(
    'OCR_LENGTHS',
    JSON.stringify(Object.fromEntries(ocrFiles.map((n) => [n, ocrAssets[n].length])))
  )
  .replace('OCR_EMBED', 'null/*ocr-images*/')
  .replace(
    'OCR_WORKER',
    Buffer.from(
      ocrAssets['tesseract-core-lstm.js'].toString('utf8') + ';\n' + read('ocr/worker.js')
    ).toString('base64')
  )
  .replace('OCR_SAMPLE', readFileSync(join(root, 'ocr/sample.png')).toString('base64'));
const withReader = (src) =>
  src.replace('null/*ocr-images*/', () =>
    JSON.stringify(Object.fromEntries(ocrFiles.map((n) => [n, ocrAssets[n].toString('base64')])))
  );
const original =
  agent +
  '\n' +
  read('mobile/ui.js')
    .replace('PROVIDER_IMAGES',()=>JSON.stringify(Object.fromEntries(
      [['xhyapi','xhyapi.jpg'],['openai','openai.svg'],['deepseek','deepseek-color.svg']].map(([id,file])=>[
        id,'data:image/'+(file.endsWith('.jpg')?'jpeg':'svg+xml')+';base64,'+
          readFileSync(join(upstream,'app/src/main/assets/provider-icons',file)).toString('base64')
      ]))))
    .replace('/* turns-ui */', () => read('mobile/turns-ui.js'))
    .replace('/* reply-ui */', () => read('mobile/reply-ui.js'))
    .replace('/* progress-ui */', () => read('mobile/progress-ui.js'))
    .replace('/* session-ui */', () => read('mobile/session-ui.js'))
    .replace('/* browser-ui */', () => read('mobile/browser-ui.js'))
    .replace('BUILD_VERSION', version.versionName)
    .replace('BUILD_CODE', String(version.versionCode))
    .replace('BUILD_CHANNEL', channel)
    .replace('/* project-ui */', () => read('mobile/project-ui.js'))
    .replace('/* workspace-ui */', () => read('mobile/workspace-ui.js'))
    .replace('/* companion-ui */', () => read('mobile/companion-ui.js'))
    .replace('/* ocr-ui */', () => ocr)
    .replace('/* study-ui */', () => read('mobile/study-ui.js'))
    .replace('/* chart-ui */', () => read('mobile/chart-ui.js'))
    .replace('/* extension-ui */', () =>
      read('mobile/extension-ui.js').replace('BUILTIN_EXAMPLES', () =>
        JSON.stringify(
          Object.fromEntries(
            ['SKILL.md', 'lines.json', 'wordcount.json'].map((n) => [n, read('examples/' + n)])
          )
        )
      )
    );
function publish(dest, script) {
  const hash = createHash('sha256').update(script).digest('base64');
  const html = read('mobile/index.html')
    .replace(
      '<!--STYLE-->',
      () => `<style>${read('mobile/style.css')}\n${read('mobile/study.css')}\n${read('mobile/shell.css')}\n${read('mobile/project.css')}\n${read('mobile/session.css')}</style>`
    )
    .replace('<!--SCRIPT-->', () => `<script>${script}</script>`)
    .replace('SCRIPT_HASH', hash)
    .replaceAll('BRAND_MARK', () => read('mobile/mark.svg'));
  const notice =
    read('NOTICE') +
    '\n' +
    read('LICENSE') +
    '\n' +
    read('linux/THIRD_PARTY.txt') +
    '\n' +
    read('ocr/THIRD_PARTY.txt');
  if (notice.includes('-->')) throw Error('Unexpected license terminator');
  writeFileSync(dest, html + '\n<!--\n' + notice + '\n-->\n');
  console.log(`Built ${Buffer.byteLength(html)} bytes, JS SHA-256 ${hash}`);
}
publish(join(root, 'entry/src/main/resources/rawfile/index.html'), original);
verifyReleaseAssets();
if (process.argv[3]) {
  const trial = original.replace(/false\s*\/\*trial-start\*\//, 'true/*trial-start*/');
  if (trial === original || !trial.includes('function studyRoom('))
    throw Error('Missing study preview hook');
  publish(process.argv[3], trial);
}
if (process.argv[4]) {
  const preview = withReader(original).replace(/false\s*\/\*ocr-start\*\//, 'true/*ocr-start*/');
  if (!preview.includes('true/*ocr-start*/') || preview.includes('null/*ocr-images*/'))
    throw Error('Missing OCR preview hook');
  publish(process.argv[4], preview);
}
if (process.argv[2])
  publish(
    process.argv[2],
    withReader(original).replace('null/*guest-images*/', () =>
      JSON.stringify(Object.fromEntries(guestFiles.map((n) => [n, assets[n].toString('base64')])))
    )
  );
