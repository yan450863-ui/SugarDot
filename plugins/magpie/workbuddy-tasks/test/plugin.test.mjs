import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import { createClient } from '../client.mjs';

const fake = 'fixture-token';
const receipt = { task_id: '12345', status: 'working', token: 'acp-secret', link: 'https://sensitive.example' };

test('uses the official API with scoped bearer, no redirects and returns only id and status', async () => {
  const calls = [];
  const client = createClient({ accessToken: fake, fetchImpl: async (url, options) => {
    calls.push({url, options}); return Response.json(receipt);
  }});
  assert.deepEqual(await client.create({ prompt: ' 指令 ', name: '测试' }), { taskId: '12345', status: 'working' });
  assert.deepEqual(await client.status('12345'), { taskId: '12345', status: 'working' });
  assert.equal(calls[0].url, 'https://www.workbuddy.cn/openapi/v2/tasks');
  assert.equal(calls[0].options.method, 'POST');
  assert.equal(calls[0].options.redirect, 'error');
  assert.deepEqual(JSON.parse(calls[0].options.body), { prompt: '指令', name: '测试' });
  assert.equal(calls[1].url, 'https://www.workbuddy.cn/openapi/v2/tasks/12345');
  assert.equal(calls[1].options.method, 'GET');
  assert.equal(calls[1].options.headers.Authorization, 'Bearer ' + fake);
});
test('rejects bad IDs and missing authorization before sending', async () => {
  const client = createClient({ fetchImpl: async () => { assert.fail('must not send'); }});
  assert.throws(() => client.status('../a'), {code: 'invalid_task'});
  assert.throws(() => client.create({prompt: ''}), {code: 'invalid_input'});
  await assert.rejects(client.status('x'), {code: 'authorization'});
});
test('ambiguous create returned once, with no upstream private details', async () => {
  let calls = 0;
  const client = createClient({ accessToken: fake, fetchImpl: async () => {
    calls++; return Response.json({ error: fake }, { status: 503 });
  }});
  await assert.rejects(client.create({prompt: '测试'}), e => e.code === 'creation_unknown' && !e.message.includes(fake));
  assert.equal(calls, 1);
});
test('wrong receipt ID and access refusal are not exposed', async () => {
  let response = Response.json(receipt);
  const client = createClient({ accessToken: fake, fetchImpl: async () => response });
  await assert.rejects(client.status('different'), { code: 'query_failed' });
  response = Response.json({ details: fake }, {status:403});
  await assert.rejects(client.status('12345'), e => e.code === 'authorization' && !e.message.includes(fake));
});
test('abort before dispatch, and network ambiguity after dispatch', async () => {
  let calls = 0;
  const client = createClient({ accessToken: fake, fetchImpl: async () => { calls++; throw new Error(fake); } });
  const stop = new AbortController();
  stop.abort();
  await assert.rejects(client.create({prompt: '测试'}, stop.signal), { code: 'cancelled' });
  await assert.rejects(client.create({prompt: '测试'}), e => e.code === 'creation_unknown' && !e.message.includes(fake));
  assert.equal(calls, 1);
});

for (const enabled of [false, true]) test('pinned Magpie host loads tool and invokes it, create enabled: ' + enabled, { timeout: 12_000 }, async t => {
  const dir = await mkdtemp(join(tmpdir(), 'wb-magpie-'));
  const host = new URL('../../../../third_party/magpie/internal/plugin/host.js', import.meta.url);
  const target = fileURLToPath(new URL('../', import.meta.url));
  const spec = '@sugardot/tools-workbuddy-tasks';
  // Exercise the vendored host's real plugin loading and tool wire with a purpose-built
  // Node shim for its unused Bun helpers; HTTP is synthetic and cannot leave the child.
  const code = 'globalThis.Bun={gc(){},inspect:String};' +
    'await import(' + JSON.stringify(host.href) + ');' +
    'globalThis.fetch=async (url,opts)=>{' +
    'if(!String(url).startsWith("https://www.workbuddy.cn/openapi/v2/tasks") || opts.headers.Authorization!=="Bearer fixture-token") throw Error("unexpected request");' +
    'return Response.json(' + JSON.stringify(receipt) + ');};';
  const child = spawn(process.execPath, ['--input-type=module', '--eval', code], {
    cwd: dir, env: { ...process.env, SUGARDOT_WORKBUDDY_ACCESS_TOKEN: fake, SUGARDOT_WORKBUDDY_ENABLE_CREATE: enabled ? '1' : '0' },
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  let err = '';
  child.stderr.on('data', bytes => { err = (err + bytes).slice(-4096); });
  const pending = new Map();
  createInterface({ input: child.stdout }).on('line', line => {
    const msg = JSON.parse(line);
    if (!pending.has(msg.id)) return;
    const done = pending.get(msg.id); pending.delete(msg.id); done.resolve(msg);
  });
  let next = 0;
  function call(method, params) {
    const id = ++next;
    return new Promise((resolve, reject) => { pending.set(id, {resolve, reject}); child.stdin.write(JSON.stringify({id, method, params}) + '\n'); });
  }
  const ended = new Promise(resolve => child.once('close', code => {
    for (const {reject} of pending.values()) reject(new Error('host exited ' + code + ': ' + err));
    pending.clear(); resolve();
  }));
  t.after(async () => { child.kill(); await ended; await rm(dir, {recursive:true, force:true}); });
  const init = await call('init', {directory:dir, authPath:join(dir,'auth.json'), plugins:[{spec,target}]});
  assert.ok(!init.error, JSON.stringify(init));
  assert.deepEqual(init.result.plugins[0].tools.map(tool => tool.name).sort(), enabled ? ['create_task','task_status'] : ['task_status']);
  const result = await call('tool', {spec, name:'task_status', args:{taskId:'12345'}, ms:3000});
  assert.deepEqual(JSON.parse(result.result.text), {taskId:'12345', status:'working'});
  const create = await call('tool', {spec, name:'create_task', args:{prompt:'smoke'}, ms:3000});
  if (enabled) assert.deepEqual(JSON.parse(create.result.text), {taskId:'12345', status:'working'});
  else assert.ok(create.error);
});

