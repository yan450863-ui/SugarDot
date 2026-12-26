import { AbilityConstant, Want, common } from '@kit.AbilityKit';
// OpenHarmony has no Huawei ShareKit. This build removes the share intent from its manifest.
class DisabledInbox {
  bind(_fn: () => void): void {}
  unbind(): void {}
  take(): string {
    return '';
  }
  async receive(_want: Want, _param: AbilityConstant.LaunchParam): Promise<void> {}
}
export const inbox = new DisabledInbox();
export async function shareText(_context: common.UIAbilityContext, _text: string): Promise<string> {
  throw new Error('No Share Kit in this SDK.');
}
