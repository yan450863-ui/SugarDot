import { existsSync } from 'node:fs';
import { resolve } from 'node:path';
import { directInputs, emitProject } from './direct-inputs.mjs';
if (process.argv.length !== 3 || !process.argv[2]) throw Error('Usage: node prepare-direct.mjs <new-directory>');
const out = resolve(process.argv[2]);
if (existsSync(out)) throw Error('Output exists; use a new directory.');
emitProject(out, directInputs());
console.log('已生成直读专版源码：无截屏权限、无系统取像实现。未签名、未安装、未验证跨应用可读性。');
