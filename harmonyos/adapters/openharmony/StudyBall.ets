import { common } from '@kit.AbilityKit';

// No floating ball entitlement on the portable build. Keep offline OCR available.
class UnavailableBall {
  availability(): string { return 'unsupported'; }
  status(): string { return 'off'; }
  take(): string { return ''; }
  source(): string { return ''; }
  searching(): boolean { return false; }
  smart(): boolean { return false; }
  foreground(_front: boolean): void {}
  bind(_notify: (value: string) => void): void {}
  unbind(): void {}
  disableAI(): void {}
  async start(_context: common.UIAbilityContext, _url: string = '', _key: string = '',
    _model: string = '', _source: string = '', _search: boolean = false): Promise<void> {
    throw new Error('此版本不支持闪控球，请使用选图识字。');
  }
  async stop(): Promise<void> {}
}
export const studyBall = new UnavailableBall();
