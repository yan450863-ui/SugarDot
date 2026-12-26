// The script, v86 and its WebAssembly artifacts are pinned at build time, never taken from a plugin.
const workerSource = 'GUEST_WORKER';
const guestLengths = GUEST_LENGTHS;
const embeddedGuest = EMBEDDED_GUEST;
const hasGuest = () => Boolean(embeddedGuest || globalThis.NovaHost?.guestChunk);
let guestBusy = false;
async function runGuest(language, code, input = '', signal, onProgress = () => {}) {
  if (!hasGuest() || typeof Worker !== 'function' || typeof WebAssembly === 'undefined')
    throw Error('此环境未提供本地虚拟机，请使用完整版或支持 WebAssembly 的原生宿主。');
  if (guestBusy) throw Error('本地虚拟机正在运行');
  if (
    !['bash', 'sh', 'python3'].includes(language) ||
    typeof code !== 'string' ||
    !code.trim() ||
    typeof input !== 'string' ||
    new TextEncoder().encode(code).length > 24576 ||
    new TextEncoder().encode(input).length > 48000
  )
    throw Error('程序最多 24 KiB，输入文件最多 48000 字节');
  signal?.throwIfAborted();
  guestBusy = true;
  let worker, timer, url, abort;
  try {
    onProgress('正在读取本机镜像…');
    const images = {};
    for (const [name, size] of Object.entries(guestLengths)) {
      const bytes = new Uint8Array(size);
      for (let i = 0; i < size; i += 98304) {
        signal?.throwIfAborted();
        const base = embeddedGuest
          ? embeddedGuest[name].slice((i / 3) * 4, ((i + 98304) / 3) * 4)
          : globalThis.NovaHost.guestChunk(name, i);
        const raw = atob(base);
        if (raw.length !== Math.min(size - i, 98304)) throw Error('虚拟机资源不完整：' + name);
        for (let j = 0; j < raw.length; j++) bytes[i + j] = raw.charCodeAt(j);
        if (i % 1572864 === 0) await new Promise((r) => setTimeout(r, 0));
      }
      images[name] = bytes.buffer;
    }
    signal?.throwIfAborted();
    onProgress('正在本机启动 Debian，首次可能需要数十秒…');
    url = URL.createObjectURL(
      new Blob([Uint8Array.from(atob(workerSource), (c) => c.charCodeAt(0))], {
        type: 'text/javascript',
      })
    );
    worker = new Worker(url);
    return await new Promise((resolve, reject) => {
      timer = setTimeout(() => reject(Error('本机启动或运行超时，已销毁临时系统。')), 150000);
      abort = () => reject(new DOMException('本地任务已停止', 'AbortError'));
      signal?.addEventListener('abort', abort, { once: true });
      worker.onmessage = ({ data }) => {
        if (data.state === 'running') onProgress('Debian 已就绪，正在执行…');
        else if (data.error) reject(Error(data.error));
        else if (Number.isInteger(data.exitCode) && typeof data.output === 'string') resolve(data);
      };
      worker.onerror = (e) => {
        e.preventDefault();
        reject(
          Error(
            '本地虚拟机不可用：' + (e.message || '请检查 ArkWeb 的 Worker 和 WebAssembly 支持。')
          )
        );
      };
      worker.postMessage({ images, language, code, input }, Object.values(images));
    });
  } finally {
    clearTimeout(timer);
    if (abort) signal?.removeEventListener('abort', abort);
    worker?.terminate();
    if (url) URL.revokeObjectURL(url);
    guestBusy = false;
  }
}
