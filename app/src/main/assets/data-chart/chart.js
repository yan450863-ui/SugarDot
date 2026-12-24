'use strict';
window.showDataChart = (report, strings, theme) => {
  const get = id => document.getElementById(id);
  const chartTab = get('show-chart'), tableTab = get('show-table'), sort = get('sort');
  const plot = get('plot'), bars = get('bars'), selection = get('selection'), grid = get('grid'), legend = get('legend');
  const previous = get('previous'), next = get('next');
  const { template, columns, rows, series, unit } = report;
  const simpleBar = template === 'bar' && series.length === 1 && rows.every(row => typeof row[1] === 'number' && row[1] >= 0);
  const hasChart = template !== 'table';
  const { dark, ink, muted, edge, surface, accent } = theme;
  const palette = [accent, ...(dark ? ['#65d6b6','#f6c079','#cbadff','#fa9fa9','#a2cceb','#d9de83','#f0a5d6'] : ['#14817a','#a46720','#7856b3','#be5668','#337da2','#75771e','#a34d83'])];
  const root = document.documentElement;
  root.dataset.theme = dark ? 'dark' : 'light';
  for (const role of ['surface', 'ink', 'muted', 'edge', 'soft', 'track', 'accent', 'tint']) root.style.setProperty(`--${role}`, theme[role]);
  const locale = strings.language;
  const percent = new Intl.NumberFormat(locale, { style: 'percent', maximumFractionDigits: 1 });
  const compact = new Intl.NumberFormat(locale, { notation: 'compact', maximumSignificantDigits: 3 });
  const numericColumns = columns.map((_, i) => rows.some(row => typeof row[i] === 'number') && rows.every(row => row[i] == null || typeof row[i] === 'number'));
  const pieMax = template === 'pie' ? Math.max(...rows.map(row => row[1])) : 0;
  const pieWeight = pieMax > 0 ? rows.reduce((sum, row) => sum + row[1] / pieMax, 0) : 0;
  const pieShare = row => pieWeight ? percent.format((row[1] / pieMax) / pieWeight) : percent.format(0);
  const hiddenSeries = new Set();
  let page = 0, mode = hasChart ? 'chart' : 'table', ascending = null, chart, picked = null;
  const trim = (v, max = 18) => { const s = [...String(v)]; return s.length > max ? s.slice(0, max - 1).join('') + '…' : s.join(''); };
  const value = v => v == null ? '—' : String(v);
  const measured = v => `${value(v)}${unit && v != null ? ` ${unit}` : ''}`;
  const create = (tag, text) => { const el = document.createElement(tag); if (text !== undefined) el.textContent = text; return el; };
  const sortIcon = direction => {
    const icon = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    icon.setAttribute('viewBox', '0 0 24 24'); icon.setAttribute('aria-hidden', 'true');
    const path = document.createElementNS(icon.namespaceURI, 'path');
    path.setAttribute('d', direction === null ? 'M4 7h10M4 12h7M4 17h4m15-2-4 4-4-4m4 4V5' : direction ? 'M7 19V5m-4 4 4-4 4 4m3 4h7m-7 5h4' : 'M7 5v14m-4-4 4 4 4-4m3-7h7m-7 5h4');
    path.setAttribute('fill', 'none'); path.setAttribute('stroke', 'currentColor'); path.setAttribute('stroke-width', '2');
    path.setAttribute('stroke-linecap', 'round'); path.setAttribute('stroke-linejoin', 'round'); icon.append(path);
    return icon;
  };
  const detail = (label, reading) => {
    selection.hidden = label == null;
    selection.replaceChildren();
    if (label != null) selection.append(create('span', label), create('strong', reading));
  };
  const paintBars = (visible, all) => {
    const max = all.reduce((high, row) => Math.max(high, row[1]), 0);
    bars.replaceChildren(...visible.map(row => {
      const button = create('button');
      const labels = create('span'); labels.className = 'labels';
      const name = create('span', row[0]);
      name.title = row[0];
      const reading = create('span', measured(row[1])); reading.className = 'bar-value number';
      labels.append(name, reading);
      const track = create('span'); track.className = 'track'; track.setAttribute('aria-hidden', 'true');
      const fill = create('i'); fill.style.width = `${max ? row[1] * 100 / max : 0}%`; track.append(fill);
      button.append(labels, track); button.setAttribute('aria-pressed', String(picked === row));
      button.addEventListener('click', () => {
        picked = picked === row ? null : row;
        for (const item of bars.children) item.setAttribute('aria-pressed', String(picked === row && item === button));
        detail(picked ? row[0] : null, measured(row[1]));
      });
      return button;
    }));
  };
  const paintTable = visible => {
    const head = create('tr');
    columns.forEach((name, i) => {
      const cell = create('th', name); cell.scope = 'col'; cell.classList.toggle('numeric', numericColumns[i]); head.append(cell);
    });
    grid.querySelector('thead').replaceChildren(head);
    grid.querySelector('tbody').replaceChildren(...visible.map(row => {
      const tr = create('tr'); tr.append(...row.map((v, i) => {
        const full = value(v), cell = create('td');
        cell.classList.toggle('numeric', numericColumns[i]);
        if (full.length > 85) {
          const more = create('details'); more.append(create('summary', trim(full, 58)), create('span', full)); cell.append(more);
        } else cell.textContent = full;
        return cell;
      })); return tr;
    }));
  };
  const chooseSlice = index => {
    const previous = picked;
    picked = previous === index ? null : index;
    if (previous !== null) chart.dispatchAction({ type: 'downplay', seriesIndex: 0, dataIndex: previous });
    if (picked !== null) chart.dispatchAction({ type: 'highlight', seriesIndex: 0, dataIndex: picked });
    detail(picked === null ? null : rows[picked][0], picked === null ? '' : `${measured(rows[picked][1])} · ${pieShare(rows[picked])}`);
    [...legend.children].forEach((button, i) => button.setAttribute('aria-pressed', String(i === picked)));
  };
  const paintLegend = () => {
    const pie = template === 'pie';
    legend.hidden = !pie && series.length <= 1;
    legend.classList.toggle('pie', pie);
    if (legend.hidden) return;
    legend.replaceChildren(...(pie ? rows.map(row => row[0]) : series).map((name, i) => {
      const button = create('button'); button.type = 'button'; button.title = name;
      const dot = create('i'); dot.className = 'swatch'; dot.style.setProperty('--series', palette[i]); dot.setAttribute('aria-hidden', 'true');
      const label = create('span', name); label.className = 'legend-name'; button.append(dot, label);
      if (pie) {
        const share = create('span', pieShare(rows[i])); share.className = 'percent number'; button.append(share);
      }
      button.setAttribute('aria-pressed', String(pie ? picked === i : !hiddenSeries.has(name)));
      button.onclick = () => {
        if (pie) return chooseSlice(i);
        if (!hiddenSeries.has(name) && hiddenSeries.size === series.length - 1) return;
        if (hiddenSeries.has(name)) hiddenSeries.delete(name); else hiddenSeries.add(name);
        button.setAttribute('aria-pressed', String(!hiddenSeries.has(name)));
        chart.dispatchAction({ type: hiddenSeries.has(name) ? 'legendUnSelect' : 'legendSelect', name });
        detail(null);
      };
      return button;
    }));
  };
  const paintChart = visible => {
    if (!chart) {
      chart = echarts.init(plot, null, { renderer: 'canvas' });
      new ResizeObserver(() => { if (!plot.hidden) chart.resize(); }).observe(plot);
      chart.on('click', item => {
        if (item.componentType !== 'series') return;
        if (template === 'pie') return chooseSlice(item.dataIndex);
        if (template === 'scatter') detail(`${columns[0]}: ${value(item.value[0])}`, `${columns[1]}: ${measured(item.value[1])}`);
        else detail(`${item.name}${series.length > 1 ? ` · ${item.seriesName}` : ''}`, measured(item.value));
      });
    }
    const common = { animation: false, color: palette, textStyle: { color: ink, fontFamily: 'system-ui' }, aria: { enabled: true } };
    const numeric = { type: 'value', splitNumber: 4, axisLabel: { color: muted, fontSize: 11, formatter: v => Math.abs(v) >= 1000 ? compact.format(v) : String(v) }, splitLine: { lineStyle: { color: edge } } };
    if (template === 'pie') chart.setOption({ ...common, series: [{ type:'pie', radius:['56%','87%'], label:{ show:false }, labelLine:{show:false},
      itemStyle:{ borderColor:surface, borderWidth:1 }, emphasis:{scaleSize:3}, data: visible.map(([name, v]) => ({name, value:pieMax ? v / pieMax : 0})) }] }, true);
    else if (template === 'scatter') chart.setOption({ ...common, grid: { left:52, right:17, top:27, bottom:42 },
      xAxis:{ ...numeric, name:trim(columns[0]), nameLocation:'middle', nameGap:27, scale:true },
      yAxis:{ ...numeric, name:trim(columns[1]), nameTextStyle:{color:muted}, scale:true }, series:[{ type:'scatter', data:visible, symbolSize:9, itemStyle:{opacity:.78} }] }, true);
    else {
      const horizontal = template === 'bar';
      const categories = { type:'category', data:visible.map(row => row[0]), inverse:horizontal,
        axisTick:{show:false}, axisLine:{lineStyle:{color:edge}}, axisLabel:{ color:muted, fontSize:11, hideOverlap:true, margin:8, formatter: v => trim(v, horizontal ? 9 : 8) } };
      const multi = series.length > 1;
      chart.setOption({ ...common, legend:multi ? { show:false, selected:Object.fromEntries(series.map(name => [name, !hiddenSeries.has(name)])) } : undefined,
        grid:{ left:horizontal ? 81 : 52, top:12, right:19, bottom:26 }, xAxis:horizontal ? numeric : categories, yAxis:horizontal ? categories : numeric,
        series:series.map((name,i) => ({ name, type:template, data:visible.map(row => row[i+1]), showSymbol:true, symbolSize:visible.length <= 12 ? 8 : 6,
          lineStyle:{width:2.5}, barMaxWidth:14, connectNulls:false })) }, true);
    }
    chart.resize();
  };
  function draw() {
    const table = mode === 'table';
    const all = ascending === null ? rows : [...rows].sort((a,b) => (a[1] - b[1]) * (ascending ? 1 : -1));
    const pageSize = table ? 5 : simpleBar ? 5 : template === 'bar' ? 8 : all.length;
    const pages = Math.ceil(all.length / pageSize);
    const visible = all.slice(page * pageSize, (page + 1) * pageSize);
    get('visual').hidden = table; grid.hidden = !table; plot.hidden = table || simpleBar; bars.hidden = table || !simpleBar;
    plot.classList.toggle('donut', template === 'pie');
    chartTab.setAttribute('aria-pressed', String(!table)); tableTab.setAttribute('aria-pressed', String(table));
    sort.hidden = !simpleBar || rows.length < 2;
    const sortLabel = ascending === true ? strings.ascending : ascending === false ? strings.descending : strings.sort;
    sort.replaceChildren(sortIcon(ascending), create('span', sortLabel.replace(/\s*[↑↓]$/, '')));
    sort.title = sortLabel; sort.setAttribute('aria-label', sortLabel);
    sort.dataset.active = String(ascending !== null);
    get('pager').hidden = pages <= 1; previous.disabled = page === 0; next.disabled = page >= pages - 1;
    get('page-info').textContent = `${page + 1} / ${pages}`;
    detail(null);
    legend.hidden = true;
    if (table) paintTable(visible);
    else if (simpleBar) paintBars(visible, all);
    else { paintChart(visible); paintLegend(); }
  }
  chartTab.textContent = strings.chart; tableTab.textContent = strings.table;
  grid.setAttribute('tabindex', '0'); grid.setAttribute('aria-label', strings.table);
  document.documentElement.lang = strings.language;
  get('previous').setAttribute('aria-label', strings.previous); get('next').setAttribute('aria-label', strings.next);
  document.querySelector('nav').hidden = !hasChart;
  const counts = [];
  if (report.shown < report.available) counts.push(strings.partial.replace('%1', report.shown).replace('%2', report.available));
  if (report.skippedRows) counts.push(strings.skipped.replace('%1', report.skippedRows));
  get('counts').hidden = !counts.length;
  get('counts').textContent = counts.join(' · ');
  const select = target => { mode = target; page = 0; picked = null; draw(); };
  chartTab.onclick = () => select('chart'); tableTab.onclick = () => select('table');
  sort.onclick = () => { ascending = ascending !== true; page = 0; picked = null; draw(); };
  const changePage = delta => {
    page += delta;
    picked = null;
    draw();
    grid.scrollTop = 0;
    grid.scrollLeft = 0;
    const card = get('card');
    if (card) card.scrollTop = 0;
    if (document.scrollingElement) document.scrollingElement.scrollTop = 0;
  };
  previous.onclick = () => changePage(-1);
  next.onclick = () => changePage(1);
  draw();
  const card = get('card');
  const height = () => Math.ceil(card.getBoundingClientRect().height);
  if (window.chartSize) new ResizeObserver(() => window.chartSize.postMessage(String(height()))).observe(card);
  return height();
};
