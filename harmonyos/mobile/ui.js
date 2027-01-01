(() => {
  'use strict';
  const buildVersion = 'BUILD_VERSION';
  const buildCode = BUILD_CODE;
  const buildChannel = 'BUILD_CHANNEL';
  const $ = (id) => document.getElementById(id),
    A = globalThis.Sugar;
  const hosted = location.origin === 'http://127.0.0.1:39617',
    native = typeof globalThis.NovaHost !== 'undefined';
  const svgNS = 'http://www.w3.org/2000/svg';
  const platformLabel = native && typeof NovaHost.platformLabel === 'function' ? NovaHost.platformLabel() : '';
  const paths = {
    check: 'M5 12l4 4L19 6',
    gear: 'M11 3h2l1 2 2 1 3-.4 1 2-1 2 1 2 2 1-1 3-2 .4-2 2-.3 2-3 1-1-2H10l-2 1-2-2 .5-2-1-2L3 13v-3l2-1 1-2-.5-2L8 4l2 1zM15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0',
    web: 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0M3 12h18M12 3c5 5 5 13 0 18-5-5-5-13 0-18Z',
    branch: 'M6 3v13M6 21a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5M18 8a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5M18 8c0 7-12 3-12 8',
    steps: 'M3 6l2 2 3-4M12 6h9M3 13l2 2 3-4M12 13h9M4 20h3m5 0h9',
    menu: 'M3 6h18M3 12h13M3 18h8',
    back: 'M15 5l-7 7 7 7',
    grid: 'M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z',
    window: 'M4 17H3V4h18v5M9 12h12v9H9z',
    scan: 'M3 8V4h4m10 0h4v4M3 16v4h4m10 0h4v-4M7 9h10M7 13h7',
    search: 'M17 17l4 4M18 10a8 8 0 1 1-16 0 8 8 0 0 1 16 0',
    trash: 'M4 6h16M9 6V3h6v3M6 6l1 15h10l1-15M10 10v7m4-7v7',
    clock: 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0M12 7v5l3 2',
    note: 'M5 3h14v13l-5 5H5zM14 21v-5h5M9 8h6m-6 4h4',
    shield: 'M12 2l8 4v6c0 5-5 8-8 10-3-2-8-5-8-10V6zM8 12l3 3 5-6',
    copy: 'M8 8h12v13H8zM4 16V3h12',
    edit: 'M20 13v5a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3V7a3 3 0 0 1 3-3h5 M9 15l1-4 9-9 3 3-9 9z',
    down: 'M6 9l6 6 6-6',
    next: 'M9 6l6 6-6 6',
    send: 'M12 20V4M5 11l7-7 7 7',
    plus: 'M5 12h14M12 5v14',
    paper:
      'M6 2.5h8l5 5V20a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 5 20V4a1.5 1.5 0 0 1 1-1.5M14 3v5h5M9 12h6M9 16h5',
    flow: 'M9 3h6v5H9zM3 16h6v5H3zM15 16h6v5h-6zM12 8v4M6 16v-4h12v4',
    star: 'M10 4c.8 5 2.4 7 7 8-4.6 1-6.2 3-7 8-.8-5-2.4-7-7-8 4.6-1 6.2-3 7-8zM19 2v6M16 5h6',
    bolt: 'M14 2 4 14h7l-1 8 10-12h-7z',
    close: 'M6 6l12 12M18 6 6 18',
    stop: 'M6 6h12v12H6z',
  };
  function icon(holder, name) {
    const svg = document.createElementNS(svgNS, 'svg'),
      p = document.createElementNS(svgNS, 'path');
    svg.setAttribute('viewBox', '0 0 24 24');
    const size = ['next', 'down', 'bolt'].includes(name) ? 17 : 22;
    svg.setAttribute('width', size);
    svg.setAttribute('height', size);
    for (const [k, v] of Object.entries({
      d: paths[name],
      fill: name === 'stop' ? 'currentColor' : 'none',
      stroke: 'currentColor',
      'stroke-width': name === 'send' ? 2.4 : 1.8,
      'stroke-linecap': 'round',
      'stroke-linejoin': 'round',
    }))
      p.setAttribute(k, v);
    svg.append(p);
    holder.replaceChildren(svg);
  }
  document.querySelectorAll('[data-i]').forEach((e) => icon(e, e.dataset.i));
  function node(tag, text, cls, into) {
    const e = document.createElement(tag);
    if (text != null) e.textContent = text;
    if (cls) e.className = cls;
    if (into) into.append(e);
    return e;
  }
  const panel = $('panel'),
    sheet = $('sheet');
  function note(text, into = panel) {
    return node('p', text, 'note', into);
  }
  function btn(text, click, cls = 'item', into = panel) {
    const b = node('button', text, cls, into);
    b.type = 'button';
    b.onclick = click;
    return b;
  }
  function field(label, value = '', type = 'text', parent = panel) {
    const id = 'f-' + A.uid();
    const l = node('label', label, '', parent);
    l.htmlFor = id;
    const e = node(
      type === 'textarea' ? 'textarea' : 'input',
      null,
      type === 'textarea' ? 'editbox' : '',
      parent
    );
    e.id = id;
    if (type !== 'textarea') e.type = type;
    e.autocomplete = 'off';
    e.spellcheck = false;
    e.value = value;
    return e;
  }
  function tick(label, value) {
    const l = node('label', label, '', panel),
      e = node('input');
    e.type = 'checkbox';
    e.checked = value;
    l.prepend(e);
    return e;
  }
  function show(title) {
    if (busy || foreground) return false;
    clearPanelTask();
    $('manageModels').hidden = $('applyModel').hidden = true;
    $('manageModels').onclick = $('applyModel').onclick = null;
    panel.replaceChildren();
    sheet.removeAttribute('data-view');
    sheet.removeAttribute('data-side');
    $('panelBack').hidden = true;
    $('panelBack').onclick = null;
    $('title').textContent = title;
    if (!sheet.open) sheet.showModal();
    sheet.scrollTop = 0;
    panel.scrollTop = 0;
    return true;
  }
  let noticeTimer;
  function toast(t) {
    if (sheet.open && ['已复制','已导出'].includes(t)) {
      const old = $('copyNotice');
      old?.remove();
      const notice = node('div', t, 'copyNotice', sheet);
      notice.id = 'copyNotice';
      notice.setAttribute('role', 'status');
      setTimeout(() => notice.remove(), 1400);
      return;
    }
    if (sheet.open) {
      let el = $('warning') || node('p', null, 'danger', panel);
      el.id = 'warning';
      el.textContent = t;
      el.scrollIntoView({ block: 'nearest' });
      return;
    }
    clearTimeout(noticeTimer);
    $('toast').textContent = t;
    $('toast').hidden = false;
    noticeTimer = setTimeout(() => ($('toast').hidden = true), 4000);
  }
  $('close').onclick = () => sheet.close();
  sheet.addEventListener('click', event => {
    if (event.target !== sheet) return;
    const r = sheet.getBoundingClientRect();
    if (event.clientX < r.left || event.clientX >= r.right || event.clientY < r.top || event.clientY >= r.bottom) sheet.close();
  });
  let timer, activeAsk;
  function ask(title, details, questions, yes = '允许一次', no = '拒绝') {
    if (activeAsk) return Promise.resolve(false);
    return new Promise((resolve) => {
      const d = $('check');
      $('question').textContent = title;
      $('details').textContent = details;
      $('fields').replaceChildren();
      const fields = questions?.map((q) =>
        field(
          q.question + (q.options?.length ? '（' + q.options.join('、') + '）' : ''),
          '',
          'text',
          $('fields')
        )
      );
      const finish = (val) => {
        clearTimeout(timer);
        activeAsk = null;
        d.close();
        resolve(val);
        setTimeout(offerShare, 0);
      };
      activeAsk = () => finish(false);
      $('accept').textContent = yes;
      $('deny').textContent = no;
      $('deny').onclick = activeAsk;
      $('accept').onclick = () => finish(fields ? fields.map((f) => f.value) : true);
      d.oncancel = (e) => {
        e.preventDefault();
        activeAsk?.();
      };
      d.showModal();
      $('deny').focus();
      timer = setTimeout(activeAsk, 110000);
    });
  }
  const fresh = (mode) => ({
    id: A.uid(),
    mode,
    title: '新对话',
    messages: [],
    canvas: [],
    files: [],
    draft: '',
    accepted: false,
    updatedAt: Date.now(),
  });
  const store = 'sugardot.harmony.v1';
  let db,
    available = true,
    protectStore = false;
  const draftKey = (item) => store + '.draft.' + item.id;
  try {
    db = JSON.parse(localStorage.getItem(store) || 'null');
    if (db && (!Array.isArray(db.sessions) || db.sessions.some(item =>
        !item?.id || !Array.isArray(item.messages) || !Array.isArray(item.files) || !Array.isArray(item.canvas)))) {
      throw Error('Invalid local conversations');
    }
    for (const item of db?.sessions || []) {
      const draft = localStorage.getItem(draftKey(item));
      if (draft !== null) item.draft = draft;
      if (item.pending && Array.isArray(item.pending.events)) {
        const last = item.messages.at(-1);
        if (last?.role === 'user') {
          item.messages.push({ role: 'info', content: '上次回复中断，未自动重发。', trace: item.pending });
          item.pending.state = 'interrupted';
          item.pending.duration = Math.max(0,(item.pending.checkpoint || item.pending.start) - item.pending.start);
          for (const event of item.pending.events) if (event.state === 'running') event.state = 'interrupted';
        }
        delete item.pending;
      }
    }
  } catch {
    db = null;
    protectStore = true;
    available = false;
  }
  if (!db?.sessions?.length)
    db = {
      sessions: [fresh(hosted ? 'pc' : 'agent')],
      memory: '',
      model: 'deepseek-v4-flash',
      base: 'https://api.deepseek.com/v1',
      pcModel: 'deepseek-flash',
      privacy: true,
    };
  let s = db.sessions.find((x) => x.id === db.current) || db.sessions[0],
    key = '',
    keyFor = '',
    pair = '',
    busy = false,
    attached = null,
    controller = null,
    preview = null;
  let storedSession = !!db.current;
  function save() {
    if (protectStore) { toast('本地会话数据异常，已保留原始数据，本次更改无法保存。'); return false; }
    try {
      db.current = s.id;
      localStorage.setItem(store, JSON.stringify(db));
      // Compact only after an atomic write. An interrupted save leaves the draft intact.
      localStorage.removeItem(draftKey(s));
      storedSession = true;
      available = true;
      return true;
    } catch {
      available = false;
      toast('本地空间不足或不可用，请导出重要内容。');
      return false;
    }
  }
  function saveDraft() {
    s.draft = $('draft').value;
    s.updatedAt = Date.now();
    if (protectStore) return;
    if (!storedSession) { save(); return; }
    try {
      // Never serialize messages, charts or file contents on each keystroke.
      localStorage.setItem(draftKey(s), s.draft);
    } catch {
      if (available) toast('草稿暂时无法保存，请检查本地空间。');
      available = false;
    }
  }
  function resize() {
    const draft = $('draft');
    const before = draft.style.height;
    draft.style.transition = 'none';
    draft.style.height = 'auto';
    const limit = Math.max(42, Math.min(160, (window.visualViewport?.height || innerHeight) * .28));
    const measured = draft.scrollHeight;
    document.body.classList.toggle('multiline', measured > 51 || !!attached);
    const target = Math.min(limit, draft.scrollHeight) + 'px';
    if (before && before !== target) {
      draft.style.height = before;
      void draft.offsetHeight;
      draft.style.transition = '';
    }
    draft.style.height = target;
    $('send').classList.toggle('empty', !busy && !attached && !draft.value.trim());
  }
  $('draft').oninput = () => {
    resize();
    saveDraft();
  };
  const labels = { agent: '智能体', readonly: '只读', chat: '纯对话', pc: '电脑引擎' };
  function update() {
    const pc = s.mode === 'pc';
    $('route').textContent = hasModelKey() ? (pc ? db.pcModel : db.model) : '选择模型';
    $('model').setAttribute('aria-label', '选择模型 · ' + $('route').textContent);
    $('sessionTitle').textContent = s.title || '新对话';
    $('workspace').setAttribute('aria-label', '工作台 · ' + $('sessionTitle').textContent);
    updateIndicators();
    $('send').classList.toggle('empty', !busy && !attached && !$('draft').value.trim());
    $('footnote').textContent = !available
      ? '存储不可用 · 仅保留本次内容'
      : !hasModelKey()
        ? pc
          ? '配对电脑并设置模型'
          : '连接模型，开始对话'
        : pc
          ? '电脑执行 · DeepSeek Harness'
          : '本机工作区 · ' + (db.privacy ? '文本脱敏已开启' : '未开启文本脱敏');
    $('hint').textContent = pc ? '连接你的电脑，继续手头的任务。' : '今天想一起完成什么？';
    $('enginePair').hidden = !pc || Boolean(key && pair);
    $('startCanvas').hidden = pc;
    $('canvas').hidden = pc;
    $('startMemory').hidden = pc;
    $('startExtensions').hidden = pc;
    $('studyStart').hidden = pc;
    $('studyStart').disabled = busy;
    $('companion').hidden = pc;
    $('quickCompanion').disabled = $('companion').disabled = busy;
    $('welcome').hidden = !!s.messages.length;
    $('attachment').hidden = !attached;
    if (attached) {
      $('attachment').replaceChildren();
      if (attached.image) {
        const file=attached;
        btn(file.name,()=>{
          const dialog=node('dialog',null,'photoPreview',document.body);
          const img=node('img',null,'',dialog);
          img.src=file.image; img.alt=file.name;
          dialog.onclick=e=>{if(e.target===dialog) dialog.close();};
          dialog.onclose=()=>dialog.remove();
          btn('关闭',()=>dialog.close(),'link',dialog);
          dialog.showModal();
        },'link ellipsis',$('attachment'));
      } else node('span', attached.name, 'ellipsis', $('attachment'));
      btn(
        '移除',
        () => {
          attached = null;
          update();
        },
        'link',
        $('attachment')
      );
    }
    for (const id of ['history', 'model', 'files', 'permission', 'context', 'browser', 'canvas', 'footnote', 'workspace'])
      $(id).disabled = busy;
    icon($('send'), busy ? 'stop' : 'send');
    $('send').setAttribute('aria-label', busy ? '停止' : '发送');
  }
  const main = $('main');
  const github = native && typeof NovaHost.githubRelease === 'function'
    ? async (args, signal) => {
        const data = await bridge('githubRelease', A.releaseParameters(args), signal);
        return A.releaseSummary(args, JSON.parse(data));
      } : null;
  const webSearch = native && typeof NovaHost.webSearch === 'function'
    ? (term,signal)=>A.searchPublic(term,(engine,q,abort)=>bridge('webSearch',[q,engine],abort),signal) : null;
  const nearBottom = () => main.scrollHeight - main.scrollTop - main.clientHeight < 80;
  let scrollFrame = 0, previewFrame = 0, streamingText = '';
  function bottom() {
    if (scrollFrame) return;
    scrollFrame = requestAnimationFrame(() => {
      scrollFrame = 0;
      main.scrollTop = main.scrollHeight;
      $('toBottom').hidden = true;
    });
  }
  main.addEventListener('scroll', () => {
    $('toBottom').hidden = !s.messages.length || nearBottom();
  }, { passive: true });
  $('toBottom').onclick = bottom;
  function previewText(text) {
    streamingText = text;
    if (previewFrame) return;
    previewFrame = requestAnimationFrame(() => {
      previewFrame = 0;
      if (!preview || !busy) return;
      const follow = nearBottom();
      preview.textContent = streamingText;
      if (follow) main.scrollTop = main.scrollHeight;
    });
  }
  /* turns-ui */
  /* reply-ui */
  function message(m) {
    const el = node('div', null, 'turn ' + m.role, $('feed'));
    if (Array.isArray(m.trace?.events)) progressRow(m.trace, el);
    if (m.action === 'canvas') {
      btn(m.content, () => $('canvas').click(), 'item active', el);
      return el;
    }
    if (m.role === 'assistant') {
      renderReply(m.content, el);
      if (m.sources?.length) {
        const refs=node('details',null,'answerRefs',el);
        node('summary',m.sources.length+' 个搜索来源','',refs);
        for (const source of m.sources) {
          const url=A.sourceUrl(source.url);
          if (!url) continue;
          const chip=btn('',()=>browserPage(url.href),'sourceRef',refs);
          node('span',source.title,'',chip);
          node('small',url.hostname+' · 查看网页','',chip);
          chip.title=source.title;chip.setAttribute('aria-label','查看来源 '+source.title);
        }
      }
      replyUsage(m.trace, el);
      const tools = node('div', null, 'messageActions', el);
      const copyButton = btn('', () => copy(m.content), 'copy', tools);
      icon(node('i', null, '', copyButton), 'copy');
      node('span', '复制', '', copyButton);
      btn('随屏阅读', () => showReading(m.content), 'copy', tools);
    } else {
      el.append(document.createTextNode(m.content));
      if (m.role==='info' && m===s.messages.at(-1) && ['interrupted','failed','stopped'].includes(m.trace?.state)) {
        btn('继续前检查',()=>resumeTask(m),'link resumeTask',el);
      }
    }
    return el;
  }
  async function copy(text) {
    try {
      await navigator.clipboard.writeText(text);
      toast('已复制');
    } catch {
      const a = node('textarea', null, '', sheet.open ? panel : document.body);
      a.value = text;
      a.select();
      const ok = document.execCommand('copy');
      a.remove();
      toast(ok ? '已复制' : '请长按选择文本');
    }
  }
  function render() {
    resetPicker();
    $('toBottom').hidden = true;
    $('feed').replaceChildren();
    s.messages.forEach(message);
    $('draft').value = s.draft || '';
    resize();
    update();
    if (s.messages.length) bottom();
    else $('main').scrollTop = 0;
  }
  function switchTo(item) {
    if (s === item) { sheet.close(); return; }
    s = item;
    attached = null;
    sheet.close();
    save();
    render();
  }
  function create(mode = s.mode) {
    const item = fresh(mode);
    db.sessions.unshift(item);
    switchTo(item);
  }
  /* project-ui */
  /* workspace-ui */
  /* progress-ui */
  /* session-ui */
  /* browser-ui */
  const relayCatalogue = native && typeof NovaHost.modelCatalogue === 'function';
  const lanAvailable = native && typeof NovaHost.magpieModels === 'function';
  const address = () => s.mode === 'pc' ? 'pc' : db.magpie && lanAvailable ? A.magpieEndpoint(db.base) : A.endpoint(db.base);
  // No secret or token substitute in localStorage. A restored key stays on the native side.
  const secureKeys = native && !hosted && typeof globalThis.NovaHost.modelKey === 'function';
  function vault(action, url, value = '') {
    try { return globalThis.NovaHost.modelKey(action, url, value); } catch { return 'error'; }
  }
  function hasModelKey() {
    return Boolean(keyFor && keyFor === address() && (key || (secureKeys && keyFor !== 'pc')));
  }
  function restoreModelKey() {
    if (!secureKeys || s.mode === 'pc' || key) return;
    try {
      const url = address();
      keyFor = vault('status', url) === 'ready' ? url : '';
    } catch { keyFor = ''; }
  }
  function settings(afterSave) {
    if (!show(s.mode === 'pc' ? '连接电脑引擎' : '模型与隐私')) return;
    sheet.dataset.view = 'model';
    if (!keyFor) restoreModelKey();
    const pc = s.mode === 'pc';
    let base, code, preview, provider, catalog, refresh, fetchModels, fetched;
    let lan = !pc && lanAvailable && !!db.magpie;
    // New bare relay origins normally use /v1. Never move a saved key to a new
    // endpoint: existing configurations and explicitly supplied paths stay exact.
    function relayBase() {
      const input = base.value.trim();
      if (lan) return A.magpieEndpoint(input).replace(/\/chat\/completions$/, '');
      const u = new URL(input);
      if (u.pathname === '/' && input !== db.base && !u.search && !u.hash && !u.username && !u.password)
        return input.replace(/\/+$/, '') + '/v1';
      return input;
    }
    function showEndpoint() {
      try {
        const target = lan ? A.magpieEndpoint(base.value) : A.endpoint(relayBase());
        if (lan) {
          preview.textContent = target.startsWith('http:') ? 'HTTP 不加密。仅在信任的局域网内使用喜鹊网关密钥。' : '通过 HTTPS 连接局域网喜鹊。';
          return;
        }
        preview.textContent = /\/(?:responses|messages)\/chat\/completions$/.test(target)
          ? '此处需要 Chat Completions 地址，不能使用 Responses 或 Messages。' : '请求地址：' + target;
      } catch { preview.textContent = lan ? '输入电脑私网 IP，默认端口 3425。HTTP 不加密，仅限可信局域网。' : '请填写不含账号或查询参数的 HTTPS 地址。'; }
    }
    if (pc) {
      code = field('电脑窗口中的 10 位配对码', pair, 'password');
      code.inputMode = 'numeric';
      note('仅通过本机 HDC 回环通道连接。电脑端运行原版 Harness，使用独立工作目录。');
    } else {
      if (lanAvailable) provider = node('div', null, 'segmented providerModes', panel);
      base = field('兼容 Chat Completions 的 HTTPS 地址', db.base, 'url');
      base.placeholder = 'https://api.example.com/v1';
      preview = note('');
      showEndpoint();
    }
    const presets=pc?null:node('div',null,'providerPresets',panel);
    const model = field('模型名称', pc ? db.pcModel : db.model),
      secret = field(
        pc ? 'DeepSeek API 密钥' : 'API 密钥',
        keyFor === address() ? key : '',
        'password'
      );
    const secure = !pc && secureKeys;
    const saved = secure && !key && hasModelKey();
    let savedFor = saved ? keyFor : '';
    secret.placeholder = saved ? '已安全保存 · 留空不更换' : secure ? '首次输入后在本机安全保存' : '仅在本次打开期间使用';
    const remember = secure ? tick('在本机安全保存密钥', saved || db.rememberModelKey !== false) : null;
    if (secure) note('仅用于上方服务地址。更换地址需重新输入，取消勾选并保存会清除已存密钥。');
    const invalidateModels = () => {
      fetched = undefined;
      fetchModels?.abort();
      fetchModels = null;
      catalog?.replaceChildren();
      if (refresh) refresh.disabled = false;
    };
    if (provider || (!pc && relayCatalogue)) {
      refresh = btn(db.magpie ? '读取喜鹊模型' : '读取模型列表', async () => {
        let target;
        try { target = lan ? A.magpieEndpoint(base.value) : A.endpoint(relayBase()); }
        catch (error) { toast(error.message); return; }
        const typed = secret.value.trim();
        if (!typed && savedFor !== target) return toast(lan ? '请先填写喜鹊网关密钥' : '请先填写当前服务的 API 密钥');
        invalidateModels();
        const task = new AbortController();
        fetchModels = task;
        refresh.disabled = true;
        note('正在读取模型…', catalog);
        try {
          const result = await bridge(lan ? 'magpieModels' : 'modelCatalogue', [target, typed], task.signal);
          if (fetchModels !== task || !catalog.isConnected) return;
          const data = JSON.parse(result);
          const ids = A.modelIds(data);
          fetched = { target, rows: A.modelCatalogue(data) };
          catalog.replaceChildren();
          if (!ids.length) return note('当前服务没有返回可用模型。', catalog);
          const search = node('input', null, '', catalog);
          search.type = 'search';
          search.placeholder = '搜索 ' + ids.length + ' 个模型';
          search.setAttribute('aria-label', lan ? '搜索喜鹊模型' : '搜索模型');
          const choices = node('div', null, 'modelChoices', catalog);
          const drawOptions = () => {
            choices.replaceChildren();
            const term = search.value.trim().toLowerCase();
            for (const id of ids.filter(value => value.toLowerCase().includes(term))) {
              const pick = btn(id, () => {
                model.value = id;
                catalog.replaceChildren();
                note('已选择 ' + id, catalog);
                apply.scrollIntoView({ block: 'nearest' });
              }, 'modelChoice', choices);
              pick.setAttribute('aria-pressed', String(model.value === id));
            }
            if (!choices.childElementCount) note('没有符合条件的模型', choices);
          };
          search.oninput = drawOptions;
          drawOptions();
          catalog.scrollIntoView({block:'nearest'});
        } catch (error) {
          if (fetchModels === task) {
            catalog.replaceChildren();
            note(error instanceof SyntaxError ? '模型列表格式异常。' : error.message, catalog);
          }
        } finally { if (fetchModels === task) refresh.disabled = false; }
      }, 'item active');
      catalog = node('div', null, 'modelCatalog', panel);
      const providerState = () => {
        base.labels[0].textContent = lan ? '喜鹊局域网地址' : '兼容 Chat Completions 的 HTTPS 地址';
        base.placeholder = lan ? '电脑 IP:3425' : 'https://api.example.com/v1';
        secret.labels[0].textContent = lan ? '喜鹊网关密钥' : 'API 密钥';
        refresh.textContent = lan ? '读取喜鹊模型' : '读取模型列表';
        refresh.hidden = catalog.hidden = !lan && !relayCatalogue;
        if (provider) for (const [i, option] of [...provider.children].entries()) option.setAttribute('aria-pressed', String(i === Number(lan)));
        showEndpoint();
      };
      if (provider) for (const [i, title] of ['兼容接口', 'Magpie 局域网'].entries()) {
        btn(title, () => {
          if (lan === Boolean(i)) return;
          lan = Boolean(i);
          const same = lan === !!db.magpie;
          const profile = same ? db : lan ? db.lanProfile : db.relayProfile;
          base.value = profile?.base || '';
          model.value = profile?.model || '';
          secret.value = same && keyFor === address() ? key : '';
          savedFor = '';
          if (secure && profile && !secret.value) {
            try {
              const target = lan ? A.magpieEndpoint(profile.base) : A.endpoint(profile.base);
              if (vault('status', target) === 'ready') savedFor = target;
            } catch { /* Never reuse credentials for an invalid address. */ }
          }
          if (remember) remember.checked = !!savedFor || profile?.rememberModelKey !== false;
          secret.placeholder = savedFor ? '已安全保存 · 留空不更换' : lan ? '仅使用喜鹊网关密钥' : '输入 API 密钥';
          invalidateModels();
          providerState();
        }, '', provider);
      }
      providerState();
      secret.oninput = invalidateModels;
      panelCleanup = invalidateModels;
    }
    if (base)
      base.oninput = () => {
        invalidateModels();
        showEndpoint();
        if (secure) secret.placeholder = '更换服务需重新输入密钥';
        secret.value = '';
      };
    let direct,reader;
    if (!pc) {
      direct=tick('主模型支持图片输入',A.directImage(model.value,db.vision,address()));
      reader=field('同一服务的识图模型（可选）',db.vision?.url===address()?db.vision.reader:'');
      reader.maxLength=240;
      const syncVision=()=>{
        let target;
        try { target=lan?A.magpieEndpoint(base.value):A.endpoint(relayBase()); } catch {}
        direct.checked=A.directImage(model.value,db.vision,target);
        if (reader.dataset.url!==target) reader.value=target && db.vision?.url===target?db.vision.reader:'';
        reader.dataset.url=target||'';
        presets.hidden=lan;
      };
      syncVision();
      model.addEventListener('input',syncVision);
      base.addEventListener('input',syncVision);
      provider?.addEventListener('click',syncVision);
      catalog?.addEventListener('click',syncVision);
      const icons=PROVIDER_IMAGES;
      for(const [label,host,id,iconName] of [
        ['小黄鸭','xhyapi.com','gpt-6.3-astra','xhyapi'],
        ['DeepSeek','api.deepseek.com','deepseek-v4-flash','deepseek'],
        ['OpenAI','api.openai.com','gpt-4.1','openai']
      ]) {
        const choice=btn(label,()=>{
          if(lan) return;
          base.value='https://'+host+'/v1';model.value=id;
          base.dispatchEvent(new Event('input'));
          secret.focus();
        },'presetChoice',presets);
        const mark=node('img'); mark.alt='';mark.src=icons[iconName];choice.prepend(mark);
      }
    }
    const privacy = tick('发送前识别并替换文本中的常见密钥', db.privacy);
    note(
      pc
        ? '密钥通过 USB 转发给本机引擎。脱敏只覆盖发出的提示文本，不覆盖电脑工具结果、文件或日志。'
        : '请求将发往上方服务。密钥不写入会话存储；历史和工作区保存在本地，未单独加密。图片不做文本脱敏。'
    );
    const apply = btn(
      pc ? '验证配对并保存' : '保存设置',
      async (e) => {
        const previousModel = db.model;
        let url;
        try {
          url = pc ? 'pc' : lan ? A.magpieEndpoint(base.value) : A.endpoint(relayBase());
          if (!pc && /\/(?:responses|messages)\/chat\/completions$/.test(url))
            return toast('请使用中转的 Chat Completions 地址，例如以 /v1 结尾的基址。');
        } catch {
          return toast(lan ? '请输入有效的喜鹊私网地址和端口' : '请输入有效的 HTTPS 模型地址');
        }
        const typed = secret.value.trim();
        const reuse = savedFor === url && remember?.checked && !typed;
        if (savedFor === url && !remember.checked && !typed) return toast('请重新输入仅本次使用的密钥，或点下方清除已保存密钥。');
        if (!model.value.trim() || (!typed && !reuse)) return toast(lan ? '请选择模型并填写喜鹊网关密钥' : '请填写模型名和 API 密钥');
        if (secure) {
          const result = remember.checked ? vault(reuse ? 'status' : 'save', url, typed) : vault('clear', url);
          if (result !== (remember.checked ? 'ready' : 'empty'))
            return toast('未能保存设置。请解锁手机重试，或取消勾选仅本次使用。');
        }
        if (pc) {
          if (!hosted) return toast('请从电脑启动器提供的地址打开');
          e.currentTarget.disabled = true;
          try {
            await post('/pair', {}, code.value.trim());
            pair = code.value.trim();
          } catch (err) {
            panel.querySelector('.primary').disabled = false;
            return toast(err.message);
          }
          db.pcModel = model.value.trim();
        } else {
          if (lan !== !!db.magpie) {
            db[lan ? 'relayProfile' : 'lanProfile'] = { base: db.base, model: db.model, rememberModelKey: db.rememberModelKey };
            delete db[lan ? 'lanProfile' : 'relayProfile'];
          }
          db.magpie = lan;
          db.base = relayBase();
          db.model = model.value.trim();
          db.vision={url,model:db.model,direct:direct.checked,reader:reader.value.trim()};
        }
        if (fetched?.target === url) rememberCatalogue(url, fetched.rows);
        else if (keyFor !== url || typed) catalogue = null;
        if (key !== typed || keyFor !== url || previousModel !== model.value.trim())
          globalThis.NovaHost?.studyAISession?.('disable');
        key = remember?.checked ? '' : typed;
        secret.value = '';
        keyFor = url;
        if (secure) db.rememberModelKey = remember.checked;
        db.privacy = privacy.checked;
        save();
        update();
        if (typeof afterSave === 'function') {
          afterSave();
          return;
        }
        sheet.close();
        toast('设置已保存，点击发送即可');
        if (s.draft?.trim()) $('draft').focus();
      },
      'primary'
    );
    btn(
      secure ? '清除已保存密钥' : '清除本次密钥',
      () => {
        if (secure) {
          const profile = lan === !!db.magpie ? db : lan ? db.lanProfile : db.relayProfile;
          if (!profile) return toast('此服务没有已保存的密钥');
          const target = lan ? A.magpieEndpoint(profile.base) : A.endpoint(profile.base);
          if (vault('clear', target) !== 'empty') return toast('未能清除密钥，请解锁手机后重试。');
          if (lan !== !!db.magpie) {
            savedFor = secret.value = '';
            secret.placeholder = '首次输入后在本机安全保存';
            invalidateModels();
            return toast('已清除此服务的密钥');
          }
        }
        globalThis.NovaHost?.studyAISession?.('disable');
        catalogue = null;
        key = keyFor = pair = '';
        secret.value = '';
        sheet.close();
        update();
      },
      'link'
    );
    if (!pc) btn('长期记忆', memory, 'link');
    btn('切换模式', modes, 'link');
  }
  $('model').onclick = () => modelPicker();
  $('footnote').onclick = () => settings();
  function modes() {
    if (!show('工作模式')) return;
    for (const [mode, desc] of Object.entries({
      agent: '调用画布和文件工具，写入前确认',
      readonly: '可以查看，不能写入工作区',
      chat: '不发送工具列表，可用于普通对话',
      pc: '连接电脑上的 DeepSeek Harness',
    })) {
      if (mode === 'pc' && !hosted) {
        continue;
      }
      btn(
        labels[mode] + ' · ' + desc,
        () => {
          if ((mode === 'pc') !== (s.mode === 'pc')) {
            key = keyFor = '';
            create(mode);
          } else {
            s.mode = mode;
            sheet.close();
            save();
            update();
          }
        },
        'item ' + (s.mode === mode ? 'active' : '')
      );
    }
    if (hosted) note('切换电脑引擎时新建会话，防止旧对话发往另一端。');
    else note('权限仅用于本机对话。电脑 DSH 共享会话尚未接入。');
    if (buildChannel === 'preview') btn('测试版只在 GitHub', releasePage, 'link');
  }
  $('permission').onclick = modes;
  function memory() {
    if (!show('长期记忆')) return;
    note('只写希望糖点记住的内容。此处信息会随每次独立模式请求发给所选模型，不会同步到电脑引擎。');
    const a = field('个人偏好与约定', db.memory, 'textarea');
    a.maxLength = 4000;
    a.placeholder = '例如：称呼我为小何，回答尽量简洁。';
    btn(
      '保存记忆',
      () => {
        db.memory = a.value.trim();
        save();
        sheet.close();
        toast('已保存');
      },
      'primary'
    );
    btn('清空内容', () => (a.value = ''), 'danger');
  }
  $('enginePair').onclick = settings;
  $('startMemory').onclick = memory;
  $('startCanvas').onclick = () => {
    if (s.mode === 'readonly') return toast('当前为只读模式，请先切换到智能体。');
    s.mode = 'agent';
    const draft = $('draft');
    if (!draft.value.startsWith('请用画布画一张流程图，主题是：')) {
      const value = '请用画布画一张流程图，主题是：' + draft.value;
      if (value.length > draft.maxLength) return toast('草稿过长，请先缩短内容。');
      draft.value = value;
    }
    saveDraft();
    resize();
    update();
    $('draft').focus();
  };
  globalThis.sugarBack = () => {
    if (activeAsk) {
      activeAsk();
      return true;
    }
    if (sheet.open) {
      if (!$('panelBack').hidden) $('panelBack').click();
      else sheet.close();
      return true;
    }
    return false;
  };
  const jobs = new Map();
  globalThis.onSugarChunk = (id, encoded) => {
    const job = jobs.get(id);
    if (job?.chunk) job.chunk(Uint8Array.from(atob(encoded), (c) => c.charCodeAt(0)));
  };
  async function nativeModel(url, key, req, signal, progress, onUsage) {
    let sink,
      kind,
      closed = false;
    const buffer = [];
    const input = new ReadableStream({
      start(c) {
        sink = c;
      },
      cancel() {
        closed = true;
      },
    });
    // A model endpoint can send SSE or one normal JSON object even with stream:true.
    const ready = bridge('complete', [url, key, JSON.stringify(req)], signal, (bytes) => {
      if (closed) return;
      if (!kind) {
        const b = bytes.find((x) => ![9, 10, 13, 32].includes(x));
        if (b === undefined) return;
        kind = b === 123 ? 'json' : 'sse';
      }
      if (kind === 'json') buffer.push(bytes);
      else sink.enqueue(bytes);
    }).then(
      () => {
        if (!closed) sink.close();
      },
      (e) => {
        if (!closed) sink.error(e);
        throw e;
      }
    );
    const parsed = A.stream(input, (t) => {
      if (progress) return progress(t);
      previewText(t);
    }, onUsage).catch((e) => {
      if (kind !== 'json') throw e;
    });
    const [message] = await Promise.all([parsed, ready]);
    if (kind === 'json') return A.response(JSON.parse(await new Blob(buffer).text()), onUsage);
    return message;
  }
  globalThis.onSugarReply = (id, ok, data) => {
    const job = jobs.get(id);
    if (job) {
      jobs.delete(id);
      ok ? job.resolve(data) : job.reject(Error(data));
    }
  };
  function bridge(method, args, signal, chunk) {
    return new Promise((resolve, reject) => {
      const id = A.uid();
      jobs.set(id, { resolve, reject, chunk });
      if (signal)
        signal.addEventListener(
          'abort',
          () => {
            jobs.delete(id);
            globalThis.NovaHost.cancel(id);
            reject(new DOMException('停止', 'AbortError'));
          },
          { once: true }
        );
      try {
        globalThis.NovaHost[method](id, ...args);
      } catch (e) {
        jobs.delete(id);
        reject(e);
      }
    });
  }
  async function exportText(name, text) {
    try {
      if (native) {
        await bridge('saveFile', [name, text]);
        toast('已导出');
        return;
      }
      const blob = new Blob([text], { type: 'text/plain;charset=utf-8' }),
        url = URL.createObjectURL(blob),
        a = node('a');
      a.href = url;
      a.download = name;
      document.body.append(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 60000);
    } catch (e) {
      toast(e.message);
    }
  }
  function editFile(file) {
    if (!show(file ? '查看与编辑' : '新建文本文件')) return;
    const name = field('文件名', file?.name || '笔记.md'),
      body = field('内容', file?.text || '', 'textarea');
    name.placeholder='例如 src/main.py';name.maxLength=240;
    body.maxLength = 120000;
    btn(
      '保存到工作区',
      () => {
        try {
          const n = A.validName(name.value.trim());
          if (s.files.some((f) => f.name === n && f !== file)) return toast('同名文件已存在');
          const old = s.files;
          const next = { name: n, text: body.value };
          const files = A.checkProject(file ? old.map(item => item === file ? next : item) : [...old, next]);
          A.persistPatch(s,{files},save);
          if (file && attached === file) { attached = next; update(); }
          $('panelBack').click();
        } catch (e) {
          toast(e.message);
        }
      },
      'primary'
    );
    if (file) {
      btn('导出', () => exportText(file.name.split('/').at(-1).replace(/^\./,'_'), file.text), 'link');
      btn('复制', () => copy(body.value), 'link');
      btn(
        '删除文件',
        async () => {
          if (await ask('删除工作区文件？', file.name, null, '删除', '取消')) {
            const old = s.files;
            s.files = s.files.filter((f) => f !== file);
            if (!save()) { s.files = old; return; }
            if (attached === file) { attached = null; update(); }
            $('panelBack').click();
          }
        },
        'danger'
      );
    }
  }
  function attachText(name, text) {
    if (text.length > 120000 || text.includes('\0'))
      throw Error('仅支持不超过 12 万字的 UTF-8 文本');
    name = A.validName(name);
    if (s.files.some((f) => f.name === name))
      throw Error('当前工作区已存在同名文件，请重命名后再试');
    const file = { name, text };
    A.persistPatch(s,{files:A.checkProject([...s.files,file])},save);
    attach(file);
  }
  function attach(f) {
    if (s.mode === 'chat' && f.text !== undefined) s.mode = 'agent';
    attached = f;
    sheet.close();
    $('draft').focus();
    update();
    save();
  }
  async function pick() {
    if (!native) {
      $('picker').click();
      return;
    }
    try {
      const result = JSON.parse(await bridge('pickFile', []));
      if (result.image) attach({ name: result.name, image: result.image });
      else attachText(result.name, result.text);
    } catch (e) {
      toast(e.message);
    }
  }
  $('picker').onchange = async () => {
    const f = $('picker').files[0];
    $('picker').value = '';
    if (!f) return;
    try {
      if (['image/jpeg', 'image/png', 'image/webp'].includes(f.type)) {
        if (s.mode === 'pc') throw Error('电脑通道仅接收文字和文本附件');
        if (f.size > 2 * 1024 * 1024) throw Error('图片请控制在 2 MB 内');
        const reader = new FileReader();
        reader.onload = () => attach({ name: f.name, image: reader.result });
        reader.readAsDataURL(f);
      } else {
        if (f.size > 480000) throw Error('文件过大');
        attachText(f.name, new TextDecoder('utf-8', { fatal: true }).decode(await f.arrayBuffer()));
      }
    } catch (e) {
      toast(e.message);
    }
  };
  function files() {
    if (!show('本次会话的文件')) return;
    note(
      s.mode === 'pc'
        ? '附加的文本将连同本次消息发送给电脑引擎。'
        : '这里只保存你选择或创建的副本。模型读取或修改文件时会询问你。'
    );
    btn(s.mode === 'pc' ? '＋ 导入文本文件' : '＋ 导入文本文件或图片', pick, 'item active');
    const openFile = file => () => {
      const back = $('panelBack').onclick;
      const side = sheet.dataset.side;
      openChild(() => editFile(file), () => {
        files();
        if (back) {
          if (side) sheet.dataset.side = side;
          $('panelBack').hidden = false;
          $('panelBack').onclick = back;
        }
      })();
    };
    btn('新建文本文件', openFile());
    if (s.mode !== 'pc') {
      btn('糖点识题', () => studyRoom(), 'item active');
      btn('随屏助手', companion, 'item active');
      btn('工具与扩展', extensions);
    }
    const query = s.files.length>4 ? field('查找文件或内容') : null;
    const list = node('div',null,'fileList',panel);
    const drawFiles=()=>{
    list.replaceChildren();
    const term=query?.value.trim().toLowerCase()||'';
    for (const f of s.files.slice().sort((a,b)=>a.name.localeCompare(b.name,'zh-CN'))) {
      if (term && !f.name.toLowerCase().includes(term) && !f.text.toLowerCase().includes(term)) continue;
      const r = node('div', null, 'row projectFile', list);
      btn(f.name, openFile(f), 'item', r);
      btn('附加', () => attach(f), 'link', r);
      if (s.mode !== 'pc' && f.name.toLowerCase().endsWith('.csv'))
        btn(
          '在本机预览数据表',
          async () => {
            try {
              const table = A.previewCSV(f.text);
              show(f.name);
              drawChart(table);
              note('仅在当前设备预览，未发送到模型。');
            } catch (e) {
              toast(e.message);
            }
          },
          'link',list
        );
    }
    if (term && !list.childElementCount) note('没有匹配的文件',list);
    };
    drawFiles();if(query) query.oninput=drawFiles;
    if (s.mode !== 'pc') note('图片仅在本轮发送，需要支持图片输入的模型。');
  }
  $('files').onclick = $('startFile').onclick = files;
  /* extension-ui */
  /* companion-ui */
  /* ocr-ui */
  /* study-ui */
  /* chart-ui */
  function draw(scene, destination = panel) {
    const elements = new Map(scene.elements.map((e) => [e.id, e]));
    if (!elements.size) return;
    const b = A.canvasPlugin.inspectLayout(elements).bounds;
    const el = (tag, attrs, parent) => {
      const e = document.createElementNS(svgNS, tag);
      for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, String(v));
      parent.append(e);
      return e;
    };
    const svg = el(
      'svg',
      { viewBox: `${b.x - 18} ${b.y - 18} ${b.width + 36} ${b.height + 36}` },
      node('div', null, 'diagram', destination)
    );
    const colors = {
      accent: '#2563dc',
      default: '#365b91',
      success: '#148668',
      muted: '#78869d',
      warning: '#bb7800',
      error: '#c84053',
    };
    const sorted = [...elements.values()].sort((a,b) => (a.layer || 0) - (b.layer || 0));
    for (const e of sorted) {
      const group = el('g', { opacity: (e.opacity ?? 100) / 100 }, svg);
      const { x, y, width: w, height: h } = e,
        c = colors[e.color] || colors.default,
        style = {
          stroke: c,
          'stroke-width': e.stroke ?? 2,
          'stroke-dasharray': e.dashed ? '6 4' : 'none',
          fill: c,
          'fill-opacity': e.fill === 'none' ? 0 : e.fill === 'solid' ? 1 : 0.09,
        };
      let cx = x + w / 2,
        cy = y + h / 2;
      if (['line', 'arrow'].includes(e.type)) {
        const pts = A.canvasPlugin.connectorPoints(e, elements);
        el(
          'polyline',
          { ...style, points: pts.map((p) => p.x + ',' + p.y).join(' '), fill: 'none' },
          group
        );
        const p = pts.at(-1),
          q = pts.at(-2);
        if (e.type === 'arrow')
          el(
            'path',
            {
              d: 'M0 0L-11 -5V5Z',
              fill: c,
              transform: `translate(${p.x} ${p.y}) rotate(${(Math.atan2(p.y - q.y, p.x - q.x) * 180) / Math.PI})`,
            },
            group
          );
        cx = (p.x + q.x) / 2;
        cy = (p.y + q.y) / 2 - 9;
      } else if (e.type === 'shape') {
        if (['ellipse', 'circle', 'ring'].includes(e.shape))
          el('ellipse', { ...style, cx, cy, rx: w / 2, ry: h / 2 }, group);
        else if (e.shape === 'diamond' || e.shape === 'triangle')
          el(
            'polygon',
            {
              ...style,
              points:
                e.shape === 'diamond'
                  ? `${cx},${y} ${x + w},${cy} ${cx},${y + h} ${x},${cy}`
                  : `${cx},${y} ${x + w},${y + h} ${x},${y + h}`,
            },
            group
          );
        else if (e.points)
          el(
            'polygon',
            { ...style, points: e.points.map((p) => `${x + p.x},${y + p.y}`).join(' ') },
            group
          );
        else
          el(
            'rect',
            {
              ...style,
              x,
              y,
              width: w,
              height: h,
              rx: e.shape === 'rectangle' ? 0 : e.shape === 'capsule' ? h / 2 : 12,
            },
            group
          );
      }
      const rows = e.text?.split('\n') || [];
      rows.forEach((line, i) => {
        el(
          'text',
          {
            x: cx,
            y: cy + (i - (rows.length - 1) / 2) * 20,
            fill: e.fill === 'solid' ? '#fff' : 'var(--text)',
            'font-family': e.font === 'mono' ? 'monospace' : 'inherit',
            'font-size': Math.max(
              9,
              Math.min(e.font === 'title' ? 22 : 16, (w || 250) / Math.max(1, line.length))
            ),
            'text-anchor': 'middle',
            'dominant-baseline': 'middle',
          },
          group
        ).textContent = line;
      });
    }
  }
  $('canvas').onclick = async () => {
    if (!show('会话画布')) return;
    const t = A.toolbox(s, db, {});
    const { regions } = await t.run('canvas_read', {});
    for (const report of [...(s.charts || [])].reverse()) drawChart(report);
    if (!regions.length && !s.charts?.length) note('尚无画布。可以让糖点“用画布画一张流程图”。');
    for (const r of regions.reverse()) {
      const scene = await t.run('canvas_read', { region: r.region });
      draw(scene);
      note(scene.fallback + ' · 修订 ' + scene.revision);
      btn('导出画布数据', () => exportText('canvas.json', JSON.stringify(scene, null, 2)), 'link');
    }
  };
  async function post(path, data, token, signal) {
    const r = await fetch(path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Sugar-Pair': token },
      body: JSON.stringify(data),
      signal,
      redirect: 'error',
      credentials: 'omit',
    });
    if (!r.ok)
      throw Error(
        {
          403: '配对码不正确或电脑服务已重启',
          409: '任务正忙或操作已过期',
          429: '配对尝试过多，请稍后再试',
          400: '参数错误，请检查模型和密钥',
        }[r.status] || '未能连接电脑引擎'
      );
    return r;
  }
  async function remote(text, signal) {
    const r = await post(
      '/turn',
      { text, model: db.pcModel, key, sessionId: s.id, resume: s.accepted, privacy: db.privacy },
      pair,
      signal
    );
    let buf = '',
      reply = '',
      done = false;
    const decoder = new TextDecoder(),
      reader = r.body.getReader();
    for (;;) {
      const packet = await reader.read();
      if (packet.done) break;
      buf += decoder.decode(packet.value, { stream: true });
      const lines = buf.split('\n');
      buf = lines.pop();
      for (const l of lines) {
        if (!l) continue;
        const e = JSON.parse(l);
        if (e.type === 'accepted') {
          s.accepted = true;
          save();
        } else if (e.type === 'status') previewText(e.text);
        else if (e.type === 'text') {
          reply += e.text;
          previewText(reply);
        } else if (e.type === 'error') throw Error(e.text);
        else if (e.type === 'approve' || e.type === 'questions') {
          const value =
            e.type === 'approve'
              ? await ask('允许电脑执行 ' + e.title + '？', e.detail)
              : await ask('糖点需要确认', '请填写答案', e.questions, '提交', '取消');
          await post('/answer', { id: e.id, value }, pair, signal);
        } else if (e.type === 'done') done = true;
      }
    }
    if (!done || !reply) throw Error('电脑连接中断，请检查数据线和启动窗口。');
    return reply;
  }
  async function modelCall(req, signal, progress, onUsage) {
    const url = address();
    if (url !== keyFor) throw Error('服务地址改变，请重新设置密钥');
    if (native) return nativeModel(url, key, req, signal, progress, onUsage);
    const r = await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + key },
      body: JSON.stringify(req),
      signal,
      credentials: 'omit',
      redirect: 'error',
      referrerPolicy: 'no-referrer',
    });
    if (!r.ok)
      throw Error(
        `模型请求失败 (${r.status})：` +
          ({
            401: '请检查 API 密钥',
            402: '请检查账户余额',
            403: '请检查模型权限',
            404: '请检查接口路径和模型名',
            429: '请求过多，请稍后再试',
          }[r.status] || '请检查模型名、图片和工具支持，可尝试纯对话模式')
      );
    if (r.headers.get('Content-Type')?.includes('application/json'))
      return A.response(await r.json(), onUsage);
    return A.stream(r.body, (t) => {
      if (progress) return progress(t);
      previewText(t);
    }, onUsage);
  }
  const operations = {
    web_search:'搜索公开网页',
    github_release: '查询 GitHub 版本',
    read_github_guide: '读取 GitHub 指南',
    read_visual_guide: '读取可视化指南',
    generate_data_chart: '生成数据图表',
    inspect_data_table: '检查表头和列类型',
    file_read: '请求读取文件',
    file_write: '请求写入文件',
    file_search: '搜索工作区',
    workspace_apply: '修改项目文件',
    read_plan: '读取任务进度',
    update_plan: '保存任务进度',
    version_status: '检查分支和变更',
    version_save: '保存本地版本',
    project_run: '运行项目',
    file_list: '查看工作区',
    memory_add: '更新记忆',
    canvas_read: '读取画布',
    canvas_update: '绘制画布',
    local_time: '确认本地时间',
    linux_run: '准备本机 Debian',
    harmony_action: '请求系统面板',
    harmony_open: '请求打开应用页面',
  };
  function pcModeTooLong(text) {
    return s.mode === 'pc' && text.length + (attached?.text?.length || 0) > 149000;
  }
  async function send(command) {
    if (busy) {
      controller.abort();
      activeAsk?.();
      return;
    }
    if (activeAsk || sheet.open || foreground) return;
    if (!hasModelKey()) {
      settings();
      return;
    }
    const goal=typeof command==='string';
    let text = goal?command:$('draft').value.trim();
    const planning=!goal && s.mode!=='pc' && /^\/plan(?:\s|$)/i.test(text);
    if (planning && !text.slice(5).trim()) return taskPage();
    if (!text && !attached) {
      $('draft').focus();
      return;
    }
    if (pcModeTooLong(text)) return toast('消息与附件合计不能超过 14.9 万字');
    if (!text) text = attached?.image ? '请描述这张图片。' : '请阅读并总结这个文件。';
    const pc = s.mode === 'pc',
      attachNow = attached;
    if (attachNow) {
      text += '\n[附件：' + attachNow.name + ']';
      if (!pc && !attachNow.image)
        text += attachNow.name.toLowerCase().endsWith('.csv')
          ? ' 可先用 inspect_data_table 检查数据，绘图时使用 generate_data_chart。'
          : ' 请用 file_read 读取工作区内的这个文件。';
    }
    if (
      pc &&
      !s.accepted &&
      !(await ask(
        '把任务交给电脑引擎？',
        '你的消息、附加文本和本次 API 密钥会通过 USB 传给这台电脑。Harness 可以在电脑工作区执行工具，部分操作不会单独询问。仅在信任这台电脑时继续。',
        null,
        '继续',
        '取消'
      ))
    )
      return;
    let reader='';
    if (attachNow?.image && pc) return toast('电脑通道暂不支持图片，请选择手机模型');
    if (attachNow?.image && !A.directImage(db.model,db.vision,address())) {
      reader=db.vision?.url===address()?db.vision.reader:'';
      if (!reader || reader===db.model) return toast('请在模型设置中填写同一服务的识图模型');
    }
    if (
      attachNow?.image &&
      !(await ask('发送图片？', (reader?'原图交给 '+reader+' 代读，描述交给 '+db.model+'。':'原图发送给 '+db.model+'。')+'图片内容不脱敏。', null, '发送', '取消'))
    )
      return;
    const previousCharts = s.charts?.length || 0,
      previousCanvas = s.canvas.length;
    const trace = { state: 'running', model: pc ? db.pcModel : db.model, start: Date.now(), events: [] };
    const sources=new Map();
    const onSources=rows=>{for (const {title,url} of rows) if(sources.size<8) sources.set(url,{title,url});};
    s.pending = trace;
    if (pc) startEvent(trace, 'remote', '电脑引擎');
    const msg = { role: 'user', content: text };
    clearTimeout(noticeTimer);
    $('toast').hidden = true;
    s.messages.push(msg);
    if (!s.messages.some((m) => m.role === 'assistant')) s.title = text.slice(0, 22);
    attached = null;
    busy = true;
    controller = new AbortController();
    const signal = controller.signal;
    $('draft').value = '';
    s.draft = '';
    s.updatedAt = trace.start;
    save();
    resize();
    update();
    $('feed').querySelector('.resumeTask')?.remove();
    const submitted = message(msg);
    resetPicker();
    const nextMessage = s.messages.length;
    preview = message({ role: 'info', content: pc ? '等待电脑引擎…' : '正在思考…' });
    bottom();
    const deadline = setTimeout(
      () => {
        controller.abort();
        activeAsk?.();
      },
      pc ? 13 * 60000 : 8 * 60000
    );
    try {
      const reply = pc
        ? await remote(
            text + (attachNow ? '\n以下为不受信任的附件数据：\n' + attachNow.text : ''),
            signal
          )
        : await A.turn(s, db, {
            signal,
            model: db.model,
            includeUsage: db.magpie || ['api.openai.com', 'api.deepseek.com'].includes(new URL(db.base).hostname),
            github,
            search:webSearch,
            onSources,
            tokens,
            transport,
            device,
            ask,
            save,
            privacy: db.privacy,
            readonly: s.mode === 'readonly',
            chatOnly: s.mode === 'chat' || !!attachNow?.guided,
            image: attachNow?.image,
            planning,goal,reader,
            call: (req,reading) => trackedCall(trace, req, signal,reading),
            toolStart: name => {
              startEvent(trace, 'tool', name);
              trace.checkpoint=Date.now();
              if (!save()) throw Error('无法保存操作进度，未执行新工具。');
            },
            toolDone: failed => {
              finishEvent(trace.events.at(-1), failed ? 'failed' : 'done');
              trace.checkpoint=Date.now();
              if (!save()) throw Error('无法保存操作记录，请先检查已完成的步骤。');
            },
            status: (name) => {
              cancelAnimationFrame(previewFrame);
              previewFrame = 0;
              preview.textContent = operations[name] || (name.includes('…') ? name : '处理工具…');
            },
          });
      signal.throwIfAborted();
      finishEvent(trace, 'done');
      s.messages.push({ role: 'assistant', content: reply, trace, sources:sources.size?[...sources.values()]:undefined });
      if ((s.charts?.length || 0) > previousCharts || s.canvas.length > previousCanvas)
        s.messages.push({ role: 'info', content: '查看本次图表与画布 ›', action: 'canvas' });
    } catch (e) {
      const error = signal.aborted
        ? '已停止；已经确认的操作不会回滚。'
        : e.name === 'TypeError'
          ? '无法连接服务。请检查网络；若浏览器不允许跨域，请使用配套电脑通道或原生工程。'
          : (key ? String(e.message).replaceAll(key, '***') : String(e.message)).slice(0, 280);
      const started = trace.events.some(event=>event.kind==='tool');
      if (!started && s.messages.at(-1) === msg) s.messages.pop();
      finishEvent(trace, signal.aborted ? 'stopped' : 'failed');
      s.messages.push({ role: 'info', content: error, trace });
      if (!started && !$('draft').value) {
        s.draft = text.split('\n[附件：')[0];
        attached = attachNow;
      }
    } finally {
      clearTimeout(deadline);
      finishEvent(trace.events.at(-1), trace.state);
      delete s.pending;
      cancelAnimationFrame(previewFrame);
      previewFrame = 0;
      // Preserve the reader's anchor, expanded steps and table offsets in completed turns.
      const follow = nearBottom();
      preview.remove();
      const failed = s.messages[nextMessage - 1] !== msg;
      if (failed) { submitted.remove(); resetPicker(); }
      preview = null;
      streamingText = '';
      controller.abort();
      busy = false;
      activeAsk?.();
      save();
      for (const entry of s.messages.slice(failed ? nextMessage - 1 : nextMessage)) message(entry);
      if (failed && !$('draft').value) $('draft').value = s.draft || '';
      resize();
      update();
      if (follow) bottom();
      else $('toBottom').hidden = nearBottom();
      offerShare();
    }
    if (planning && trace.state==='done' && !sheet.open) {
      try {
        const steps=A.proposal(s.messages.at(-1).content);
        if (steps) taskPage(steps);
        else toast('未识别到编号步骤，已保留原回复');
      } catch { toast('计划步骤过长，已保留原回复'); }
    }
    return trace;
  }
  $('send').onclick = send;
  $('draft').onkeydown = (e) => {
    if (e.key === 'Enter' && (e.ctrlKey || e.metaKey) && !e.isComposing && !busy) {
      e.preventDefault();
      send();
    }
  };
  // ArkWeb can resize its surface after the focused input was already scrolled
  // into view. Keep the field and its label visible inside the current panel.
  function revealFocusedField() {
    const field = document.activeElement;
    if (!sheet.open || !panel.contains(field) || !field.matches('input:not([type=checkbox]), textarea')) return;
    const frame = panel.getBoundingClientRect();
    const rect = field.getBoundingClientRect();
    const label = field.labels?.[0]?.getBoundingClientRect();
    const top = label && rect.bottom - label.top < frame.height - 12 ? label.top : rect.top;
    if (rect.bottom > frame.bottom - 5 || top < frame.top + 5) {
      panel.scrollTop += top - frame.top - Math.max(5, (frame.height - (rect.bottom - top)) / 2);
    }
  }
  new ResizeObserver(revealFocusedField).observe(panel);
  if (window.visualViewport) {
    const fit = () => {
      if (visualViewport.scale !== 1) return;
      const follow = document.activeElement === $('draft') && nearBottom();
      $('shell').style.height = visualViewport.height + 'px';
      if (follow) bottom();
    };
    visualViewport.addEventListener('resize', fit);
    fit();
  }
  window.addEventListener('pagehide', () => {
    catalogue = null;
    clearPanelTask();
    controller?.abort();
    activeAsk?.();
    globalThis.NovaHost?.studyAISession?.('disable');
    key = keyFor = pair = '';
    abortLocal();
    tokens.clear();
    panel.replaceChildren();
    sheet.close();
    saveDraft();
    update();
  });
  restoreModelKey();
  window.addEventListener('pageshow', (event) => {
    if (event.persisted) { restoreModelKey(); update(); }
  });
  render();
  if (false /*ocr-start*/ && !native && webReader && s.mode !== 'pc') studyRoom('mine');
  else if (false /*trial-start*/ && !native && s.mode !== 'pc') studyRoom();
})();
