function csv(text) {
  const rows = [];
  let row = [],
    v = '',
    quote = false,
    closed = false;
  text = text.replace(/^\ufeff/, '');
  const push = () => {
    if (row.length >= 64) throw Error('最多 64 列');
    row.push(v);
    v = '';
    closed = false;
  };
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (quote) {
      if (c === '"') {
        if (text[i + 1] === '"') {
          v += '"';
          i++;
        } else {
          quote = false;
          closed = true;
        }
      } else v += c;
      continue;
    }
    if (c === ',') push();
    else if (c === '\n' || c === '\r') {
      if (row.length || v || closed) {
        push();
        rows.push(row);
        row = [];
      }
      if (c === '\r' && text[i + 1] === '\n') i++;
    } else if (c === '"' && !v && !closed) quote = true;
    else if (closed || c === '"') throw Error('CSV 引号不匹配');
    else v += c;
  }
  if (quote) throw Error('CSV 引号未闭合');
  if (row.length || v || closed) {
    push();
    rows.push(row);
  }
  return rows;
}
function registerCharts(tools, session, opts, confirm, find) {
  const table = (source) => {
    const file = find(source);
    if (!file || !source.toLowerCase().endsWith('.csv')) throw Error('请先导入 UTF-8 CSV 文件');
    return chartEngine.tabular(csv(file.text));
  };
  tools.set('inspect_data_table', {
    name: 'inspect_data_table',
    description: 'Inspect CSV column IDs, labels and types without returning individual rows.',
    parameters: { type: 'object', properties: { source: { type: 'string' } }, required: ['source'] },
    execute: async (a) => {
      const data = table(a.source);
      await confirm('向模型发送 CSV 表头和列类型？', a.source, false);
      return { columns: data.columns, rowCount: data.rows.length };
    },
  });
  tools.set('generate_data_chart', {
    name: 'generate_data_chart',
    description:
      'Generate and display a chart from an inspected CSV file or inline observed data, never invent data. Use column IDs c1, c2 etc.',
    parameters: chartEngine.schema,
    execute: async (args) => {
      if (!!args.source === !!args.data) throw Error('请选择一个 CSV 文件或内联数据');
      const data = args.source
        ? table(args.source)
        : chartEngine.tabular([args.data.headers, ...args.data.rows]);
      const report = chartEngine.result(data, args);
      if (new TextEncoder().encode(JSON.stringify(report)).length > 240 * 1024) throw Error('图表过大');
      await confirm(
        '保存图表并将摘要返回模型？',
        report.title +
          ' · ' +
          (args.source || '内联数据') +
          '\n' +
          JSON.stringify(report.rows.slice(0, 6))
      );
      session.charts ??= [];
      session.charts.push(report);
      opts.save();
      return {
        title: report.title,
        shown: report.shown,
        available: report.available,
        skipped: report.skippedRows,
        columns: report.columns,
        summary: report.rows.slice(0, 6),
      };
    },
  });
}
