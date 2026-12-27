import { util } from '@kit.ArkTS';
import { commonEventManager } from '@kit.BasicServicesKit';
import { StudyQuestion } from './StudyQuestion';
import { PracticeProtocol } from './PracticeProtocol';

// Supplied by the content owner, never inferred from other applications, UI nodes or pixels.
export interface PracticePage {
  mode: string;
  protectedPage: boolean;
  complete: boolean;
  textOnly: boolean;
  allowAssist: boolean;
  allowExternal: boolean;
  allowSearch: boolean;
  kind: string;
  stem: string;
  options: string[];
}

function permitted(page: PracticePage, search: boolean): boolean {
  return page.mode === 'practice' && page.protectedPage === false && page.complete === true &&
    page.textOnly === true && page.allowAssist === true && page.allowExternal === true &&
    (!search || page.allowSearch === true);
}

// Explicit projection: do not serialize the page object, a correct answer, page ID, progress or identity.
function extract(page: PracticePage): string {
  if (!['单选题','多选题','判断题','简答题','填空题'].includes(page.kind) ||
      !Array.isArray(page.options) || typeof page.stem !== 'string' || page.stem.length > 1500) return '';
  const choice = page.kind === '单选题' || page.kind === '多选题';
  const count = page.options.length;
  if (choice ? count < 2 || count > 8 : count !== 0) return '';
  const fields: string[] = [page.stem, ...page.options];
  if (fields.some((field: string) => typeof field !== 'string' || !field.trim() || field.length > 1500 ||
      /[\x00-\x1f\u2028\u2029\uFFFC]|(?:^|\s)[A-HＡ-Ｈ][.、．:：)）]/.test(field))) return '';
  let text = page.kind + '\n' + page.stem;
  for (let i = 0; i < count; i++) text += '\n' + 'ABCDEFGH'.charAt(i) + '. ' + page.options[i];
  const q = StudyQuestion.fromNodes(text);
  return q.canSend() && q.choices.length === count ? text : '';
}

// Only UI-safe data. Neither the session identifier nor the content is part of this snapshot.
export class PracticeStatus {
  message: string = '尚未核对小点';
  host: string = '';
  search: boolean = false;
  canCheck: boolean = false;
  canAllow: boolean = false;
  allowed: boolean = false;
}

export class PracticeSource {
  onChange?: (status: PracticeStatus) => void;
  private probe: string = '';
  private checkingSince: number = 0;
  private checkTimer: number = 0;
  private session: string = '';
  private host: string = '';
  private peerSearch: boolean = false;
  private notice: string = '';

  status(): PracticeStatus {
    const result = new PracticeStatus();
    result.host = this.host;
    result.search = this.peerSearch;
    result.canCheck = !!this.sub && this.front && !!this.page && permitted(this.page,false) && !this.probe;
    result.canAllow = result.canCheck && !!this.session && !!this.page && permitted(this.page,this.peerSearch);
    result.allowed = result.canAllow && this.allowed;
    if (!this.sub) result.message = '练习通道未就绪';
    else if (!this.front) result.message = '当前练习不在前台';
    else if (!this.page || !permitted(this.page,false)) result.message = '本页不允许辅助';
    else if (this.probe) result.message = '正在核对小点，不发送题目';
    else if (this.session && !result.canAllow) result.message = '本页不允许联网搜索，请关闭搜索再连接';
    else if (this.notice) result.message = this.notice;
    else if (this.session) result.message = result.allowed ? '本次练习已授权' : '已核对接收方，尚未授权';
    return result;
  }
  private refresh(): void { this.onChange?.(this.status()); }
  private disconnect(reason: string = ''): void {
    this.invalidate();
    clearTimeout(this.checkTimer);
    this.checkTimer = 0;
    this.probe = '';
    this.host = '';
    this.session = '';
    this.peerSearch = false;
    this.allowed = false;
    this.notice = reason;
    this.refresh();
  }
  // Explicit local action. Check contains no exercise, field values, URL, credential or user identifier.
  check(): void {
    if (!this.status().canCheck) return;
    this.disconnect();
    const id = util.generateRandomUUID();
    this.probe = id;
    this.checkingSince = Date.now();
    this.checkTimer = setTimeout(() => {
      if (this.probe === id) this.disconnect('小点未响应，请先开启联调球');
    }, PracticeProtocol.wait);
    this.refresh();
    try {
      commonEventManager.publish(PracticeProtocol.response, {
        bundleName: PracticeProtocol.reader, data: '',
        parameters: { stage: 'check', ticket: id, sentAt: this.checkingSince }
      }, (err) => { if (err && this.probe === id) this.disconnect('核对请求未发出'); });
    } catch (_) { this.disconnect('核对请求未发出'); }
  }
  private receiveCheck(msg: commonEventManager.CommonEventData, ticket: string, session: string): void {
    if (!this.probe || ticket !== this.probe || !this.front || !this.page || !permitted(this.page,false)) return;
    if (!PracticeProtocol.fresh(this.checkingSince)) { this.disconnect('小点未响应，请重新核对'); return; }
    const host = msg.parameters?.['host'] as string;
    const search = msg.parameters?.['search'] as boolean;
    if (!PracticeProtocol.validTicket(session) || !PracticeProtocol.validHost(host) || typeof search !== 'boolean') {
      this.disconnect('接收方信息不完整'); return;
    }
    clearTimeout(this.checkTimer);
    this.checkTimer = 0;
    this.probe = '';
    this.session = session;
    this.host = host;
    this.peerSearch = search;
    this.refresh();
  }
  private sub?: commonEventManager.CommonEventSubscriber;
  private generation: number = 0;
  private page?: PracticePage;
  private front: boolean = false;
  private allowed: boolean = false;
  private changed: number = Date.now();
  private ticket: string = '';
  private due: number = 0;
  private search: boolean = false;
  private projected: string = '';
  private expiry: number = 0;
  private next: string = '';
  private seen: Map<string, number> = new Map<string, number>();

