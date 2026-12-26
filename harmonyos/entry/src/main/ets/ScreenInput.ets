import { abilityAccessCtrl, common, Permissions } from '@kit.AbilityKit';
import { screenshot } from '@kit.ArkUI';
import { image } from '@kit.ImageKit';

// Only the regular edition contains this implementation. Callers retain consent and lifetime checks.
export class ScreenInput {
  static readonly directOnly: boolean = false;
  static async authorize(context: common.UIAbilityContext): Promise<void> {
    const result = await abilityAccessCtrl.createAtManager().requestPermissionsFromUser(context, [
      'ohos.permission.CUSTOM_SCREEN_CAPTURE' as Permissions,
    ]);
    if (result.authResults[0] !== 0) throw new Error('permission');
  }
  static frame(excludeWindow?: number): Promise<image.PixelMap> {
    if (excludeWindow === undefined) return screenshot.capture({ displayId: 0 });
    return screenshot.capture({ displayId: 0, blackWindowIds: [excludeWindow] });
  }
}
