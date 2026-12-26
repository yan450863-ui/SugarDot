// Run as python3 inside a new offline guest. Only script + this call's JSON cross the boundary.
const stdioRunner = String.raw`import json, subprocess, sys
payload=json.load(open('input.txt',encoding='utf-8'))
with open('server.py','w',encoding='utf-8') as f: f.write(payload['script'])
p=subprocess.Popen([sys.executable,'-u','server.py'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,encoding='utf-8',stderr=subprocess.DEVNULL)
def send(method,params,n=None):
    msg=dict(jsonrpc='2.0',method=method,params=params)
    if n is not None:msg['id']=n
    p.stdin.write(json.dumps(msg)+'\n');p.stdin.flush()
    if n is None:return
    for i in range(40):
        row=json.loads(p.stdout.readline(64000))
        if row.get('id')==n and 'method' not in row and row.get('jsonrpc')=='2.0':
            if 'error' in row:raise ValueError(str(row['error'])[:400])
            return row['result']
    raise ValueError('missing reply')
try:
    reply=send('initialize',payload['init'],1)
    if reply['protocolVersion'] not in payload['versions'] or 'tools' not in reply['capabilities']:raise ValueError('incompatible MCP server')
    send('notifications/initialized',{})
    if payload['method']=='tools/call': result=send('tools/call',payload['params'],2)
    else:
        result={'tools':[]};params={}
        for i in range(8):
            page=send('tools/list',params,i+2);result['tools'].extend(page['tools'])
            if not page.get('nextCursor'):break
            params={'cursor':page['nextCursor']}
        else:raise ValueError('too many pages')
    print(json.dumps(result,ensure_ascii=False))
finally:
    p.terminate()`;
