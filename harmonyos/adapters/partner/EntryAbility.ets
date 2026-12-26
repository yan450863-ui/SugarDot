import { UIAbility } from '@kit.AbilityKit';
import { window } from '@kit.ArkUI';
import { practiceSource } from '../PracticeSource';

export default class EntryAbility extends UIAbility {
  private visible: boolean = false;
  private stage?: window.WindowStage;
  private syncFocus = (): void => {
    let active = false;
    try { active = this.visible && !!this.stage?.getMainWindowSync().isFocused(); } catch (_) {}
    practiceSource.foreground(active);
  };
  onWindowStageCreate(stage: window.WindowStage): void {
    this.stage = stage;
    practiceSource.open(this.context.abilityInfo.bundleName).then(() => {
      if (this.stage === stage) this.syncFocus();
    }).catch(() => { if (this.stage === stage) practiceSource.close(); });
    try {
      stage.on('windowStageEvent', this.syncFocus);
      stage.loadContent('pages/Index').catch(() => { if (this.stage === stage) practiceSource.close(); });
    } catch (_) {
      practiceSource.close();
    }
  }
  onForeground(): void { this.visible = true; this.syncFocus(); }
  onBackground(): void { this.visible = false; practiceSource.foreground(false); }
  onWindowStageDestroy(): void {
    practiceSource.close();
    try { this.stage?.off('windowStageEvent', this.syncFocus); } catch (_) {}
    this.stage = undefined;
  }
}
