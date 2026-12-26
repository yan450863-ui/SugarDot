// Optional project profile for authorized local testing or approved USE_FLOAT_BALL distribution.
// This does not apply for, grant or bypass any permissions.
import { readFileSync, writeFileSync } from 'node:fs';
const manifest = new URL('./entry/src/main/module.json5', import.meta.url);
const data = JSON.parse(readFileSync(manifest, 'utf8'));
const arg = process.argv[2];
if (!['local-ball', 'approved-ball', 'standard'].includes(arg))
  throw Error('Choose local-ball, approved-ball or standard');
const name = 'ohos.permission.USE_FLOAT_BALL';
const list = data.module.requestPermissions.filter((p) => p.name !== name);
if (arg !== 'standard') list.push({ name });
data.module.requestPermissions = list;
writeFileSync(manifest, JSON.stringify(data, null, 2) + '\n');
console.log(
  arg === 'approved-ball'
    ? '已声明受限权限；仍需华为审批和匹配的签名。'
    : arg === 'local-ball'
      ? '仅增加本地测试声明，不会授予权限；仍需有效签名和系统许可。'
      : '标准版：不声明闪控球受限权限。'
);
