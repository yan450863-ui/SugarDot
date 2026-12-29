// Keep request bodies, credentials and tool arguments out of the inline reply summary.
const traceStates = {
  running: '进行中', done: '已完成', stopped: '已停止', failed: '失败', interrupted: '已中断',
};
function elapsed(ms) {
  if (!Number.isFinite(ms) || ms < 0) return '?';
  return ms < 1000 ? Math.round(ms) + ' ms' : (ms / 1000).toFixed(1) + ' 秒';
}
function traceSummary(trace) {
  const tools = trace.events.filter(e => e.kind === 'tool').length;
  return [tools ? tools + ' 次工具' : '', elapsed(trace.duration)].filter(Boolean).join(' · ');
}
function finishEvent(event, state) {
  if (event?.state !== 'running') return;
  event.state = state;
  event.duration = Math.max(0, Date.now() - event.start);
}
function startEvent(trace, kind, name) {
  const event = { kind, name, state: 'running', start: Date.now() };
  trace.events.push(event);
  return event;
}
async function trackedCall(trace, req, signal, reading=false) {
  const event = startEvent(trace, 'model', reading?'图片代读':'模型请求');
  try {
    const limit = !reading && currentModelWindow();
    if (limit) event.windowSize = limit;
    const message = await modelCall(req, signal, reading?()=>{}:previewText, usage => A.usageSample(event, usage));
    signal.throwIfAborted();
    finishEvent(event, 'done');
    return message;
  } catch (error) {
    finishEvent(event, signal.aborted ? 'stopped' : 'failed');
    throw error;
  }
}
function compactNumber(value) {
  if (!Number.isFinite(value)) return '?';
  const unit = value >= 1e6 ? 1e6 : value >= 1e3 ? 1e3 : 1;
  return String(+(value / unit).toFixed(1)) + (unit === 1 ? '' : unit === 1e3 ? 'K' : 'M');
}
function percent(ratio) {
  if (!Number.isFinite(ratio)) return '?';
  return ratio > 0 && ratio < .001 ? '<0.1%' : +(ratio * 100).toFixed(1) + '%';
}
function usageStats(events, exact = false) {
  const values = A.sessionMetrics(events);
  const format = (key, render = exact ? n => n.toLocaleString('zh-CN') : compactNumber) => {
    const item = values[key];
    if (!Number.isFinite(item.value)) return '?';
    return (item.partial ? '≈' : '') + render(item.value);
  };
  return { input: format('input'), output: format('output'), cached: format('cached'),
    hit: format('hit', percent), uncached: format('uncached'), reasoning: format('reasoning'),
    cacheWrite: format('cacheWrite'), speed: format('speed', n => n.toFixed(1) + ' token/s'),
    calls: values.calls, tools: values.tools };
}
function replyUsage(trace, parent) {
  const events = Array.isArray(trace?.events) ? trace.events : [];
  const stats = usageStats(events);
  const line = btn('', () => usageDetails(trace), 'usageLine', parent);
  const values = [['输入', stats.input], ['输出', stats.output], ['命中', stats.hit], ['速度', stats.speed]];
  for (const [label, value] of values) {
    const item = node('span', null, '', line);
    node('small', label, '', item);
    node('strong', value, '', item);
  }
  line.setAttribute('aria-label', '本轮用量 · ' + values.map(row => row.join(' ')).join('，'));
}
function progressRow(trace, parent) {
  const row = node('div', null, 'progressRow', parent);
  const status = btn('', toggle, 'progressButton', row);
  status.dataset.state = trace.state;
  node('strong', traceStates[trace.state] || '本轮回复', '', status);
  node('small', traceSummary(trace), '', status);
  if (!trace.events.length) { status.disabled = true; return; }
  const action = node('span', '展开', '', status);
  icon(node('i', null, '', status), 'down');
  status.setAttribute('aria-expanded', 'false');
  const list = node('ol', null, 'progressSteps', row);
  list.hidden = true;
  function toggle() {
    if (!list.childElementCount) {
      for (const event of trace.events) {
        const step = node('li', null, '', list);
        step.dataset.state = event.state;
        node('span', Object.hasOwn(operations, event.name) ? operations[event.name] : event.name, '', step);
        node('small', [traceStates[event.state], elapsed(event.duration)].filter(Boolean).join(' · '), '', step);
      }
    }
    list.hidden = !list.hidden;
    action.textContent = list.hidden ? '展开' : '收起';
    status.setAttribute('aria-expanded', String(!list.hidden));
  }
}
