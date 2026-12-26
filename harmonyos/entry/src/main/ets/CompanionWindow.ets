import { ScreenInput } from './ScreenInput';
import { common } from '@kit.AbilityKit';
import { window } from '@kit.ArkUI';
import { image } from '@kit.ImageKit';

// Observe our own main window only. The user, never the web page, changes its mode.
class CompanionWindow {
  private main?: window.Window;
  private notify?: (value: boolean) => void;
  private changed = (status: window.WindowStatusType): void => {
    if (this.notify) this.notify(status === window.WindowStatusType.FLOATING);
  };
  attach(main: window.Window): void {
    this.detach();
    this.main = main;
    try {
      main.on('windowStatusChange', this.changed);
    } catch (_) {
      this.main = undefined;
    }
  }
  detach(): void {
    try {
      this.main?.off('windowStatusChange', this.changed);
    } catch (_) {}
    this.main = undefined;
    if (this.notify) this.notify(false);
    this.unbind();
  }
  bind(fn: (value: boolean) => void): void {
    this.notify = fn;
    fn(this.floating());
  }
  unbind(): void {
    this.notify = undefined;
  }
  floating(): boolean {
    try {
      return (
        this.main !== undefined && this.main.getWindowStatus() === window.WindowStatusType.FLOATING
      );
    } catch (_) {
      return false;
    }
  }
  async once(context: common.UIAbilityContext, live: () => boolean): Promise<Uint8Array> {
    if (ScreenInput.directOnly) throw new Error('仅支持点球直读');
    const main = this.main;
    if (!main || !live() || !this.floating()) throw new Error('window');
    // This consent is per snapshot, even if the OS permission was granted earlier.
    const consent = await main
      .getUIContext()
      .getPromptAction()
      .showDialog({
        title: '仅截取当前屏幕一次？',
        message:
          '整屏可能包含通知、小点和其他应用内容。截图只在本机预览，框选后还需单独确认发送。请避开隐私页面。',
        buttons: [
          { text: '取消', color: '#59708B' },
          { text: '截取一次', color: '#175DCC' },
        ],
      });
    const valid = (): boolean => live() && main === this.main && this.floating();
    if (consent.index !== 1 || !valid()) throw new Error('cancel');
    await ScreenInput.authorize(context);
    if (!valid()) throw new Error('cancel');
    const pixels = await ScreenInput.frame();
    try {
      if (!valid()) throw new Error('closed');
      const packer = image.createImagePacker();
      try {
        const options: image.PackingOption = { format: 'image/jpeg', quality: 86 };
        const buffer = await packer.packToData(pixels, options);
        if (!valid() || !buffer.byteLength || buffer.byteLength > 4194304) throw new Error('size');
        return new Uint8Array(buffer);
      } finally {
        await packer.release();
      }
    } finally {
      await pixels.release();
    }
  }
}
export const companionWindow = new CompanionWindow();
