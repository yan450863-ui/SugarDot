import { AbilityConstant, Want, common } from '@kit.AbilityKit';
import { systemShare } from '@kit.ShareKit';
import { uniformTypeDescriptor } from '@kit.ArkData';

// One pending text record. No file URIs, automatic links, contacts or commands.
class ShareInbox {
  private value: string = '';
  private revision: number = 0;
  private notify?: () => void;
  bind(fn: () => void): void {
    this.notify = fn;
    if (this.value) fn();
  }
  unbind(): void {
    this.notify = undefined;
  }
  take(): string {
    const text = this.value;
    this.value = '';
    return text;
  }
  async receive(want: Want, param: AbilityConstant.LaunchParam): Promise<void> {
    if (
      param.launchReasonMessage !== 'ReasonMessage_SystemShare' ||
      want.action !== 'ohos.want.action.sendData'
    )
      return;
    const order = ++this.revision;
    const records = (await systemShare.getSharedData(want)).getRecords();
    if (this.revision !== order || records.length !== 1) return;
    const record = records[0];
    if (
      record.utd !== uniformTypeDescriptor.UniformDataType.TEXT &&
      record.utd !== uniformTypeDescriptor.UniformDataType.PLAIN_TEXT &&
      record.utd !== uniformTypeDescriptor.UniformDataType.HYPERLINK
    )
      return;
    const text = record.content;
    if (record.uri || !text || !text.trim() || text.length > 12000 || text.includes('\0')) return;
    this.value = text;
    if (this.notify) this.notify();
  }
}
export const inbox = new ShareInbox();

export async function shareText(context: common.UIAbilityContext, text: string): Promise<string> {
  const data = new systemShare.SharedData({
    utd: uniformTypeDescriptor.UniformDataType.PLAIN_TEXT,
    content: text,
  });
  const controller = new systemShare.ShareController(data);
  await controller.show(context, {
    previewMode: systemShare.SharePreviewMode.DETAIL,
    selectionMode: systemShare.SelectionMode.SINGLE,
  });
  return '已打开分享面板，未确认发送。';
}
