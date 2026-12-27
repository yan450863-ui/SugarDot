// Included in the private UI scope by build.mjs. No credentials or model calls here.
function panelLink(text, glyph, click, parent = panel, detail = '') {
  const row = btn('', click, 'panelLink', parent);
  icon(node('i', null, 'tileIcon', row), glyph);
  const labels = node('span', null, 'linkText', row);
  node('span', text, '', labels);
  if (detail) node('small', detail, 'ellipsis', labels);
  icon(node('i', null, 'endMark', row), 'next');
  return row;
}
function grouped() {
  return node('div', null, 'linkGroup', panel);
}
function openChild(action, back) {
  return () => {
    const scroll = panel.scrollTop;
    const side = sheet.dataset.side;
    action();
    if (!sheet.open || sheet.classList.contains('studySheet') || sheet.classList.contains('companionSheet')) return;
    if (side) sheet.dataset.side = side;
    $('panelBack').hidden = false;
    $('panelBack').onclick = () => { back(); panel.scrollTop = scroll; };
  };
}
function readableTime(stamp) {
  if (!stamp) return '';
  const t = new Date(stamp), today = new Date();
  return t.toDateString() === today.toDateString()
    ? t.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false })
    : (t.getMonth() + 1) + ' 月 ' + t.getDate() + ' 日';
}
function openHistory() {
  if (!show('会话')) return;
  sheet.dataset.view = 'history';
  sheet.dataset.side = 'left';
  const bar = node('div', null, 'searchBox', panel);
  icon(node('i', null, '', bar), 'search');
  const search = node('input', null, '', bar);
  search.type = 'search';
  search.placeholder = '搜索标题、消息和草稿';
  search.setAttribute('aria-label', '搜索会话');
  const start = btn('', () => create(), 'startChat', panel);
  icon(node('i', null, '', start), 'edit');
  node('span', '新对话', '', start);
  const list = node('div', null, 'historyList', panel);
  const items = db.sessions.slice().sort((a, b) => (b.updatedAt || 0) - (a.updatedAt || 0));
  const draw = () => {
    const term = search.value.trim().toLocaleLowerCase();
    list.replaceChildren();
    for (const item of items) {
      const has = (text) => text?.toLocaleLowerCase().includes(term);
      if (term && !has(item.title) && !has(item.draft) && !item.messages.some(m => has(m.content))) continue;
      const row = node('div', null, 'row sessionRow' + (s === item ? ' current' : ''), list);
      const open = btn('', () => switchTo(item), 'sessionTitle', row);
      const title = item.messages.length ? item.title : item.draft?.trim() || item.notebook?.trim() || item.title;
      node('span', title, 'ellipsis', open);
      node('small', [item.draft ? '草稿' : labels[item.mode], readableTime(item.updatedAt)].filter(Boolean).join(' · '), '', open);
      if (s === item) open.setAttribute('aria-current', 'true');
      const remove = btn('', async () => {
        if (!(await ask('删除本地会话？', '会话、草稿、笔记、画布和本地工作区文件将一起删除。电脑上的项目和记录需单独删除。', null, '删除', '取消'))) return;
        const prior = db.sessions;
        const current = s;
        db.sessions = prior.filter(v => v !== item);
        if (!db.sessions.length) db.sessions.push(fresh(s.mode));
        if (s === item) s = db.sessions[0];
        if (!save()) { db.sessions = prior; s = current; return; }
        localStorage.removeItem(draftKey(item));
        if (item === current) attached = null;
        sheet.close();
        render();
      }, 'removeChat circle', row);
      remove.setAttribute('aria-label', '删除会话 ' + title.slice(0, 32));
      icon(remove, 'trash');
    }
    if (!list.childElementCount) note('没有找到符合条件的会话', list);
  };
  search.oninput = draw;
  draw();
  const links = grouped();
  panelLink('模型与隐私', 'shield', openChild(settings, openHistory), links);
  if (s.messages.length) panelLink('导出当前对话', 'paper', () => exportText('SugarDot.md',
    s.messages.map(m => '## ' + (m.role === 'user' ? '我' : '小点') + '\n\n' + m.content).join('\n\n')), links, 'Markdown');
}
$('history').onclick = openHistory;

function notebook() {
  if (!show('会话笔记')) return;
  const noteArea = field('只保存在当前会话，不会发送给模型。', s.notebook || '', 'textarea');
  noteArea.placeholder = '下一步准备做什么？';
  noteArea.maxLength = 16000;
  noteArea.classList.add('notebook');
  btn('保存笔记', () => {
    const old = s.notebook;
    s.notebook = noteArea.value.trim();
    s.updatedAt = Date.now();
    if (!save()) { s.notebook = old; return; }
    $('panelBack').click();
  }, 'primary');
}
const nightPreference = matchMedia('(prefers-color-scheme: dark)');
nightPreference.addEventListener('change', appearance);
function appearance() {
  const theme = ['light', 'dark'].includes(db.theme) ? db.theme : 'system';
  document.documentElement.dataset.theme = theme;
  document.documentElement.dataset.palette = theme === 'system' ? (nightPreference.matches ? 'dark' : 'light') : theme;
}
function conversationStats() {
  const turns = s.messages.filter(m => Array.isArray(m.trace?.events));
  const requests = turns.flatMap(m => m.trace.events.filter(e => e.kind === 'model'));
  if (!requests.length) return;
  const stats = usageStats(requests);
  const card = node('section', null, 'usageCard', panel);
  const title = node('div', null, 'row', card);
  node('strong', '本次会话', '', title);
  node('small', requests.length + ' 次模型请求', '', title);
  const metrics = node('div', null, 'metrics', card);
  for (const [name, value] of [['输入 token', stats.input], ['输出 token', stats.output], ['缓存命中', stats.hit]]) {
    const item = node('div', null, '', metrics);
    node('small', name, '', item);
    node('strong', value, '', item);
  }
}
function openWorkspace() {
  if (!show('工作台')) return;
  sheet.dataset.view = 'workspace';
  sheet.dataset.side = 'right';
  conversationStats();
  const current = grouped();
  const go = action => openChild(action, openWorkspace);
  panelLink('会话笔记', 'note', go(notebook), current, s.notebook ? '已保存' : '仅本地');
  panelLink('工作区文件', 'paper', go(files), current, s.files.length + ' 个文件');
  if (s.mode !== 'pc') {
    panelLink('会话画布', 'flow', go(() => $('canvas').click()), current);
  }
  const tools = grouped();
  panelLink('模型与隐私', 'shield', go(settings), tools, hasModelKey() ? $('route').textContent : '待配置');
  if (s.mode !== 'pc') {
    panelLink('长期记忆', 'star', go(memory), tools);
    panelLink('工具与扩展', 'bolt', go(extensions), tools);
  }
  node('h3', '外观', '', panel);
  const group = node('div', null, 'segmented', panel);
  const options = [['system', '跟随系统'], ['light', '浅色'], ['dark', '夜间']];
  for (const [value, label] of options) {
    const option = btn(label, () => {
      db.theme = value;
      appearance();
      save();
      for (const other of group.children) other.setAttribute('aria-pressed', String(other === option));
    }, '', group);
    option.setAttribute('aria-pressed', String(document.documentElement.dataset.theme === value));
  }
  node('p', 'SugarDot · 鸿蒙版 ' + buildVersion, 'version', panel);
}
$('workspace').onclick = openWorkspace;
appearance();
