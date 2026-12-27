// Session-relative text paths only. They are never resolved on the host filesystem.
const utf8 = new TextEncoder();
function validName(name) {
  if (typeof name !== 'string' || !name || name.length > 240 || /[\\<>:"|?*\x00-\x1f\x7f\u202a-\u202e\u2066-\u2069\uD800-\uDFFF]/u.test(name) ||
      name.split('/').some(part => !part || part.length > 120 || part.trim() !== part || /[. ]$/.test(part) ||
        (part.startsWith('.') && part !== '.gitignore') || /^(?:con|prn|aux|nul|com\d|lpt\d|git~\d)(?:\.|$)/i.test(part)) ||
      name.split('/').length > 12) throw Error('请使用工作区相对路径，例如 src/main.py');
  return name;
}
function checkProject(files) {
  if (!Array.isArray(files) || files.length > 100) throw Error('工作区最多 100 个文件');
  const paths = new Set(), dirs = new Set();
  for (const f of files) {
    const parts = validName(f.name).normalize('NFC').toLowerCase().split('/');
    const full = parts.join('/');
    if (paths.has(full) || dirs.has(full)) throw Error('文件名重复或与目录冲突：' + f.name);
    paths.add(full);
    while (parts.length > 1) {
      parts.pop();
      const parent = parts.join('/');
      if (paths.has(parent)) throw Error('文件与目录同名：' + parent);
      dirs.add(parent);
    }
    if (typeof f.text !== 'string' || f.text.length > 120000 || /[\0\uD800-\uDFFF]/u.test(f.text))
      throw Error('仅支持不超过 12 万字的 UTF-8 文本');
  }
  return files;
}
// A failed localStorage write must never look like a successful tool.
function persistPatch(target, patch, save) {
  const old = Object.keys(patch).map(k => [k, Object.hasOwn(target, k), target[k]]);
  Object.assign(target, patch);
  try {
    if (save() === false) throw Error('本地保存失败，此次改动已撤销');
  } catch (error) {
    for (const [key, exists, value] of old) {
      if (exists) target[key] = value;
      else delete target[key];
    }
    throw error;
  }
}
function projectEdit(files, edits) {
  if (!Array.isArray(edits) || edits.length < 1 || edits.length > 12) throw Error('一次提交 1 至 12 项变更');
  const next = new Map(files.map(f => [f.name, f]));
  for (const { name, before, text } of edits) {
    const original = next.get(validName(name));
    if (typeof text !== 'string') throw Error('需要提供新内容');
    if (!original && before !== undefined) throw Error('原文件不存在：' + name);
    if (original && (typeof before !== 'string' || !before || original.text.indexOf(before) < 0 ||
        original.text.indexOf(before) !== original.text.lastIndexOf(before)))
      throw Error('先读取文件，再提供唯一匹配的原文：' + name);
    next.set(name, {name, text:original ? original.text.replace(before, () => text) : text});
  }
  return checkProject([...next.values()]);
}
function changesBetween(before, after) {
  const from = new Map(before.map(f => [f.name, f.text]));
  const to = new Map(after.map(f => [f.name, f.text]));
  return [...new Set([...from.keys(), ...to.keys()])].sort().filter(name => from.get(name) !== to.get(name))
    .map(name => ({name, before:from.get(name), text:to.get(name), kind:!to.has(name) ? '删除' : !from.has(name) ? '新增' : '修改'}));
}
function lineDiff(edit) {
  const a = edit.before?.split('\n') || [], b = edit.text?.split('\n') || [];
  let left = 0, endA = a.length, endB = b.length;
  while (left < endA && left < endB && a[left] === b[left]) left++;
  while (endA > left && endB > left && a[endA-1] === b[endB-1]) { endA--; endB--; }
  const removed = a.slice(left,endA), added = b.slice(left,endB);
  // Bound memory even on generated files.
  const rows = [], width = added.length + 1, cost = width * (removed.length + 1);
  const lengths = cost <= 160000 ? new Uint32Array(cost) : null;
  if (lengths) for (let i = removed.length-1; i >= 0; i--) for (let j = added.length-1; j >= 0; j--) {
    const p = i*width+j;
    lengths[p] = removed[i] === added[j] ? 1+lengths[p+width+1] : Math.max(lengths[p+width],lengths[p+1]);
  }
  let i = 0, j = 0;
  while ((i < removed.length || j < added.length) && rows.length < 160) {
    const p = i*width+j;
    if (i < removed.length && j < added.length && removed[i] === added[j]) { i++; j++; continue; }
    if (j === added.length || (i < removed.length && (!lengths || lengths[p+width] >= lengths[p+1])))
      rows.push(['-', left+i+1, removed[i++]]);
    else rows.push(['+', left+j+1, added[j++]]);
  }
  return {rows, clipped:i < removed.length || j < added.length, coarse:!lengths};
}
