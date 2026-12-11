const tasksUrl = 'https://www.workbuddy.cn/openapi/v2/tasks';
const knownStatuses = new Set(['creating', 'idle', 'planning', 'working', 'pending', 'completed', 'failed', 'archived', 'deleted']);
const maxResponse = 256 * 1024;
export class WorkBuddyError extends Error {
  constructor(code, message) { super(message); this.name = 'WorkBuddyError'; this.code = code; }
}

function requestError(status, create) {
  if (status === 401 || status === 403) return new WorkBuddyError('authorization', 'WorkBuddy 未授权或权限不足，请检查官方应用授权。');
  if (status === 404 && !create) return new WorkBuddyError('task_not_found', '任务不存在，或不属于当前授权账号。');
  if (status === 429 && !create) return new WorkBuddyError('rate_limited', '查询过于频繁，稍后再查。');
  if (create && (status >= 500 || status === 429 || status === 408)) {
    return new WorkBuddyError('creation_unknown', '提交结果未确认。先在 WorkBuddy 查看，勿直接重发。');
  }
  return new WorkBuddyError('request_rejected', 'WorkBuddy 拒绝了请求（HTTP ' + status + '）。');
}

function taskId(value) {
  if (typeof value !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(value)) {
    throw new WorkBuddyError('invalid_task', '任务 ID 格式无效。');
  }
  return value;
}

function result(body, requestedId) {
  const id = taskId(body?.task_id);
  if ((requestedId && requestedId !== id) || typeof body.status !== 'string') throw new Error('invalid task response');
  const status = body.status.toLowerCase();
  return { taskId: id, status: knownStatuses.has(status) ? status : 'unknown' };
}

async function readJson(res) {
  if (!res.body) throw new Error('missing body');
  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let total = 0;
  let data = '';
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) return JSON.parse(data + decoder.decode());
      total += value.byteLength;
      if (total > maxResponse) throw new Error('oversized response');
      data += decoder.decode(value, { stream: true });
    }
  } finally { await reader.cancel().catch(() => {}); }
}

export function createClient({ accessToken, fetchImpl = globalThis.fetch, timeoutMs = 15_000 } = {}) {
  async function request(url, args, lifetime, id) {
    const token = (typeof accessToken === 'function' ? accessToken() : accessToken)?.trim();
    if (!token || token.length > 8192 || /[\s\u0000-\u001f\u007f]/.test(token)) {
      throw new WorkBuddyError('authorization', '未配置 WorkBuddy 官方 Open API 用户授权，请在 Magpie 宿主配置。');
    }
    const create = args !== undefined;
    const deadline = AbortSignal.timeout(timeoutMs);
    const signal = lifetime ? AbortSignal.any([deadline, lifetime]) : deadline;
    if (signal.aborted) throw new WorkBuddyError('cancelled', '调用已取消，未提交请求。');
    try {
      const res = await fetchImpl(url, {
        redirect: 'error', signal, method: create ? 'POST' : 'GET',
        headers: { Authorization: 'Bearer ' + token, Accept: 'application/json', ...(create ? { 'Content-Type': 'application/json' } : {}) },
        ...(create ? { body: JSON.stringify(args) } : {}),
      });
      if (!res.ok) {
        await res.body?.cancel().catch(() => {});
        throw requestError(res.status, create);
      }
      return result(await readJson(res), id);
    } catch (error) {
      if (error instanceof WorkBuddyError && error.code !== 'invalid_task') throw error;
      if (create) throw new WorkBuddyError('creation_unknown', '提交结果未确认。先在 WorkBuddy 查看，勿直接重发。');
      if (lifetime?.aborted) throw new WorkBuddyError('cancelled', '查询已取消。');
      throw new WorkBuddyError('query_failed', '未能读取 WorkBuddy 任务状态，请稍后再查。');
    }
  }
  return {
    create(input, signal) {
      const { prompt, name } = input ?? {};
      if (typeof prompt !== 'string' || !prompt.trim() || prompt.length > 8000 ||
          (name !== undefined && (typeof name !== 'string' || !name.trim() || name.length > 100))) {
        throw new WorkBuddyError('invalid_input', '请输入任务内容，标题最多 100 字。');
      }
      return request(tasksUrl, { prompt: prompt.trim(), ...(name ? { name: name.trim() } : {}) }, signal);
    },
    status(id, signal) {
      const key = taskId(id);
      return request(tasksUrl + '/' + encodeURIComponent(key), undefined, signal, key);
    },
  };
}
