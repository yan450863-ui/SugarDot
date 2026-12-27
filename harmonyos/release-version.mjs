// Android is authoritative. Standalone checkouts may supply the same file explicitly.
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { resolve, join } from 'node:path';
import { fileURLToPath } from 'node:url';
const root = fileURLToPath(new URL('.', import.meta.url));
export function readRelease(text) {
  const values = new Map();
  for (const line of text.split(/\r?\n/)) {
    const entry = /^\s*(versionName|versionCode|releaseChannel)\s*=\s*(.*?)\s*$/.exec(line);
    if (!entry) continue;
    if (values.has(entry[1])) throw Error('Duplicate release field ' + entry[1]);
    values.set(entry[1], entry[2]);
  }
  const versionName = values.get('versionName'), code = values.get('versionCode');
  const channel = values.get('releaseChannel') ?? 'formal';
  if (!/^\d+\.\d+\.\d+$/.test(versionName) || !/^[1-9]\d*$/.test(code) || Number(code) > 2147483647 ||
      !['formal', 'preview'].includes(channel)) throw Error('Invalid release.properties version or channel');
  return { versionName, versionCode: Number(code), channel };
}
export function syncRelease(write = false, dir = root, explicit = process.env.SUGARDOT_RELEASE_PROPERTIES) {
  const canonical = resolve(dir, '../tools/release.properties');
  const inputs = existsSync(canonical) ? [canonical] : [];
  if (explicit && !inputs.includes(resolve(explicit))) inputs.push(resolve(explicit));
  if (!inputs.length) throw Error('Missing tools/release.properties. Set SUGARDOT_RELEASE_PROPERTIES to its path.');
  const [version, override] = inputs.map(f => readRelease(readFileSync(f, 'utf8')));
  if (override && JSON.stringify(override) !== JSON.stringify(version)) throw Error('Release override conflicts with Android');
  const changes = [];
  for (const file of ['AppScope/app.json5', 'oh-package.json5', 'entry/oh-package.json5']) {
    const path = join(dir, file), text = readFileSync(path, 'utf8');
    const config = JSON.parse(text), app = file.startsWith('AppScope/');
    const props = app ? { versionName: version.versionName, versionCode: version.versionCode } : { version: version.versionName };
    let next = text;
    for (const [key, value] of Object.entries(props)) {
      const current = (app ? config.app : config)[key];
      if (current === value) continue;
      if (!write) throw Error(file + ' is out of sync. Run node build.mjs first.');
      const match = new RegExp('("' + key + '"\\s*:\\s*)(?:"[^"]*"|[0-9]+)', 'g');
      if ([...text.matchAll(match)].length !== 1) throw Error('Ambiguous version field in ' + file);
      next = next.replace(match, (_, lead) => lead + JSON.stringify(value));
    }
    if (next !== text) changes.push([path, next]);
  }
  for (const [path, next] of changes) writeFileSync(path, next);
  return version;
}

// Both OpenHarmony and optional phone exports must reject the previous release's page.
export function verifyReleaseAssets(dir = root, explicit = process.env.SUGARDOT_RELEASE_PROPERTIES) {
  const version = syncRelease(false, dir, explicit);
  const html = readFileSync(join(dir, 'entry/src/main/resources/rawfile/index.html'), 'utf8');
  if (!html.includes("const buildVersion = '" + version.versionName + "';") ||
      !html.includes('const buildCode = ' + version.versionCode + ';') ||
      !html.includes("const buildChannel = '" + version.channel + "';"))
    throw Error('Stale HarmonyOS web assets. Run node build.mjs before packaging.');
  return version;
}
