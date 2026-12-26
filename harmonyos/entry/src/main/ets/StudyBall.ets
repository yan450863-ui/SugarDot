import { image } from '@kit.ImageKit';
import { commonEventManager, BusinessError } from '@kit.BasicServicesKit';
import { abilityAccessCtrl, bundleManager, common, Permissions } from '@kit.AbilityKit';
import { ScreenInput } from './ScreenInput';
import { floatingBall } from '@kit.ArkUI';
import { studyReader } from './StudyReader';

import { PhotoAnswer, StudyQuestion } from './StudyQuestion';
import { StudySolver } from './StudySolver';
import { StudyDirect } from './StudyDirect';

// Local to one click only. Never keep images in the controller, pending string or WebView.
class ScreenRead {
  text: string = '';
  question?: StudyQuestion;
  jpeg?: ArrayBuffer;
}
class StudyBall {
  private front: boolean = false;
  // Keep the selected source independent of IPC lifetime. A lost channel is never consent to capture.
  private inputMode: string = '';
  private get visual(): boolean { return this.inputMode === 'vision' || this.inputMode === 'visionFast'; }
  private get shared(): boolean { return this.inputMode === 'share'; }
  private direct?: StudyDirect;
  private subscriber?: commonEventManager.CommonEventSubscriber;
  source(): string {
    return this.inputMode;
  }
  searching(): boolean {
    return this.solver.searching();
  }
  private unlisten(): void {
    this.direct?.close();
    this.direct = undefined;
    const sub = this.subscriber;
    this.subscriber = undefined;
    if (sub) {
      try { commonEventManager.unsubscribe(sub); } catch (_) {}
    }
  }
  private async listen(bundle: string, round: number): Promise<void> {
    if (!bundle) throw new Error('bundle');
    const name = bundle + '.STUDY_SELECTION';
    const sub = await commonEventManager.createSubscriber({ events: [name], publisherBundleName: bundle });
    if (round !== this.revision) throw new Error('cancel');
    await commonEventManager.subscribeToEvent(sub, (data) => {
      if (this.subscriber !== sub || data.event !== name || !this.controller ||
        !this.shared || !this.smart()) return;
      const sentAt = data.parameters?.['sentAt'] as number;
      const age = Date.now() - sentAt;
      if (!Number.isFinite(sentAt) || age < 0 || age > 10000) return;
      const phase = this.status();
      if (!['ready', 'queued', 'matched', 'failed', 'solving'].includes(phase)) return;
      this.revision++;
      this.clear();
      this.solver.cancel();
      const text = data.data || '';
      if (!text.trim() || text.length > 12000) {
        this.fail('请分享文字');
        return;
      }
      this.pending = text;
      this.publish('queued');
      this.watch(this.revision, 120000);
      this.controller.updateFloatingBall(this.label('已收到题', '点我解答')).catch(() => {});
      const ticket = data.parameters?.['ticket'] as string;
      if (ticket && ticket.length <= 64) {
        commonEventManager.publish(name + '.ACK', { bundleName: bundle, data: ticket }, () => {});
      }
    });
    if (round !== this.revision) {
      try { commonEventManager.unsubscribe(sub); } catch (_) {}
      throw new Error('cancel');
    }
    this.subscriber = sub;
  }
  private solver: StudySolver = new StudySolver();
  private began: number = 0;
  smart(): boolean {
    return this.solver.enabled();
  }
  disableAI(): void {
    if (!this.solver.enabled()) return;
    this.solver.clear();
    this.stop().catch(() => {});
  }
  private controller?: floatingBall.FloatingBallController;
  private notify?: (status: string) => void;
  private phase: string = 'off';
  private revision: number = 0;
  private pending: string = '';
  private pages: floatingBall.FloatingBallParams[] = [];
  private expiry: number = 0;
  private until: number = 0;
  foreground(value: boolean): void {
    this.front = value;
    if (value) this.publish(this.status());
  }
  bind(fn: (status: string) => void): void {
    this.notify = fn;
    this.publish(this.status());
  }
  unbind(): void {
    this.notify = undefined;
  }
  private publish(value: string): void {
    this.phase = value;
    if (this.front && this.notify) this.notify(value);
  }
  private clear(): void {
    this.direct?.cancel();
    this.pages = [];
    clearTimeout(this.expiry);
    this.expiry = 0;
    this.pending = '';
    this.until = 0;
  }
  private label(
    title: string,
    content: string,
    color: string = '#175DCC'
  ): floatingBall.FloatingBallParams {
    return {
      template: floatingBall.FloatingBallTemplate.NORMAL,
      title: title,
      content: content,
      backgroundColor: color,
    };
  }
  private idle(): floatingBall.FloatingBallParams {
    if (this.visual && this.smart()) return this.label('点我发图', this.inputMode === 'visionFast' ? '极速看图' : 'AI 看图');
    if (this.inputMode === 'screen' && this.smart()) return this.label('点我识题', '截屏问 AI');
    return this.label(
      this.smart() ? '智能识题' : '本机识题',
      this.direct ? '点我直读' : this.shared ? '请分享题' : studyReader.webOCR ? '点按截题' : '点我识题'
    );
  }
  private ready(): void {
    this.revision++;
    this.solver.cancel();
    this.clear();
    this.publish('ready');
    this.controller?.updateFloatingBall(this.idle()).catch(() => {});
  }
  status(): string {
    if (this.until && Date.now() >= this.until) this.timeout(this.revision);
    return this.phase;
  }
  take(): string {
    if (!this.front || this.status() !== 'review') return '';
    const value = this.pending;
    this.ready();
    return value;
  }
  private reset(): void {
    this.unlisten();
    this.inputMode = '';
    this.revision++;
    this.solver.clear();
    const ball = this.controller;
    this.controller = undefined;
    this.clear();
    try {
      ball?.off('click');
    } catch (_) {}
    try {
      ball?.off('stateChange');
    } catch (_) {}
    try {
      ball?.offDestroy();
    } catch (_) {}
    this.publish('off');
  }
  async stop(): Promise<void> {
    this.unlisten();
    this.solver.clear();
    const ball = this.controller;
    if (!ball) {
      this.reset();
      return;
    }
    if (this.phase === 'closing') return;
    this.revision++;
    this.clear();
    this.publish('closing');
    try {
      await ball.stopFloatingBall();
    } catch (_) {
      if (this.controller !== ball) return;
      // Keep the controller only to allow closing again. Never resume capture here.
      this.publish('stopFailed');
      await ball.updateFloatingBall(this.label('已停用', '请关闭')).catch(() => {});
      throw new Error('stop');
    }
    if (this.controller === ball) this.reset();
  }
  // Read-only preflight: no image, system prompt or window creation here.
  availability(): string {
    try {
      if (
        !canIUse('SystemCapability.WindowManager.WindowManager.Core') ||
        !canIUse('SystemCapability.Window.SessionManager') ||
        !floatingBall.isFloatingBallEnabled()
      )
        return 'unsupported';
      const mgr = abilityAccessCtrl.createAtManager();
      const app = bundleManager.getBundleInfoForSelfSync(
        bundleManager.BundleFlag.GET_BUNDLE_INFO_WITH_APPLICATION
      );
      const grant = mgr.checkAccessTokenSync(
        app.appInfo.accessTokenId,
        'ohos.permission.USE_FLOAT_BALL' as Permissions
      );
      return grant === abilityAccessCtrl.GrantStatus.PERMISSION_GRANTED ? 'eligible' : 'restricted';
    } catch (_) {
      return 'unknown';
    }
  }
  async start(
    context: common.UIAbilityContext,
    url: string = '',
    key: string = '',
    model: string = '',
    source: string = '',
    search: boolean = false
  ): Promise<void> {
    if (!this.front || this.phase !== 'off') throw new Error('请先回到小点前台，检查闪控球状态。');
    const mode = this.availability();
    if (mode === 'restricted') throw new Error('此签名没有华为闪控球授权，可改用选图识字。');
    if (mode !== 'eligible') throw new Error('当前系统不支持闪控球或文字识别。');
    const ai = !!(url || key || model);
    if (ScreenInput.directOnly && (!ai || source !== 'direct')) throw new Error('仅支持点球直读');
    // The phone always needs a configured model and an explicitly confirmed source.
    // Only the separate OpenHarmony OCR worker can start without a model.
    if (!ai && !studyReader.webOCR) throw new Error('请先设置识题模型。');
    const input = studyReader.webOCR && !ai && !source ? 'screen' : source;
    const visual = input === 'vision' || input === 'visionFast';
    if ((!visual && !['screen', 'share', 'direct'].includes(input)) || (visual && (search || studyReader.webOCR)) ||
      (!ai && (input !== 'screen' || search)))
      throw new Error('输入模式无效');
    if ((input === 'screen' || input === 'vision') && !studyReader.available()) throw new Error('不支持识字');
    this.inputMode = input;
    let directFailure = '请检查识题模型和搜索设置。';
    const round = ++this.revision;
    try {
      if (ai) {
        if (studyReader.webOCR) throw new Error('unsupported');
        this.solver.enable(url, key, model, search);
      }
      this.publish('starting');
      if (input === 'direct') {
        directFailure = '直读服务未响应，未能建立连接。';
        const channel = new StudyDirect(context.abilityInfo.bundleName);
        this.direct = channel;
        channel.onInvalidated = (): void => {
          if (this.direct !== channel || !this.controller) return;
          if (this.phase === 'matched') this.ready();
          else if (this.phase === 'reading' || this.phase === 'solving') this.fail('题面已变');
        };
        try {
          await channel.open();
        } catch (err) {
          const cause = (err as Error).message;
          if (cause === '直读未启用') directFailure = '直读未启用或授权已变化，未读取题目。';
          if (cause === '直读消息通道不可用') directFailure = StudyDirect.edition === 'partner' ?
            '直读消息通道未就绪，尚未读取练习。' : '直读消息通道未就绪，尚未检查扩展连接。';
          throw new Error('direct');
        }
        directFailure = StudyDirect.edition === 'partner' ? '直读联调球未能启动，请检查窗口冲突。' :
          '直读已连接，但闪控球未能启动，请检查窗口冲突。';
      } else if (this.shared) {
        await this.listen(context.abilityInfo.bundleName, round);
      } else if (input === 'screen' || visual) {
        await ScreenInput.authorize(context);
      }
      if (!this.front || round !== this.revision) throw new Error('cancel');
      const config: floatingBall.FloatingBallConfiguration = { context: context };
      const ball = await floatingBall.create(config);
      if (!this.front || round !== this.revision) throw new Error('cancel');
      this.controller = ball;
      ball.on('stateChange', (state: floatingBall.FloatingBallState) => {
        if (state === floatingBall.FloatingBallState.STOPPED && this.controller === ball)
          this.reset();
      });
      ball.onDestroy((_reason: string) => {
        if (this.controller === ball) this.reset();
      });
      ball.on('click', () => {
        this.click(ball).catch(() => {});
      });
      await ball.startFloatingBall(this.idle());
      if (round !== this.revision || this.controller !== ball) {
        if (this.controller !== ball) await ball.stopFloatingBall().catch(() => {});
        throw new Error('cancel');
      }
      // Do not disclose a secret, model name, URL path or content to the consent panel.
      if (this.direct?.onStarted) {
        const authority = url.match(/^https:\/\/([a-zA-Z0-9.-]+(?::[0-9]{1,5})?)\//);
        this.direct.onStarted(authority ? authority[1].toLowerCase() : '', this.searching());
      }
      this.publish('ready');
    } catch (_) {
      if (this.revision === round) this.reset();
      if (input === 'direct') throw new Error(directFailure);
      if (input === 'share') throw new Error('分享模式未就绪，请检查模型、消息订阅和闪控球权限。');
      throw new Error('未能启动。请核对前台状态、截屏授权和窗口冲突，或使用选图识字。');
    }
  }
  private watch(round: number, ms: number): void {
    clearTimeout(this.expiry);
    this.until = Date.now() + ms;
    this.expiry = setTimeout(() => this.timeout(round), ms);
  }
  private timeout(round: number): void {
    if (round !== this.revision || !this.controller) return;
    if (this.phase === 'reading') this.fail('识别超时');
    else if (this.phase === 'solving') this.fail('AI 超时');
    else if (this.phase === 'matched' || this.phase === 'review' || this.phase === 'queued') this.ready();
  }
  private valid(round: number): boolean {
    if (round !== this.revision || !this.controller) return false;
    // A suspended app may receive a result before its overdue timer runs.
    if (this.until && Date.now() >= this.until) {
      this.timeout(round);
      return false;
    }
    return true;
  }
  private fail(title: string, detail: string = ''): void {
    this.revision++;
    this.solver.cancel();
    this.clear();
    this.publish('failed');
    this.controller?.updateFloatingBall(this.label(title, detail || (this.shared ? '重新分享' : '点按重试'), '#934414')).catch(() => {});
  }
  private async encodeView(shot: image.PixelMap, round: number): Promise<ArrayBuffer> {
    const info = await shot.getImageInfo();
    const width = info.size.width;
    const height = info.size.height;
    if (!this.valid(round) || width < 64 || height < 64 || width * height > 24000000) throw new Error('crop');
    // Omit narrow system strips. This is NOT redaction: the in-app confirmation explicitly
    // says that most of the screen, including any remaining notifications, will be sent.
    // The last answer often sits just above the gesture bar. Keep it and the fine print on papers.
    const top = Math.ceil(height * 0.05);
    const bottom = Math.ceil(height * 0.01);
    const area: image.Region = { x: 0, y: top, size: { width: width, height: height - top - bottom } };
    const scale = Math.min(1, 2560 / Math.max(width, area.size.height));
    const cut = await shot.createCroppedAndScaledPixelMap(area, scale, scale);
    try {
      if (!this.valid(round)) throw new Error('cancel');
      const packer = image.createImagePacker();
      try {
        const options: image.PackingOption = { format: 'image/jpeg', quality: 87 };
        const data = await packer.packToData(cut, options);
        if (!data.byteLength || data.byteLength > 2097152) throw new Error('imageSize');
        return data;
      } finally { await packer.release(); }
    } finally { await cut.release(); }
  }
  private async readScreen(
    ball: floatingBall.FloatingBallController,
    round: number
  ): Promise<ScreenRead> {
    const vision = this.visual;
    if ((!vision && this.inputMode !== 'screen') || this.direct || !this.valid(round)) throw new Error('source');
    const info = await ball.getFloatingBallWindowInfo();
    if (!this.valid(round)) throw new Error('cancel');
    const shot = await ScreenInput.frame(info.windowId);
    try {
      if (!this.valid(round)) throw new Error('cancel');
      const data = new ScreenRead();
      if (this.inputMode === 'visionFast') {
        data.question = StudyQuestion.fromImage();
      } else {
        try { data.text = await studyReader.screen(shot); }
        catch (e) {
          const reason = (e as Error).message;
          throw new Error(['empty', 'tooLong', 'ocr', 'cancel'].includes(reason) ? reason : 'ocrFailed');
        }
        if (!this.valid(round)) throw new Error('cancel');
        if (!studyReader.webOCR) data.question = StudyQuestion.fromScreen(data.text, vision);
      }
      if (vision && data.question?.canSend()) {
        try { data.jpeg = await this.encodeView(shot, round); }
        catch (e) { throw new Error((e as Error).message === 'imageSize' ? 'imageSize' : 'crop'); }
      }
      return data;
    } finally { await shot.release(); }
  }
  // Keep only the unshown pages for this click, never the image. The system caps
  // title and content at 64 UTF-8 bytes each; shorter titles also fit compact balls.
  private fillPages(answer: string, source: string = ''): floatingBall.FloatingBallParams[] {
    const blanks = answer.split('\n');
    const pages: floatingBall.FloatingBallParams[] = [];
    for (let i = 0; i < blanks.length; i++) {
      let part = blanks[i];
      while (part.length) {
        const latin = /^[\x20-\x7e]+$/.test(part);
        let end = Math.min(latin ? 12 : 8, part.length);
        if (latin && end < part.length) {
          const space = part.lastIndexOf(' ', end);
          if (space > 0) end = space;
        }
        if (end < part.length && /[\uD800-\uDBFF]/.test(part.charAt(end - 1))) end--;
        const title = part.slice(0, end);
        part = part.slice(end).trimStart();
        const number = blanks.length > 1 ? '第' + (i + 1) + '空' : '填空';
        const hint = number + (part.length || i + 1 < blanks.length ? ' · 点翻页' : ' · 下题');
        const tag = source + (blanks.length > 1 ? '·空' + (i + 1) : '');
        pages.push(this.label(title, source ? tag : hint, '#087556'));
      }
    }
    return pages;
  }
  // Group only adjacent answers with the same numbering scheme and display type.
  // Each token is indivisible. A long ID + multi-select falls back to its own page.
  private compactRun(rows: PhotoAnswer[], start: number, pages: floatingBall.FloatingBallParams[]): number {
    const numbered = !!rows[start].number;
    const judgment = rows[start].kind === '判断';
    const tokens: string[] = [];
    for (let i = start; i < rows.length; i++) {
      const row = rows[i];
      if (!!row.number !== numbered) break;
      if (judgment ? row.kind !== '判断' : !['单选', '多选'].includes(row.kind)) break;
      const value = judgment ? (row.answer === '正确' ? '对' : '错') : row.answer;
      const token = (row.number || row.position) + '.' + value;
      if (token.length > 12) break;
      tokens.push(token);
    }
    if (tokens.length < 2) return 0;
    const hint = numbered ? '题号' : '屏内序';
    let title = '';
    for (const token of tokens) {
      const line = title ? title + ' ' + token : token;
      // Chinese judgments occupy roughly two Latin character cells.
      if (line.replace(/[对错]/g, 'xx').length > 12) {
        pages.push(this.label(title, hint, '#087556'));
        title = token;
      } else title = line;
    }
    pages.push(this.label(title, hint, '#087556'));
    return tokens.length;
  }
  private paperPages(rows: PhotoAnswer[]): floatingBall.FloatingBallParams[] {
    const pages: floatingBall.FloatingBallParams[] = [];
    for (let i = 0; i < rows.length; i++) {
      if (this.inputMode === 'visionFast') {
        const grouped = this.compactRun(rows, i, pages);
        if (grouped) { i += grouped - 1; continue; }
      }
      const row = rows[i];
      const source = row.number ? '第' + row.number + '题' : '屏内' + row.position;
      if (['填空', '短答', '简答'].includes(row.kind)) {
        for (const part of this.fillPages(row.answer, source)) pages.push(part);
      } else {
        const title = (row.kind === '单选' || row.kind === '多选') && row.answer.length <= 4 ? '答案 ' + row.answer : row.answer;
        pages.push(this.label(title, source, '#087556'));
      }
    }
    for (let i = 0; i < pages.length; i++) {
      pages[i].content = (pages[i].content || '') + (pages.length > 1 ? ' ' + (i + 1) + '/' + pages.length : ' · 重截');
    }
    return pages;
  }
  private async click(ball: floatingBall.FloatingBallController): Promise<void> {
    if (this.controller !== ball) return;
    const phase = this.status();
    if (phase === 'reading' || phase === 'solving') {
      // Debounce accidental double taps. After that, a deliberate tap cancels without recapturing.
      if (Date.now() - this.began >= 500) this.ready();
      return;
    }
    if (!['ready', 'matched', 'failed', 'review', 'queued'].includes(phase)) return;
    if (phase === 'matched' && this.pages.length) {
      const next = this.pages.shift();
      if (next) {
        const pageRound = ++this.revision;
        this.watch(pageRound, 12000);
        try { await ball.updateFloatingBall(next); }
        catch (_) { if (this.valid(pageRound)) this.fail('显示失败'); }
      }
      return;
    }
    const shared = this.shared;
    const direct = this.direct;
    if ((ScreenInput.directOnly || this.inputMode === 'direct') && !direct) {
      this.fail('直读未连接');
      return;
    }
    const selection = shared && phase === 'queued' ? this.pending : '';
    if (shared && !selection) {
      await ball.updateFloatingBall(this.label('选中题目', '分享给球'));
      return;
    }
    const round = ++this.revision;
    this.clear();
    this.began = Date.now();
    this.publish('reading');
    this.watch(round, 8000);
    try {
      await ball.updateFloatingBall(this.label(direct ? '直读中' : shared ? '读取题目' : '识别中', '点按取消', '#5044A0'));
      if (!this.valid(round)) return;
      const vision = this.visual;
      const data = direct || shared ? new ScreenRead() : await this.readScreen(ball, round);
      const text = direct ? await direct.read(this.searching(), this.began) : shared ? selection : data.text;
      if (!this.valid(round)) return;
      if (studyReader.webOCR) {
        // Only the separate OpenHarmony worker build needs foreground retrieval.
        this.pending = text;
        this.publish('review');
        this.watch(round, 120000);
        await ball.updateFloatingBall(this.label('已截取', '点按重截'));
        return;
      }
      const question = direct ? StudyQuestion.fromNodes(text) : shared ? StudyQuestion.fromSelection(text) : data.question;
      if (!question) { this.fail('未认出题'); return; }
      if (question.error) {
        if (question.privacyHint) {
          this.fail(question.privacyHint, '第' + question.privacyLine + '行·' + (vision ? '未发图' : '未发送'));
        } else if (this.inputMode === 'screen' && question.error === '需看原图') {
          this.fail('图片题', '开启AI看图');
        } else if (this.inputMode === 'screen' && ['题前有杂行', '选项有杂行'].includes(question.error)) {
          this.fail('文字错行', '开启AI看图');
        } else if (this.inputMode === 'screen' && ['多题同屏', '选项不全', '未读出选项'].includes(question.error)) {
          this.fail(question.error === '选项不全' ? '文字漏项' : question.error, '开启AI看图');
        } else if ((this.inputMode === 'screen' || vision) && question.error === '未找到题') {
          // Only a line count is shown. Do not persist or log screen text.
          const lines = text.split('\n').filter((row: string) => !!row.trim()).length;
          this.fail('未认出题', '已读' + lines + '行');
        } else {
          this.fail(question.error);
        }
        return;
      }
      if (!question.canSend()) {
        this.fail('请核对');
        return;
      }
      this.publish('solving');
      this.watch(round, vision ? 65000 : this.searching() ? 38000 : 20000);
      await ball.updateFloatingBall(this.label(vision ? 'AI 看图中' : this.searching() ? '联网解题' : 'AI 解题中', '点按取消', '#955112'));
      if (!this.valid(round)) return;
      // Revocation during traversal or the UI update must prevent model submission too.
      if (direct) {
        const permitted = await direct.verify('submit');
        if (!this.valid(round)) return;
        if (!permitted) { this.fail('无读取权限'); return; }
      }
      if (vision !== !!data.jpeg) { this.fail('裁图失败'); return; }
      const answer = await this.solver.solve(question, data.jpeg);
      if (!this.valid(round)) return;
      if (direct) {
        const current = await direct.verify('display');
        if (!this.valid(round)) return;
        if (!current) { this.fail('无读取权限'); return; }
      }
      if (!answer) {
        if (vision && question.emptyPhoto && question.isImageOnly()) this.fail('未找到题', '换页重截');
        else if (vision && question.incompletePhoto) this.fail('题面不全', '滑动后重试');
        else this.fail('请核对', vision ? 'AI未确认' : '');
        return;
      }
      const title = (question.kind === '单选' || question.kind === '多选') && answer.length <= 4 ? '答案 ' + answer : answer;
      const selected = answer.length === 1 ? question.choices['ABCDEFGH'.indexOf(answer)] : '';
      const shortValue =
        selected && /^[-+]?\d{1,4}([.%°]|\.\d)?$/.test(selected) ? selected : '下题';
      const origin = vision ? '看图' : this.solver.searched() ? '已搜' : 'AI';
      const hint = origin + ' · ' + shortValue;
      this.publish('matched');
      this.watch(round, 12000);
      if (question.photoAnswers.length || question.kind === '填空' || (vision && ['短答', '简答'].includes(question.kind))) {
        this.pages = question.photoAnswers.length ? this.paperPages(question.photoAnswers) : this.fillPages(answer);
        const first = this.pages.shift();
        if (first) await ball.updateFloatingBall(first);
      } else {
        await ball.updateFloatingBall(this.label(title, hint, '#087556'));
      }
    } catch (e) {
      if (!this.valid(round)) return;
      const err = e as Error;
      const message = err.message;
      if (this.phase === 'solving') {
        const known = ['检查密钥', '稍后重试', '余额不足', '检查模型', '检查搜索', '服务异常', '请核对'];
        if (message === '图片被拒') this.fail(message, '检查模型');
        else if (message === '图片过大') this.fail(message, '缩小题图');
        else this.fail(known.includes(message) ? message : '联网失败');
      } else if (direct) {
        const known = ['练习未接入', '本页未授权', '题面已变', '直读未连接', '非本次应用', '请到题目页', '窗口已变', '含输入框', '页面过长', '未找到窗口',
          '请对准题目', '未找到题', '需看原图', '多题同屏', '选项不全', '含隐私信息', '题目过长', '选项重复', '无读取权限'];
        this.fail(known.includes(message) ? message : '页面不可读');
      } else if ((e as BusinessError).code === 201) this.fail('需截屏授权');
      else if (message === 'imageSize') this.fail('图片过大', '缩小题图');
      else if (message === 'crop') this.fail('裁图失败', '未发图片');
      else if (message === 'empty') this.fail('未读到字', '换页试试');
      else if (message === 'tooLong') this.fail('页面太长', this.inputMode === 'vision' ? '分屏重试' : '只留一题');
      else if (message === 'ocrFailed') this.fail('识字失败');
      else if (message === 'ocr') this.fail('识别器忙');
      else if ((this.inputMode === 'screen' || this.visual) && this.phase === 'reading') this.fail('截屏失败');
      else this.fail('识别失败');
    }
  }
}
export const studyBall = new StudyBall();
