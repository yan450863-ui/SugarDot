function workspaceStatus(session) {
  const history = session.history || {branch:'main', heads:[{name:'main',id:0}], commits:[]};
  const id = history.heads.find(h => h.name === history.branch).id;
  return { history, id, changes:changesBetween(revisionFiles(history,id),session.files) };
}
function revisionFiles(history, id) {
  const files = new Map(), visited = new Set();
  while (id !== 0) {
    const entry = history.commits[id-1];
    if (!entry || entry.id !== id || visited.has(id)) throw Error('版本记录不完整');
    visited.add(id);
    for (const f of entry.files) if (!files.has(f.name)) files.set(f.name,f);
    id = entry.parent;
  }
  return [...files.values()].filter(f => f.text !== null).map(({name,text}) => ({name,text}));
}
function commitProject(session, message, selected, save, now = Date.now()) {
  const {history, id:parent, changes} = workspaceStatus(session);
  if (typeof message !== 'string' || !message.trim() || message.length > 160 || /[\x00-\x1f\uD800-\uDFFF]/u.test(message))
    throw Error('请用一行文字说明本次修改，最多 160 字');
  checkProject(session.files);
  if (!Array.isArray(selected) || !selected.length || new Set(selected).size !== selected.length) throw Error('请选择要保存的变更');
  const files = changes.filter(c => selected.includes(c.name)).map(c => ({name:c.name,text:c.text ?? null}));
  if (files.length !== selected.length) throw Error('文件状态已变化，请重新选择');
  const id = history.commits.length+1;
  const commit = {id, parent, message:message.trim(), branch:history.branch, time:now, files};
  const next = {...history, heads:history.heads.map(h => h.name === history.branch ? {...h,id} : h), commits:[...history.commits,commit]};
  checkProject(revisionFiles(next,id));
  persistPatch(session, {history:next}, save);
  return id;
}
function validBranch(name) {
  if (typeof name !== 'string' || !/^[\p{L}\p{N}][\p{L}\p{N}_.-]{0,47}$/u.test(name) || /\.\.|\.$|\.lock$|^HEAD$/i.test(name))
    throw Error('分支名可用字母、中文、数字、点、下划线和短横线');
  return name;
}
function switchBranch(session, name, from, save) {
  const {history,changes} = workspaceStatus(session);
  if (changes.length) throw Error('请先保存当前变更，再切换分支');
  validBranch(name);
  const current = history.heads.find(h => h.name === name);
  if (from !== undefined && history.heads.some(h => h.name.normalize('NFC').toLowerCase() === name.normalize('NFC').toLowerCase()))
    throw Error('分支已存在');
  const id = from === undefined ? current?.id : from;
  if (!Number.isInteger(id) || id < 1 || id > history.commits.length || (!current && from === undefined)) throw Error('请先保存一个版本');
  const heads = current ? history.heads : [...history.heads,{name,id}];
  persistPatch(session,{history:{...history,heads,branch:name},files:checkProject(revisionFiles(history,id))},save);
}
// Git fast-import accepts UTF-8 text. The native document picker need not expose arbitrary binary writes.
function gitStream(history) {
  if (!history?.commits.length) throw Error('请先保存一个版本');
  const blocks = ['feature done\n'];
  const put = text => blocks.push('data '+utf8.encode(text).length+'\n'+text+'\n');
  for (const c of history.commits) {
    if (!Number.isSafeInteger(c.time) || c.time <= 0 || !Number.isInteger(c.id) || !Number.isInteger(c.parent) ||
        c.parent >= c.id || c.parent < 0 || /[\x00-\x1f]/.test(c.message)) throw Error('版本数据无效');
    blocks.push('commit refs/heads/'+validBranch(c.branch)+'\nmark :'+c.id+'\ncommitter SugarDot <local@sugardot.invalid> '+Math.floor(c.time/1000)+' +0000\n');
    put(c.message+'\n');
    if (c.parent) blocks.push('from :'+c.parent+'\n');
    for (const f of c.files.filter(f => f.text === null)) blocks.push('D '+validName(f.name)+'\n');
    for (const f of c.files.filter(f => f.text !== null)) { blocks.push('M 100644 inline '+validName(f.name)+'\n'); put(f.text); }
    blocks.push('\n');
  }
  for (const h of history.heads) {
    if (!Number.isInteger(h.id) || !history.commits[h.id-1]) throw Error('分支引用丢失');
    blocks.push('reset refs/heads/'+validBranch(h.name)+'\nfrom :'+h.id+'\n\n');
  }
  blocks.push('done\n');
  const out = blocks.join('');
  if (out.length > 2000000) throw Error('版本导出超过当前系统文件上限');
  return out;
}
