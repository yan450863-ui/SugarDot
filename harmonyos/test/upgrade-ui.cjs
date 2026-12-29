// Exercise the packaged offline UI. No service keys or remote calls.
const {chromium}=require('playwright'),assert=require('node:assert/strict');
const {pathToFileURL}=require('node:url'),path=require('node:path');
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROME_PATH,headless:true});
  try {
    const p=await browser.newPage({viewport:{width:390,height:844},isMobile:true,hasTouch:true});
    p.setDefaultTimeout(4000);
    const errors=[];
    p.on('pageerror',e=>errors.push(e.message));
    await p.route(/^https?:/,r=>{errors.push('unexpected network');r.abort();});
    await p.addInitScript(()=>{
      window.calls=[];
      window.fetch=async(url,init)=>{
        const req=JSON.parse(init.body);calls.push(req);
        const content=calls.length===1?'1. 阅读\n2. 汇总':'本地测试回执';
        return Response.json({choices:[{message:{role:'assistant',content}}]});
      };
    });
    const click=text=>p.getByText(text,{exact:true}).first().click();
    await p.goto(pathToFileURL(path.resolve('entry/src/main/resources/rawfile/index.html')).href);
    await p.click('#model');await click('小黄鸭');
    assert.equal(await p.getByLabel('模型名称',{exact:true}).inputValue(),'gpt-6.3-astra');
    assert(await p.getByLabel('主模型支持图片输入').isChecked());
    await p.locator('input[type=password]').first().fill('offline');
    await click('DeepSeek');assert.equal(await p.locator('input[type=password]').first().inputValue(),'');
    assert(!await p.getByLabel('主模型支持图片输入').isChecked());
    await p.getByLabel('同一服务的识图模型（可选）').fill('vision-local-test');
    await p.locator('input[type=password]').first().fill('offline');
    if(process.argv[2]) await p.screenshot({path:path.join(process.argv[2],'services.png')});
    await click('保存设置');await p.fill('#draft','/plan 整理文档');await p.click('#send');
    await click('启动目标');await p.click('#deny');await click('继续目标');
    await p.click('#accept');await p.getByText('标记完成',{exact:true}).click();
    await p.getByText('已完成 2 / 2',{exact:true}).waitFor();await p.click('#close');
    const first=await p.evaluate(()=>calls[0]);assert(!first.tools);
    assert.equal(await p.evaluate(()=>calls.length),4);
    await p.setInputFiles('#picker',{name:'photo.png',mimeType:'image/png',buffer:Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX7sAAAAASUVORK5CYII=','base64')});
    await click('photo.png');await p.locator('.photoPreview').click({position:{x:8,y:100}});
    await p.locator('.photoPreview').waitFor({state:'detached'});
    await p.click('#send');await p.click('#accept');await p.waitForFunction(()=>calls.length===6);
    const [reading,main]=await p.evaluate(()=>calls.slice(-2));
    assert.equal(reading.model,'vision-local-test');assert.equal(reading.messages.length,1);
    assert(!reading.tools);assert(!JSON.stringify(main).includes('data:image'));
    assert.match(main.messages.at(-1).content,/本地测试回执/);assert.deepEqual(errors,[]);
    console.log('PASS presets, key isolation, plan-only, pause, resume, next step, image preview, separate image reader');
  } finally {await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
