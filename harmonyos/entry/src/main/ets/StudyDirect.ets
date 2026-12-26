import { StudyGate } from './StudyGate';
import { commonEventManager } from '@kit.BasicServicesKit';
import { util } from '@kit.ArkTS';

// The UI can inspect registration, but cannot request page text. The native ball owns the channel.
export class StudyDirect {
  static readonly edition: string = 'direct';
  // A cooperative provider may invalidate a particular question while the model is running.
  onInvalidated?: () => void;
  // Only the explicitly paired lab adapter implements the receiver-disclosure hook.
  onStarted?: (host: string, search: boolean) => void;
  private self: string;
  private target: string = '';
  private subscriber?: commonEventManager.CommonEventSubscriber;
  private ticket: string = '';
  private pending?: (status: string, owner: string, text: string) => void;
  private closed: boolean = false;
  private abortSubscribe?: () => void;
  constructor(self: string) {
    this.self = self;
  }
  static status(self: string): string {
    return StudyGate.inspect(self).status();
  }
  async open(): Promise<void> {
    if (!this.authorized()) throw new Error('直读未启用');
    // The handshake deadline starts after registration. Bound registration separately, including
    // createSubscriber(), and never let a late OS completion revive a closed session.
    let timer = 0;
    const until = Date.now() + 2500;
    const timeout = new Promise<void>((_resolve, reject) => {
      const abort = (): void => reject(new Error('subscription'));
      this.abortSubscribe = abort;
      timer = setTimeout(abort, 2500);
    });
    try {
      await Promise.race([this.subscribe(), timeout]);
      if (this.closed || Date.now() >= until) throw new Error('subscription');
    } catch (_) {
      this.close();
      throw new Error('直读消息通道不可用');
    } finally {
      this.abortSubscribe = undefined;
      clearTimeout(timer);
    }
    if (!this.authorized()) throw new Error('直读未启用');
    await this.ask('ping');
    if (!this.authorized()) throw new Error('直读未启用');
  }
  private async subscribe(): Promise<void> {
    const name = this.self + '.STUDY_DIRECT.RESULT';
    const sub = await commonEventManager.createSubscriber({events: [name], publisherBundleName: this.self});
    if (this.closed) throw new Error('已取消');
    await commonEventManager.subscribeToEvent(sub, (msg) => {
      if (sub !== this.subscriber || msg.event !== name || !this.ticket ||
          msg.parameters?.['ticket'] !== this.ticket) return;
      this.pending?.(msg.parameters?.['status'] as string, msg.parameters?.['owner'] as string, msg.data || '');
    });
    if (this.closed) {
      try { commonEventManager.unsubscribe(sub); } catch (_) {}
      throw new Error('已取消');
    }
    this.subscriber = sub;
  }
  private send(action: string, ticket: string): void {
    commonEventManager.publish(this.self + '.STUDY_DIRECT', {
      bundleName: this.self, data: action, parameters: { ticket: ticket, target: this.target, sentAt: Date.now() },
    }, (err) => { if (err && this.ticket === ticket) this.pending?.('直读未连接', '', ''); });
  }
  private ask(action: string): Promise<string> {
    return new Promise<string>((resolve, reject) => {
      if (this.closed || !this.subscriber || this.pending) { reject(new Error('直读未连接')); return; }
      const id = util.generateRandomUUID();
      const ms = action === 'ping' ? 1800 : 6500;
      const until = Date.now() + ms;
      this.ticket = id;
      const timer = setTimeout(() => {
        if (this.ticket === id) this.cancel('直读未连接');
      }, ms);
      // The OS can mark the extension enabled before onConnect has finished registering.
      // Only retry the content-free handshake; never retry a read or model submission.
      let retry = 0;
      if (action === 'ping') {
        retry = setTimeout(() => {
          if (this.ticket !== id || Date.now() >= until) return;
          if (!this.authorized()) { this.pending?.('直读未启用', '', ''); return; }
          try { this.send('ping', id); } catch (_) { this.pending?.('直读未连接', '', ''); }
        }, 600);
      }
      this.pending = (status: string, owner: string, text: string): void => {
        if (retry) clearTimeout(retry);
        clearTimeout(timer);
        this.pending = undefined;
        this.ticket = '';
        if (Date.now() >= until) reject(new Error('直读未连接'));
        else if (action === 'ping' && status === 'ready') resolve('');
        else if (action === 'read' && status === 'ok' && owner && owner !== this.self &&
            (!this.target || owner === this.target) && text && text.length <= 6000) {
          this.target = owner;
          resolve(text);
        } else reject(new Error(status || '页面不可读'));
      };
      try { this.send(action, id); } catch (_) { this.pending?.('直读未连接', '', ''); }
    });
  }
  authorized(): boolean {
    return !this.closed && StudyDirect.status(this.self) === 'enabled';
  }
  verify(_stage: string): Promise<boolean> {
    // This legacy channel can recheck OS authorization, not the source app's question identity.
    return Promise.resolve(this.authorized());
  }
  read(_search: boolean = false, tappedAt: number = Date.now()): Promise<string> {
    const elapsed = Date.now() - tappedAt;
    if (elapsed < 0 || elapsed >= 1800) return Promise.reject(new Error('直读未连接'));
    if (!this.authorized()) return Promise.reject(new Error('无读取权限'));
    return this.ask('read');
  }
  cancel(reason: string = '已取消'): void {
    const id = this.ticket;
    if (!id) return;
    this.pending?.(reason, '', '');
    try { this.send('cancel', id); } catch (_) {}
  }
  close(): void {
    this.closed = true;
    this.abortSubscribe?.();
    this.cancel();
    this.target = '';
    const sub = this.subscriber;
    this.subscriber = undefined;
    if (sub) {
      try { commonEventManager.unsubscribe(sub); } catch (_) {}
    }
  }
}
