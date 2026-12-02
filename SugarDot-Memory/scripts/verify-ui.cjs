"use strict";

const assert = require("node:assert/strict");
const { execFileSync, spawn } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");
const playwright = require(process.env.SUGARDOT_PLAYWRIGHT_MODULE || "playwright");

const executable = path.resolve(process.argv[2]);
const out = path.resolve(process.argv[3]);
const browserPath = process.env.SUGARDOT_TEST_BROWSER;
const data = path.join(out, "ui-data");
const temp = path.join(out, "browser-temp");
fs.mkdirSync(temp, {recursive:true});
const environment = {...process.env,TEMP:temp,TMP:temp};
const server = spawn(executable,["--port","0","--data-dir",data], {stdio:["ignore","pipe","pipe"],windowsHide:true,env:environment});
let serverErrors = "";
server.stderr.on("data", (chunk) => { serverErrors += chunk.toString(); });

function listenUrl() {
  return new Promise((resolve,reject) => {
    let text = "";
    const timeout = setTimeout(() => reject(new Error("release did not announce its listen address")),12000);
    server.once("error",(error) => { clearTimeout(timeout); reject(error); });
    server.once("exit",(code) => { clearTimeout(timeout); reject(new Error(`release exited ${code}: ${serverErrors}`)); });
    server.stdout.on("data",(chunk) => {
      text += chunk.toString();
      const match = text.match(/http:\/\/127\.0\.0\.1:\d+\//);
      if (match) { clearTimeout(timeout); resolve(match[0]); }
    });
  });
}

async function response(page, url) {
  return page.evaluate(async (url) => (await fetch(url)).json(),url);
}

async function until(collect, pass, description) {
  const stop = Date.now() + 25000;
  while (Date.now() < stop) {
    const result = await collect();
    if (pass(result)) return result;
    await new Promise((resolve) => setTimeout(resolve,120));
  }
  throw new Error(`Timed out: ${description}`);
}

function textAppears(page, id, text) {
  return page.waitForFunction(({id,text}) => document.getElementById(id)?.textContent.includes(text),{id,text});
}

function workingSet() {
  const bytes = Number(execFileSync("powershell.exe",["-NoProfile","-Command",`(Get-Process -Id ${server.pid}).WorkingSet64`],{
    windowsHide:true,encoding:"utf8",
  }).trim());
  assert.ok(bytes > 0);
  return bytes;
}

async function main() {
  let browser;
  const checks = [];
  try {
    const url = await listenUrl();
    const startupWorkingSet = workingSet();
    const idleWait = 12000;
    await new Promise((resolve) => setTimeout(resolve,idleWait));
    const idleWorkingSet = workingSet();
    browser = await playwright.chromium.launch({headless:true,executablePath:browserPath || undefined,
      env:environment,args:["--disable-background-networking","--disable-component-update","--disable-gpu"]});
    const page = await browser.newPage({viewport:{width:1100,height:820}});
    await page.route("**/*",(route) => route.request().url().startsWith(url) ? route.continue() : route.abort());
    const exceptions = [];
    page.on("pageerror",(exception) => exceptions.push(exception.message));
    await page.goto(url);
    await textAppears(page,"mode","聊天 本地模拟");

    await page.locator("#chat-input").fill("测试记录：南山咖啡，杭州灵隐。");
    await page.locator("#explicit").check();
    await page.getByRole("button",{name:"发送",exact:true}).click();
    await textAppears(page,"notice","本地模拟回复已完成");
    assert.match(await page.locator("#messages").textContent(),/南山咖啡/);
    checks.push("离线 SSE 聊天与明确记住");

    await page.locator("#explicit").uncheck();
    await page.locator("#chat-input").fill("用来测试停止的长一些的内容。".repeat(12));
    await page.getByRole("button",{name:"发送",exact:true}).click();
    await page.waitForFunction(() => document.querySelector(".assistant:last-child p")?.textContent.length > 0);
    await page.getByRole("button",{name:"停止",exact:true}).click();
    await until(() => response(page,"/v1/messages?scope_id=default&conversation_id=chat"),
      (data) => data.items.at(-1)?.state === "interrupted","interrupted streamed reply");
    checks.push("停止流式回复并保留中断内容");

    await page.getByRole("button",{name:"表层记忆",exact:true}).click();
    await textAppears(page,"surface-budget","12800 token");
    await page.locator("#note-text").fill("根据气氛吐槽，避免重复梗。");
    await page.getByRole("button",{name:"添加笔记"}).click();
    await page.getByRole("button",{name:"锁定",exact:true}).click();
    await page.getByRole("button",{name:"解锁",exact:true}).waitFor();
    await page.getByRole("button",{name:"版本历史"}).click();
    await page.locator("#surface-revisions summary").first().waitFor();
    checks.push("表层预算、编辑、锁定和版本");

    const remembered = "测试记录：南山咖啡，杭州灵隐。";
    await page.getByRole("button",{name:"图书馆",exact:true}).click();
    await page.getByRole("button",{name:"独立记忆",exact:true}).click();
    await page.locator("#library-tree article").filter({hasText:remembered})
      .getByRole("button",{name:"提升到表层"}).click();
    await textAppears(page,"notice","已保留来源并加入表层记忆");
    const promoted = await response(page,"/v1/surface?scope_id=default");
    const promotedEntry = promoted.surface.entries.find((entry) => entry.text === remembered);
    assert.equal(promotedEntry.source_refs.length,1);
    await page.getByRole("button",{name:"表层记忆",exact:true}).click();
    await page.locator("#surface-list article").filter({hasText:remembered})
      .getByRole("button",{name:"归档",exact:true}).click();
    await textAppears(page,"surface-budget",`版本 ${promoted.surface.revision+1} ·`);
    const notes = await response(page,"/v1/memories?scope_id=default");
    const archivedNote = notes.items.find((item) => item.memory_type === "persona_note" && item.content === remembered);
    assert.deepEqual(archivedNote.source_ids,promotedEntry.source_refs);
    await page.getByRole("button",{name:"版本历史"}).click();
    const prior = page.locator("#surface-revisions details").filter({
      has:page.locator("summary").filter({hasText:new RegExp(`^${promoted.surface.revision} ·`)}),
    });
    await prior.locator("summary").click();
    await prior.getByRole("button",{name:"回滚到此版"}).click();
    await page.locator("#surface-list").getByText(remembered,{exact:true}).waitFor();
    await page.getByRole("button",{name:"解锁",exact:true}).waitFor();
    checks.push("深层提升、带来源归档和保留锁定项的回滚");

    await page.getByRole("button",{name:"图书馆",exact:true}).click();
    await page.locator("#search-input").fill("灵隐");
    await page.getByRole("button",{name:"搜索",exact:true}).click();
    await page.locator("#search-results").getByRole("button",{name:/^原文/}).first().click();
    await page.locator("#source-view").getByText("测试记录：南山咖啡，杭州灵隐。",{exact:true}).waitFor();
    checks.push("中文二字搜索与原文定位");

    await page.getByRole("button",{name:"上下文",exact:true}).click();
    await page.locator("#context-input").fill("南山咖啡");
    await page.getByRole("button",{name:"组装预览"}).click();
    await page.locator("#context-output").getByText("Token 分区").waitFor();
    checks.push("上下文预算与召回诊断");

    await page.getByRole("button",{name:"设置",exact:true}).click();
    await page.locator("#memory-mode").selectOption("mock");
    await page.locator("#schedule").selectOption("manual");
    await page.getByRole("button",{name:"保存设置"}).click();
    await textAppears(page,"notice","本机设置已保存");
    await textAppears(page,"mode","归档 本地模拟");
    await page.getByRole("button",{name:"压缩",exact:true}).click();
    await page.getByRole("button",{name:"载入合成对话"}).click();
    await textAppears(page,"notice","写入 20 条合成消息");
    const fixture = await page.locator("#scope").inputValue();
    await page.getByRole("button",{name:"整理旧对话"}).click();
    await textAppears(page,"notice","归档任务");
    const jobs = await until(() => response(page,`/v1/jobs?scope_id=${fixture}`),
      (data) => data.items.some((job) => job.state === "committed"),"archive commit in browser fixture");
    await page.getByRole("button",{name:"刷新",exact:true}).click();
    await page.locator("#jobs").getByText("committed",{exact:false}).waitFor();
    await page.screenshot({path:path.join(out,"主机前端-压缩.png")});
    await page.getByRole("button",{name:"图书馆",exact:true}).click();
    await page.getByText("本地模拟卷",{exact:true}).first().click();
    await page.getByText("模拟会话章节",{exact:true}).first().click();
    await page.getByText("模拟来源节",{exact:true}).first().waitFor();
    checks.push("浏览器合成数据归档与卷章节逐级展开");
    assert.deepEqual(exceptions,[]);
    const result = {checks,startup_working_set_bytes:startupWorkingSet,idle_working_set_bytes:idleWorkingSet,
      idle_wait_ms:idleWait,browser:browser.version(),archive:jobs.items[0],server_stderr:serverErrors};
    fs.writeFileSync(path.join(out,"browser-report.json"),JSON.stringify(result,null,2));
    console.log(JSON.stringify(result,null,2));
  } finally {
    if (browser) await browser.close();
    server.kill();
  }
}

main().catch((error) => { console.error(error); process.exitCode = 1; });
