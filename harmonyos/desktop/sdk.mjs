// Transport for §5 of SugarDot's ENGINE-CONTRACT. The CLI is installed by the user, not redistributed.
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { existsSync, mkdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { randomBytes } from 'node:crypto';
import { createVault } from '../../js/packages/bundle-android/privacy-core.mjs';
export function findSdk() {
  const custom = process.env.SUGARDOT_DSH_ENTRY;
  if (custom && existsSync(custom) && /\.[cm]?js$/i.test(custom))
    return [process.execPath, [resolve(custom)]];
  for (const dir of [
    process.env.SUGARDOT_DSH_DIR,
    join(process.env.LOCALAPPDATA || '.', 'Programs', 'DeepSeek Harness'),
    join(process.env.ProgramFiles || '.', 'DeepSeek Harness'),
  ].filter(Boolean)) {
    const exe = join(dir, 'DeepSeek Harness.exe');
    if (existsSync(exe) && existsSync(join(dir, 'resources', 'app.asar')))
      return [
        exe,
        [
          '--expose-internals',
          join(
            dir,
            'resources',
            'app.asar',
            'dsh',
            'node_modules',
            '@deepseek-ai',
            'dsh-desktop-host',
            'lib',
            'cli.js'
          ),
        ],
      ];
  }
}
export async function approval(method, p, ask) {
  if (method === 'approval/request') {
    const ok = await ask({
      type: 'approve',
      title: String(p.toolName || '工具'),
      detail: String(p.reason || '未提供操作详情；不确定时请拒绝。').slice(0, 8000),
    });
    return { outcome: ok === true ? 'allowed-once' : 'rejected' };
  }
  if (method === 'user-question/ask') {
    if (!Array.isArray(p.questions) || p.questions.length > 12) throw Error('无效问题');
    const values = await ask({
      type: 'questions',
      questions: p.questions.map((q) => ({
        question: String(q.question ?? q.prompt ?? q.title ?? ''),
        options: (q.options || []).map((o) => o.label ?? o.value ?? String(o)),
      })),
    });
    return {
      answers: p.questions.map((q, i) => ({
        id: q.id,
        selected: [],
        custom: typeof values?.[i] === 'string' ? values[i].slice(0, 4000) : '',
      })),
    };
  }
  throw Error('不支持的 SDK 请求');
}
export async function runSdk(
  input,
  { signal, emit, ask, root = fileURLToPath(new URL('../local-data/', import.meta.url)), upstream }
) {
  const sdk = findSdk();
  if (!sdk) throw Error('找不到 DeepSeek Harness，请检查电脑安装路径。');
  const { sessionId, model, resume, key } = input;
  if (!/^[a-f0-9-]{36}$/i.test(sessionId)) throw Error('会话编号不正确');
  const home = join(root, sessionId),
    cwd = join(home, 'project');
  mkdirSync(cwd, { recursive: true });
  const env = {};
  for (const name of [
    'SystemRoot',
    'Path',
    'ComSpec',
    'PATHEXT',
    'WINDIR',
    'PROCESSOR_ARCHITECTURE',
    'NUMBER_OF_PROCESSORS',
    'LANG',
    'ProgramFiles',
  ])
    if (process.env[name]) env[name] = process.env[name];
  Object.assign(env, {
    HOME: home,
    USERPROFILE: home,
    APPDATA: home,
    LOCALAPPDATA: home,
    TEMP: home,
    TMP: home,
    DSH_HOME: join(home, 'dsh'),
    DEEPSEEK_API_KEY: key,
  });
  if (sdk[0] !== process.execPath) env.ELECTRON_RUN_AS_NODE = '1';
  // Only the local test harness may inject a loopback mock. No network parameter selects this URL.
  if (upstream) {
    if (!/^http:\/\/127\.0\.0\.1:\d+$/.test(upstream)) throw Error('测试地址无效');
    env.DEEPSEEK_BASE_URL = upstream;
  }
  signal.throwIfAborted();
  const child = spawn(sdk[0], [...sdk[1], '--profile', 'sdk'], {
    cwd,
    env,
    windowsHide: true,
    stdio: ['pipe', 'pipe', 'ignore'],
  });
  const pending = new Map();
  let serial = 0,
    err = '',
    received = false,
    open = true,
    done = false;
  const send = (obj) => {
    if (open && child.stdin.writable)
      child.stdin.write(JSON.stringify({ jsonrpc: '2.0', ...obj }) + '\n');
  };
  function fail(reason) {
    open = false;
    for (const { reject } of pending.values()) reject(reason);
    pending.clear();
  }
  const abort = () => {
    fail(Error('任务已停止'));
    child.kill();
  };
  signal.addEventListener('abort', abort, { once: true });
  child.on('error', () => fail(Error('无法启动 DSH')));
  child.stdin.on('error', () => fail(Error('引擎连接已关闭')));
  const closed = new Promise((resolve) =>
    child.once('close', () => {
      fail(Error('引擎已退出；请检查版本或会话是否仍存在'));
      resolve();
    })
  );
  function rpc(method, params) {
    return new Promise((resolve, reject) => {
      if (!open) return reject(Error('DSH 已关闭'));
      const id = ++serial;
      pending.set(id, { resolve, reject });
      send({ id, method, params });
    });
  }
  const lines = createInterface({ input: child.stdout, crlfDelay: Infinity });
  lines.on('line', (line) => {
    let m;
    try {
      m = JSON.parse(line);
    } catch {
      return;
    }
    if (!m.method) {
      const slot = pending.get(m.id);
      pending.delete(m.id);
      if (!slot) return;
      if (m.error)
        slot.reject(Error('DSH 请求失败：' + String(m.error.code ?? '请检查模型名称或新建会话')));
      else slot.resolve(m.result);
      return;
    }
    const p = m.params || {};
    if (m.id !== undefined) {
      if (p.sessionId !== sessionId)
        return send({ id: m.id, error: { code: -32602, message: 'Session mismatch' } });
      approval(m.method, p, ask).then(
        (result) => send({ id: m.id, result }),
        () => send({ id: m.id, error: { code: -32601, message: 'Request declined' } })
      );
      return;
    }
    if (p.sessionId !== sessionId || !open || m.method !== 'session.event') return;
    const e = p.event || {},
      d = e.data || {};
    if (e.type === 'tool/call')
      emit({
        type: 'status',
        text: `执行工具 · ${String(d.name ?? d.toolName ?? d.call?.name ?? 'DSH').slice(0, 100)}`,
      });
    if (e.type === 'assistant/message') {
      const blocks = d.message?.content;
      const text = Array.isArray(blocks)
        ? blocks
            .filter((b) => b.type === 'text')
            .map((b) => b.text)
            .join('\n')
        : '';
      if (text) {
        emit({ type: 'text', text: (received ? '\n\n' : '') + text });
        received = true;
      }
    }
    if (e.type === 'turn/end') {
      done = true;
      if (d.reason?.kind === 'error')
        err =
          '模型或工具执行失败：' + String(d.reason?.error?.code || '请检查密钥与模型权限').slice(0, 100);
    }
  });
  try {
    const result = await rpc('initialize', {
      cwd,
      provider: 'deepseek-official',
      model,
      approvalRequests: true,
      capabilities: { userQuestions: true },
    });
    if (result?.serverInfo?.name !== 'deepseek-harness-sdk-runtime') throw Error('DSH SDK 版本不匹配');
    if (resume) await rpc('session/resume', { sessionId });
    const text =
      input.privacy === false ? input.text : createVault(randomBytes(32)).maskText(input.text);
    await rpc('session/prompt', { sessionId, contentBlocks: [{ type: 'text', text }] });
    emit({ type: 'accepted' });
    await rpc('session/wait', { sessionId });
    if (err) throw Error(err);
    if (!done || !received) throw Error('当前任务没有返回可显示的内容。');
  } finally {
    signal.removeEventListener('abort', abort);
    child.stdin.end();
    const timeout = setTimeout(() => child.kill(), 2200);
    await closed;
    clearTimeout(timeout);
    lines.close();
  }
}
