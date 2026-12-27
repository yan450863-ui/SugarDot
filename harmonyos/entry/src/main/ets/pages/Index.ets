import { webview } from '@kit.ArkWeb';
import { common } from '@kit.AbilityKit';
import { NovaHost } from '../NovaHost';

@Entry
@Component
struct Index {
  private controller: webview.WebviewController = new webview.WebviewController();
  private host: NovaHost = new NovaHost(this.controller);

  aboutToAppear(): void {
    this.host.attach(this.getUIContext().getHostContext() as common.UIAbilityContext);
  }

  aboutToDisappear(): void {
    this.host.shutdown();
    try { this.controller.deleteJavaScriptRegister('NovaHost'); } catch (_) {}
  }

  onBackPress(): boolean {
    // The local page may have a modal or an approval prompt open.
    this.controller.runJavaScript('window.sugarBack()').then((value: string) => {
      if (value !== 'true') {
        const context = this.getUIContext().getHostContext() as common.UIAbilityContext;
        context.moveAbilityToBackground().catch(() => {});
      }
    }).catch(() => {});
    return true;
  }

  build() {
    Column() {
      Web({ src: $rawfile('index.html'), controller: this.controller })
        .width('100%')
        .height('100%')
        .javaScriptAccess(true)
        .domStorageAccess(true)
        .fileAccess(false)
        .blockNetwork(true)
        .onlineImageAccess(false)
        .multiWindowAccess(false)
        .javaScriptProxy({
          object: this.host, name: 'NovaHost', controller: this.controller,
          methodList: ['modelKey', 'complete', 'magpieModels', 'githubRelease', 'cancel', 'pickFile', 'saveFile', 'mcp', 'handoff', 'guestChunk', 'takeSharedText', 'snapshotOnce', 'studyControl', 'studyBeginAI', 'studyAISession', 'studyBackend', 'studyAvailability', 'studyDirectStatus']
        })
        .onPageEnd(() => { this.host.pageReady(); })
        .onOverrideUrlLoading((request: WebResourceRequest) => {
          return request.getRequestUrl() !== 'resource://rawfile/index.html';
        })
    }.height('100%').width('100%').backgroundColor($r('app.color.start_bg'))
  }
}