  async open(self: string): Promise<void> {
    this.close();
    if (self !== PracticeProtocol.source) throw new Error('应用不匹配');
    const generation = this.generation;
    const sub = await commonEventManager.createSubscriber({
      events: [PracticeProtocol.request], publisherBundleName: PracticeProtocol.reader
    });
    if (this.generation !== generation) return;
    await commonEventManager.subscribeToEvent(sub, (msg) => {
      if (sub !== this.sub || msg.event !== PracticeProtocol.request || msg.bundleName !== PracticeProtocol.reader) return;
      try { this.receive(msg); } catch (_) { this.invalidate(); }
    });
    if (generation !== this.generation) {
      try { commonEventManager.unsubscribe(sub); } catch (_) {}
      return;
    }
    this.sub = sub;
    this.refresh();
  }
  // Call on every content, visibility or authorization change, including a switch to another exercise.
  setPage(value?: PracticePage): void {
    this.page = value;
    if (!value || !permitted(value,this.peerSearch) || this.probe) { this.disconnect(); return; }
    this.invalidate();
    this.notice = '';
    this.refresh();
  }
  foreground(value: boolean): void {
    if (this.front === value) return;
    this.front = value;
    this.disconnect();
  }
  consent(value: boolean): void {
    if (!value) { this.disconnect('授权已撤销'); return; }
    if (!this.status().canAllow || this.allowed) return;
    this.invalidate();
    this.allowed = true;
    this.notice = '';
    this.refresh();
  }
  close(): void {
    this.generation++;
    this.front = false;
    this.page = undefined;
    const sub = this.sub;
    this.sub = undefined;
    this.disconnect();
    if (sub) {
      try { commonEventManager.unsubscribe(sub); } catch (_) {}
    }
  }
  private release(): void {
    clearTimeout(this.expiry);
    this.expiry = 0;
    this.ticket = '';
    this.next = '';
    this.projected = '';
  }
  private invalidate(): void {
    const old = this.ticket;
    this.changed = Date.now();
    this.release();
    if (old && Date.now() < this.due) this.reply(old, 'lost', false);
  }
  private reply(ticket: string, stage: string, ok: boolean, text: string = ''): void {
    try {
      commonEventManager.publish(PracticeProtocol.response, {
        bundleName: PracticeProtocol.reader, data: text,
        parameters: { ticket: ticket, stage: stage, ok: ok }
      }, () => {});
    } catch (_) {}
  }
  private receive(msg: commonEventManager.CommonEventData): void {
    const ticket = msg.parameters?.['ticket'] as string;
    const sent = msg.parameters?.['sentAt'] as number;
    const stage = msg.data || '';
    const now = Date.now();
    if (!PracticeProtocol.validTicket(ticket) || !PracticeProtocol.fresh(sent)) return;
    const session = msg.parameters?.['session'] as string;
    if (stage === 'ready') { this.receiveCheck(msg,ticket,session); return; }
    if (stage === 'closed') {
      if (this.session && session === this.session) this.disconnect('小点已关闭，授权已结束');
      return;
    }
    if (!this.session || session !== this.session) {
      if (stage === 'read') {
        if (this.session) this.disconnect('小点会话已变化，请重新核对');
        this.reply(ticket, stage, false);
      }
      return;
    }
    this.seen.forEach((until: number, id: string) => { if (now >= until) this.seen.delete(id); });
    if (stage === 'cancel') {
      // Unordered delivery: the cancellation can reach the provider before the original read.
      if (this.seen.size < 128) this.seen.set(ticket, now + PracticeProtocol.lifetime);
      if (this.ticket === ticket) this.release();
      return;
    }
    const page = this.page;
    const active = this.allowed && this.front && sent > this.changed;
    if (stage === 'read') {
      const search = msg.parameters?.['search'] as boolean;
      if (typeof search !== 'boolean' || search !== this.peerSearch) { this.disconnect('搜索设置已变化'); return; }
      if (this.seen.has(ticket) || this.seen.size >= 128) return;
      this.seen.set(ticket, now + PracticeProtocol.lifetime);
      const text = active && page && permitted(page, search) ? extract(page) : '';
      if (text) {
        this.release();
        this.ticket = ticket;
        this.projected = text;
        this.expiry = setTimeout(() => { if (this.ticket === ticket) this.release(); }, PracticeProtocol.lifetime);
        this.due = sent + PracticeProtocol.lifetime;
        this.search = search;
        this.next = 'submit';
      }
      this.reply(ticket, stage, !!text, text);
      if (text) { this.notice = '本题已交给小点'; this.refresh(); }
      return;
    }
    if (stage !== 'submit' && stage !== 'display') return;
    // Reconfirm the same lease before external submission and display, never return content twice.
    const ok = !!page && active && now < this.due && ticket === this.ticket && this.next === stage &&
      permitted(page,this.search) && !!this.projected && this.projected === extract(page);
    if (ok) {
      this.next = stage === 'submit' ? 'display' : '';
      if (stage === 'display') this.projected = '';
      this.notice = stage === 'submit' ? '已允许将本题发给模型' : '本题已核对，允许显示结果';
      this.refresh();
    } else if (ticket === this.ticket) this.release();
    this.reply(ticket, stage, ok);
  }
}
export const practiceSource = new PracticeSource();
