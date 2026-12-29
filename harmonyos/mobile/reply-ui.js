// Parse the 4.1 reply protocol as data. Never insert model HTML, CSS, scripts or URLs.
function inlineText(text, parent) {
  for (const part of text.split(/(\*\*[^*\n]+\*\*|\x60[^\x60\n]+\x60|\[[^\]\n]{1,160}\]\(https:\/\/[^()\s]{1,2048}\))/gi)) {
    if (part.length > 4 && part.startsWith('**') && part.endsWith('**')) node('strong', part.slice(2,-2), '', parent);
    else if (part.length > 2 && part.charCodeAt(0) === 96 && part.charCodeAt(part.length - 1) === 96)
      node('code', part.slice(1,-1), '', parent);
    else if (part.startsWith('[') && part.endsWith(')') && part.includes('](')) {
      const split=part.indexOf(']('), url=A.sourceUrl(part.slice(split+2,-1));
      if (!url) {parent.append(document.createTextNode(part));continue;}
      node('span',part.slice(1,split),'',parent);
      const source=btn(url.hostname.replace(/^www\./,''),()=>browserPage(url.href),'sourceChip',parent);
      source.setAttribute('aria-label','查看来源 '+url.hostname);source.title=url.href;
    } else parent.append(document.createTextNode(part));
  }
}
// Parse only structural Markdown. Model text always enters the DOM through text nodes.
function tableCells(source) {
  const cells = [];
  let text = '', inCode = false;
  const line = source.trim();
  for (let i = line.startsWith('|') ? 1 : 0; i < line.length; i++) {
    const c = line[i];
    if (c === '\\' && line[i + 1] === '|') { text += '|'; i++; continue; }
    if (c.charCodeAt(0) === 96) inCode = !inCode;
    if (c === '|' && !inCode) {
      cells.push(text.trim());
      text = '';
    } else text += c;
  }
  if (text || !line.endsWith('|')) cells.push(text.trim());
  return cells;
}
function markdownText(source, parent) {
  const lines = source.replaceAll('\r\n', '\n').split('\n');
  let paragraph, list;
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (!line.trim()) { paragraph = list = null; continue; }
    if (line.includes('|') && lines[i + 1]?.includes('|') && /^[\s:|-]+$/.test(lines[i + 1])) {
      const header = tableCells(line), divider = tableCells(lines[i + 1]);
      if (header.length && header.length === divider.length && divider.every(v => /^:?-{1,}:?$/.test(v))) {
        const wrap = node('div', null, 'replyTable', parent);
        const table = node('table', null, '', wrap);
        const head = node('thead', null, '', table), body = node('tbody', null, '', table);
        const drawRow = (values, isHeader) => {
          const row = node('tr', null, '', isHeader ? head : body);
          values.forEach((value, col) => {
            const cell = node(isHeader ? 'th' : 'td', null, '', row);
            if (isHeader) cell.scope = 'col';
            const rule = divider[col] || '';
            if (rule.endsWith(':')) cell.style.textAlign = rule.startsWith(':') ? 'center' : 'right';
            inlineText(value, cell);
          });
        };
        drawRow(header, true);
        i++;
        while (lines[i + 1]?.includes('|')) drawRow(tableCells(lines[++i]), false);
        paragraph = list = null;
        continue;
      }
    }
    const heading = line.match(/^(#{1,6})\s+(.+)$/);
    const item = line.match(/^\s{0,3}(\d+[.)]|[*+-])\s+(.+)$/);
    if (heading) {
      inlineText(heading[2], node('h' + Math.min(6, heading[1].length + 1), null, 'replyHeading', parent));
      paragraph = list = null;
    } else if (item) {
      const tag = item[1].length === 1 ? 'ul' : 'ol';
      if (list?.localName !== tag) {
        list = node(tag, null, 'replyList', parent);
        if (tag === 'ol') list.start = parseInt(item[1], 10);
      }
      inlineText(item[2], node('li', null, '', list));
      paragraph = null;
    } else {
      list = null;
      if (!paragraph) paragraph = node('p', null, 'replyText', parent);
      else paragraph.append(document.createTextNode('\n'));
      inlineText(line, paragraph);
    }
  }
}
function replyVisual(block, destination) {
  const text = (v, max = 80) => typeof v === 'string' && v.trim() && v.length <= max;
  if (!block || typeof block !== 'object' || !text(block.fallback, 320) || (block.version ?? 1) !== 1) return false;
  const { type, items, title, unit = '' } = block;
  const card = node('section', null, 'visualCard');
  card.setAttribute('aria-label', block.fallback);
  if (text(title)) node('strong', title, '', card);
  if (type === 'canvas') {
    if (!text(block.region, 48)) return false;
    const scene = new Map();
    for (const event of s.canvas) {
      if (event.type === A.canvasPlugin.canvasEvent && event.data.region === block.region)
        A.canvasPlugin.restorePatch(scene, event.data);
    }
    const region = scene.get(block.region);
    if (!region?.elements.size) return false;
    draw({ elements: [...region.elements.values()] }, card);
    btn('查看画布 · 修订 ' + region.revision, () => $('canvas').click(), 'link', card);
  } else {
    const limit = new Map([['bars',12],['progress',8],['metrics',6],['trend',24],['steps',6]]).get(type);
    if (!limit || !Array.isArray(items) || !items.length || items.length > limit ||
        typeof unit !== 'string' || unit.length > 16) return false;
    if (type === 'steps') {
      if (items.length < 2 || items.some(i => !text(i?.title) || (i.text && !text(i.text, 180)))) return false;
      const steps = node('ol', null, 'stepList', card);
      for (const item of items) {
        const row = node('li', item.title, '', steps);
        if (item.text) node('small', item.text, '', row);
      }
    } else {
      const x = block.encoding?.x ?? 'label', y = block.encoding?.y ?? 'value';
      if (!text(x) || !text(y)) return false;
      const rows = items.map(i => ({ label: i?.[x], value: i?.[y], unit: i?.unit ?? unit }));
      if (rows.some(r => !text(r.label) || !Number.isFinite(r.value) || Math.abs(r.value) > 1e15 ||
          typeof r.unit !== 'string' || r.unit.length > 16 ||
          (['bars','progress'].includes(type) && r.value < 0) || (type === 'progress' && r.value > 100))) return false;
      if (['green','purple','orange'].includes(block.theme?.accent)) card.dataset.accent = block.theme.accent;
      const top = Math.max(...rows.map(r => r.value));
      if (type === 'trend') {
        if (rows.length < 2) return false;
        const low = Math.min(...rows.map(r => r.value));
        const summary=node('div',null,'datum',card);
        node('span',rows[0].label+' → '+rows.at(-1).label,'',summary);
        node('strong',String(rows.at(-1).value)+rows.at(-1).unit,'',summary);
        const svg = document.createElementNS(svgNS, 'svg');
        svg.setAttribute('viewBox', '0 0 300 100');
        svg.setAttribute('role','img');
        svg.setAttribute('aria-label',rows.map(r=>r.label+' '+r.value+r.unit).join('，'));
        const line = document.createElementNS(svgNS, 'polyline');
        line.setAttribute('points', rows.map(({ value }, i) =>
          (4 + 292*i/(rows.length-1)) + ',' + (top === low ? 50 : 94-88*(value-low)/(top-low))).join(' '));
        svg.append(line);
        card.append(svg);
      }
      const container = type === 'trend' ? node('details', null, '', card) : card;
      if (type === 'trend') node('summary', rows[0].label + ' → ' + rows.at(-1).label + ' · ' + rows.length + ' 个数据点', '', container);
      for (const r of rows) {
        const row = node('div', null, 'datum', container);
        node('span', r.label, '', row);
        node('strong', String(r.value) + (r.unit || (type === 'progress' ? '%' : '')), '', row);
        if (type === 'bars' || type === 'progress') {
          const bar = node('div', null, 'meter', row);
          node('div', null, '', bar).style.width = (type === 'progress' ? r.value : 100 * r.value / (top || 1)) + '%';
        }
      }
    }
  }
  node('p', block.fallback, 'note', card);
  destination.append(card);
  return true;
}
function renderReply(content, parent) {
  let visuals = 0;
  const parts = content.split(/\x60{3}/);
  parts.forEach((part, i) => {
    if (i % 2 === 0) { markdownText(part, parent); return; }
    if (i + 1 < parts.length && /^sugardot-visual[ \t]*\r?\n/.test(part) && part.length <= 8224) {
      let block;
      try { block = JSON.parse(part.slice(part.indexOf('\n') + 1)); } catch {}
      if (typeof block?.fallback === 'string' && block.fallback.trim() && block.fallback.length <= 320) {
        const display = target => {
          try { if (replyVisual(block, target)) return; } catch {}
          node('p', block.fallback, 'note', target);
        };
        if (++visuals <= 3) display(parent);
        else {
          const more = node('details', null, 'moreVisual', parent);
          node('summary', '查看图表 ' + visuals, '', more);
          more.addEventListener('toggle', () => display(more), { once: true });
        }
        return;
      }
    }
    const code = part.replace(/^[\w.+-]*\r?\n/, '');
    if (/^(diff|patch)\r?\n/.test(part)) {
      const changes = node('details', null, 'fileChanges', parent);
      node('summary', '查看代码变更', '', changes);
      node('pre', code, '', changes);
    } else {
      const block=node('div',null,'codeBox',parent);
      const bar=node('div',null,'codeHeader',block);
      node('small',part.match(/^([\w.+-]{1,28})\r?\n/)?.[1] || '代码','',bar);
      btn('复制代码',()=>copy(code),'link',bar);
      node('pre',code,'',block);
    }
  });
}
