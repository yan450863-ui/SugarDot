import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, readFileSync, readdirSync, rmSync } from 'node:fs';
import { join, resolve, dirname } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { stripTypeScriptTypes } from 'node:module';
import vm from 'node:vm';
import { spawnSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';

// A source delivery contains both generated projects; the main tree also exercises the generator.
const source = fileURLToPath(new URL('../',import.meta.url));
const portable = !existsSync(join(source,'prepare-partner.mjs'));
const base = portable ? null : mkdtempSync(join(tmpdir(),'dot-pair-'));
const out = portable ? source : join(base,'pair');
const build = () => spawnSync(process.execPath,[fileURLToPath(new URL('../prepare-partner.mjs',import.meta.url)),out],{encoding:'utf8'});
const read = (app,path) => readFileSync(join(out,app,path),'utf8');
const name = app => JSON.parse(read(app,'AppScope/app.json5')).app.bundleName;
const ets = 'entry/src/main/ets';
before(()=>{if(portable)return;const run=build();assert.equal(run.status,0,run.stderr);});
after(()=>{if(base&&dirname(resolve(base))===resolve(tmpdir()))rmSync(base,{recursive:true,force:true});});
const tick = () => new Promise(r => setImmediate(r));
const sample = () => ({kind:'单选题',stem:'哪个数是偶数？',options:['7','12'],mode:'practice',
  complete:true,textOnly:true,protectedPage:false,allowExternal:true,allowSearch:false,allowAssist:true,
  account:'unrelated-account',answer:'not-for-export'});

// Run the generated ArkTS logic in independent JS contexts; emulate only OS delivery, clock and HTTP.
function pair() {
  const listeners = new Map(), timers = new Map();let seq=0;
  const x = {now:20000,wire:[],model:[],labels:[],stops:0,handlers:{},listeners,timers};
  const bus = owner => ({
    async createSubscriber(spec){return {owner,spec};},
    async subscribeToEvent(sub,cb){await x.registration;listeners.set(sub,cb);},
    unsubscribe(sub){listeners.delete(sub);},
    publish(event,data,cb){
      const msg=structuredClone({event,...data,bundleName:owner});
      const packet={from:owner,to:data.bundleName,msg};x.wire.push(packet);
      if (!x.drop?.(packet)) queueMicrotask(()=>x.deliver(packet));
      cb(null);
    }
  });
  x.deliver = ({from,to,msg}) => {
    for (const [sub,fn] of listeners) if(sub.owner===to && sub.spec.events.includes(msg.event) &&
      sub.spec.publisherBundleName===from) fn(structuredClone(msg));
  };
  const run = (app,files,expr,extra={}) => {
    const code=files.map(f=>stripTypeScriptTypes(read(app,ets+'/'+f+'.ets')
      .replace(/^import .*$/gm,'').replace(/^export /gm,''))).join('\n');
    return vm.runInNewContext(code+'\n'+expr,{
      commonEventManager:bus(name(app)),util:{generateRandomUUID:randomUUID},Date:{now:()=>x.now},
      setTimeout:(fn,ms)=>{timers.set(++seq,{fn,ms});return seq;},clearTimeout:id=>timers.delete(id),
      canIUse:()=>true,...extra
    });
  };
  x.reader=name('reader');x.source=name('practice');
  const win={
    on:(key,cb)=>x.handlers[key]=cb,off:key=>delete x.handlers[key],onDestroy(){},offDestroy(){},
    async startFloatingBall(label){x.labels.push(label);},async stopFloatingBall(){x.stops++;},
    async updateFloatingBall(label){x.labels.push(label);await x.blockUI?.(label);},
  };
  x.provider = run('practice',['StudyQuestion','PracticeProtocol','PracticeSource'],'new PracticeSource()');
  x.ball = run('reader',['StudyQuestion','PracticeProtocol','StudyDirect','ScreenInput','StudyReader','StudySolver','StudyBall'],'studyBall',{
    abilityAccessCtrl:{createAtManager:()=>({checkAccessTokenSync:()=>0}),GrantStatus:{PERMISSION_GRANTED:0}},
    bundleManager:{BundleFlag:{},getBundleInfoForSelfSync:()=>({appInfo:{accessTokenId:9}})},
    floatingBall:{isFloatingBallEnabled:()=>true,FloatingBallTemplate:{NORMAL:1},create:async()=>win},
    http:{RequestMethod:{POST:1},HttpDataType:{STRING:0},createHttp:()=>({destroy(){},async request(url,options){
      x.model.push({url,body:JSON.parse(options.extraData)});await x.delay;
      return {responseCode:200,result:JSON.stringify({choices:[{finish_reason:'stop',message:{content:JSON.stringify({answer:x.answer||'B'})}}]})};
    }})}
  });
  x.begin=async(search=false)=>{
    x.ball.foreground(true);
    await x.ball.start({abilityInfo:{bundleName:x.reader}},x.api || 'https://api.deepseek.com/v1/chat/completions','lab-key-only','deepseek-flash','direct',search);
    x.ball.foreground(false);
  };
  x.show=(q=sample())=>{x.provider.setPage(q);x.now+=10;};
  x.prepare=async(q=sample())=>{await x.provider.open(x.source);x.provider.foreground(true);x.show(q);};
  x.check=async()=>{x.provider.check();await tick();x.now+=10;};
  x.approve=async()=>{await x.check();x.provider.consent(true);x.now+=10;};
  x.open=async(q=sample())=>{await x.prepare(q);await x.approve();};
  x.readRequest=()=>x.wire.find(p=>p.msg.data==='read');
  x.tap=async()=>{x.handlers.click();await tick();};
  x.timeout=async()=>{const pending=[...timers.values()].sort((a,b)=>a.ms-b.ms)[0];assert.ok(pending);x.now+=pending.ms;pending.fn();await tick();};
  x.finish=async()=>{await x.ball.stop();x.provider.close();await tick();assert.equal(listeners.size+timers.size,0);};
  return x;
}

test('双端生成：独立包名，供题端零权限，两端均无取屏、无障碍、分享扩展及 OCR 模块',()=>{
  if(!portable) assert.notEqual(build().status,0);
  assert.notEqual(name('reader'),name('practice'));
  assert.equal(read('reader',ets+'/PracticeProtocol.ets'),read('practice',ets+'/PracticeProtocol.ets'));
  assert.equal(read('reader',ets+'/StudyQuestion.ets'),read('practice',ets+'/StudyQuestion.ets'));
  for(const app of ['reader','practice']){
    const m=JSON.parse(read(app,'entry/src/main/module.json5')).module;
    assert.deepEqual(m.extensionAbilities??[],[]);
    assert.deepEqual((m.requestPermissions??[]).map(p=>p.name).sort(),app==='reader'?['ohos.permission.INTERNET','ohos.permission.USE_FLOAT_BALL']:[]);
    assert.equal(m.abilities[0].skills.length,1);
    assert.deepEqual(JSON.parse(read(app,'build-profile.json5')).app.signingConfigs,[]);
    for(const path of readdirSync(join(out,app,ets),{recursive:true}).filter(f=>f.endsWith('.ets'))){
      const text=read(app,join(ets,path));
      assert.doesNotMatch(text,/AccessibilityKit|\.capture\(|CUSTOM_SCREEN_CAPTURE|AVScreenCapture|pasteboard|CoreVisionKit|\.recognizeText\(/i);
      if(app==='practice')assert.doesNotMatch(text,/NetworkKit|http\.createHttp|\.request\(|\.performAction\(/);
    }
  }
});

test('授权联调：先启球再开原生练习，空题库，一次点球只返回当题一次、请求模型一次，切题清除答案',async()=>{
  const x=pair();await x.begin();await x.open();assert.equal(x.wire.filter(p=>p.msg.data==='read').length,0);assert.equal(typeof x.ball.setPractice,'undefined');
  await x.tap();assert.equal(x.labels.at(-1).title,'答案 B');assert.equal(x.model.length,1);
  assert.deepEqual(JSON.parse(x.model[0].body.messages[1].content),{kind:'单选',stem:'哪个数是偶数?',options:['7','12']});
  assert.equal(x.wire.filter(p=>JSON.stringify(p).includes('偶数')).length,1);
  assert.doesNotMatch(JSON.stringify(x.wire),/unrelated-account|not-for-export|lab-key-only|deepseek-flash|chat\/completions/);
  assert.ok(x.wire.every(p=>p.to===(p.from===x.reader?x.source:x.reader)));
  x.show({...sample(),stem:'哪个数是奇数？'});await tick();assert.equal(x.ball.status(),'ready');
  x.answer='A';await x.tap();assert.equal(x.labels.at(-1).title,'答案 A');assert.equal(x.model.length,2);await x.finish();
});

test('授权联调：默认关闭、离开前台、受保护、非练习、图题、材料不全及未许可外发时零题面、零模型请求',async()=>{
  const x=pair();await x.begin();await x.provider.open(x.source);x.provider.foreground(true);x.show();await x.tap();
  await x.approve();x.provider.foreground(false);await x.tap();x.provider.foreground(true);
  for(const cfg of [{protectedPage:true},{mode:'exam'},{mode:undefined},{textOnly:false},{complete:false},{allowExternal:false},
    {allowAssist:false},{protectedPage:undefined},{stem:'登录验证码是多少？'},{stem:'如图所示，哪个数是偶数？'},{options:['7']},{options:['7','12\nC. 90']}]){
    x.show();await x.approve();assert.equal(x.provider.status().allowed,true);x.show({...sample(),...cfg});await x.tap();
  }
  assert.doesNotMatch(JSON.stringify(x.wire),/偶数|验证码|如图/);assert.equal(x.model.length,0);await x.finish();
});

test('授权联调：不允许搜索时不能把题面给启用了搜索的模型',async()=>{
  const x=pair();await x.begin(true);await x.open();await x.tap();assert.equal(x.model.length,0);
  assert.doesNotMatch(JSON.stringify(x.wire),/偶数/);x.show({...sample(),allowSearch:true});await x.approve();await x.tap();assert.equal(x.model.length,1);await x.finish();
});

test('授权联调：无供题方与伪来源都不能激活模型，超时不重读',async()=>{
  const x=pair();await x.begin();await x.tap();const first=x.readRequest();assert.equal(first.to,x.source);
  await x.prepare();x.deliver({...first,from:'other.app'});await tick();assert.equal(x.wire.length,1);
  await x.timeout();assert.equal(x.ball.status(),'failed');assert.equal(x.model.length,0);assert.equal(x.wire.filter(p=>p.msg.data==='read').length,1);await x.finish();
});

test('授权联调：点球后、发模型前换题，即使撤销通知丢失也拒发；不重放过期请求',async()=>{
  const x=pair();await x.begin();await x.open();x.drop=p=>p.msg.parameters?.stage==='lost';
  x.blockUI=label=>{if(label.title==='AI 解题中')x.show({...sample(),stem:'现在是哪题？'});};
  await x.tap();assert.equal(x.model.length,0);assert.equal(x.ball.status(),'failed');
  const first=x.readRequest();x.deliver(first);await tick();x.now+=3000;x.deliver(first);await tick();
  assert.equal(x.wire.filter(p=>JSON.stringify(p).includes('偶数')).length,1);assert.doesNotMatch(JSON.stringify(x.wire),/现在哪题/);await x.finish();
});

test('授权联调：中途撤权，模型迟到不显示；未收到撤销事件时仍复核当题',async()=>{
  for(const drop of [true,false]){
    const x=pair();await x.begin();await x.open();const wait=Promise.withResolvers();x.delay=wait.promise;
    x.drop=p=>drop&&p.msg.parameters?.stage==='lost';await x.tap();await x.tap();assert.equal(x.model.length,1);
    x.provider.consent(false);await tick();wait.resolve();await tick();assert.ok(!x.labels.some(o=>o.title.includes('答案')));await x.finish();
  }
});

test('授权联调：用户停止后旧回复及重复票据不能被下一次会话采用',async()=>{
  const x=pair();await x.begin();await x.open();x.drop=p=>p.from===x.source;await x.tap();
  const old=x.wire.find(p=>p.msg.parameters?.stage==='read');assert.ok(old);x.deliver(x.readRequest());await tick();assert.equal(x.wire.filter(p=>JSON.stringify(p).includes('偶数')).length,1);
  await x.ball.stop();await x.begin();await x.tap();x.deliver(old);await tick();assert.equal(x.model.length,0);await x.finish();
});

test('授权联调：球面刷新期间已换题，点按时刻之后出现的题目不能被第一次点击带出',async()=>{
  const x=pair();await x.begin();await x.open();
  x.blockUI=label=>{if(label.title==='直读中')x.show({...sample(),stem:'后出现的题目是哪个？'});};
  await x.tap();assert.equal(x.model.length,0);assert.doesNotMatch(JSON.stringify(x.wire),/后出现的题目|偶数/);await x.finish();
});

test('授权联调：只允许启动时仍打开的订阅生效，逾时晚到的订阅不得泄漏',async()=>{
  const x=pair();const wait=Promise.withResolvers();x.registration=wait.promise;
  const begin=x.begin();await tick();const fail=assert.rejects(begin,/直读消息通道/);await x.timeout();await fail;
  wait.resolve();await tick();assert.equal(x.wire.length+x.model.length,0);await x.finish();
});

test('授权联调：取消先于读题请求到达时，不能再提供题面',async()=>{
  const x=pair();await x.begin();await x.open();x.drop=p=>p.msg.data==='read';await x.tap();
  const first=x.readRequest();x.now+=550;await x.tap();x.deliver(first);await tick();
  assert.doesNotMatch(JSON.stringify(x.wire),/偶数/);assert.equal(x.model.length,0);await x.finish();
});

test('授权联调：练习端的内容对象被原地改写，不能把原题答案显示在新题上',async()=>{
  const x=pair();await x.begin();await x.open();const card=sample();x.show(card);
  const wait=Promise.withResolvers();x.delay=wait.promise;await x.tap();assert.equal(x.model.length,1);
  card.stem='哪一个数更小？';wait.resolve();await tick();
  assert.ok(!x.labels.some(o=>o.title.includes('答案')));await x.finish();
});

test('授权联调：单选、多选、判断和短答沿用请求模型，不把标准答案放入供题消息', async()=>{
  const x=pair();await x.begin();await x.open();
  for(const [kind,stem,options,answer,title] of [
    ['单选题','水的化学式是什么？',['H₂O','CO₂','NaCl','O₂'],'A','答案 A'],
    ['多选题','哪些是奇数？',['1','2','3','4'],'AC','答案 AC'],
    ['判断题','一个小时等于六十分钟。',[],'正确','正确'],
    ['简答题','中国的首都是哪里？',[],'北京','北京']
  ]){
    x.show({...sample(),kind,stem,options});await tick();x.answer=answer;await x.tap();
    assert.equal(x.labels.at(-1).title,title);
  }
  assert.equal(x.model.length,4);assert.doesNotMatch(JSON.stringify(x.wire),/not-for-export|北京|答案 AC/);await x.finish();
});

test('练习端授权：关球重开后不能沿用上一会话的供题许可',async()=>{
  const x=pair();await x.begin();await x.open();await x.tap();assert.equal(x.model.length,1);
  await x.ball.stop();await tick();await x.begin();x.now+=40;await x.tap();
  assert.equal(x.model.length,1);assert.equal(x.wire.filter(p=>JSON.stringify(p).includes('偶数')).length,1);await x.finish();
});

test('练习端授权：离开前台再返回，不能自动恢复一次旧授权',async()=>{
  const x=pair();await x.begin();await x.open();x.provider.foreground(false);x.now+=100;
  x.provider.foreground(true);x.now+=100;await x.tap();assert.equal(x.model.length,0);
  assert.doesNotMatch(JSON.stringify(x.wire),/偶数/);await x.finish();
});

test('练习端授权：未核对接收方时直接开启开关，必须拒绝发送',async()=>{
  const x=pair();await x.begin();await x.provider.open(x.source);x.provider.foreground(true);x.show();
  x.provider.consent(true);x.now+=100;await x.tap();assert.equal(x.model.length,0);
  assert.doesNotMatch(JSON.stringify(x.wire),/偶数/);await x.finish();
});

test('练习端核对：显示实际接收域名，不发送密钥、接口路径、模型名或题目；检查本身不是授权',async()=>{
  const x=pair();x.api='https://example.test:8443/private-route/v1/chat/completions';await x.begin();await x.prepare();
  assert.equal(x.wire.length,0);await x.check();const s=x.provider.status();
  assert.equal(s.host,'example.test:8443');assert.equal(s.allowed,false);assert.equal(s.canAllow,true);
  assert.equal(x.wire.length,2);assert.doesNotMatch(JSON.stringify(x.wire),/private-route|chat\/completions|lab-key-only|deepseek-flash|偶数|unrelated-account/);
  await x.tap();assert.equal(x.model.length,0);assert.doesNotMatch(JSON.stringify(x.wire),/偶数/);
  x.provider.consent(true);x.now+=100;await x.tap();assert.equal(x.model.length,1);
  assert.match(x.provider.status().message,/本题/);assert.equal(x.model[0].url,x.api);await x.finish();
});

test('练习端核对：联调球不在线、检查超时及迟到的回复均不能授权',async()=>{
  const x=pair();await x.prepare();await x.check();await x.timeout();
  assert.match(x.provider.status().message,/未响应/);assert.equal(x.provider.status().canAllow,false);
  await x.begin();x.drop=p=>p.from===x.reader;await x.check();const late=x.wire.at(-1);await x.timeout();
  x.deliver(late);await tick();assert.equal(x.provider.status().canAllow,false);
  x.drop=undefined;x.provider.consent(true);x.now+=100;await x.tap();assert.equal(x.model.length,0);await x.finish();
});

test('练习端核对：未知来源、冒用旧核对号和不合法的服务地址都不得显示为已连接',async()=>{
  const x=pair();await x.begin();await x.prepare();x.drop=p=>p.from===x.reader;await x.check();const packet=x.wire.at(-1);
  x.deliver({...packet,from:'other.app'});assert.equal(x.provider.status().canAllow,false);
  await x.timeout();await x.check();x.deliver(packet);assert.equal(x.provider.status().canAllow,false);
  const bad=structuredClone(x.wire.at(-1));bad.msg.parameters.host='sender.test/another-path';x.deliver(bad);
  assert.equal(x.provider.status().canAllow,false);assert.equal(x.provider.status().host,'');await x.finish();
});

test('练习端核对：即使关球通知丢失，换服务或重新开球也不得继续取题',async()=>{
  const x=pair();await x.begin();await x.open();x.drop=()=>true;await x.ball.stop();await tick();x.drop=undefined;
  x.api='https://next.example.test/api/chat/completions';await x.begin();x.now+=100;await x.tap();
  assert.equal(x.model.length,0);assert.doesNotMatch(JSON.stringify(x.wire),/偶数/);assert.equal(x.provider.status().allowed,false);
  await x.approve();assert.equal(x.provider.status().host,'next.example.test');await x.tap();assert.equal(x.model.length,1);await x.finish();
});

test('练习端核对：禁止辅助的页面不允许检查，离开后原许可失效',async()=>{
  const x=pair();await x.begin();await x.open();const sent=x.wire.length;
  x.show({...sample(),mode:'exam'});await x.check();assert.equal(x.wire.length,sent);assert.equal(x.provider.status().allowed,false);
  x.show();await x.tap();assert.equal(x.model.length,0);assert.doesNotMatch(JSON.stringify(x.wire),/偶数/);await x.finish();
});