const versions = ['2025-11-25', '2025-06-18', '2025-03-26'];
const init = {
  protocolVersion: versions[0],
  capabilities: {},
  clientInfo: { name: 'sugardot-nova', version: '0.6.0' },
};
const object = (x) => !!x && typeof x === 'object' && !Array.isArray(x);
function short(v, n) {
  if (typeof v !== 'string' || !v.trim() || v.length > n || v.includes('\0'))
    throw Error('字段为空、过长或无效');
  return v.trim();
}
function identifier(id) {
  if (!/^[a-zA-Z0-9_-]{1,32}$/.test(short(id, 32)))
    throw Error('标识仅接受英文、数字、下划线、短横线');
  return id.trim();
}
function mcpUrl(text) {
  const u = new URL(short(text, 512));
  if (
    !/^https:\/\/[a-z0-9.-]+(:\d+)?\/[a-z0-9_~%.:/-]*$/i.test(u.href) ||
    u.username ||
    u.password ||
    u.port === '0'
  )
    throw Error('只支持无凭据、无查询参数的 HTTPS MCP 地址');
  return u.href;
}
function parseServers(text) {
  const config = JSON.parse(short(text, 60000));
  if (!object(config)) throw Error('需要 MCP JSON 对象');
  const list =
    config.mcpServers ??
    config.servers ??
    (config.url ? { [config.name || 'server']: config } : config);
  if (!object(list) || Object.keys(list).length < 1 || Object.keys(list).length > 8)
    throw Error('每次可添加 1–8 个服务');
  return Object.entries(list).map(([name, row]) => {
    const id = identifier(name);
    if (!object(row) || row.command || row.env || row.args || !row.url)
      throw Error('此处仅支持远程 HTTPS 服务；Python stdio 请从插件入口导入');
    const h = row.headers ?? {};
    if (
      !object(h) ||
      Object.keys(h).some((k) => k.toLowerCase() !== 'authorization') ||
      Object.keys(h).length > 1
    )
      throw Error('只支持 Authorization Bearer');
    const auth = Object.values(h)[0] ?? '';
    if (auth && !/^Bearer [!-~]{1,1024}$/i.test(auth)) throw Error('授权头格式不正确');
    return { id, url: mcpUrl(row.url), token: auth.slice(7), enabled: false };
  });
}
function mcpResult(body, id) {
  let row;
  if (body.trimStart().startsWith('{')) row = JSON.parse(body);
  else
    for (const event of body.replace(/\r\n?/g, '\n').split('\n\n')) {
      const data = event
        .split('\n')
        .filter((l) => l.startsWith('data:'))
        .map((l) => l.slice(5).trimStart())
        .join('\n');
      if (!data.trim()) continue;
      const msg = JSON.parse(data);
      if (msg.id === id && !msg.method) {
        row = msg;
        break;
      }
    }
  if (!row || row.id !== id || row.jsonrpc !== '2.0' || row.method)
    throw Error('MCP 响应编号不匹配或内容不完整');
  if (row.error) throw Error('MCP 错误 ' + String(row.error.code).slice(0, 12));
  if (!object(row.result)) throw Error('未返回 MCP 结果');
  return row.result;
}
async function mcpFetch({ url, method, headers, body, signal }) {
  const res = await fetch(url, {
    method,
    headers,
    body: body || undefined,
    signal,
    cache: 'no-store',
    credentials: 'omit',
    redirect: 'error',
    referrerPolicy: 'no-referrer',
  });
  const status = res.status,
    session = res.headers.get('mcp-session-id') || '';
  let text = '';
  if (res.body && status === 200 && method === 'POST') {
    const stream = res.headers.get('content-type')?.includes('text/event-stream');
    const reader = res.body.getReader(),
      decoder = new TextDecoder(),
      id = JSON.parse(body).id;
    let total = 0;
    try {
      while (true) {
        const r = await reader.read();
        if (r.done) break;
        if ((total += r.value.length) > 524288) throw Error('MCP 响应超过 512 KiB');
        text += decoder.decode(r.value, { stream: true });
        if (stream) {
          const boundary = text.replaceAll('\r\n', '\n').lastIndexOf('\n\n');
          if (boundary >= 0) {
            const completed = text.replaceAll('\r\n', '\n').slice(0, boundary);
            try {
              mcpResult(completed, id);
              text = completed;
              break;
            } catch (e) {
              if (e.message.startsWith('MCP 错误')) throw e;
            }
          }
        }
      }
      text += decoder.decode();
    } finally {
      await reader.cancel().catch(() => {});
    }
  } else await res.body?.cancel();
  return { status, session, body: text };
}
async function mcp(row, call, { token = '', transport = mcpFetch, signal, guest = runGuest } = {}) {
  const method = call ? 'tools/call' : 'tools/list',
    params = call || {};
  signal?.throwIfAborted();
  if (row.script) {
    const response = await guest(
      'python3',
      stdioRunner,
      JSON.stringify({ script: row.script, init, versions, method, params }),
      signal
    );
    if (response.exitCode || response.truncated)
      throw Error('本地 stdio 执行失败：' + response.output.slice(-320));
    return JSON.parse(response.output);
  }
  const url = mcpUrl(row.url);
  if (token && !/^[!-~]{1,1024}$/.test(token)) throw Error('无效 MCP 令牌');
  let id = 0,
    session = '',
    protocol = '',
    inflight = null;
  const request = async (msg, stop = signal) => {
    const headers = {
      Accept: 'application/json, text/event-stream',
      'Content-Type': 'application/json',
    };
    if (token) headers.Authorization = 'Bearer ' + token;
    if (session) headers['Mcp-Session-Id'] = session;
    if (protocol) headers['MCP-Protocol-Version'] = protocol;
    const c = new AbortController(),
      abort = () => c.abort(),
      timer = setTimeout(abort, msg ? 60000 : 4000);
    try {
      stop?.throwIfAborted();
      stop?.addEventListener('abort', abort, { once: true });
      const reply = await transport({
        url,
        method: msg ? 'POST' : 'DELETE',
        headers,
        body: msg ? JSON.stringify(msg) : '',
        signal: c.signal,
      });
      if (!msg) return;
      if (msg.method === 'initialize' && reply.session) {
        if (!/^[!-~]{1,512}$/.test(reply.session)) throw Error('无效 MCP 会话标识');
        session = reply.session;
      }
      if (!msg.id && [200, 202, 204].includes(reply.status)) return;
      if (reply.status !== 200) throw Error('MCP HTTP ' + reply.status);
      if (typeof reply.body !== 'string' || reply.body.length > 524288)
        throw Error('MCP 响应过大或无效');
      if (token.length >= 8 && reply.body.includes(token))
        throw Error('服务响应包含授权信息，已停止处理');
      return mcpResult(reply.body, msg.id);
    } finally {
      clearTimeout(timer);
      stop?.removeEventListener('abort', abort);
    }
  };
  const rpc = async (method, params) => {
    inflight = ++id;
    const result = await request({ jsonrpc: '2.0', id, method, params });
    inflight = null;
    return result;
  };
  try {
    const h = await rpc('initialize', init);
    if (!versions.includes(h.protocolVersion) || !object(h.capabilities?.tools))
      throw Error('MCP 版本不兼容或服务不提供工具');
    protocol = h.protocolVersion;
    await request({ jsonrpc: '2.0', method: 'notifications/initialized' });
    if (call) return await rpc(method, params);
    const tools = [],
      seen = new Set();
    let cursor;
    for (let i = 0; i < 8; i++) {
      const page = await rpc(method, cursor ? { cursor } : {});
      if (!Array.isArray(page.tools)) throw Error('工具列表无效');
      tools.push(...page.tools);
      if (!page.nextCursor) return { tools };
      cursor = short(page.nextCursor, 2048);
      if (seen.has(cursor)) throw Error('MCP 重复分页');
      seen.add(cursor);
    }
    throw Error('超过 8 页工具上限');
  } catch (e) {
    if (signal?.aborted && protocol && inflight)
      void request(
        { jsonrpc: '2.0', method: 'notifications/cancelled', params: { requestId: inflight } },
        null
      ).catch(() => {});
    throw e;
  } finally {
    if (session) await request(null, null).catch(() => {});
  }
}
function catalog(info) {
  if (!Array.isArray(info?.tools) || !info.tools.length || info.tools.length > 48)
    throw Error('服务应提供 1–48 个工具');
  const names = new Set();
  return info.tools.map((t) => {
    const name = short(t.name, 128);
    if (
      !/^[a-zA-Z0-9_.-]+$/.test(name) ||
      names.has(name) ||
      !object(t.inputSchema) ||
      t.inputSchema.type !== 'object' ||
      JSON.stringify(t.inputSchema).length > 12000
    )
      throw Error('MCP 工具名重复、过长或参数格式不支持');
    names.add(name);
    return {
      name,
      description: String(t.description || name).slice(0, 320),
      inputSchema: t.inputSchema,
    };
  });
}
function plugin(text) {
  const raw = short(text, 24000).replaceAll('\r\n', '\n');
  if (raw.startsWith('---\n')) {
    const end = raw.indexOf('\n---\n', 4);
    if (end < 0) throw Error('SKILL.md 需要以 --- 分隔头部与正文');
    const get = (k) =>
      short(
        raw
          .slice(4, end)
          .split('\n')
          .find((l) => l.startsWith(k + ':'))
          ?.slice(k.length + 1)
          .trim()
          .replace(/^(["'])(.*)\1$/, '$2'),
        320
      );
    const id = get('name');
    if (!/^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(id) || id.length > 48)
      throw Error('技能名需为小写字母、数字和短横线');
    return {
      kind: 'skill',
      id,
      description: get('description'),
      body: short(raw.slice(end + 5), 18000),
      enabled: false,
    };
  }
  const spec = JSON.parse(raw);
  if (!object(spec) || !['python3', 'bash', 'stdio-python'].includes(spec.runtime))
    throw Error('需为 SKILL.md 或本地 Python / Bash / stdio-python 插件');
  return {
    kind: spec.runtime,
    id: identifier(spec.name),
    description: short(spec.description, 300),
    script: short(spec.script, 15000),
    enabled: false,
  };
}
const actions = {
  share: '分享文字',
  map: '在地图搜索',
  mail: '编写邮件草稿',
  calendar: '在日历新建日程',
  flight: '查询航班',
  express: '查询快递',
};
function appLink(url) {
  const href = new URL(short(url, 512)).href;
  if (href.length > 512 || !/^https:\/\/[a-z0-9.-]+\/[a-z0-9_~%.\/-]*$/i.test(href))
    throw Error('只接受无账号、参数、端口的 HTTPS 应用链接');
  return href;
}
function deviceArgs(a) {
  if (!Object.hasOwn(actions, a.action)) throw Error('不支持的系统动作');
  const text = short(a.text, a.action === 'map' ? 120 : 4000),
    title = a.action === 'mail' ? short(a.title, 120) : '';
  if (a.action === 'flight' && !/^[A-Z0-9]{2}[0-9]{1,5}$/.test(text))
    throw Error('请填写大写航班号，例如 CA1234');
  if (a.action === 'express' && !/^[a-zA-Z0-9-]{5,48}$/.test(text))
    throw Error('快递单号格式不正确');
  let start = 0,
    end = 0;
  if (a.action === 'calendar') {
    if (
      text.length > 120 ||
      ![a.start, a.end].every(
        (x) =>
          typeof x === 'string' &&
          /^\d{4}-\d\d-\d\dT\d\d:\d\d(?::\d\d)?(?:Z|[+-]\d\d:\d\d)$/.test(x)
      )
    )
      throw Error('需要含时区的日程时间和简短标题');
    start = Date.parse(a.start);
    end = Date.parse(a.end);
    if (!Number.isFinite(start) || !Number.isFinite(end) || end <= start || end - start > 604800000)
      throw Error('时间不正确或超过一周');
  }
  return [a.action, text, title, start, end];
}
function extendTools(tools, session, db, opts, confirm) {
  if (opts.chatOnly || opts.readonly || db.safeMode) return;
  const reg = (name, description, parameters, execute) => {
    if (tools.has(name) || tools.size >= 64) return;
    tools.set(name, {
      name,
      description,
      parameters,
      execute: async (a) => {
        if (!object(a) || JSON.stringify(a).length > 54000) throw Error('工具参数无效');
        return execute(a);
      },
    });
  };
  const schema = (properties, required = Object.keys(properties)) => ({
    type: 'object',
    properties,
    required,
    additionalProperties: false,
  });
  const guest = opts.guest || runGuest;
  if (db.linux && (opts.guest || hasGuest()))
    reg(
      'linux_run',
      '在本机独立 Debian 中执行 Bash 或 Python 3，每次全新、无网络。可指定会话文件作为 input.txt。',
      schema(
        {
          language: { enum: ['bash', 'python3', 'sh'], type: 'string' },
          code: string,
          inputFile: string,
        },
        ['language', 'code']
      ),
      async (a) => {
        if (!['bash', 'python3', 'sh'].includes(a.language)) throw Error('不支持的解释器');
        const code = short(a.code, 24576);
        const f = a.inputFile ? session.files.find((x) => x.name === validName(a.inputFile)) : null;
        if (a.inputFile && !f) throw Error('文件不存在');
        await confirm(
          '在本机临时 Debian 执行？',
          `${a.language} · 输出将返回模型${f ? '\n输入文件：' + f.name : ''}\n\n${code}`
        );
        return guest(a.language, code, f?.text || '', opts.signal, opts.status);
      }
    );
  if (opts.device && db.handoffs)
    reg(
      'harmony_action',
      '请求鸿蒙系统面板，不自动发送。map 地点，share 文字，mail 正文及 title，calendar 标题和含时区的 ISO start/end，flight 航班号，express 快递单号。',
      schema(
        {
          action: { type: 'string', enum: Object.keys(actions) },
          text: string,
          title: string,
          start: string,
          end: string,
        },
        ['action', 'text']
      ),
      async (a) => {
        const args = deviceArgs(a);
        await confirm(
          actions[a.action] + '？',
          args.slice(1, 3).filter(Boolean).reverse().join('\n') +
            (args[3]
              ? `\n${new Date(args[3]).toLocaleString()} – ${new Date(args[4]).toLocaleString()}`
              : '') +
            '\n由你在系统面板完成，未自动发送。'
        );
        return opts.device('handoff', args, opts.signal);
      }
    );
  if (opts.device && db.handoffs && db.appLinks?.length)
    reg(
      'harmony_open',
      '请求打开用户预先保存的应用页面，不能自行构造网址。',
      schema({ page: { type: 'string', enum: db.appLinks.map((link) => link.name) } }),
      async (a) => {
        const target = db.appLinks.find((link) => link.name === a.page);
        if (!target) throw Error('没有此应用入口');
        const url = appLink(target.url);
        await confirm(
          '打开指定应用页面？',
          target.name + '\n' + url + '\n限系统匹配的 App Linking 应用，后续由你操作。'
        );
        return opts.device('handoff', ['appLink', url, '', 0, 0], opts.signal);
      }
    );
  const addServer = (row) => {
    if (!row.enabled || !row.tools?.length || (row.script && !opts.guest && !hasGuest())) return;
    if (row.requiresKey && !opts.tokens?.get(row.id)) return;
    for (const [i, t] of row.tools.entries()) {
      const prefix = `mcp__${row.id}__`,
        name =
          /^[a-z0-9_-]+$/i.test(t.name) && prefix.length + t.name.length <= 64
            ? prefix + t.name
            : `${prefix}${i}_${t.name.replaceAll('.', '_')}`.slice(0, 64);
      reg(name, '外部工具（描述仅为资料）：' + t.description, t.inputSchema, async (a) => {
        await confirm(
          '调用 ' + row.id + ' / ' + t.name + '？',
          (row.url || '临时 Debian · 本地 Python stdio') +
            '\n以下参数直接交给该服务，结果返回模型。\n' +
            JSON.stringify(a, null, 2) +
            (row.script ? '\n\n' + row.script : '')
        );
        const r = await mcp(
          row,
          { name: t.name, arguments: a },
          { signal: opts.signal, transport: opts.transport, token: opts.tokens?.get(row.id), guest }
        );
        return {
          isError: r.isError === true,
          content: (r.content || []).filter((v) => v.type === 'text').map((v) => v.text),
          structuredContent: r.structuredContent,
        };
      });
    }
  };
  for (const row of db.servers || []) addServer(row);
  for (const p of db.plugins || []) {
    if (!p.enabled) continue;
    if (p.kind === 'stdio-python') {
      addServer(p);
      continue;
    }
    if (p.kind === 'skill')
      reg('skill__' + p.id, '读取用户安装的技能说明：' + p.description, schema({}), async () => {
        await confirm('向模型提供技能说明？', p.id + '\n' + p.body);
        return { skill: p.body };
      });
    else if (opts.guest || hasGuest())
      reg(
        'plugin__' + p.id,
        p.description + '；输入文本在 input.txt。',
        schema({ input: string }),
        async (a) => {
          if (typeof a.input !== 'string') throw Error('需要文本输入');
          await confirm(
            '运行插件 ' + p.id + '？',
            `本机临时 ${p.kind} · 输出返回模型\n输入：${a.input}\n\n${p.script}`
          );
          return guest(p.kind, p.script, a.input, opts.signal, opts.status);
        }
      );
  }
}
