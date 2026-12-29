function checkedPlan(items) {
  if (!Array.isArray(items) || !items.length || items.length > 12 || items.filter(t => t?.state === 'active').length > 1)
    throw Error('请提供 1 至 12 步，同时只能有一步进行中');
  return items.map(t => {
    if (!['todo','active','done'].includes(t?.state)) throw Error('请选择正确的任务状态');
    return {title:short(t.title,140),state:t.state};
  });
}
function projectRunner(files, entry, selected) {
  if (!Array.isArray(selected) || !selected.length || selected.length > 100 || !selected.includes(entry) ||
      new Set(selected).size !== selected.length || !/\.(py|sh)$/i.test(validName(entry)))
    throw Error('请选择 .py 或 .sh 入口及要带入的文件');
  const chosen = checkProject(files.filter(f => selected.includes(f.name)));
  if (chosen.length !== selected.length) throw Error('运行文件不存在');
  const input = JSON.stringify([entry,chosen]);
  if (utf8.encode(input).length > 48000) throw Error('所选文件超过临时 Linux 输入上限 48 KB，请减少文件');
  // Never interpolate the project content into shell code. A fresh guest is used on every invocation.
  const code = [
    'import os,sys,json',
    'with open("input.txt",encoding="utf-8") as source: entry,files=json.load(source)',
    'os.mkdir("project")', 'os.chdir("project")',
    'for f in files:',
    '    path=f["name"]',
    '    if any(not x or x in (".","..") for x in path.split("/")): raise ValueError("path")',
    '    os.makedirs(os.path.dirname(path) or ".",exist_ok=True)',
    '    with open(path,"x",encoding="utf-8") as dest: dest.write(f["text"])',
    'runner="/usr/bin/python3" if entry.lower().endswith(".py") else "/bin/bash"',
    'os.execv(runner,[runner,"./"+entry])',
  ].join('\n');
  return {input,code};
}
const arrayOf = items => ({type:'array',items});
const fieldsOf = (properties, required=Object.keys(properties)) => ({type:'object',properties,required,additionalProperties:false});
function projectTools(session, db, opts, add, confirm) {
  if (opts.chatOnly) return;
  const files = () => session.files;
  const task = fieldsOf({title:string,state:{type:'string',enum:['todo','active','done']}});
  add('read_plan', '按需读取本次会话的任务步骤，不读取笔记。', {}, async () => {
    if (!session.plan?.length) return {items:[]};
    await confirm('向模型提供当前任务进度？', session.plan.map(t=>t.title).join('\n'), false);
    return {items:session.plan};
  });
  add('file_search', '在工作区文本中按原文查找，返回至多 30 个匹配片段。name 可限定文件。',
    {query:string,name:string}, async ({query,name}) => {
      if (typeof query !== 'string' || !query.trim() || query.length > 200 || /[\r\n]/.test(query)) throw Error('请输入单行关键词');
      const list = name === undefined ? files() : files().filter(f => f.name === validName(name));
      if (!list.length) throw Error('没有可查找的文件');
      await confirm('向模型提供匹配片段？', '搜索“'+query+'”\n'+list.map(f=>f.name).join('\n'),false);
      const matches = [];
      for (const f of list) {
        const lines = f.text.split('\n');
        for (let i=0; i<lines.length; i++) {
          const at = lines[i].indexOf(query);
          if (at < 0) continue;
          if (matches.length === 30) return {matches,truncated:true};
          matches.push({name:f.name,line:i+1,text:lines[i].slice(Math.max(0,at-90),at+query.length+90)});
        }
      }
      return {matches};
    }, ['query']);
  add('version_status','查看工作区分支、当前本地版本、最近 10 条记录和有变更的路径。',{},async () => {
    const {history,id,changes} = workspaceStatus(session);
    await confirm('向模型提供本地版本信息？','仅提供分支名、版本说明及变更路径，不含文件内容。',false);
    return {branch:history.branch,id,branches:history.heads,changes:changes.map(({name,kind})=>({name,kind})),
      recent:history.commits.slice(-10).reverse().map(({files,...meta})=>meta)};
  });
  if (opts.readonly) return;
  if (!opts.goal) add('update_plan','仅在用户要求编写计划时使用。todo 待办，active 进行中，done 已完成。',
    {items:arrayOf(task)}, async ({items})=>{
      const plan=checkedPlan(items);
      await confirm('保存本次任务进度？',plan.map(t=>({todo:'○ ',active:'→ ',done:'✓ '})[t.state]+t.title).join('\n'));
      persistPatch(session,{plan},opts.save);
      return {saved:plan.length};
    });
  add('workspace_apply','成组新建或精确修改 1 至 12 处。name 为相对路径，已有文件的 before 必须唯一匹配，新文件不传 before。所有修改一起保存。',
    {edits:arrayOf(fieldsOf({name:string,before:string,text:string},['name','text']))},async ({edits})=>{
      const next = projectEdit(files(), edits);
      const changes = changesBetween(files(),next);
      if (!changes.length) return {saved:[]};
      const preview = edits.map(e=>e.name+'\n'+(e.before === undefined ? '' : '− '+e.before+'\n')+'+ '+e.text).join('\n\n');
      if (preview.length > 48000) throw Error('变更预览太长，请分批修改');
      await confirm('保存 '+changes.length+' 个文件的变更？',preview);
      persistPatch(session,{files:next},opts.save);
      return {saved:changes.map(c=>c.name)};
    });
  add('version_save','将用户指定的变更保存为本地版本。仅保存明确列出的路径，不会推送或发布。',
    {message:string,paths:arrayOf(string)},async ({message,paths})=>{
      const {changes,history} = workspaceStatus(session);
      if (!Array.isArray(paths) || !paths.length || paths.some(p=>!changes.some(c=>c.name===p))) throw Error('请先核对变更路径');
      await confirm('保存到本地分支 '+history.branch+'？', short(message,160)+'\n\n'+changes.filter(c=>paths.includes(c.name)).map(c=>c.kind+' '+c.name).join('\n'));
      return {branch:history.branch,id:commitProject(session,message,paths,opts.save)};
    });
  if (db.linux && !db.safeMode && (opts.guest || hasGuest())) {
    add('project_run','离线运行选定的 .py 或 .sh 项目。files 列出入口及依赖，合计最多 48 KB。返回退出码和输出，不回写工作区。',
      {entry:string,files:arrayOf(string)},async ({entry,files:selected})=>{
        const {code,input}=projectRunner(files(),entry,selected);
        await confirm('在临时 Linux 运行 '+entry+'？','以下文件会进入临时系统。输出会发给模型。\n\n'+
          files().filter(f=>selected.includes(f.name)).map(f=>f.name+'\n'+f.text).join('\n\n'));
        return (opts.guest || runGuest)('python3',code,input,opts.signal,opts.status);
      });
  }
}
