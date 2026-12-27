// Keep request bodies, credentials and tool arguments out of the inline reply summary.
const traceStates = {
  running: '进行中', done: '已完成', stopped: '已停止', failed: '失败', interrupted: '已中断',
};
function elapsed(ms) {
  if (!Number.isFinite(ms) || ms < 0) return '—';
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
async function trackedCall(trace, req, signal) {
  const event = startEvent(trace, 'model', '模型请求');
  try {
    const message = await modelCall(req, signal, previewText, usage => {
      const count = value => Number.isSafeInteger(value) && value >= 0 ? value : undefined;
      // Usage is sometimes split across multiple SSE frames, including an empty final one.
      event.input = count(usage.prompt_tokens ?? usage.input_tokens) ?? event.input;
      event.output = count(usage.completion_tokens ?? usage.output_tokens) ?? event.output;
      event.cached = count(usage.prompt_tokens_details?.cached_tokens ?? usage.prompt_cache_hit_tokens ?? usage.input_tokens_details?.cached_tokens) ?? event.cached;
      if (event.cached > event.input) delete event.cached;
    });
    signal.throwIfAborted();
    finishEvent(event, 'done');
    return message;
  } catch (error) {
    finishEvent(event, signal.aborted ? 'stopped' : 'failed');
    throw error;
  }
}
function compactNumber(value) {
  if (!Number.isFinite(value)) return '—';
  const unit = value >= 1e6 ? 1e6 : value >= 1e3 ? 1e3 : 1;
  return String(+(value / unit).toFixed(1)) + (unit === 1 ? '' : unit === 1e3 ? 'K' : 'M');
}
function usageStats(requests) {
  const total = (items, key) => items.reduce((sum, e) => sum + e[key], 0);
  const value = key => {
    const items = requests.filter(e => e[key] !== undefined);
    if (!items.length) return '—';
    return (items.length === requests.length ? '' : '≈') + compactNumber(total(items, key));
  };
  const cache = requests.filter(e => e.input > 0 && e.cached !== undefined);
  const hit = cache.length ? (cache.length === requests.length ? '' : '≈') +
    +(total(cache, 'cached') * 100 / total(cache, 'input')).toFixed(1) + '%' : '—';
  const timed = requests.filter(e => e.output > 0 && e.duration > 0);
  const speed = timed.length ? '≈' + (1000 * total(timed, 'output') / total(timed, 'duration')).toFixed(1) : '—';
  return { input: value('input'), output: value('output'), hit, speed };
}
function usageLine(trace) {
  const requests = trace.events.filter(e => e.kind === 'model');
  if (!requests.length) return '';
  const { input, output, hit, speed } = usageStats(requests);
  return '↑ ' + input + '　↓ ' + output + '　命中 ' + hit + '　' + speed + ' token/s';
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
