// Every subpage stays in the existing drawer, even on a landscape phone.
function projectPage(title, back) {
  if (!show(title)) return false;
  sheet.dataset.side='right';
  sheet.dataset.view='project';
  $('panelBack').hidden=false;
  $('panelBack').onclick=back;
  return true;
}
function projectAction(fn) {
  return async () => {try {await fn();} catch (error) {toast(error.message);} };
}
function taskPage(proposed) {
  if (!projectPage('计划与目标',openWorkspace)) return;
  const items = (Array.isArray(proposed)?proposed:s.plan || []).map(t=>({...t}));
  const head = node('div',null,'taskHead',panel);
  const caption = node('strong',null,'',head), meter = node('progress',null,'',head);
  meter.setAttribute('aria-label','完成进度');
  const list = node('div',null,'taskList',panel);
  const refresh = () => {
    meter.max = items.length || 1;
    meter.value = items.filter(i=>i.state==='done').length;
    caption.textContent = items.length ? '已完成 '+meter.value+' / '+items.length : '把任务分成几个步骤';
  };
  const draw = () => {
    list.replaceChildren();
    refresh();
    for (const [index,item] of items.entries()) {
      const row = node('div',null,'planItem',list);
      const state = btn('',()=>{
        if (item.state==='todo') {
          for (const other of items) if (other.state==='active') other.state='todo';
          item.state='active';
        } else item.state=item.state==='active'?'done':'todo';
        draw();
      },'taskState',row);
      state.dataset.state=item.state;
      state.textContent=({todo:'待办',active:'进行中',done:'完成'})[item.state];
      state.setAttribute('aria-label','第 '+(index+1)+' 步，'+state.textContent+'，切换状态');
      const input = node('textarea',null,'taskInput',row);
      input.value=item.title; input.placeholder='第 '+(index+1)+' 步'; input.maxLength=140;input.rows=2;
      input.setAttribute('aria-label',input.placeholder);
      input.oninput=()=>{item.title=input.value;};
      const remove = btn('',()=>{items.splice(index,1);draw();},'circle',row);
      icon(remove,'close');remove.setAttribute('aria-label','移除第 '+(index+1)+' 步');
    }
  };
  if (!items.length) items.push({title:'',state:'todo'});
  draw();
  btn('＋ 添加步骤',()=>{
    if (items.length>=12) return toast('最多 12 个步骤');
    items.push({title:'',state:'todo'});draw();list.lastChild.querySelector('textarea').focus();
  },'link');
  const storePlan=async()=>{
    const valid=items.filter(t=>t.title.trim());
    if (!valid.length && s.plan?.length && !await ask('清空计划？','会话和文件保持不变。',null,'清空','取消')) return;
    A.persistPatch(s,{plan:valid.length?A.checkedPlan(valid):[],goalPaused:false},save);
    return true;
  };
  btn('保存计划',projectAction(async()=>{if(await storePlan()) openWorkspace();}),'item');
  if (s.mode!=='agent') return note('切换到智能体模式后可执行。');
  const run = continuous => projectAction(async()=>{
    if (attached || $('draft').value.trim()) return toast('请先处理输入栏中的草稿或附件');
    if (!hasModelKey()) return toast('请先设置模型');
    if (!items.some(i=>i.title.trim() && i.state!=='done')) return toast('请添加未完成步骤');
    if (!await storePlan()) return;
    sheet.close();
    await runPlan(continuous);
  });
  const controls=node('div', null, 'goalActions', panel);
  btn('执行计划',run(false),'item',controls);
  btn(s.goalPaused?'继续目标':'启动目标',run(true),'primary',controls);
  note('执行计划只运行一轮。持续目标逐步核对，停止后保留进度。');
}
async function runPlan(continuous) {
  const session=s;
  for (let n=0; n<12; n++) {
    if (busy || s!==session || sheet.open || attached || $('draft').value.trim()) break;
    const item=s.plan.find(t=>t.state==='active') || s.plan.find(t=>t.state==='todo');
    if (!item) break;
    const step=s.plan.indexOf(item)+1;
    item.state='active'; s.goalPaused=continuous;
    if(!save()) return;
    const instruction=continuous ? '仅处理第 '+step+' 步：'+item.title : '执行以下计划中未完成的步骤：\n'+s.plan.filter(i=>i.state!=='done').map(i=>i.title).join('\n');
    const trace=await send(instruction+'\n先核对已有结果，不重复已执行的操作。说明完成依据，无法确认时停止。');
    if (!trace || s!==session || sheet.open || trace.state!=='done') break;
    const tools=trace.events.filter(e=>e.kind==='tool');
    if (tools.some(e=>e.state!=='done')) {toast('有操作未成功，请先核对结果');break;}
    const evidence=tools.map(e=>operations[e.name]||e.name).join('、') || '仅有文字回复，请核对内容';
    const next=continuous && s.plan.some(i=>i.state==='todo');
    if (!await ask(continuous?'第 '+step+' 步完成了吗？':'计划已完成吗？',evidence+'\n\n'+s.messages.at(-1).content.slice(0,550),null,next?'完成并继续':'标记完成','暂停')) break;
    for (const t of s.plan) if(!continuous || t===item) t.state='done';
    s.goalPaused=next;
    if (!save() || !next) break;
  }
  if (s===session && !busy && !sheet.open) taskPage();
}
function drawChanges(changes,parent,selectable) {
  const choices=[];
  for (const edit of changes) {
    const block=node('div',null,'changeItem',parent);
    if (selectable) {
      const pick=node('input',null,'',block);
      pick.type='checkbox';pick.checked=true;
      pick.setAttribute('aria-label','保存 '+edit.name);
      choices.push({pick,name:edit.name});
    }
    const box=node('details',null,'changeDetails',block);
    const title=node('summary',null,'',box);
    const chip=node('span',edit.kind,'changeKind',title);
    chip.dataset.kind=edit.kind;
    node('span',edit.name,'pathLabel',title);
    box.ontoggle=()=>{
      if (!box.open || box.children.length>1) return;
      const diff=A.lineDiff(edit), code=node('pre',null,'diffLines',box);
      for (const [sign,num,line] of diff.rows) {
        const row=node('span',sign+' '+num+'  '+line+'\n','',code);
        row.dataset.sign=sign;
      }
      if (diff.coarse || diff.clipped) note('大文件只预览局部变更。',box);
    };
  }
  return ()=>choices.filter(x=>x.pick.checked).map(x=>x.name);
}
function saveRevision() {
  if (!projectPage('保存本地版本',versionsPage)) return;
  const {history,changes}=A.workspaceStatus(s);
  const message=field('版本说明','');message.placeholder='这次修改了什么？';message.maxLength=160;
  const bar=node('div',null,'projectHeading',panel);
  node('strong',history.branch,'ellipsis',bar);
  node('small',changes.length+' 项变更','',bar);
  const region=node('div',null,'changeList',panel);
  const selected=drawChanges(changes,region,true);
  btn('保存所选变更',projectAction(()=>{
    A.commitProject(s,message.value,selected(),save);versionsPage();
  }),'primary');
  note('仅保存在本机，点文件名可展开差异。');
}
function chooseBranch(from) {
  if (!projectPage(from?'从版本 #'+from+' 新建分支':'切换分支',versionsPage)) return;
  const {history,id}=A.workspaceStatus(s);
  const change=(name,at)=>{
    A.switchBranch(s,name,at,save);
    attached=null;update();versionsPage();
  };
  if (!from) {
    const list=grouped();
    for (const h of history.heads) {
      const row=panelLink(h.name,'branch',projectAction(()=>change(h.name)),list,'#'+h.id+(h.name===history.branch?' · 当前分支':''));
      row.disabled=h.name===history.branch;
    }
  }
  const name=field('新分支名','');name.maxLength=48;name.placeholder='例如 feature-login';
  btn('创建并切换',projectAction(()=>change(name.value.trim(),from||id)),'primary');
  note('切换后显示该分支的文件，其他分支和对话保留。');
}
function revisionView(c) {
  if (!projectPage('版本 #'+c.id,versionsPage)) return;
  const {history,changes}=A.workspaceStatus(s);
  const card=node('div',null,'usageCard',panel);
  node('strong',c.message,'',card);
  node('p',c.branch+' · '+new Date(c.time).toLocaleString('zh-CN'),'note',card);
  const current=A.revisionFiles(history,c.id);
  const prior=A.revisionFiles(history,c.parent);
  node('small',(c.parent?'基于 #'+c.parent:'初始版本')+' · '+current.length+' 个文件','',card);
  const view=node('div',null,'changeList',panel);
  drawChanges(A.changesBetween(prior,current),view,false);
  if (s.mode==='readonly') return;
  const branch=btn('从这个版本新建分支',()=>chooseBranch(c.id),'primary');
  branch.disabled=!!changes.length;
  note(changes.length?'请先保存工作区的变更。':'用新分支恢复当时的文件，当前分支不变。');
}
function versionGraph(history,id) {
  const list=node('div',null,'versionGraph',panel);
  const tree=node('div',null,'graphContent',list);
  const svg=document.createElementNS(svgNS,'svg');tree.append(svg);
  const rows=history.commits.slice().reverse();
  const laneNames=[...new Set(history.commits.map(c=>c.branch))];
  const lane = c=>laneNames.indexOf(c.branch);
  const color=c=>['#5287df','#18a180','#b484e1','#de934a','#df7481'][lane(c)%5];
  const step=72, width=32+Math.max(0,laneNames.length-1)*17;
  svg.setAttribute('width',width);svg.setAttribute('height',step*rows.length);
  svg.setAttribute('aria-hidden','true');
  const paint=(tag,attrs)=>{
    const el=document.createElementNS(svgNS,tag);
    for (const [key,value] of Object.entries(attrs)) el.setAttribute(key,value);
    svg.append(el);
  };
  const x=c=>15+lane(c)*17, y=c=>step*(rows.length-c.id+.5);
  for (const c of rows) if (c.parent) {
    const p=history.commits[c.parent-1];
    paint('path',{d:'M'+x(c)+' '+y(c)+' V'+(y(p)-32)+' Q'+x(c)+' '+(y(p)-12)+' '+x(p)+' '+y(p),
      stroke:color(c),'stroke-width':2.2,fill:'none','stroke-linecap':'round'});
  }
  for (const c of rows) {
    if (c.id===id) paint('circle',{cx:x(c),cy:y(c),r:10,fill:color(c),opacity:.19});
    paint('circle',{cx:x(c),cy:y(c),r:c.id===id?6:4.5,fill:color(c),stroke:'var(--surface)','stroke-width':2});
    const row=btn('',()=>revisionView(c),'versionRow',tree);
    row.style.paddingLeft=width+'px';row.style.height=step+'px';
    row.style.minWidth=(width+190)+'px';
    row.setAttribute('aria-current',String(c.id===id));
    node('strong',c.message,'ellipsis',row);
    const tags=history.heads.filter(h=>h.id===c.id).map(h=>h.name);
    node('small','#'+c.id+' · '+(tags.join(' / ')||c.branch)+' · '+c.files.length+' 项 · '+readableTime(c.time),'ellipsis',row);
  }
}
function versionsPage() {
  if (!projectPage('版本管理',openWorkspace)) return;
  const {history,id,changes}=A.workspaceStatus(s);
  const bar=node('div',null,'projectHeading',panel);
  const branch=btn(history.branch+' ⌄',()=>chooseBranch(),'branchPick ellipsis',bar);
  branch.disabled=!id || !!changes.length || s.mode==='readonly';
  node('small',history.heads.length+' 个分支 · '+history.commits.length+' 个版本','',bar);
  if (changes.length) {
    if (s.mode!=='readonly') panelLink('保存本地版本','edit',saveRevision,grouped(),changes.length+' 项变更 · 先查看差异');
    else drawChanges(changes,node('div',null,'changeList',panel),false);
  } else if (id) note('当前分支没有待保存的变更。');
  if (!id) {
    if (!changes.length) panelLink('工作区文件','paper',openChild(files,versionsPage),grouped(),'新建或导入文件');
    note('保存第一个版本后，可查看分支、比较修改或从旧版本继续。');
    return;
  }
  versionGraph(history,id);
  btn('导出 Git 历史',projectAction(async()=>{
    if (!await ask('导出所有分支和历史文件？','包含已保存的旧版本，可能含后来删除的内容。未保存的修改不包含在内。',null,'导出','取消')) return;
    await exportText('SugarDot.fi',A.gitStream(history));
  }),'link');
  note('电脑端可在空仓库中通过 git fast-import 导入。');
}
function runProject(entry) {
  if (!projectPage('运行项目',openWorkspace)) return;
  note('选择本次需要的文件。代码在离线 Linux 中运行，结束后不写回工作区。');
  const group=grouped();
  const choices=s.files.map(f=>{
    const line=node('label',null,'runPick',group);
    const pick=node('input',null,'',line);pick.type='checkbox';
    pick.checked=pick.disabled=f.name===entry;
    node('span',f.name,'pathLabel',line);
    return {name:f.name,pick};
  });
  btn('运行 '+entry, projectAction(async()=>{
    const {code,input}=A.projectRunner(s.files,entry,choices.filter(v=>v.pick.checked).map(v=>v.name));
    const result=await withTask('准备离线执行…',(signal,status)=>A.runGuest('python3',code,input,signal,status));
    if (!result || !group.isConnected) return;
    $('runReceipt')?.remove();
    const receipt=node('section',null,'usageCard',panel);receipt.id='runReceipt';
    node('strong','退出码 '+result.exitCode+(result.truncated?' · 输出有截断':''),'',receipt);
    node('pre',result.output||'无输出','runResult',receipt);
    receipt.scrollIntoView({block:'nearest'});
  }),'primary');
}
function runList() {
  if (!projectPage('选择运行入口',openWorkspace)) return;
  const group=grouped();
  for (const f of s.files) if (/\.(py|sh)$/i.test(f.name))
    panelLink(f.name,'bolt',()=>runProject(f.name),group,/\.py$/i.test(f.name)?'Python 3':'Bash');
  if (!group.childElementCount) note('先在工作区新建或导入 .py、.sh 文件。');
}
