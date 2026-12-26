import { AbilityConstant, UIAbility, Want } from '@kit.AbilityKit';
import { window } from '@kit.ArkUI';
import { companionWindow } from '../CompanionWindow';
import { studyBall } from '../StudyBall';
import { inbox } from '../ShareInbox';

export default class EntryAbility extends UIAbility {
  onCreate(want: Want, param: AbilityConstant.LaunchParam): void {
    inbox.receive(want, param).catch(() => {});
  }
  onNewWant(want: Want, param: AbilityConstant.LaunchParam): void {
    inbox.receive(want, param).catch(() => {});
  }
  onWindowStageCreate(stage: window.WindowStage): void {
    try {
      companionWindow.attach(stage.getMainWindowSync());
    } catch (_) {}
    stage.loadContent('pages/Index');
  }
  onForeground(): void {
    studyBall.foreground(true);
  }
  onBackground(): void {
    studyBall.foreground(false);
  }
  onWindowStageDestroy(): void {
    studyBall.foreground(false);
    studyBall.stop().catch(() => {});
    companionWindow.detach();
  }
}
