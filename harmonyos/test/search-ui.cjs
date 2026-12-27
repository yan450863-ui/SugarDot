const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const {chromium}=require('playwright');
const {pathToFileURL}=require('node:url');
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROME_PATH,headless:true});
  const output=process.argv[2]||'test-results';fs.mkdirSync(output,{recursive:true});
  try {
    const page=await browser.newPage({viewport:{width:360,height:780},isMobile:true,hasTouch:true});
    const errors=[];page.on('pageerror',e=>errors.push(e.message));page.setDefaultTimeout(4300);
    await page.route(/^https?:/,r=>{errors.push(r.request().url());r.abort();});
    await page.addInitScript(()=>{
      window.test={queries:[],requests:[],configured:true};
      window.NovaHost={modelKey(){return test.configured?'ready':'empty'},cancel(){},takeSharedText(){return ''},
        webSearch(id,query,engine){
          test.queries.push([query,engine]);
          const html='<div class="result results_links"><a class="result__a" href="https://example.org/manual?utm_source=drop">OpenHarmony ArkUI</a><a class="result__snippet">ArkUI Guide</a></div>';
          queueMicrotask(()=>window.onSugarReply(id,true,query==='NoHits'?(engine==='ddg'?'No results found for':'<rss/>'):html));
        },
        complete(id,url,key,body){
          const req=JSON.parse(body);test.requests.push(req);
          const prompt=req.messages.at(-1);
          const action=prompt.role==='user' && !prompt.content.startsWith('你好');
          const query=prompt.content.includes('补充词')?'additional phrase':'OpenHarmony ArkUI';
          const payload={choices:[{message:action?{role:'assistant',content:'',tool_calls:[{id:'call_lookup',type:'function',function:{name:'web_search',arguments:JSON.stringify({query})}}]}:{role:'assistant',content:'请阅读 [官方指南](https://example.org/manual)。'}}]};
          queueMicrotask(()=>{onSugarChunk(id,btoa(String.fromCharCode(...new TextEncoder().encode(JSON.stringify(payload)))));onSugarReply(id,true,'')});
        }};
    });
    const l=s=>page.locator(s),click=t=>page.getByText(t,{exact:true}).click();
    const shot=async n=>{await page.waitForTimeout(260);await page.screenshot({path:path.join(output,n+'.png')})};
    await page.goto(pathToFileURL(path.resolve('entry/src/main/resources/rawfile/index.html')).href);
    for(const width of [320,390,430,360]) {
      await page.setViewportSize({width,height:780});
      assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth && document.getElementById('send').getBoundingClientRect().right<=innerWidth));
    }
    assert.equal(await l('#searchNext').count(),0);
    const send=async text=>{await l('#draft').fill(text);await l('#send').click()};
    await send('你好，请只打招呼');
    await l('.assistant').first().waitFor();
    assert.equal(await page.evaluate(()=>test.queries.length),0);
    await send('OpenHarmony ArkUI 的官网在哪？');
    await page.waitForSelector('.answerRefs');
    const access=await page.evaluate(()=>test);
    assert.deepEqual(access.queries,[['OpenHarmony ArkUI','ddg']]);
    assert.equal(access.requests.length,3);
    assert(access.requests[1].tools.some(x=>x.function.name==='web_search'));
    const tool=access.requests[2].messages.at(-1);
    assert.equal(tool.role,'tool');assert.equal(tool.tool_call_id,'call_lookup');
    assert.match(tool.content,/ArkUI Guide/);assert(!tool.content.includes('utm_source'));
    await l('.answerRefs summary').click();await l('.sourceRef').first().waitFor();
    assert.equal(await l('.sourceRef').count(),1);await shot('web-tool');
    await send('测试补充词');await l('#deny').click();
    await page.waitForFunction(()=>test.requests.length===5 && document.querySelectorAll('.assistant').length===3);
    assert.equal(await page.evaluate(()=>test.queries.length),1);
    assert.match(await page.evaluate(()=>test.requests.at(-1).messages.at(-1).content),/拒绝/);
    await page.reload();await l('.answerRefs summary').click();await l('.sourceRef').first().waitFor();
    assert.equal(await l('.sourceRef').count(),1);assert.deepEqual(errors,[]);
    console.log('PASS ordinary chat, tool declaration, automatic public lookup, citation persistence, denial without retry, no separate composer control.');
  }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
