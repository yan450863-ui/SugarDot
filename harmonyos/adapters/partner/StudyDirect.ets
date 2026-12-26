import { commonEventManager } from '@kit.BasicServicesKit';
import { util } from '@kit.ArkTS';
import { PracticeProtocol } from './PracticeProtocol';

// Build-time alternative to the accessibility adapter. Eligibility means only local API availability.
export class StudyDirect {
  static readonly edition: string = 'partner';
  onInvalidated?: () => void;
  private self: string;
  private session: string = '';
  private host: string = '';
  private search: boolean = false;
  private disclosed: boolean = false;
  onStarted(host: string, search: boolean): void {
    if (this.closed || !this.sub || !PracticeProtocol.validHost(host)) return;
    this.host = host;
    this.search = search;
    this.session = util.generateRandomUUID();
  }
  private respond(ticket: string, stage: string): void {
    if (!this.session || !PracticeProtocol.validTicket(ticket)) return;
    try {
      commonEventManager.publish(PracticeProtocol.request, {
        bundleName: PracticeProtocol.source, data: stage,
        parameters: { ticket: ticket, sentAt: Date.now(), session: this.session,
          host: stage === 'ready' ? this.host : '', search: this.search }
      }, () => {});
    } catch (_) {}
  }
  private sub?: commonEventManager.CommonEventSubscriber;
  private closed: boolean = false;
  private ticket: string = '';
  private stage: string = '';
  private tappedAt: number = 0;
  private due: number = 0;
  private finish?: (ok: boolean, value: string) => void;
  private abortOpen?: () => void;
  constructor(self: string) { this.self = self; }
  static status(self: string): string {
    return self === PracticeProtocol.reader && canIUse('SystemCapability.Notification.CommonEvent') ? 'enabled' : 'unsupported';
  }
  async open(): Promise<void> {
    if (this.closed || this.sub || this.abortOpen || StudyDirect.status(this.self) !== 'enabled') throw new Error('直读未启用');
    let timer = 0;
    const end = Date.now() + 2500;
    const limit = new Promise<void>((_resolve, reject) => {
      const abort = (): void => reject(new Error('timeout'));
      this.abortOpen = abort;
      timer = setTimeout(abort, 2500);
    });
    try {
      await Promise.race([this.listen(), limit]);
      if (this.closed || Date.now() >= end) throw new Error('closed');
    } catch (_) {
      this.close();
      throw new Error('直读消息通道不可用');
    } finally {
      clearTimeout(timer);
      this.abortOpen = undefined;
    }
  }
  private async listen(): Promise<void> {
    const sub = await commonEventManager.createSubscriber({
      events: [PracticeProtocol.response], publisherBundleName: PracticeProtocol.source
    });
    if (this.closed) return;
    await commonEventManager.subscribeToEvent(sub, (msg) => {
      if (this.closed || this.sub !== sub || msg.event !== PracticeProtocol.response ||
          msg.bundleName !== PracticeProtocol.source) return;
      const stage = msg.parameters?.['stage'] as string;
      const ticket = msg.parameters?.['ticket'] as string;
      if (stage === 'check') {
        if (!this.session || msg.data || !PracticeProtocol.validTicket(ticket) ||
            !PracticeProtocol.fresh(msg.parameters?.['sentAt'] as number)) return;
        this.disclosed = true;
        this.respond(ticket, 'ready');
        return;
      }
      if (!this.ticket || ticket !== this.ticket) return;
      if (stage === 'lost') {
        this.ticket = '';
        this.finish?.(false, '');
        this.onInvalidated?.();
        return;
      }
      if (this.stage === stage) this.finish?.(msg.parameters?.['ok'] === true, msg.data || '');
    });
    if (this.closed) {
      try { commonEventManager.unsubscribe(sub); } catch (_) {}
      return;
    }
    this.sub = sub;
  }
  private send(stage: string, ticket: string, search: boolean): void {
    commonEventManager.publish(PracticeProtocol.request, {
      bundleName: PracticeProtocol.source, data: stage,
      parameters: { ticket: ticket, sentAt: stage === 'read' ? this.tappedAt : Date.now(), search: search, session: this.session }
    }, (err) => {
      if (err && this.ticket === ticket && this.stage === stage) this.finish?.(false, '');
    });
  }
  private ask(stage: string, search: boolean): Promise<string> {
    return new Promise<string>((resolve, reject) => {
      const id = this.ticket;
      if (this.closed || !this.sub || this.finish || !id || Date.now() >= this.due) {
        reject(new Error('练习未接入')); return;
      }
      this.stage = stage;
      const now = Date.now();
      const until = Math.min(this.due, (stage === 'read' ? this.tappedAt : now) + PracticeProtocol.wait);
      const timer = setTimeout(() => {
        if (this.ticket === id && this.stage === stage) this.finish?.(false,'');
      }, until - now);
      this.finish = (ok: boolean, text: string): void => {
        clearTimeout(timer);
        this.finish = undefined;
        this.stage = '';
        const expired = Date.now() >= until || Date.now() < now;
        if (!ok || expired || id !== this.ticket || typeof text !== 'string' ||
            (stage === 'read' ? !text || text.length > 6000 : !!text)) {
          reject(new Error(expired ? '练习未接入' : '本页未授权'));
        } else resolve(text);
      };
      try { this.send(stage,id,search); } catch (_) { this.finish?.(false,''); }
    });
  }
  read(search: boolean = false, tappedAt: number = Date.now()): Promise<string> {
    const elapsed = Date.now() - tappedAt;
    if (elapsed < 0 || elapsed >= PracticeProtocol.wait) return Promise.reject(new Error('题面已变'));
    if (this.ticket || this.closed || !this.sub) return Promise.reject(new Error('直读未连接'));
    if (!this.session || search !== this.search) return Promise.reject(new Error('本页未授权'));
    this.ticket = util.generateRandomUUID();
    this.tappedAt = tappedAt;
    this.due = tappedAt + PracticeProtocol.lifetime;
    return this.ask('read',search);
  }
  async verify(stage: string): Promise<boolean> {
    if (stage !== 'submit' && stage !== 'display') return false;
    try { await this.ask(stage,false); return !!this.ticket && !this.closed; } catch (_) { return false; }
  }
  cancel(): void {
    const id = this.ticket;
    this.ticket = '';
    this.finish?.(false,'');
    if (id && this.sub) {
      try { this.send('cancel',id,false); } catch (_) {}
    }
  }
  close(): void {
    this.closed = true;
    this.onInvalidated = undefined;
    this.abortOpen?.();
    this.cancel();
    if (this.disclosed) this.respond(this.session, 'closed');
    this.session = '';
    this.host = '';
    this.disclosed = false;
    const sub = this.sub;
    this.sub = undefined;
    if (sub) {
      try { commonEventManager.unsubscribe(sub); } catch (_) {}
    }
  }
}
