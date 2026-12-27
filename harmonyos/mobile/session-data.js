// The text history budget is a local limit, independent of any provider token window.
const historyLimits = Object.freeze({ chars: 96000, turns: 32 });
function metricCount(value) {
  return Number.isSafeInteger(value) && value >= 0 ? value : undefined;
}
function usageSample(event, usage) {
  if (!usage || typeof usage !== 'object') return;
  const set = (key, ...values) => {
    const value = values.map(metricCount).find(n => n !== undefined);
    if (value !== undefined) event[key] = value;
  };
  set('input', usage.prompt_tokens, usage.input_tokens);
  set('output', usage.completion_tokens, usage.output_tokens);
  set('cached', usage.prompt_tokens_details?.cached_tokens, usage.prompt_cache_hit_tokens,
    usage.input_tokens_details?.cached_tokens);
  set('reasoning', usage.completion_tokens_details?.reasoning_tokens, usage.output_tokens_details?.reasoning_tokens);
  set('cacheWrite', usage.prompt_tokens_details?.cache_write_tokens, usage.input_tokens_details?.cache_write_tokens);
  // Some relays supply hits and misses without a prompt total. Never count the cache twice.
  const miss = metricCount(usage.prompt_cache_miss_tokens);
  if (event.input === undefined && miss !== undefined && event.cached !== undefined)
    set('input', miss + event.cached);
}
function sessionMetrics(events) {
  const requests = events.filter(e => e?.kind === 'model');
  const sum = (rows, key) => rows.reduce((total, e) => total + e[key], 0);
  const valid = (e, key) => metricCount(e[key]) !== undefined;
  const counted = (key, rows = requests.filter(e => valid(e, key))) => {
    if (!rows.length) return {};
    return { value: metricCount(sum(rows, key)), partial: rows.length < requests.length };
  };
  const cache = requests.filter(e => valid(e, 'input') && valid(e, 'cached') && e.cached <= e.input);
  const cached = counted('cached', cache);
  const base = sum(cache, 'input');
  const hit = base > 0 && cached.value !== undefined ? { value: cached.value / base, partial: cached.partial } : {};
  const uncached = cached.value !== undefined && !cached.partial ? { value: base - cached.value } : {};
  const timed = requests.filter(e => valid(e, 'output') && e.output > 0 && valid(e, 'duration') && e.duration > 0);
  // Includes request latency, excludes tool and approval time. This is always an estimate.
  const speed = timed.length ? { value: 1000 * sum(timed, 'output') / sum(timed, 'duration'), partial: true } : {};
  return { calls: requests.length, tools: events.filter(e => e?.kind === 'tool').length,
    input: counted('input'), output: counted('output'), cached, hit, uncached,
    reasoning: counted('reasoning'), cacheWrite: counted('cacheWrite'), speed };
}
function measureContext(session, model, limit) {
  const history = conversationHistory(session);
  const chars = history.reduce((n, m) => n + m.content.length, 0);
  const user = history.filter(m => m.role === 'user');
  const writing = user.reduce((n, m) => n + m.content.length, 0);
  const reply = session.messages.findLast(m => m.role === 'assistant');
  const trace = reply?.trace;
  const events = Array.isArray(trace?.events) ? trace.events : [];
  const last = events.findLast(e => e.kind === 'model');
  const input = trace?.model === model ? metricCount(last?.input) : undefined;
  const windowSize = metricCount(limit) || (trace?.model === model ? metricCount(last?.windowSize) : undefined) || undefined;
  return { chars, writing, answers: chars - writing, turns: user.length, input, windowSize,
    fraction: windowSize && input !== undefined ? input / windowSize : undefined,
    cache: sessionMetrics(events).hit };
}
function modelCatalogue(result) {
  const ids = modelIds(result);
  const byId = new Map(result.data.map(m => [m?.id, m]));
  return ids.map(id => {
    const row = byId.get(id);
    return { id, windowSize: metricCount(row.context_window) || metricCount(row.context_length) || undefined };
  });
}
function groupModels(rows, provider) {
  const groups = new Map();
  for (const row of rows) {
    const slash = row.id.indexOf('/');
    const name = slash > 0 && slash < row.id.length - 1 ? row.id.slice(0, slash) : provider;
    if (!groups.has(name)) groups.set(name, []);
    groups.get(name).push(row);
  }
  return groups;
}
// These are release pages, never install candidates. A tag or filename cannot prove the
// bundle ID, signing identity, SDK, platform or ABI of a downloadable package.
function officialReleases(testing, tag) {
  if (typeof testing !== 'boolean' || !/^v\d+\.\d+\.\d+$/.test(tag)) throw Error('版本标签无效');
  const github = 'https://github.com/yan450863-ui/SugarDot/releases';
  if (testing) return [{ name: 'GitHub', url: github }];
  return [
    { name: 'GitHub', url: github + '/tag/' + tag },
    { name: 'AtomGit', url: 'https://atomgit.com/yan450863-ui/sugardot-releases/releases/' + tag },
  ];
}
