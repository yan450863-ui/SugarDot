import { ShareExtensionAbility, UIExtensionContentSession, Want, AbilityConstant } from '@kit.AbilityKit';
import { commonEventManager } from '@kit.BasicServicesKit';
import { systemShare } from '@kit.ShareKit';
import { uniformTypeDescriptor } from '@kit.ArkData';
import { util } from '@kit.ArkTS';

// This extension never starts EntryAbility, holds a model key or performs a network request.
// The OS can run it in a different process. Confine both directions to this application.
class StudyShare extends ShareExtensionAbility {
  private systemLaunch: boolean = false;
  private active?: UIExtensionContentSession;
  private cancel?: () => void;
  onCreate(param: AbilityConstant.LaunchParam): void {
    this.systemLaunch = param.launchReasonMessage === 'ReasonMessage_SystemShare';
  }
  onSessionCreate(want: Want, session: UIExtensionContentSession): void {
    this.cancel?.();
    this.active = session;
    this.receive(want, session).catch(() => {});
  }
  onSessionDestroy(session: UIExtensionContentSession): void {
    if (session !== this.active) return;
    this.active = undefined;
    this.cancel?.();
  }
  private async receive(want: Want, session: UIExtensionContentSession): Promise<void> {
    let message = '请只分享一道题的文字，不要分享图片、链接或文件。';
    let accepted = false;
    try {
      if (!this.systemLaunch || want.action !== 'ohos.want.action.sendData') throw new Error('source');
      const records = (await systemShare.getSharedData(want)).getRecords();
      if (records.length !== 1 || this.active !== session) throw new Error('records');
      const record = records[0];
      const text = record.content?.trim();
      if (record.uri || !text || text.length > 12000 || /\0|https?:\/\//i.test(text) ||
        (record.utd !== uniformTypeDescriptor.UniformDataType.PLAIN_TEXT &&
        record.utd !== uniformTypeDescriptor.UniformDataType.TEXT)) throw new Error('text');
      message = '请先在小点开启「分享文字」闪控球，再分享题目。';
      accepted = await this.offer(text, session);
    } catch (_) {}
    if (this.active !== session) return;
    if (accepted) {
      await session.terminateSelfWithResult({ resultCode: systemShare.ShareAbilityResultCode.CLOSE });
    } else {
      await session.terminateSelfWithResult({ resultCode: systemShare.ShareAbilityResultCode.ERROR,
        want: { parameters: { message: message } } });
    }
  }
  private async offer(text: string, session: UIExtensionContentSession): Promise<boolean> {
    const bundle = this.context.applicationInfo.name;
    if (!bundle) return false;
    const event = bundle + '.STUDY_SELECTION';
    const ticket = util.generateRandomUUID();
    const ack = await commonEventManager.createSubscriber({
      events: [event + '.ACK'], publisherBundleName: bundle,
    });
    if (this.active !== session) return false;
    return new Promise<boolean>((resolve) => {
      let ended = false;
      let timer = 0;
      const finish = (ok: boolean): void => {
        if (ended) return;
        ended = true;
        this.cancel = undefined;
        clearTimeout(timer);
        try { commonEventManager.unsubscribe(ack); } catch (_) {}
        resolve(ok);
      };
      this.cancel = () => finish(false);
      timer = setTimeout(() => finish(false), 2500);
      try {
        commonEventManager.subscribeToEvent(ack, (data) => {
          if (data.event === event + '.ACK' && data.data === ticket) finish(true);
        }).then(() => {
          // The session can close or expire while the system is registering the listener.
          if (ended || this.active !== session) {
            try { commonEventManager.unsubscribe(ack); } catch (_) {}
            return;
          }
          commonEventManager.publish(event, {
            bundleName: bundle, data: text, parameters: { ticket: ticket, sentAt: Date.now() },
          }, (error) => { if (error) finish(false); });
        }).catch(() => finish(false));
      } catch (_) { finish(false); }
    });
  }
}
export default StudyShare;
