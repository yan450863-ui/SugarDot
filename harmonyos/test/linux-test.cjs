const { chromium } = require('playwright'),
  assert = require('node:assert/strict'),
  path = require('node:path'),
  { readFileSync } = require('node:fs'),
  { pathToFileURL } = require('node:url');
(async () => {
  let b = await chromium.launch({
    executablePath:
      process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe',
    headless: true,
  });
  try {
    let p = await b.newPage({
      viewport: { width: 390, height: 844 },
      isMobile: true,
      hasTouch: true,
    });
    let faults = [];
    p.on('console', (m) => {
      if (m.type() === 'error') faults.push(m.text().slice(0, 220));
    });
    p.on('pageerror', (e) => faults.push(e.message));
    await p.route('https://**', (r) => {
      faults.push('unexpected network');
      r.abort();
    });
    await p.goto(pathToFileURL(path.resolve(process.argv[2])).href);
    const project = await p.evaluate(async () => {
      const files = [{name:'src/demo.py',text:'from calc import add\nprint(add(32,10),"项目验证")'},
        {name:'src/calc.py',text:'def add(a,b): return a+b'}];
      const {code,input}=Sugar.projectRunner(files,'src/demo.py',files.map(f=>f.name));
      return Sugar.runGuest('python3',code,input);
    });
    assert.equal(project.exitCode,0,project.output);
    assert.match(project.output,/42 项目验证/);
    console.log('PASS multi-file offline Python project',project.output);
    let x = await p.evaluate(() =>
      Sugar.runGuest(
        'bash',
        `set -e\nuname -r\ncat /etc/os-release\npython3 -c 'import sqlite3,platform,sys,math; print(sys.version,math.factorial(10),open("input.txt").read(),"中文测试")'\ntouch private-state`,
        '手机本地',
        null,
        console.log
      )
    );
    console.log(x);
    assert.equal(x.exitCode, 0);
    assert.match(x.output, /Debian[\s\S]*3\.11[\s\S]*3628800 手机本地 中文测试/);
    assert.doesNotMatch(x.output, /warning/);
    let y = await p.evaluate(() =>
      Sugar.runGuest(
        'python3',
        `import os, csv, io, json, statistics\nassert not os.path.exists('private-state')\nprint(statistics.mean([1,2,3]),'中文')\nraise SystemExit(7)`
      )
    );
    console.log(y);
    assert.equal(y.exitCode, 7);
    assert.match(y.output, /2 中文/);
    let stdio = readFileSync('examples/wordcount.json', 'utf8');
    let m = await p.evaluate(async (s) => {
      let r = Sugar.plugin(s);
      return Sugar.catalog(await Sugar.mcp(r));
    }, stdio);
    console.log(m);
    assert.equal(m[0].name, 'count');
    let z = await p.evaluate(
      (s) => Sugar.mcp(Sugar.plugin(s), { name: 'count', arguments: { text: '华为nova13' } }),
      stdio
    );
    assert.equal(z.content[0].text, '8');
    console.log('stdio tools/call:', z);
    const aborted = await p.evaluate(async () => {
      const c = new AbortController();
      setTimeout(() => c.abort(), 1000);
      try {
        await Sugar.runGuest('bash', 'sleep 20', '', c.signal);
        return false;
      } catch (e) {
        return e.name === 'AbortError';
      }
    });
    assert(aborted);
    assert.deepEqual(faults, []);
    console.log(
      'PASS: actual offline Debian, Python, Bash, multi-byte input, disposable state, local MCP stdio and cancellation.'
    );
  } finally {
    await b.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
