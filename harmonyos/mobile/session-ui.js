// Dialog work belongs to the panel that started it, even when the drawer stays open.
let panelCleanup = null;
function clearPanelTask() {
  const teardown = panelCleanup;
  panelCleanup = null;
  teardown?.();
}
sheet.addEventListener('close', () => { if (!sheet.open) clearPanelTask(); });

// Catalogues are transient and scoped to the current endpoint. Opening the picker never
// makes a request. Explicit refresh reads only the model list, without starting a turn.
let catalogue = null;
function rememberCatalogue(target, rows) {
  catalogue = { target, rows };
}
function knownModels() {
  if (s.mode === 'pc' || !hasModelKey() || catalogue?.target !== address()) return [];
  return catalogue.rows;
}
function currentModelWindow() {
  return knownModels().find(row => row.id === db.model)?.windowSize;
}
function providerLabel() {
  if (s.mode === 'pc') return '电脑引擎';
  if (db.magpie) return '喜鹊局域网';
  try { return new URL(db.base).hostname || '兼容接口'; } catch { return '兼容接口'; }
}
function modelPicker(back) {
  if (!hasModelKey() || s.mode === 'pc') return settings();
  if (!show('选择模型')) return;
  sheet.dataset.view = 'picker';
  if (back) { $('panelBack').hidden = false; $('panelBack').onclick = back; }
  const manage = $('manageModels'), confirm = $('applyModel');
  manage.hidden = confirm.hidden = false;
  manage.onclick = () => settings();
  const target = address(), initial = db.model;
  const bar = node('div', null, 'pickerBar', panel);
  const search = node('input', null, '', bar);
  search.type = 'search'; search.placeholder = '搜索供应商或模型';
  search.setAttribute('aria-label', search.placeholder);
  const status = node('small', '', 'pickerStatus', panel);
  status.setAttribute('role', 'status');
  const list = node('div', null, 'modelColumns', panel);
  const rail = node('div', null, 'providerList', list), models = node('div', null, 'modelList', list);
  let draft = initial, group, rows = knownModels(), request;
  if (!rows.length && initial) rows = [{ id: initial }];
  function draw() {
    const term = search.value.toLowerCase().trim();
    const groups = A.groupModels(rows.filter(row => row.id.toLowerCase().includes(term) ||
      providerLabel().toLowerCase().includes(term)), providerLabel());
    if (!groups.has(group)) group = [...groups].find(([, items]) => items.some(row => row.id === draft))?.[0]
      ?? groups.keys().next().value;
    rail.replaceChildren(); models.replaceChildren();
    for (const [name] of groups) {
      const button = btn('', () => { group = name; search.blur(); draw(); }, 'providerTile', rail);
      button.setAttribute('aria-pressed', String(group === name));
      button.setAttribute('aria-label', name); button.title = name;
      node('span', name.slice(0, 1).toUpperCase(), 'providerMark', button).setAttribute('aria-hidden', 'true');
      node('span', name, 'ellipsis', button);
    }
    const options = groups.get(group) || [];
    const eligible = options.some(row => row.id === draft);
    confirm.disabled = !!request || !eligible;
    if (!options.length) note(term ? '没有匹配的模型' : '未返回可用模型', models);
    for (const { id, windowSize } of options) {
      const item = btn('', () => {
        draft = id; search.blur();
        for (const option of models.children) option.setAttribute('aria-pressed', String(item === option));
        confirm.disabled = !!request;
        status.textContent = id;
      }, 'routeTile', models);
      item.setAttribute('aria-pressed', String(id === draft));
      item.setAttribute('aria-label', id); item.title = id;
      node('span', id.startsWith(group + '/') ? id.slice(group.length + 1) : id, '', item);
      if (windowSize) node('small', compactNumber(windowSize), '', item);
      icon(node('i', null, '', item), 'check');
    }
    rail.querySelector('[aria-pressed=true]')?.scrollIntoView({ block: 'nearest' });
    models.querySelector('[aria-pressed=true]')?.scrollIntoView({ block: 'nearest' });
    status.textContent = eligible ? draft : options.length ? '请在右侧选择模型' : '';
  }
  search.oninput = draw;
  if (db.magpie ? lanAvailable : relayCatalogue) {
    const refresh = btn(db.magpie ? '读取喜鹊模型' : '读取模型列表', async () => {
      if (request || target !== address()) return;
      const task = new AbortController();
      request = task; confirm.disabled = refresh.disabled = true;
      status.textContent = '正在读取模型…';
      try {
        const raw = await bridge(db.magpie ? 'magpieModels' : 'modelCatalogue', [target, key], task.signal);
        if (task !== request || !list.isConnected || !sheet.open || address() !== target) return;
        rows = A.modelCatalogue(JSON.parse(raw));
        rememberCatalogue(target, rows);
        updateIndicators();
        request = null; draw();
      } catch (error) {
        if (request !== task) return;
        request = null; draw();
        status.textContent = error instanceof SyntaxError ? '模型列表格式异常' : error.message;
      } finally { refresh.disabled = false; }
    }, 'link', bar);
    panelCleanup = () => { request?.abort(); request = null; };
  }
  confirm.onclick = () => {
    if (confirm.disabled || request || !hasModelKey() || target !== address() || db.model !== initial ||
        !rows.some(row => row.id === draft)) return;
    if (draft !== initial) {
      db.model = draft;
      if (!save()) { db.model = initial; return; }
      globalThis.NovaHost?.studyAISession?.('disable');
      update();
    }
    if (back) back(); else sheet.close();
  };
  draw();
}
function updateIndicators() {
  const permission = $('permission');
  permission.dataset.mode = s.mode;
  const name = labels[s.mode] + (db.safeMode && s.mode !== 'pc' ? ' · 扩展已暂停' : '');
  permission.title = name;
  permission.setAttribute('aria-label', '工作权限 · ' + name);
  const control = $('context');
  control.hidden = s.mode === 'pc';
  if (control.hidden) return;
  const data = A.measureContext(s, db.model, currentModelWindow());
  const ring = control.firstElementChild;
  ring.style.setProperty('--used', Math.min(1, data.fraction || 0) * 100 + '%');
  ring.textContent = data.fraction === undefined ? '?' : Math.min(100,
    Math.max(data.fraction > 0 ? 1 : 0, Math.floor(data.fraction * 100)));
  control.title = '上次请求上下文 · ' + percent(data.fraction);
  control.setAttribute('aria-label', control.title);
}
function contextCard(detail = false) {
  const data = A.measureContext(s, db.model, currentModelWindow());
  const card = node('section', null, 'usageCard contextCard', panel);
  const model = btn('', () => modelPicker(detail ? contextPage : openWorkspace), 'workModel', card);
  node('small', hasModelKey() ? providerLabel() : '模型服务', 'ellipsis', model);
  node('strong', $('route').textContent, '', model);
  icon(node('i', null, '', model), 'down');
  const row = node('div', null, 'contextPair', card);
  for (const [label, value, partial] of [['上次请求上下文', data.fraction, false],
    ['最近回复缓存命中', data.cache.value, data.cache.partial]]) {
    const block = node('div', null, '', row);
    node('small', label, '', block);
    node('strong', (partial ? '≈' : '') + percent(value), '', block);
    const track = node('div', null, 'metricTrack', block);
    if (Number.isFinite(value)) node('i', null, '', track).style.width = Math.min(value, 1) * 100 + '%';
  }
  const detailLine = node('div', null, 'contextCaption', card);
  node('small', '输入 / 模型窗口', '', detailLine);
  node('small', compactNumber(data.input) + ' / ' + compactNumber(data.windowSize) + ' token', '', detailLine);
  const head = node('div', null, 'contextTitle', card);
  node('small', '本机历史 · ' + data.turns + ' / ' + A.historyLimits.turns + ' 轮', '', head);
  node('small', data.chars.toLocaleString('zh-CN') + ' / 96,000 字符', '', head);
  const grid = node('div', null, 'contextGrid', card);
  grid.setAttribute('role','img');
  grid.setAttribute('aria-label', '提问 ' + data.writing + ' 字符，回复 ' + data.answers + ' 字符');
  // One continuous character scale, with no minimum fill or fabricated token counts.
  for (let i = 0; i < 40; i++) {
    const cell = node('i', null, '', grid);
    const fill = n => Math.min(100, Math.max(0, n * 4000 / A.historyLimits.chars - i * 100)) + '%';
    cell.style.setProperty('--question', fill(data.writing));
    cell.style.setProperty('--pct', fill(data.chars));
  }
  const key = node('div', null, 'mapKey', card);
  node('small', '提问 ' + data.writing.toLocaleString('zh-CN'), '', key);
  node('small', '回复 ' + data.answers.toLocaleString('zh-CN'), '', key);
  if (detail) {
    note('上下文取当前模型最近一次回复的最后一笔输入。模型未提供窗口或用量时显示 ?。本机历史只计算对话文字，按完整轮次保留。');
  }
}
function contextPage() {
  if (!show('上下文')) return;
  sheet.dataset.view = 'context';
  contextCard(true);
  btn('查看工作台', openWorkspace, 'link');
}
$('context').onclick = contextPage;
function usageGrid(events, parent) {
  const stats = usageStats(events, true);
  const grid = node('div', null, 'usageGrid', parent);
  for (const [name, value] of [['输入', stats.input], ['输出', stats.output], ['缓存读取', stats.cached],
    ['缓存命中', stats.hit], ['未缓存', stats.uncached], ['缓存写入', stats.cacheWrite],
    ['推理', stats.reasoning], ['速度', stats.speed], ['模型请求', stats.calls || '?'], ['工具调用', stats.calls ? stats.tools : '?']]) {
    const item = node('div', null, '', grid);
    node('small', name, '', item);
    node('strong', value, '', item);
  }
}
function usageCard(events, last) {
  const card = node('section', null, 'usageCard', panel);
  const title = node('div', null, 'workHeading', card);
  node('strong', '用量信息', '', title);
  btn('查看用量日历', usagePage, 'link', title);
  const tabs = node('div', null, 'segmented', card);
  const content = node('div', null, '', card);
  function select(index) {
    for (const tab of tabs.children) tab.setAttribute('aria-pressed', String(tab === tabs.children[index]));
    content.replaceChildren();
    usageGrid(index === 0 ? events : last?.trace?.events || [], content);
  }
  btn('本次会话', () => select(0), '', tabs);
  if (last) btn('最近回复', () => select(1), '', tabs);
  else tabs.hidden = true;
  select(0);
}
function usageDetails(trace) {
  if (!show('本轮用量')) return;
  sheet.dataset.view = 'usage';
  const card = node('section', null, 'usageCard', panel);
  if (trace?.model) node('strong', trace.model, 'pathLabel', card);
  usageGrid(trace?.events || [], card);
  note('输入和输出以 token 计。速度按模型请求耗时计算，含等待首字的时间。≈ 表示估算或部分统计，? 表示未提供。');
}
function readOnlyFiles(prefix = '', filter = '') {
  if (!projectPage('工作区文件', prefix ? () => readOnlyFiles(prefix.split('/').slice(0, -2).join('/') +
    (prefix.split('/').length > 2 ? '/' : '')) : openWorkspace)) return;
  const header = node('div', null, 'workHeading', panel);
  node('strong', prefix || '当前会话', 'pathLabel', header);
  node('small', '只读', '', header);
  const search = field('查找文件', filter, 'search');
  const list = grouped();
  function draw() {
    list.replaceChildren();
    const term = search.value.trim().toLowerCase();
    const folders = new Set();
    const entries = [];
    for (const file of s.files) {
      if (!file.name.startsWith(prefix)) continue;
      const name = file.name.slice(prefix.length);
      if (term && !name.toLowerCase().includes(term)) continue;
      if (!term && name.includes('/')) folders.add(name.split('/')[0] + '/');
      else entries.push({ name, file });
    }
    for (const name of [...folders].sort()) panelLink(name, 'grid', () => readOnlyFiles(prefix + name), list);
    for (const { name, file } of entries.sort((a, b) => a.name.localeCompare(b.name, 'zh-CN'))) {
      panelLink(name, 'paper', () => {
        if (!projectPage('文件预览', () => readOnlyFiles(prefix, term))) return;
        const row = node('div', null, 'workHeading', panel);
        node('strong', file.name, 'pathLabel', row);
        btn('复制', () => copy(file.text), 'link', row);
        node('small', '只读 · ' + file.text.length + ' 字符', '', panel);
        node('pre', file.text, 'textPreview', panel);
      }, list, file.text.length + ' 字符');
    }
    if (!list.childElementCount) note(term ? '没有匹配的文件' : '工作区暂无文件。输入栏的 ＋ 可导入或新建文件。', list);
  }
  search.oninput = draw;
  draw();
}
// Start at a screen edge. Ignore text selection, vertical scrolls, multi-touch and controls.
let edgeStart;
main.addEventListener('touchstart', event => {
  edgeStart = null;
  if (event.touches.length !== 1 || sheet.open || busy || activeAsk ||
      event.target.closest('button, input, textarea, pre, table, a, summary, [role=slider]')) return;
  const touch = event.touches[0];
  if (touch.clientX < 26 || touch.clientX > innerWidth - 26) edgeStart = touch;
}, { passive: true });
main.addEventListener('touchcancel', () => { edgeStart = null; });
main.addEventListener('touchend', event => {
  const start = edgeStart, end = event.changedTouches[0];
  edgeStart = null;
  if (!start || !end || start.identifier !== end.identifier || event.touches.length || !getSelection()?.isCollapsed) return;
  const dx = end.clientX - start.clientX;
  if (Math.abs(dx) < 70 || Math.abs(dx) < Math.abs(end.clientY - start.clientY) * 2) return;
  if (start.clientX < 26 && dx > 0) openHistory();
  if (start.clientX > innerWidth - 26 && dx < 0) openWorkspace();
}, { passive: true });
