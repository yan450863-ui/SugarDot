import { createServer } from 'node:http';
import { randomInt, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runSdk, findSdk } from './sdk.mjs';
export function checkInput(p) {
  const str = (x, max) => typeof x === 'string' && x.trim().length > 0 && x.length <= max;
  if (
    !p ||
    Object.keys(p).some(
      (k) => !['sessionId', 'model', 'key', 'text', 'resume', 'privacy'].includes(k)
    ) ||
    !str(p.sessionId, 36) ||
    !/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/i.test(p.sessionId) ||
    !str(p.model, 128) ||
    !/^[\w.\-:/]+$/.test(p.model) ||
    !str(p.key, 512) ||
    /[^\x21-\x7e]/.test(p.key) ||
    !str(p.text, 150000) ||
    typeof p.resume !== 'boolean' ||
    (p.privacy !== undefined && typeof p.privacy !== 'boolean')
  )
    throw Error('请求参数错误');
}
export function makeServer({ token, runner = runSdk }) {
  if (!token) throw Error('缺少配对码');
  let busy = false;
  const pending = new Map();
  let misses = [];
  const server = createServer(async (req, res) => {
    const host = '127.0.0.1:' + server.address().port;
    const end = (status, msg = '') => {
      res.writeHead(status, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end(msg);
    };
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('X-Frame-Options', 'DENY');
    res.setHeader('Referrer-Policy', 'no-referrer');
    if (req.headers.host !== host) return end(403);
    if (req.method === 'GET' && req.url === '/') {
      try {
        const page = readFileSync(
          new URL('../entry/src/main/resources/rawfile/index.html', import.meta.url)
        );
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
        res.end(page);
      } catch {
        end(500, '请先运行 node build.mjs');
      }
      return;
    }
    if (req.method !== 'POST' || !['/turn', '/answer', '/pair'].includes(req.url)) return end(404);
    if (req.headers.origin !== 'http://' + host || req.headers['content-type'] !== 'application/json')
      return end(403);
    misses = misses.filter((at) => Date.now() - at < 60000);
    if (misses.length >= 8) return end(429);
    if (req.headers['x-sugar-pair'] !== token) {
      misses.push(Date.now());
      return end(403);
    }
    if (req.url === '/pair') return end(200, 'OK');
    let p;
    try {
      let raw = '';
      req.setEncoding('utf8');
      for await (const c of req) {
        raw += c;
        if (raw.length > 190000) return end(413);
      }
      p = JSON.parse(raw);
    } catch {
      return end(400);
    }
    if (req.url === '/answer') {
      const ack = pending.get(p?.id);
      if (!ack) return end(409);
      ack(p.value);
      return end(200, 'OK');
    }
    try {
      checkInput(p);
    } catch {
      return end(400);
    }
    if (busy) return end(409);
    busy = true;
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), 12 * 60 * 1000);
    res.on('close', () => ctrl.abort());
    res.writeHead(200, { 'Content-Type': 'application/x-ndjson; charset=utf-8' });
    const emit = (e) => {
      if (!res.destroyed && !res.writableEnded) res.write(JSON.stringify(e) + '\n');
    };
    const ask = (q) =>
      new Promise((resolve) => {
        if (ctrl.signal.aborted) return resolve(null);
        const id = randomUUID();
        const cancel = () => ack(null);
        const ack = (value) => {
          clearTimeout(limit);
          pending.delete(id);
          ctrl.signal.removeEventListener('abort', cancel);
          resolve(value);
        };
        const limit = setTimeout(cancel, 120000);
        pending.set(id, ack);
        ctrl.signal.addEventListener('abort', cancel, { once: true });
        emit({ ...q, id });
      });
    emit({ type: 'start' });
    try {
      await runner(p, { signal: ctrl.signal, emit, ask });
      emit({ type: 'done' });
    } catch (e) {
      emit({
        type: 'error',
        text: ctrl.signal.aborted
          ? '任务已中止'
          : String(e.message).replaceAll(p.key, '***').slice(0, 320),
      });
    } finally {
      clearTimeout(timer);
      ctrl.abort();
      busy = false;
      res.end();
    }
  });
  return server;
}
if (process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1])) {
  if (!findSdk()) throw Error('请安装 DeepSeek Harness 或指定 SUGARDOT_DSH_DIR。');
  const token = String(randomInt(1e9, 1e10));
  const server = makeServer({ token });
  server.on('error', () => {
    console.error('端口 39617 正在使用。请关闭旧窗口再试。');
    process.exitCode = 1;
  });
  server.listen(39617, '127.0.0.1', () =>
    console.log(
      '\nSugarDot · 电脑引擎\n手机浏览器打开 http://127.0.0.1:39617/\n本次配对码：' +
        token +
        '\n仅供已连接的本人设备。关闭窗口停止服务。\n'
    )
  );
}
