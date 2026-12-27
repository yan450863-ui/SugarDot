import { asset } from '@kit.AssetStoreKit';
import { BusinessError, deviceInfo } from '@kit.BasicServicesKit';
import { ScreenInput } from './ScreenInput';
import { common } from '@kit.AbilityKit';
import { webview } from '@kit.ArkWeb';
import { http } from '@kit.NetworkKit';
import { fileIo, picker } from '@kit.CoreFileKit';
import { util } from '@kit.ArkTS';

import { companionWindow } from './CompanionWindow';
import { studyBall } from './StudyBall';
import { StudyDirect } from './StudyDirect';
import { studyReader } from './StudyReader';
import { inbox } from './ShareInbox';
import { openPanel } from './Panels';

// The external reader never shares the trusted resource:// document or its host proxy.
export function isWebAddress(address: string): boolean {
  if (!address || address.length > 2048 || /[\u0000-\u0020\u007f\\]/.test(address)) return false;
  const match = /^https:\/\/((?:[a-z0-9][a-z0-9-]{0,62}\.)+[a-z]{2,63})(?:[/?#]|$)/i.exec(address);
  return !!match && !/\.(local|internal|localhost|lan|home|onion)$/i.test(match[1]);
}

// Parse the same narrow endpoint format as the trusted settings form. No DNS or redirect hops.
function magpieEndpoint(url: string): boolean {
  const parts = /^https?:\/\/((?:[0-9]{1,3}\.){3}[0-9]{1,3}):([1-9][0-9]{0,4})\/v1\/chat\/completions$/.exec(url);
  if (!parts || Number(parts[2]) > 65535) return false;
  const ip = parts[1].split('.').map((v: string): number => Number(v));
  if (ip.join('.') !== parts[1] || ip.some((v: number): boolean => v > 255)) return false;
  return ip[0] === 10 || (ip[0] === 172 && ip[1] >= 16 && ip[1] <= 31) || (ip[0] === 192 && ip[1] === 168);
}
function modelEndpoint(url: string): boolean {
  return url.length <= 1024 && (/^https:\/\/[a-zA-Z0-9.-]+(:[0-9]{1,5})?(\/[a-zA-Z0-9_~%.:-]+)*\/chat\/completions$/.test(url) || magpieEndpoint(url));
}

interface McpMessage {
  jsonrpc: string;
  method: string;
}
class McpReply {
  status: number = 0;
  session: string = '';
  body: string = '';
}
class Selection {
  name: string = '';
  text: string = '';
  image: string = '';
}

// No general filesystem or command API is exposed to the page. Only system pickers return URIs.
export class NovaHost {
  private browse?: (address: string) => void;
  private product: string = 'HarmonyOS';
  private context?: common.UIAbilityContext;
  private web: webview.WebviewController;
  private requests: Map<string, http.HttpRequest> = new Map();
  private releaseResumeAt: number = 0;
  private codec: util.Base64Helper = new util.Base64Helper();
  private active: boolean = false;

  private shot: string = '';
  private studyJobs: Set<string> = new Set();
  private guest?: Uint8Array;
  private guestName: string = '';
  private pickerOpen: boolean = false;

  constructor(web: webview.WebviewController) {
    this.web = web;
  }
  bindBrowser(product: string, browse: (address: string) => void): void {
    this.product = product;
    this.browse = browse;
  }
  platformLabel(): string {
    if (!this.active) return '';
    return this.product + ' · ' + (deviceInfo.abiList || '?') + ' · API ' + deviceInfo.sdkApiVersion;
  }
  openPage(address: string): boolean {
    if (!this.active || !this.browse || !isWebAddress(address)) return false;
    this.browse(address);
    return true;
  }
  attach(context: common.UIAbilityContext): void {
    this.context = context;
    this.active = true;
  }
  pageReady(): void {
    studyBall.bind((state: string) => {
      if (this.active)
        this.web.runJavaScript(`window.onStudyState(${JSON.stringify(state)})`).catch(() => {});
    });
    companionWindow.bind((floating: boolean) => {
      if (!floating && this.shot) {
        this.reply(this.shot, false, '已离开悬浮窗，截图已取消。');
        this.shot = '';
      }
      if (this.active)
        this.web.runJavaScript(`window.onCompanionMode(${floating})`).catch(() => {});
    });
    inbox.bind(() => {
      if (this.active) this.web.runJavaScript('window.onSharedTextReady()').catch(() => {});
    });
  }
  takeSharedText(): string {
    return this.active ? inbox.take() : '';
  }
  shutdown(): void {
    this.browse = undefined;
    this.studyJobs.clear();
    studyBall.unbind();
    studyBall.disableAI();
    companionWindow.unbind();
    this.shot = '';
    inbox.unbind();
    this.active = false;
    this.guest = undefined;
    this.requests.forEach((request: http.HttpRequest) => {
      request.destroy();
    });
    this.requests.clear();
  }
  private valid(id: string): boolean {
    return this.active && /^[a-f0-9-]{36}$/.test(id);
  }
  private reply(id: string, ok: boolean, data: string): void {
    if (!this.valid(id)) return;
    const code: string = `window.onSugarReply(${JSON.stringify(id)},${ok},${JSON.stringify(data)})`;
    this.web.runJavaScript(code).catch(() => {});
  }
  studyAvailability(): string {
    return this.active ? studyBall.availability() : 'unknown';
  }
  studyBackend(): string {
    return studyReader.webOCR ? 'worker' : ScreenInput.directOnly ? StudyDirect.edition : 'system';
  }
  private async sendStudyImage(id: string, value: string): Promise<number> {
    // The chunks end on complete base64 quanta. The final reply gives decoded byte lengths.
    const size = value.length;
    if (!size || size % 4 !== 0 || size > 5592408) throw new Error('image size');
    for (let offset = 0; offset < size; offset += 131072) {
      if (!this.active || !this.studyJobs.has(id)) throw new Error('cancel');
      const chunk = value.slice(offset, offset + 131072);
      await this.web.runJavaScript(
        `window.onSugarChunk(${JSON.stringify(id)},${JSON.stringify(chunk)})`
      );
    }
    return (size / 4) * 3 - (value.endsWith('==') ? 2 : value.endsWith('=') ? 1 : 0);
  }
  private async deliverStudy(id: string, action: string, value: string): Promise<void> {
    if (!this.studyJobs.has(id)) return;
    let result = value;
    if (studyReader.webOCR && value && (action === 'take' || action === 'file')) {
      result = String(await this.sendStudyImage(id, value));
    }
    if (this.studyJobs.delete(id)) this.reply(id, true, result);
  }
  private async readStudyBatch(context: common.UIAbilityContext, id: string): Promise<string> {
    const dialog = new picker.DocumentViewPicker(context);
    const options = new picker.DocumentSelectOptions();
    options.maxSelectNumber = 10;
    options.fileSuffixFilters = ['练习截图|.png,.jpg,.jpeg,.webp'];
    const uris = await dialog.select(options);
    if (!uris.length || uris.length > 10) throw new Error('count');
    const texts: string[] = [];
    const sizes: number[] = [];
    let total = 0;
    for (const uri of uris) {
      if (!this.active || !this.studyJobs.has(id)) throw new Error('cancel');
      const file = await fileIo.open(uri, fileIo.OpenMode.READ_ONLY);
      let data: ArrayBuffer;
      try {
        const size = (await fileIo.stat(file.fd)).size;
        total += size;
        if (size <= 0 || size > 4194304 || total > 16777216) throw new Error('size');
        data = new ArrayBuffer(size);
        if ((await fileIo.read(file.fd, data)) !== size) throw new Error('short read');
      } finally {
        await fileIo.close(file);
      }
      if (!this.active || !this.studyJobs.has(id)) throw new Error('cancel');
      const value = await studyReader.read(data);
      if (studyReader.webOCR) sizes.push(await this.sendStudyImage(id, value));
      else {
        texts.push(value);
        if (texts.join('\n\n').length > 12000) throw new Error('length');
      }
    }
    return studyReader.webOCR ? JSON.stringify(sizes) : texts.join('\n\n');
  }
  // Separate local-only assets for compatible providers and the LAN gateway.
  // The page can check, replace or erase the credential; it cannot read it back.
  private assetQuery(url: string): asset.AssetMap {
    const query: asset.AssetMap = new Map();
    query.set(asset.Tag.ALIAS, new util.TextEncoder().encodeInto(magpieEndpoint(url) ? 'sugardot.magpie.v1' : 'sugardot.model.v1'));
    return query;
  }
  private readModelKey(url: string): string {
    const query = this.assetQuery(url);
    query.set(asset.Tag.RETURN_TYPE, asset.ReturnType.ALL);
    const results = asset.querySync(query);
    if (results.length !== 1) return '';
    const endpoint = results[0].get(asset.Tag.DATA_LABEL_CRITICAL_1) as Uint8Array;
    const secret = results[0].get(asset.Tag.SECRET) as Uint8Array;
    if (!endpoint || !secret) return '';
    const decoder = util.TextDecoder.create('utf-8', { fatal: true });
    if (decoder.decodeToString(endpoint) !== url) return '';
    return decoder.decodeToString(secret);
  }
  private requestKey(url: string, supplied: string): string {
    if (supplied) return supplied;
    try { return this.readModelKey(url); } catch (_) { return ''; }
  }
  modelKey(action: string, url: string, value: string): string {
    if (!this.active || !this.context) return 'error';
    try {
      if (!modelEndpoint(url)) return 'error';
      if (action === 'clear') {
        studyBall.disableAI();
        asset.removeSync(this.assetQuery(url));
        return 'empty';
      }
      if (action === 'status') return this.readModelKey(url) ? 'ready' : 'empty';
      if (action !== 'save' || !/^[!-~]{1,1024}$/.test(value)) return 'error';
      const attrs = this.assetQuery(url);
      const encoder = new util.TextEncoder();
      attrs.set(asset.Tag.SECRET, encoder.encodeInto(value));
      attrs.set(asset.Tag.DATA_LABEL_CRITICAL_1, encoder.encodeInto(url));
      attrs.set(asset.Tag.ACCESSIBILITY, asset.Accessibility.DEVICE_UNLOCKED);
      attrs.set(asset.Tag.SYNC_TYPE, asset.SyncType.NEVER);
      attrs.set(asset.Tag.CONFLICT_RESOLUTION, asset.ConflictResolution.OVERWRITE);
      asset.addSync(attrs);
      studyBall.disableAI();
      return this.readModelKey(url) === value ? 'ready' : 'error';
    } catch (e) {
      if (action !== 'save' && (e as BusinessError).code === asset.ErrorCode.NOT_FOUND) return 'empty';
      return 'error';
    }
  }
  // Only the foreground, user-confirmed start path supplies a one-session model configuration.
  studyDirectStatus(): string {
    if (!this.active || !this.context || studyReader.webOCR) return 'unsupported';
    return StudyDirect.status(this.context.abilityInfo.bundleName);
  }
  studyAISession(action: string): boolean {
    if (!this.active) return false;
    if (action === 'disable') studyBall.disableAI();
    if (action === 'direct') return studyBall.source() === 'direct';
    if (action === 'vision') return studyBall.source() === 'vision' || studyBall.source() === 'visionFast';
    if (action === 'visionFast') return studyBall.source() === 'visionFast';
    if (action === 'shared') return studyBall.source() === 'share';
    if (action === 'search') return studyBall.searching();
    return studyBall.smart();
  }
  studyBeginAI(id: string, url: string, key: string, model: string, input: string, search: boolean): void {
    if (!this.context || !this.valid(id) || this.studyJobs.has(id)) return;
    if (ScreenInput.directOnly && input !== 'direct') {
      this.reply(id, false, '此版本仅支持点球直读。');
      return;
    }
    const credential = this.requestKey(url, key);
    if (this.pickerOpen || this.shot || studyReader.webOCR || !url || !credential || !model ||
      !['direct', 'share', 'screen', 'vision', 'visionFast'].includes(input) ||
      ((input === 'vision' || input === 'visionFast') && search) || typeof search !== 'boolean') {
      this.reply(id, false, '请检查模型设置并结束其他识图任务。');
      return;
    }
    this.studyJobs.add(id);
    studyBall.start(this.context, url, credential, model, input, search).then(() => {
      if (this.studyJobs.delete(id)) this.reply(id, true, studyBall.status());
    }).catch((err: Error) => {
      if (!this.studyJobs.delete(id)) return;
      if (input === 'direct') {
        const message = /^(直读|请检查识题模型)/.test(err.message) ? err.message : '请检查闪控球权限。';
        this.reply(id, false, message + '没有启动截图。');
        return;
      }
      this.reply(id, false, input === 'share' ? '分享模式未就绪，请检查模型、消息订阅和闪控球权限。无需截图权限。' : '请检查模型设置、闪控球与截屏授权。');
    });
  }
  studyControl(id: string, action: string): void {
    if (!this.context || !this.valid(id)) return;
    if (this.studyJobs.has(id)) return;
    if (ScreenInput.directOnly && (action === 'start' || action === 'take')) {
      this.reply(id, false, '此版本仅支持点球直读。');
      return;
    }
    this.studyJobs.add(id);
    this.studyRequest(this.context, action, id)
      .then((value: string) => this.deliverStudy(id, action, value))
      .catch((err: Error) => {
        if (!this.studyJobs.delete(id)) return;
        const explanation =
          action === 'start' && err.message && err.message.startsWith('此签名')
            ? err.message
            : action === 'stop'
              ? '系统未能关闭闪控球。截题已停用，请再试一次或长按系统闪控球关闭。'
              : action === 'batch'
                ? '未完成批量识字。请选 1–10 张清晰题图，单张最多 4 MB，总计最多 16 MB、12000 字。原输入已保留。'
                : action === 'file'
                  ? '图片未选择或无法识别。请选择清晰的 2 MB 内图片，也可粘贴文字。'
                  : '闪控球未就绪，请检查支持情况、受限权限和截屏授权。可以改用选图识字。';
        this.reply(id, false, explanation);
      });
  }
  private async studyRequest(
    context: common.UIAbilityContext,
    action: string,
    id: string
  ): Promise<string> {
    if (action === 'status') return studyBall.status();
    if (action === 'take') return studyBall.take();
    if (action === 'stop') {
      await studyBall.stop();
      return studyBall.status();
    }
    if (this.pickerOpen || this.shot) throw new Error('busy');
    if (action === 'start' && studyReader.webOCR) {
      await studyBall.start(context);
      return studyBall.status();
    }
    if (action !== 'file' && action !== 'batch') throw new Error('invalid');
    this.pickerOpen = true;
    try {
      if (action === 'batch') return await this.readStudyBatch(context, id);
      const file = await this.readSelection(context);
      if (!file.image || !this.active || !this.studyJobs.has(id)) throw new Error('no image');
      if (studyReader.webOCR) return file.image.split(',')[1];
      const bytes = this.codec.decodeSync(file.image.split(',')[1]);
      return await studyReader.read(bytes.buffer as ArrayBuffer);
    } finally {
      this.pickerOpen = false;
    }
  }
  snapshotOnce(id: string): void {
    if (!this.valid(id)) return;
    if (!this.context || this.shot || this.pickerOpen || !companionWindow.floating()) {
      this.reply(id, false, '请在系统悬浮窗中单次截屏，或选择已有图片。');
      return;
    }
    this.shot = id;
    const live = (): boolean => this.active && this.shot === id;
    companionWindow
      .once(this.context, live)
      .then(async (bytes: Uint8Array) => {
        for (let offset = 0; offset < bytes.length; offset += 98304) {
          if (!live()) return;
          const content = this.codec.encodeToStringSync(bytes.slice(offset, offset + 98304));
          await this.web.runJavaScript(`window.onSugarChunk('${id}','${content}')`);
        }
        if (live()) this.reply(id, true, String(bytes.length));
      })
      .catch(() => {
        if (live()) this.reply(id, false, '未取得截图。请检查授权和系统限制，或改用选图。');
      })
      .finally(() => {
        if (live()) this.shot = '';
      });
  }
  cancel(id: string): void {
    this.studyJobs.delete(id);
    if (this.shot === id) this.shot = '';
    const request = this.requests.get(id);
    this.requests.delete(id);
    if (request) request.destroy();
  }
  // Read-only public releases. Never share the model endpoint, headers, keys or auth storage.
  private releaseLimit(): string {
    const minutes = Math.ceil((this.releaseResumeAt - Date.now()) / 60000);
    return minutes > 0 ? 'GitHub 公开查询已达上限，请在 ' + minutes + ' 分钟后再试。' : 'GitHub 暂时限制访问，请稍后再试。';
  }
  githubRelease(id: string, repo: string, channel: string, tag: string): void {
    if (!this.valid(id)) return;
    if (this.releaseResumeAt > Date.now()) {
      this.reply(id, false, this.releaseLimit());
      return;
    }
    if (this.requests.size > 0 || !/^[a-zA-Z0-9][a-zA-Z0-9-]{0,38}\/[a-zA-Z0-9_.-]{1,100}$/.test(repo) ||
      repo.endsWith('/.') || repo.endsWith('/..') || !['stable', 'recent', 'tag'].includes(channel) ||
      (channel === 'tag' && (!tag || tag.length > 160 || tag.includes('..') || tag === '.' || /[\s?#%\\]/.test(tag)))) {
      this.reply(id, false, '请检查仓库、标签和当前请求状态。');
      return;
    }
    const route = channel === 'tag' ? '/tags/' + encodeURIComponent(tag) :
      channel === 'recent' ? '?per_page=5' : '/latest';
    const url = 'https://api.github.com/repos/' + repo + '/releases' + route;
    const request = http.createHttp();
    this.requests.set(id, request);
    const headers: Record<string, string> = {};
    headers['Accept'] = 'application/vnd.github+json';
    headers['User-Agent'] = 'SugarDot-Harmony';
    request.request(url, {
      method: http.RequestMethod.GET, header: headers, usingCache: false, maxRedirects: 0,
      maxLimit: 1048576, readTimeout: 12000, connectTimeout: 8000, expectDataType: http.HttpDataType.STRING,
    }).then((r: http.HttpResponse) => {
      if (!this.requests.has(id)) return;
      if (r.responseCode === 200 && typeof r.result === 'string') this.reply(id, true, r.result);
      else if (r.responseCode === 404) this.reply(id, false, '未找到公开版本，请核对仓库或改查最近版本。');
      else if (r.responseCode === 403 || r.responseCode === 429) {
        try {
          const h = typeof r.header === 'string' ? JSON.parse(r.header as string) as Record<string, string> : r.header as Record<string, string>;
          let remaining: number = -1;
          let reset: number = 0;
          let retry: number = 0;
          for (const k of Object.keys(h)) {
            if (k.toLowerCase() === 'x-ratelimit-remaining') remaining = Number(h[k]);
            if (k.toLowerCase() === 'x-ratelimit-reset') reset = Number(h[k]) * 1000;
            if (k.toLowerCase() === 'retry-after') retry = Number(h[k]) * 1000;
          }
          const now = Date.now();
          const until = retry > 0 ? now + retry : remaining === 0 ? reset : 0;
          if (until > now && until <= now + 7200000) this.releaseResumeAt = until;
        } catch (_) { /* Optional server headers. */ }
        this.reply(id, false, this.releaseLimit());
      }
      else this.reply(id, false, 'GitHub 查询失败，HTTP ' + r.responseCode);
    }).catch(() => {
      if (this.requests.has(id)) this.reply(id, false, '无法连接 GitHub 或返回内容过大。');
    }).finally(() => this.cancel(id));
  }
  // No model credentials or arbitrary destination. Return only the search page to the local parser.
  webSearch(id: string, query: string, engine: string = 'ddg'): void {
    if (!this.valid(id)) return;
    if (this.requests.size > 0 || typeof query !== 'string' || (!query.trim() && engine !== 'iana') || query.length > 240 || /[\x00-\x1f\x7f]/.test(query)) {
      this.reply(id, false, '请检查搜索词和当前请求状态。');
      return;
    }
    let url = '';
    const q = encodeURIComponent(query);
    switch (engine) {
      case 'ddg': url = 'https://html.duckduckgo.com/html/?q=' + q; break;
      case 'bing': url = 'https://www.bing.com/search?format=rss&q=' + q; break;
      case 'bingNews': url = 'https://www.bing.com/news/search?format=rss&q=' + q; break;
      case 'iana': url = 'https://www.iana.org/help'; break;
      case 'mdn': url = 'https://developer.mozilla.org/api/v1/search?locale=en-US&q=' + q; break;
      case 'npm': url = 'https://registry.npmjs.org/-/v1/search?size=10&text=' + q; break;
      default: this.reply(id, false, '不支持的公开搜索源。'); return;
    }
    const request = http.createHttp();
    this.requests.set(id, request);
    const headers: Record<string, string> = {};
    headers['Accept'] = 'text/html, application/rss+xml, application/json, */*';
    headers['User-Agent'] = 'SugarDot-Harmony';
    request.request(url, {
      method: http.RequestMethod.GET, header: headers, usingCache: false, maxRedirects: 0,
      maxLimit: 524288, readTimeout: 12000, connectTimeout: 7000, expectDataType: http.HttpDataType.STRING,
    }).then((r: http.HttpResponse) => {
      if (!this.requests.has(id)) return;
      if (r.responseCode === 200 && typeof r.result === 'string') this.reply(id, true, r.result);
      else this.reply(id, false, '搜索服务暂不可用，HTTP ' + r.responseCode);
    }).catch(() => {
      if (this.requests.has(id)) this.reply(id, false, '无法连接搜索服务或结果过大。');
    }).finally(() => this.cancel(id));
  }
  magpieModels(id: string, url: string, supplied: string): void {
    this.readCatalogue(id, url, supplied, true);
  }
  modelCatalogue(id: string, url: string, supplied: string): void {
    this.readCatalogue(id, url, supplied, false);
  }
  private readCatalogue(id: string, url: string, supplied: string, lan: boolean): void {
    if (!this.valid(id)) return;
    const permitted = lan ? magpieEndpoint(url) : modelEndpoint(url) && url.startsWith('https://') &&
      !magpieEndpoint(url) && !url.endsWith('/responses/chat/completions') && !url.endsWith('/messages/chat/completions');
    if (!permitted || this.requests.size > 0) {
      this.reply(id, false, lan ? '请检查喜鹊局域网地址和当前请求状态。' : '请检查 HTTPS 模型接口和当前请求状态。');
      return;
    }
    const key = this.requestKey(url, supplied);
    if (!/^[!-~]{1,1024}$/.test(key)) {
      this.reply(id, false, lan ? '请填写喜鹊局域网密钥。' : '请填写当前服务的 API 密钥。');
      return;
    }
    const request = http.createHttp();
    this.requests.set(id, request);
    const headers: Record<string, string> = {};
    headers['Authorization'] = 'Bearer ' + key;
    headers['Accept'] = 'application/json';
    request.request(url.replace(/\/chat\/completions$/, '/models'), {
      method: http.RequestMethod.GET, header: headers, usingCache: false, maxRedirects: 0,
      maxLimit: 524288, readTimeout: 12000, connectTimeout: 6000, expectDataType: http.HttpDataType.STRING,
    }).then((r: http.HttpResponse) => {
      if (!this.requests.has(id)) return;
      if (r.responseCode === 200 && typeof r.result === 'string') this.reply(id, true, r.result);
      else if (r.responseCode === 401 || r.responseCode === 403) this.reply(id, false,
        (lan ? '喜鹊拒绝访问，请检查网关密钥和共享权限。' : '请检查当前服务的 API 密钥和访问权限。') + ' HTTP ' + r.responseCode);
      else if (r.responseCode === 404 || r.responseCode === 405)
        this.reply(id, false, '该地址不支持读取模型列表，可在设置中手动填写模型名称。HTTP ' + r.responseCode);
      else this.reply(id, false, '模型列表请求失败，HTTP ' + r.responseCode);
    }).catch(() => {
      if (this.requests.has(id)) this.reply(id, false, lan ? '连接不到喜鹊，请核对同一局域网、端口、协议和电脑共享设置。' : '无法连接模型服务或列表过大。');
    }).finally(() => this.cancel(id));
  }
  complete(id: string, url: string, supplied: string, payload: string): void {
    if (!this.valid(id)) return;
    const key = this.requestKey(url, supplied);
    if (
      !modelEndpoint(url) ||
      !key || key.length > 1024 ||
      /[\r\n]/.test(key) ||
      payload.length > 4000000 ||
      this.requests.size > 0
    ) {
      this.reply(id, false, '请检查模型接口、密钥、附件大小和当前任务状态。');
      return;
    }
    const request = http.createHttp();
    this.requests.set(id, request);
    let size: number = 0;
    let ended: boolean = false;
    let status: number = 0;
    let inflight: number = 0;
    const finish = (): void => {
      if (!this.requests.has(id) || !ended || status === 0 || inflight !== 0) return;
      this.cancel(id);
      if (status >= 200 && status < 300) this.reply(id, true, '');
      else this.reply(id, false, `模型请求失败：HTTP ${status}，请检查接口、密钥和模型名称。`);
    };
    request.on('dataReceive', (buffer: ArrayBuffer) => {
      if (!this.requests.has(id)) return;
      size += buffer.byteLength;
      if (size > 4194304) {
        this.cancel(id);
        this.reply(id, false, '模型响应超过 4 MB。');
        return;
      }
      inflight++;
      const encoded = this.codec.encodeToStringSync(new Uint8Array(buffer));
      this.web
        .runJavaScript(`window.onSugarChunk('${id}','${encoded}')`)
        .then(() => {
          inflight--;
          finish();
        })
        .catch(() => {
          if (this.requests.has(id)) {
            this.cancel(id);
            this.reply(id, false, '响应传输中断。');
          }
        });
    });
    request.on('dataEnd', () => {
      ended = true;
      finish();
    });
    const headers: Record<string, string> = {};
    headers['Content-Type'] = 'application/json';
    headers['Authorization'] = `Bearer ${key}`;
    const options: http.HttpRequestOptions = {
      method: http.RequestMethod.POST,
      header: headers,
      extraData: payload,
      usingCache: false,
      connectTimeout: 20000,
      readTimeout: 180000,
      maxRedirects: 0,
    };
    request
      .requestInStream(url, options)
      .then((code: number) => {
        status = code;
        finish();
      })
      .catch(() => {
        if (!this.requests.has(id)) return;
        this.cancel(id);
        this.reply(id, false, '无法连接模型，请检查网络、地址和证书。');
      });
  }
  // JS only requests one pinned guest artifact at a time, in fixed chunks. No path from a user.
  guestChunk(name: string, offset: number): string {
    if (
      !this.context ||
      !this.active ||
      ![
        'bios.bin',
        'vga.bin',
        'kernel.bin',
        'cpu.wasm',
        'initrd.gz',
        'reader.wasm',
        'chi_sim.traineddata',
      ].includes(name) ||
      !Number.isSafeInteger(offset) ||
      offset < 0 ||
      offset % 98304 !== 0
    )
      return '';
    try {
      if (this.guestName !== name || !this.guest) {
        this.guest = this.context.resourceManager.getRawFileContentSync('guest/' + name);
        this.guestName = name;
      }
      const bytes = this.guest;
      if (!bytes || offset >= bytes.length) return '';
      const data = this.codec.encodeToStringSync(bytes.slice(offset, offset + 98304));
      if (offset + 98304 >= bytes.length) this.guest = undefined;
      return data;
    } catch (_) {
      this.guest = undefined;
      return '';
    }
  }
  handoff(id: string, kind: string, text: string, title: string, start: number, end: number): void {
    if (!this.context || !this.valid(id)) return;
    openPanel(this.context, kind, text, title, start, end)
      .then((message: string) => {
        this.reply(id, true, message);
      })
      .catch(() => {
        this.reply(id, false, '系统面板不可用、未找到匹配应用或用户已取消。');
      });
  }
  mcp(
    id: string,
    url: string,
    method: string,
    key: string,
    session: string,
    protocol: string,
    payload: string
  ): void {
    if (!this.valid(id)) return;
    if (
      !/^https:\/\/[a-zA-Z0-9.-]+(:[0-9]{1,5})?\/[a-zA-Z0-9_~%.:\/-]*$/.test(url) ||
      url.length > 512 ||
      (method !== 'POST' && method !== 'DELETE') ||
      !/^[!-~]{0,1024}$/.test(key) ||
      !/^[!-~]{0,512}$/.test(session) ||
      !['', '2025-03-26', '2025-06-18', '2025-11-25'].includes(protocol) ||
      payload.length > 80000 ||
      this.requests.size > 3
    ) {
      this.reply(id, false, 'MCP 地址、会话或参数无效。');
      return;
    }
    try {
      if (method === 'POST') {
        const msg = JSON.parse(payload) as McpMessage;
        if (
          msg.jsonrpc !== '2.0' ||
          ![
            'initialize',
            'notifications/initialized',
            'notifications/cancelled',
            'tools/list',
            'tools/call',
          ].includes(msg.method)
        )
          throw new Error('method');
      } else if (payload || !session) throw new Error('delete');
    } catch (_) {
      this.reply(id, false, '不是受支持的 MCP 请求。');
      return;
    }
    const headers: Record<string, string> = {};
    headers['Content-Type'] = 'application/json';
    headers['Accept'] = 'application/json, text/event-stream';
    if (key) headers['Authorization'] = 'Bearer ' + key;
    if (session) headers['Mcp-Session-Id'] = session;
    if (protocol) headers['MCP-Protocol-Version'] = protocol;
    const options: http.HttpRequestOptions = {
      method: method === 'POST' ? http.RequestMethod.POST : http.RequestMethod.DELETE,
      header: headers,
      usingCache: false,
      connectTimeout: 15000,
      readTimeout: 60000,
      maxRedirects: 0,
      maxLimit: 524288,
      expectDataType: http.HttpDataType.STRING,
    };
    if (method === 'POST') options.extraData = payload;
    const request = http.createHttp();
    this.requests.set(id, request);
    request
      .request(url, options)
      .then((r: http.HttpResponse) => {
        if (!this.requests.has(id)) return;
        const h =
          typeof r.header === 'string'
            ? (JSON.parse(r.header as string) as Record<string, string>)
            : (r.header as Record<string, string>);
        const result = new McpReply();
        result.status = r.responseCode;
        for (const k of Object.keys(h)) {
          if (k.toLowerCase() === 'mcp-session-id') result.session = String(h[k]);
        }
        if (typeof r.result === 'string') result.body = r.result;
        this.reply(id, true, JSON.stringify(result));
      })
      .catch(() => {
        if (this.requests.has(id))
          this.reply(id, false, 'MCP 连接失败或响应过大，请检查 HTTPS 服务。');
      })
      .finally(() => {
        this.cancel(id);
      });
  }
  pickFile(id: string): void {
    if (!this.valid(id)) return;
    if (!this.context || this.pickerOpen) {
      this.reply(id, false, '选择器正忙');
      return;
    }
    this.pickerOpen = true;
    this.readSelection(this.context)
      .then((result: Selection) => {
        this.reply(id, true, JSON.stringify(result));
      })
      .catch(() => {
        this.reply(id, false, '已取消或文件不符合要求：UTF-8 文本最多 480 KB，图片最多 2 MB。');
      })
      .finally(() => {
        this.pickerOpen = false;
      });
  }
  private async readSelection(context: common.UIAbilityContext): Promise<Selection> {
    const dialog = new picker.DocumentViewPicker(context);
    const options = new picker.DocumentSelectOptions();
    options.maxSelectNumber = 1;
    options.fileSuffixFilters = [
      '文本或图片|.txt,.md,.csv,.log,.json,.xml,.html,.js,.ts,.py,.css,.yaml,.png,.jpg,.jpeg,.webp',
    ];
    const uris = await dialog.select(options);
    if (!uris.length) throw new Error('cancelled');
    const result = new Selection();
    result.name = decodeURIComponent(uris[0].substring(uris[0].lastIndexOf('/') + 1));
    const ext = result.name.toLowerCase().split('.').pop() ?? '';
    const image = ['jpg', 'jpeg', 'png', 'webp'].includes(ext);
    const file = await fileIo.open(uris[0], fileIo.OpenMode.READ_ONLY);
    try {
      const size = (await fileIo.stat(file.fd)).size;
      if (size < 0 || size > (image ? 2097152 : 480000)) throw new Error('size');
      const buffer = new ArrayBuffer(size);
      if (size > 0 && (await fileIo.read(file.fd, buffer)) !== size) throw new Error('short read');
      const bytes = new Uint8Array(buffer);
      if (image) {
        const mime = ext === 'jpg' ? 'jpeg' : ext;
        result.image = `data:image/${mime};base64,${this.codec.encodeToStringSync(bytes)}`;
      } else result.text = util.TextDecoder.create('utf-8', { fatal: true }).decodeToString(bytes);
    } finally {
      await fileIo.close(file);
    }
    return result;
  }
  saveFile(id: string, name: string, text: string): void {
    if (!this.valid(id)) return;
    if (
      !this.context ||
      this.pickerOpen ||
      !name ||
      name.length > 120 ||
      /[\\/:\x00-\x1f]/.test(name) ||
      name.startsWith('.') ||
      text.length > 2000000
    ) {
      this.reply(id, false, '文件名无效、内容过大或选择器正忙');
      return;
    }
    this.pickerOpen = true;
    this.writeSelection(this.context, name, text)
      .then(() => {
        this.reply(id, true, '');
      })
      .catch(() => {
        this.reply(id, false, '已取消或无法写入文件。');
      })
      .finally(() => {
        this.pickerOpen = false;
      });
  }
  private async writeSelection(
    context: common.UIAbilityContext,
    name: string,
    text: string
  ): Promise<void> {
    const dialog = new picker.DocumentViewPicker(context);
    const options = new picker.DocumentSaveOptions();
    options.newFileNames = [name];
    const uris = await dialog.save(options);
    if (!uris.length) throw new Error('cancelled');
    const file = await fileIo.open(uris[0], fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.TRUNC);
    try {
      const bytes = new util.TextEncoder().encodeInto(text);
      if (bytes.length && (await fileIo.write(file.fd, text)) !== bytes.length)
        throw new Error('short write');
    } finally {
      await fileIo.close(file);
    }
  }
}
