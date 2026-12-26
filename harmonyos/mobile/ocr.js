// Untrusted image data never becomes code. No CDN, remote recognition service or persistent store.
const studyBytes = OCR_LENGTHS;
const embeddedOCR = OCR_EMBED;
const engineSource = 'OCR_WORKER';
const exampleCard = 'data:image/png;base64,OCR_SAMPLE';
const studyEdition = native && globalThis.NovaHost?.studyBackend?.();
const portableOCR = studyEdition === 'worker';
const partnerBall = studyEdition === 'partner';
const strictBall = studyEdition === 'direct' || partnerBall;
const webReader = !!embeddedOCR || portableOCR;
async function readStudyAsset(name, signal) {
  const size = studyBytes[name],
    out = new Uint8Array(size);
  for (let pos = 0; pos < size; pos += 98304) {
    signal.throwIfAborted();
    const chunk = embeddedOCR
      ? embeddedOCR[name].slice((pos / 3) * 4, ((pos + 98304) / 3) * 4)
      : globalThis.NovaHost.guestChunk(name, pos);
    const raw = atob(chunk);
    if (raw.length !== Math.min(size - pos, 98304)) throw Error('识字资源不完整。');
    for (let j = 0; j < raw.length; j++) out[pos + j] = raw.charCodeAt(j);
    if (pos % 786432 === 0) await new Promise((resolve) => setTimeout(resolve, 0));
  }
  return out.buffer;
}
function selectStudyImage(signal) {
  return new Promise((resolve) => {
    const picker = node('input');
    picker.type = 'file';
    picker.multiple = true;
    picker.accept = 'image/jpeg,image/png,image/webp';
    picker.onchange = () => resolve(Array.from(picker.files || []));
    picker.oncancel = () => resolve(null);
    signal.addEventListener('abort', () => resolve(null), { once: true });
    picker.click();
  });
}
async function readStudyImage(file, signal, progress) {
  signal.throwIfAborted();
  if (!file) return;
  if (!file.size || file.size > 8 * 1024 * 1024) throw Error('请选择 8 MB 以内的清晰截图。');
  const signature = new Uint8Array(await file.slice(0, 12).arrayBuffer());
  if (
    !(signature[0] === 255 && signature[1] === 216 && signature[2] === 255) &&
    !(signature[0] === 137 && signature[1] === 80 && signature[2] === 78 && signature[3] === 71) &&
    !(signature[0] === 82 && signature[1] === 73 && signature[8] === 87 && signature[9] === 69)
  )
    throw Error('仅支持 JPG、PNG、WebP 图片。');
  if (
    typeof Worker !== 'function' ||
    typeof WebAssembly === 'undefined' ||
    typeof createImageBitmap !== 'function'
  )
    throw Error('当前浏览器不支持离线识字，可改用粘贴文字。');
  progress('正在本机处理图片…');
  let bmp;
  try {
    bmp = await createImageBitmap(file);
  } catch {
    throw Error('无法解码，请换一张截图。');
  }
  let width, height, gray;
  const canvas = node('canvas');
  try {
    signal.throwIfAborted();
    if (bmp.width * bmp.height > 24000000 || Math.min(bmp.width, bmp.height) < 30)
      throw Error('图片尺寸不适合识字，请先裁出题目。');
    const scale = Math.min(
      2,
      2400 / Math.max(bmp.width, bmp.height),
      Math.sqrt(3500000 / (bmp.width * bmp.height)),
      Math.max(1, 1800 / bmp.width)
    );
    width = canvas.width = Math.max(1, Math.round(bmp.width * scale));
    height = canvas.height = Math.max(1, Math.round(bmp.height * scale));
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = '#fff';
    ctx.fillRect(0, 0, width, height);
    ctx.drawImage(bmp, 0, 0, width, height);
    const rgba = ctx.getImageData(0, 0, width, height).data;
    gray = new Uint8Array(width * height);
    let total = 0;
    for (let j = 0, k = 0; j < gray.length; j++, k += 4) {
      gray[j] = (rgba[k] * 77 + rgba[k + 1] * 150 + rgba[k + 2] * 29) >> 8;
      total += gray[j];
    }
    if (total < gray.length * 108) for (let j = 0; j < gray.length; j++) gray[j] = 255 - gray[j];
  } finally {
    bmp.close();
    canvas.width = canvas.height = 1;
  }
  progress('正在本机识别中文…');
  const wasm = await readStudyAsset('reader.wasm', signal),
    lang = await readStudyAsset('chi_sim.traineddata', signal);
  signal.throwIfAborted();
  const url = URL.createObjectURL(
    new Blob([Uint8Array.from(atob(engineSource), (c) => c.charCodeAt(0))], {
      type: 'text/javascript',
    })
  );
  let worker, timeout, abort;
  try {
    worker = new Worker(url);
    return await new Promise((resolve, reject) => {
      abort = () => reject(new DOMException('停止', 'AbortError'));
      signal.addEventListener('abort', abort, { once: true });
      timeout = setTimeout(() => reject(Error('识别超时，请裁出题目后再试。')), 60000);
      worker.onerror = () => reject(Error('本机识字启动失败，请换浏览器或粘贴文字。'));
      worker.onmessage = ({ data }) => {
        if (typeof data.text !== 'string' || !data.text.trim() || data.text.length > 12000)
          return reject(
            Error(
              data.error === 'empty'
                ? '没有识别到清晰文字，请换一张截图。'
                : '识字失败，请检查文件或粘贴文字。'
            )
          );
        resolve(data.text.replace(/([\u4e00-\u9fff]) +(?=[\u4e00-\u9fff])/g, '$1'));
      };
      worker.postMessage({ gray: gray.buffer, width, height, wasm, lang }, [
        gray.buffer,
        wasm,
        lang,
      ]);
    });
  } finally {
    clearTimeout(timeout);
    if (abort) signal.removeEventListener('abort', abort);
    worker?.terminate();
    URL.revokeObjectURL(url);
  }
}
async function readStudyGroup(files, signal, progress) {
  signal.throwIfAborted();
  if (!files?.length) return;
  if (files.length > 10 || files.reduce((n, f) => n + f.size, 0) > 16777216)
    throw Error('一次最多选 10 张，总大小不超过 16 MB。');
  const texts = [];
  for (const [index, file] of files.entries()) {
    signal.throwIfAborted();
    const prefix = files.length > 1 ? `第 ${index + 1}/${files.length} 张 · ` : '';
    try {
      texts.push(await readStudyImage(file, signal, (t) => progress(prefix + t)));
    } catch (error) {
      if (signal.aborted) throw error;
      throw Error(prefix + error.message);
    }
    if (texts.join('\n\n').length > 12000) throw Error('识别结果超过 12000 字，请分组识别。');
  }
  return texts.join('\n\n');
}
async function loadStudyText(action, signal, progress) {
  if (action === 'sample')
    return readStudyImage(
      new Blob([Uint8Array.from(atob(exampleCard.split(',')[1]), (c) => c.charCodeAt(0))], {
        type: 'image/png',
      }),
      signal,
      progress
    );
  if (!native) return readStudyGroup(await selectStudyImage(signal), signal, progress);
  if (!portableOCR) return bridge('studyControl', [action], signal);
  const blocks = [];
  let length = 0;
  const expected = await bridge('studyControl', [action], signal, (block) => {
    length += block.length;
    if (length <= 16777216) blocks.push(block);
  });
  if (expected === '' && length === 0) return '';
  const sizes = action === 'batch' ? JSON.parse(expected) : [Number(expected)];
  if (
    !Array.isArray(sizes) ||
    !sizes.length ||
    sizes.length > 10 ||
    sizes.some((s) => !Number.isSafeInteger(s) || s < 1 || s > 4194304) ||
    length > 16777216 ||
    sizes.reduce((n, v) => n + v, 0) !== length
  )
    throw Error('图片传输不完整，请重试。');
  const blob = new Blob(blocks);
  blocks.length = 0;
  let start = 0;
  return readStudyGroup(
    sizes.map((size) => {
      const img = blob.slice(start, start + size);
      start += size;
      return img;
    }),
    signal,
    progress
  );
}
