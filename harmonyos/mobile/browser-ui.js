// Public webpages open only after a tap, in a different ArkWeb controller without NovaHost.
function viewWeb(value) {
  const url = A.sourceUrl(value);
  if (!url) return toast('只支持不带账号、端口的公开 HTTPS 网页。');
  if (!native || typeof NovaHost.openPage !== 'function') return toast('当前环境没有鸿蒙网页组件，可复制链接。');
  try { if (NovaHost.openPage(url.href)) return; } catch { /* Leave the address available to copy. */ }
  toast('无法打开网页，请核对地址。');
}
function browserPage(initial = '') {
  if (!show('浏览器')) return;
  sheet.dataset.view = 'browser';
  const input = field('网页地址', initial, 'url');
  input.placeholder = 'https://';
  input.maxLength = 2048;
  input.autocapitalize = 'none';
  const address = () => {
    const value = input.value.trim();
    return value && !value.includes(':') ? 'https://' + value : value;
  };
  const actions = node('div', null, 'releaseActions', panel);
  btn('浏览网页', () => viewWeb(address()), 'primary', actions);
  btn('复制链接', () => {
    const url = A.sourceUrl(address());
    if (url) copy(url.href); else toast('请输入有效的 HTTPS 地址。');
  }, 'item', actions);
  input.onkeydown = e => { if (!e.isComposing && e.key === 'Enter') viewWeb(address()); };
  const sources = [...new Map(s.messages.flatMap(m => Array.isArray(m.sources) ? m.sources : [])
    .filter(row => A.sourceUrl(row?.url)).map(row => [row.url, row])).values()].slice(-8).reverse();
  if (sources.length) {
    node('h3', '本次会话的来源', '', panel);
    const links = grouped();
    for (const { url, title } of sources) {
      const address = A.sourceUrl(url);
      panelLink(title || address.hostname, 'web', () => browserPage(address.href), links, address.hostname);
    }
  }
  note('独立浏览网页，不向网站提供会话、模型密钥或工作区文件。');
}
$('browser').onclick = () => browserPage();

// Release navigation deliberately has no installer, asset picker or arbitrary repository field.
function releasePage() {
  if (!projectPage('版本与更新', openWorkspace)) return;
  const card = node('section', null, 'usageCard', panel);
  node('strong', 'SugarDot ' + buildVersion + '（' + buildCode + '）', '', card);
  node('small', platformLabel || '平台信息不可用', 'releasePlatform', card);
  const channel = node('div', null, 'segmented', panel);
  const box = node('div', null, 'releaseBox', panel);
  function display(testing) {
    for (const tab of channel.children) tab.setAttribute('aria-pressed', String(tab === channel.children[Number(testing)]));
    box.replaceChildren();
    const tag = 'v' + buildVersion;
    node('h3', testing ? '测试版 · 仅 GitHub' : '正式版 · ' + tag, '', box);
    const links = node('div', null, 'linkGroup', box);
    for (const release of A.officialReleases(testing, tag)) {
      panelLink(release.name, 'web', () => viewWeb(release.url), links,
        testing ? '查看预发布记录' : '查看此版本');
    }
    const text = node('p', '在发布页查看版本说明。此客户端不下载或安装更新包。', 'note', box);
    if (github) {
      const check = btn('查询 GitHub 版本', async () => {
        const task = new AbortController();
        panelCleanup = () => task.abort();
        check.disabled = true;
        text.textContent = '正在读取公开版本…';
        try {
          const result = await github({ repo: 'yan450863-ui/SugarDot', channel: testing ? 'recent' : 'stable' }, task.signal);
          if (task.signal.aborted || !check.isConnected) return;
          const release = testing ? result.recent.find(item => item.prerelease) : result;
          text.textContent = release ? 'GitHub ' + (testing ? '测试版 ' : '正式版 ') + release.tag +
            ' · 仅供查阅，未验证可安装的鸿蒙包。' : '最近五个公开版本中没有测试版。';
        } catch (error) {
          if (!task.signal.aborted) text.textContent = error.message;
        } finally { if (!task.signal.aborted) check.disabled = false; }
      }, 'link', box);
    }
  }
  if (buildChannel === 'preview') channel.hidden = true;
  else for (const [index, title] of ['正式版', '测试版'].entries())
    btn(title, () => { clearPanelTask(); display(Boolean(index)); }, '', channel);
  display(buildChannel === 'preview');
  note('Android APK 无法用于鸿蒙。HAP 需要匹配平台、应用标识、架构和签名。');
}
