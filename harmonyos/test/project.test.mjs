import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync,mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {execFileSync} from 'node:child_process';
import vm from 'node:vm';
const context=vm.createContext({crypto,TextEncoder,TextDecoder,URL,AbortController,console,setTimeout,clearTimeout,structuredClone,DOMException});
vm.runInContext(readFileSync(new URL('../mobile/agent.js',import.meta.url),'utf8'),context);
const A=context.Sugar, save=()=>true;
const empty=()=>({files:[],canvas:[],messages:[]});
const setup=(s,opts={},db={})=>A.toolbox(s,{memory:'',...db},{ask:async()=>true,save,...opts});
test('工作区限制相对路径、目录冲突、无效文本与跨平台歧义',()=>{
  for(const name of ['../x','/x','a/./b','a//b','a\\b','a:foo','CON.txt','.git/config','x/.Git/config','a\nb','x/..','nul','a/aux.md','file.']) assert.throws(()=>A.validName(name));
  assert.equal(A.validName('图标/糖点😀.txt'),'图标/糖点😀.txt');
  for(const pair of [['A','a'],['a','a/b'],['a/b','A']]) assert.throws(()=>A.checkProject(pair.map(name=>({name,text:''}))));
  assert.throws(()=>A.checkProject([{name:'ok',text:'\uD800'}]));
});
test('小范围替换和新文件原子保存，歧义、取消或容量不足不留半次结果',async()=>{
  const s=empty();s.files.push({name:'a',text:'line\nline\n中文'});
  const edits=[{name:'src/b',text:'v1'},{name:'a',before:'line',text:'v2'}];
  await assert.rejects(setup(s).run('workspace_apply',{edits}),/唯一/);
  edits[1].before='中文'; edits[1].text='$& new';
  await assert.rejects(setup(s,{ask:async()=>false}).run('workspace_apply',{edits}),/拒绝/);
  await assert.rejects(setup(s,{save:()=>false}).run('workspace_apply',{edits}),/撤销/);
  assert.equal(s.files.length,1);
  await setup(s).run('workspace_apply',{edits});
  assert.equal(s.files[0].text,'line\nline\n$& new');
  const result=await setup(s).run('file_search',{query:'$&'});
  assert.equal(result.matches[0].line,3);
  await assert.rejects(setup(s,{save:()=>false}).run('file_write',{name:'a',text:'replaced'}),/撤销/);
  assert.equal(s.files[0].text,'line\nline\n$& new');
});
test('任务与版本只在许可后改变，纯对话和只读模式不能修改',async()=>{
  const s=empty(), items=[{title:'验证',state:'active'}];
  assert.throws(()=>A.checkedPlan([...items,...items]));
  for(const options of [{readonly:true},{chatOnly:true},{save:()=>false},{ask:async()=>false}]){
    await assert.rejects(setup(s,options).run('update_plan',{items}));
    assert(!s.plan);
  }
  await setup(s).run('update_plan',{items});
  assert.equal((await setup(s).run('read_plan',{})).items[0].title,'验证');
  await assert.rejects(setup(s,{ask:async()=>false}).run('read_plan',{}));
  s.files=[{name:'a',text:'1'},{name:'b',text:'2'}];
  await setup(s).run('version_save',{message:'one',paths:['a']});
  const status=await setup(s).run('version_status',{});
  assert.equal(status.changes[0].name,'b');
  assert.throws(()=>A.switchBranch(s,'other',1,save),/保存/);
  assert.throws(()=>A.commitProject(s,'two',['b'],()=>false));
  assert.equal(s.history.commits.length,1);
});
test('Git 导入保留中文文件、父子关系、空分支、删除与分支恢复，真实 git fsck',()=>{
  const s=empty(),file='src/界面 1.py';
  s.files=[{name:file,text:'第一行\r\n第二行😀'},{name:'a',text:'remove me'}];
  A.commitProject(s,'初版',[file,'a'],save);
  s.files=[{name:file,text:'继续\n'}];
  A.commitProject(s,'删除临时文件',[file,'a'],save);
  for(const invalid of ['HEAD','x..y','main','main\nreset refs/heads/main','b.lock']) assert.throws(()=>A.switchBranch(s,invalid,1,save));
  A.switchBranch(s,'实验',1,save);
  assert.equal(s.files.length,2);
  s.files.push({name:'test.txt',text:'\nreset refs/heads/other\ndone\n'});
  A.commitProject(s,'试验',['test.txt'],save);
  A.switchBranch(s,'backup',1,save);
  A.switchBranch(s,'main',undefined,save);
  assert.equal(s.files.length,1);
  const repo=mkdtempSync(join(tmpdir(),'sugardot-versions-'));
  const git=(args,input)=>execFileSync('git',args,{cwd:repo,input,encoding:'utf8',windowsHide:true,stdio:['pipe','pipe','pipe']});
  try {
    git(['init','-q','-b','main']);git(['fast-import','--quiet'],A.gitStream(s.history));
    git(['fsck','--full']);assert.equal(git(['show','main:'+file]),'继续\n');
    assert.equal(git(['show','实验:'+file]),'第一行\r\n第二行😀');
    assert.equal(git(['rev-parse','实验^']),git(['rev-parse','main^']));
    assert.equal(git(['rev-parse','backup']),git(['rev-parse','main^']));
    assert.equal(git(['rev-list','--count','--all']).trim(),'3');
    assert.equal(git(['ls-tree','--name-only','main']).trim(),'src');
  }finally{rmSync(repo,{recursive:true,force:true});}
});
test('运行入口必须存在，禁用 Linux 或拒绝时不执行，选中文件以外的数据不进入虚拟机',async()=>{
  const s=empty();s.files=[{name:'a.py',text:'print(1)'},{name:'hidden',text:'PRIVATE'}];
  let runs=0;
  const guest=async(lang,code,input)=>{runs++;assert(!input.includes('PRIVATE'));return {exitCode:0}};
  const request={entry:'a.py',files:['a.py']};
  for (const db of [{linux:false},{linux:true,safeMode:true}]) await assert.rejects(setup(s,{guest},db).run('project_run',request));
  await assert.rejects(setup(s,{guest,ask:async()=>false},{linux:true}).run('project_run',request));
  assert.equal(runs,0);
  await setup(s,{guest},{linux:true}).run('project_run',request);
  assert.equal(runs,1);
  assert.throws(()=>A.projectRunner(s.files,'a.py',['hidden']));
});

