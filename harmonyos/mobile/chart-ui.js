function drawChart(report) {
  const { template, columns, rows, title, unit, shown, available, skippedRows } = report;
  node('h3', title + (unit ? ' · ' + unit : ''), '', panel);
  const colors = [
    '#1c6bda',
    '#168a7f',
    '#a071df',
    '#e3903c',
    '#de6075',
    '#587e9c',
    '#567f37',
    '#935942',
  ];
  const add = (tag, attrs, parent) => {
    const e = document.createElementNS(svgNS, tag);
    for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, String(v));
    parent.append(e);
    return e;
  };
  if (template !== 'table') {
    const svg = add('svg', { viewBox: '0 0 352 224' }, node('div', null, 'diagram', panel));
    const label = (x, y, t, anchor = 'middle') => {
      add('text', { x, y, 'text-anchor': anchor, 'font-size': 11, fill: 'var(--text)' }, svg).textContent =
        t;
    };
    if (template === 'pie') {
      const total = rows.reduce((n, r) => n + r[1], 0);
      let a = 0;
      for (const [i, r] of rows.entries()) {
        let part = (100 * r[1]) / total;
        add(
          'circle',
          {
            cx: 104,
            cy: 110,
            r: 61,
            pathLength: 100,
            fill: 'none',
            stroke: colors[i],
            'stroke-width': 38,
            'stroke-dasharray': `${part} ${100 - part}`,
            'stroke-dashoffset': -a,
            transform: 'rotate(-90 104 110)',
          },
          svg
        );
        a += part;
        add('circle', { cx: 202, cy: 28 + i * 23, r: 4, fill: colors[i] }, svg);
        label(213, 32 + i * 23, String(r[0]).slice(0, 7) + ' ' + part.toFixed(1) + '%', 'start');
      }
    } else {
      const values = rows.flatMap((row) => row.slice(1)).filter(Number.isFinite),
        low = Math.min(0, ...values),
        high = Math.max(0, ...values),
        range = high - low || 1;
      const y = (v) => 180 - ((v - low) / range) * 152;
      const step = 280 / rows.length;
      const xs = rows.map((r) => r[0]),
        left = template === 'scatter' ? Math.min(...xs) : 0,
        right = template === 'scatter' ? Math.max(...xs) : 0;
      const x = (i) =>
        template === 'scatter'
          ? 54 + (280 * (xs[i] - left)) / (right - left || 1)
          : 54 + step * (i + 0.5);
      for (let i = 0; i <= 4; i++) {
        const v = low + (i * range) / 4;
        add('line', { x1: 54, x2: 334, y1: y(v), y2: y(v), stroke: '#d5dfee' }, svg);
        label(49, y(v) + 3, Number(v.toPrecision(3)), 'end');
      }
      add('line', { x1: 54, x2: 334, y1: y(0), y2: y(0), stroke: '#8696af' }, svg);
      for (let j = 1; j < columns.length; j++) {
        const color = colors[j - 1];
        let last = null;
        for (const [i, row] of rows.entries()) {
          const v = row[j];
          if (!Number.isFinite(v)) {
            last = null;
            continue;
          }
          const px = x(i),
            py = y(v);
          if (template === 'bar') {
            const width = (0.78 * step) / (columns.length - 1);
            add(
              'rect',
              {
                x: px - 0.39 * step + (j - 1) * width,
                y: Math.min(y(0), py),
                width,
                height: Math.abs(y(0) - py),
                rx: 1,
                fill: color,
              },
              svg
            );
          } else {
            if (last && template === 'line')
              add(
                'line',
                { x1: last[0], y1: last[1], x2: px, y2: py, stroke: color, 'stroke-width': 2 },
                svg
              );
            add('circle', { cx: px, cy: py, r: 3, fill: color }, svg);
            last = [px, py];
          }
        }
      }
      if (template === 'scatter') {
        label(54, 201, left);
        label(332, 201, right);
      } else
        rows.forEach((r, i) => {
          if (i % Math.ceil(rows.length / 4) === 0) label(x(i), 201, String(r[0]).slice(0, 5));
        });
      columns.slice(1).forEach((t, i) => {
        const span = node('span', '● ' + t + '  ', 'legend', panel);
        span.style.color = colors[i];
      });
    }
  }
  const wrap = node('div', null, 'tableWrap', panel),
    tbl = node('table', null, '', wrap);
  for (const [idx, r] of [columns, ...rows].entries()) {
    const tr = node('tr', null, '', tbl);
    for (const v of r) node(idx ? 'td' : 'th', v ?? '—', '', tr);
  }
  note(`显示 ${shown} / ${available} 条，跳过 ${skippedRows} 条。`);
  btn('导出图表数据', () => exportText('chart.json', JSON.stringify(report, null, 2)), 'link');
}
