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
      const main = stage.getMainWindowSync();
      companionWindow.attach(main);
      try { main.setWindowLayoutFullScreen(false).catch(() => {}); } catch (_) {}
    } catch (_) {}
    // Leave floating windows movable. The main window's status is reliable after the page loads.
    stage.loadContent('pages/Index').then(() => {
      try {
        const main = stage.getMainWindowSync();
        if (main.getWindowStatus() !== window.WindowStatusType.FULL_SCREEN) return;
        main.setWindowDecorVisible(false);
        main.setWindowTitleButtonVisible(false, false, false);
      } catch (_) {}
    });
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
