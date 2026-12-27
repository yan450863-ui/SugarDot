import { AccessibilityExtensionAbility } from '@kit.AccessibilityKit';
import { commonEventManager, BusinessError } from '@kit.BasicServicesKit';
import { StudyNodes } from './StudyNodes';

// No accessibility-event handler, keyboard hook, gestures, storage or network client.
// The system must connect this extension; only an app-scoped tap request may query a root.
class StudyAccess extends AccessibilityExtensionAbility {
  private revision: number = 0;
  private subscriber?: commonEventManager.CommonEventSubscriber;
  private active: string = '';
  private last: string = '';
  onConnect(): void {
    this.onDisconnect();
    this.listen(this.revision).catch(() => {});
  }
  onDisconnect(): void {
    this.revision++;
    this.active = '';
    const sub = this.subscriber;
    this.subscriber = undefined;
    if (sub) {
      try { commonEventManager.unsubscribe(sub); } catch (_) {}
    }
  }
  private async listen(round: number): Promise<void> {
    const self = this.context.applicationInfo.name;
    if (!self) return;
    const event = self + '.STUDY_DIRECT';
    const sub = await commonEventManager.createSubscriber({ events: [event], publisherBundleName: self });
    if (round !== this.revision) return;
    await commonEventManager.subscribeToEvent(sub, (msg) => {
      if (sub !== this.subscriber || msg.event !== event) return;
      const ticket = msg.parameters?.['ticket'] as string;
      if (typeof ticket !== 'string' || !/^[a-f0-9-]{36}$/i.test(ticket)) return;
      if (msg.data === 'cancel') {
        if (this.active === ticket) this.active = '';
        this.last = ticket;
        return;
      }
      const sent = msg.parameters?.['sentAt'] as number;
      const target = msg.parameters?.['target'] as string;
      if (!Number.isFinite(sent) || Date.now() < sent || Date.now() - sent > 1800 ||
          typeof target !== 'string' || target.length > 256 || this.last === ticket) return;
      this.last = ticket;
      if (msg.data === 'ping') {
        this.reply(self, ticket, '', '', 'ready');
      } else if (msg.data === 'read') {
        this.active = ticket;
        this.read(self, ticket, target, sent, round).catch(() => {});
      }
    });
    if (round !== this.revision) {
      try { commonEventManager.unsubscribe(sub); } catch (_) {}
      return;
    }
    this.subscriber = sub;
  }
  private reply(self: string, ticket: string, owner: string, text: string, status: string): void {
    commonEventManager.publish(self + '.STUDY_DIRECT.RESULT', {
      bundleName: self, data: text, parameters: { ticket: ticket, owner: owner, status: status },
    }, () => {});
  }
  private async read(self: string, ticket: string, target: string, sent: number, round: number): Promise<void> {
    const live = (): boolean => this.active === ticket && round === this.revision &&
      Date.now() >= sent && Date.now() - sent < 6500;
    try {
      const nodes = new StudyNodes(live);
      const text = await nodes.read(this.context, self, target);
      if (live()) this.reply(self, ticket, nodes.owner, text, 'ok');
    } catch (error) {
      const known = ['非本次应用', '请到题目页', '窗口已变', '含输入框', '页面过长', '未找到窗口',
        '请对准题目', '未找到题', '需看原图', '多题同屏', '选项不全', '含隐私信息', '题目过长', '选项重复'];
      const message = (error as Error).message;
      const reason = (error as BusinessError).code === 9300003 || (error as BusinessError).code === 201 ?
        '无读取权限' : known.includes(message) ? message : '页面不可读';
      if (live()) this.reply(self, ticket, '', '', reason);
    } finally {
      if (this.active === ticket) this.active = '';
    }
  }
}
export default StudyAccess;