test('搜索只返回公开 HTTPS 摘要，确认后同一轮相同关键词仅查询一次',async()=>{
  for(const input of ['http://test.com','https://user:pw@test.com','https://127.0.0.1','https://internal.local','https://[::1]','javascript:alert(1)']) assert.equal(A.sourceUrl(input),undefined);
  const url='https://docs.openharmony.cn/';
  const html='<a class="result__a" href="//duckduckgo.com/l/?uddg='+encodeURIComponent(url)+'&amp;rut=test">Open&amp;Harmony</a><a class="result__snippet" href="x"><b>内容</b> &#128512;</a>';
  const rows=A.webResults(html+html+'<a class="result__a" href="file:///tmp">private</a>');
  assert.equal(rows.length,1);assert.equal(rows[0].url,url);assert.equal(rows[0].title,'Open&Harmony');assert.equal(rows[0].snippet,'内容 😀');
  assert.throws(()=>A.webResults('<title>captcha</title>'));
  let calls=0, approvals=0;
  const search=async()=>{calls++;return rows};
  const tool=setup(empty(),{search,ask:async()=>{approvals++;return true}});
  for (const opts of [{chatOnly:true},{ask:async()=>false}]) await assert.rejects(setup(empty(),{search,...opts}).run('web_search',{query:'文档'}));
  assert.equal(calls,0);
  for(let i=0;i<2;i++)assert.equal((await tool.run('web_search',{query:'文档'})).results[0].url,url);
  assert.equal(calls,1);assert.equal(approvals,1);
});
test('当前问题的公开用词自动搜索，拒绝后不重试，也不发送私有信息或附件',async()=>{
  let calls=0,asks=0;
  const s=empty(), opts={search:async()=>{calls++;return []},ask:async()=>{asks++;return false}};
  s.messages=[{role:'user',content:'查一下 OpenHarmony 的 ArkUI 官方文档\n[附件：finance.md]'}];
  const tool=setup(s,opts);
  assert(tool.specs.some(t=>t.function.name==='web_search'));
  for(const db of [{safeMode:true},{}]) {
    const off=setup(s,{...opts,chatOnly:!db.safeMode},db);
    assert(!off.specs.some(t=>t.function.name==='web_search'));
  }
  for(const query of ['OpenHarmony ArkUI 官方文档','openharmony ArkUI文档']) await tool.run('web_search',{query});
  for(const query of ['OpenHarmony ArkUI 官方文档 概述','OpenHarmony ArkUI documentation'])
    assert.equal((await tool.run('web_search',{query})).query,'OpenHarmony ArkUI');
  assert.equal(A.searchPermission('OpenHarmony documentation',s),true);
  assert.equal(A.searchPermission('OpenHarmony site:unknown.example',s),false);
  assert.equal(A.searchPermission('OpenHarmony additional docs',s),false);
  assert.equal(A.searchPermission('OpenHarmony docs.internaldomain',s),false);
  assert.equal(asks,0);assert.equal(calls,2);
  for(const query of ['a@private.example','192.168.1.2','[::1]','docs.internal','/home/alex/notes','{{DSH_VALUE_fixture}}'])
    await assert.rejects(tool.run('web_search',{query}),/隐私/);
  assert.equal(asks,0);
  await assert.rejects(tool.run('web_search',{query:'finance.md'}),/拒绝/);
  await assert.rejects(tool.run('web_search',{query:'another'}),/拒绝/);
  s.messages.push({role:'user',content:'不要联网查询 ArkUI'});
  await assert.rejects(setup(s,opts).run('web_search',{query:'ArkUI'}),/不联网/);
  assert.equal(asks,1);assert.equal(calls,2);
});
test('模型补写的内容不外发，主题词换序复用同轮来源，站点过滤不能改写',async()=>{
  const s=empty(),sent=[];
  s.messages=[{role:'user',content:'查一下 OpenHarmony ArkUI 官方文档\n[附件：finance.md]'}];
  const tool=setup(s,{ask:async()=>false,search:async q=>{sent.push(q);return [{url:'https://example.org/'}]}});
  for(const query of ['OpenHarmony ArkUI 开发范式','ArkUI OpenHarmony 声明式UI 开发范式',
    'OpenHarmony ArkUI 官方文档 概述','OpenHarmony ArkUI finance.md']) {
    const result=await tool.run('web_search',{query});
    assert.equal(result.query,'OpenHarmony ArkUI');assert.equal(result.results.length,1);
  }
  await assert.rejects(tool.run('web_search',{query:'OpenHarmony ArkUI site:unknown.org'}),/拒绝/);
  assert.deepEqual(sent,['OpenHarmony ArkUI']);
});
test('搜索保留应用名、引号、指定站点、排除和时间条件',async()=>{
  for (const query of ['Google Docs API','"Mobile UI" 框架 文档','site:iana.org Example Domains docs',
      'OpenHarmony ArkUI -deprecated docs','OpenHarmony ArkUI after:2026-01-01 docs']) {
    const s=empty();s.messages=[{role:'user',content:query}];
    const tool=setup(s,{ask:async()=>false,search:async term=>{assert.equal(term,query);return []}});
    assert.equal((await tool.run('web_search',{query})).query,query);
  }
});
test('中断后不执行后续操作，版本、笔记、文件和任务内容不自动发给模型',async()=>{
  const s=empty();s.messages=[{role:'user',content:'继续'}];s.notebook='PRIVATE';s.files=[{name:'private.txt',text:'PRIVATE'}];
  s.plan=[{title:'PRIVATE',state:'todo'}];A.commitProject(s,'PRIVATE',['private.txt'],save);
  const controller=new AbortController();let calls=0;
  const tool={id:'task',type:'function',function:{name:'read_plan',arguments:'{}'}};
  await assert.rejects(A.turn(s,{memory:''},{signal:controller.signal,ask:async()=>{controller.abort();return true},
    call:async req=>{calls++;assert(!JSON.stringify(req.messages).includes('PRIVATE'));return {role:'assistant',content:'',tool_calls:[tool]}}}),/abort/i);
  assert.equal(calls,1);
});
