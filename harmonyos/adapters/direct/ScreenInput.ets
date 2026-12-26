import { common } from '@kit.AbilityKit';
import { image } from '@kit.ImageKit';

// Deliberately no platform capture dependency, permission request or fallback.
export class ScreenInput {
  static readonly directOnly: boolean = true;
  static authorize(_context: common.UIAbilityContext): Promise<void> {
    return Promise.reject(new Error('仅支持点球直读'));
  }
  static frame(_excludeWindow?: number): Promise<image.PixelMap> {
    return Promise.reject(new Error('仅支持点球直读'));
  }
}
