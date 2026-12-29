const {chromium}=require('playwright');
const path=require('node:path'),assert=require('node:assert/strict');
const fs=require('node:fs');
const {pathToFileURL}=require('node:url');
(async()=>{
  const dest=process.argv[2]||'test-results';fs.mkdirSync(dest,{recursive:true});
  const browser=await chromium.launch({executablePath:process.env.CHROME_PATH,headless:true});
  try {
    const p=await browser.newPage({viewport:{width:390,height:844},isMobile:true,hasTouch:true});
    p.setDefaultTimeout(3500);
    const errors=[];p.on('pageerror',e=>{errors.push(e.message);console.log(e.stack);});
    await p.route(/^https?:/,r=>{errors.push('unexpected network');r.abort();});
    const click=t=>p.getByText(t,{exact:true}).first().click();
    const back=()=>p.click('#panelBack');
    const snap=async name=>{
      assert.deepEqual(errors,[]);
      assert(await p.evaluate(()=>document.body.scrollWidth<=innerWidth && (!document.querySelector('#sheet').open ||
        document.querySelector('#panel').scrollWidth<=document.querySelector('#panel').clientWidth+2)),'overflow '+name);
      await p.waitForTimeout(275);await p.screenshot({path:path.join(dest,name+'.png')});
    };
    await p.addInitScript(()=>{
      if (sessionStorage.seeded) return;
      sessionStorage.seeded='true';
      const s={id:'acceptance',mode:'agent',title:'项目验收',canvas:[],messages:[],files:[{name:'src/main.py',text:'print(1)'},{name:'README.md',text:'说明'}]};
      const trace={state:'done',duration:890,events:[{kind:'model',name:'模型请求',state:'done',start:Date.now(),input:8000,cached:6300,output:430,duration:890}]};
      for(let i=1;i<=15;i++)s.messages.push({role:'user',content:'本地样例 '+i},{role:'assistant',content:'第 '+i+' 段\n'+'内容\n'.repeat(12),trace});
      localStorage.setItem('sugardot.harmony.v1',JSON.stringify({privacy:true,memory:'',sessions:[s],current:s.id}));
    });
    await p.goto(pathToFileURL(path.resolve('entry/src/main/resources/rawfile/index.html')).href);assert.deepEqual(errors,[]);await p.waitForSelector('#feed .turn.user');
    await p.click('#workspace');await snap('workbench');
    await click('查看用量日历');await snap('calendar');await back();
    await click('计划与目标');await p.locator('.taskInput').first().fill('整理目录');await click('待办');
    await click('＋ 添加步骤');await p.locator('.taskInput').last().fill('测试分支');await snap('plan');await click('保存计划');
    await click('版本管理');await click('保存本地版本');await p.getByLabel('版本说明').fill('初始文件');
    await p.locator('summary').last().click();await snap('diff');await click('保存所选变更');
    await p.click('.branchPick');await p.getByLabel('新分支名').fill('preview');await click('创建并切换');await back();
    await p.click('#close');await p.click('#files');await click('src/main.py');
    await p.getByLabel('内容',{exact:true}).fill('print(42)');await click('保存到工作区');
    await p.click('#close');await p.click('#workspace');
    await click('版本管理');await click('保存本地版本');await p.getByLabel('版本说明').fill('更新运行结果');await click('保存所选变更');
    await p.reload();await p.click('#workspace');await click('版本管理');await snap('versions');
    assert.equal(await p.locator('.versionRow').count(),2);
    await click('更新运行结果');await p.locator('summary').first().click();await snap('change');await back();
    await p.click('.branchPick');await click('main');await back();
    await click('工作区文件');await click('src/');await click('main.py');
    assert.equal(await p.locator('.textPreview').innerText(),'print(1)');
    assert.equal(await p.locator('#panel textarea, #panel input').count(),0);
    await p.keyboard.press('Escape');await p.reload();await p.waitForSelector('#feed .turn.user');
    await p.evaluate(()=>{const m=document.getElementById('main');m.dispatchEvent(new WheelEvent('wheel'));m.scrollTop-=40;});
    await p.waitForTimeout(90);assert(await p.locator('#roundPicker').isHidden());
    await p.evaluate(()=>{const m=document.getElementById('main');m.dispatchEvent(new WheelEvent('wheel'));m.scrollTop-=1850;});
    await p.waitForSelector('#roundPicker');await snap('rounds');
    const wheel=p.locator('#roundPicker'),box=await wheel.boundingBox();
    const n=Number(await wheel.getAttribute('aria-valuenow'));
    await p.mouse.move(box.x+20,box.y+50);await p.mouse.down();await p.mouse.move(box.x+20,box.y-5,{steps:5});await p.mouse.up();
    assert.equal(Number(await wheel.getAttribute('aria-valuenow')),n-2);
    await p.evaluate(()=>{const key='sugardot.harmony.v1',db=JSON.parse(localStorage.getItem(key)),s=db.sessions[0];db.theme='dark';
      s.messages.push({role:'user',content:'检查已有进度'});s.pending={start:Date.now(),state:'running',events:[{name:'workspace_apply',kind:'tool',state:'running'}]};localStorage.setItem(key,JSON.stringify(db));});
    await p.setViewportSize({width:800,height:432});await p.reload();await click('继续前检查');await snap('recover');
    await click('返回输入栏');assert.match(await p.inputValue('#draft'),/核对/);
    await p.click('#workspace');await click('版本管理');await snap('night');
    assert.deepEqual(errors,[]);
    console.log('PASS workspace, calendar, plan, commit, branch switch, diff, cold reopen, turn picker, interrupted draft, night.');
  }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
