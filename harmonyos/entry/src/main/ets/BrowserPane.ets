import { webview } from '@kit.ArkWeb';
import { isWebAddress } from './NovaHost';

@Component
export struct BrowserPane {
  initialAddress: string = '';
  reader: webview.WebviewController = new webview.WebviewController();
  closePage: () => void = () => {};
  @State private failed: string = '';
  @State private currentUrl: string = '';
  @State private loadProgress: number = 0;
  build() {
    Column() {
      Row({ space: 8 }) {
        Button('‹').width(42).height(42).accessibilityText('后退').onClick(() => {
          try { if (this.reader.accessBackward()) this.reader.backward(); } catch (_) {}
        })
        Button('›').width(42).height(42).accessibilityText('前进').onClick(() => {
          try { if (this.reader.accessForward()) this.reader.forward(); } catch (_) {}
        })
        Button('刷新').width(60).height(42).fontSize(14).padding(0).onClick(() => {
          try { this.reader.refresh(); } catch (_) {}
        })
        Text((this.currentUrl || this.initialAddress).split('/')[2]).fontSize(13).maxLines(1)
          .textOverflow({ overflow: TextOverflow.Ellipsis }).layoutWeight(1)
        Button('完成').width(60).height(42).fontSize(14).padding(0).onClick(() => this.closePage())
      }.width('100%').height(45).padding({ left: 10, right: 10 })
      Progress({ value: this.loadProgress, total: 100, type: ProgressType.Linear })
        .width('100%').height(3).color('#4380DF')
        .visibility(this.loadProgress > 0 && this.loadProgress < 100 ? Visibility.Visible : Visibility.Hidden)
      Web({ src: this.initialAddress, controller: this.reader, incognitoMode: true, renderMode: RenderMode.SYNC_RENDER })
        .layoutWeight(1).width('100%').javaScriptAccess(true).domStorageAccess(false)
        .fileAccess(false).onlineImageAccess(true).multiWindowAccess(false).allowWindowOpenMethod(false)
        .mixedMode(MixedMode.None).geolocationAccess(false)
        .blockNetwork(false).onPageBegin((event: OnPageBeginEvent) => {
          if (!isWebAddress(event.url)) { try { this.reader.stop(); } catch (_) {} }
          else { this.currentUrl = event.url; this.failed = ''; }
        }).onPageEnd((event: OnPageEndEvent) => {
          if (isWebAddress(event.url)) this.currentUrl = event.url;
        }).onProgressChange((event: OnProgressChangeEvent) => { this.loadProgress = event.newProgress; })
        .onShowFileSelector((event: OnShowFileSelectorEvent): boolean => {
          event.result.handleFileList([]); return true;
        }).onPermissionRequest((event: OnPermissionRequestEvent) => { event.request.deny(); })
        .onOverrideUrlLoading((event: WebResourceRequest): boolean => {
          return !isWebAddress(event.getRequestUrl());
        }).onLoadIntercept((event: OnLoadInterceptEvent): boolean => {
          return !isWebAddress(event.data.getRequestUrl());
        }).onSslErrorEventReceive((event: OnSslErrorEventReceiveEvent) => {
          event.handler.handleCancel();
          this.failed = '网站证书验证失败，已停止加载。';
        }).onDownloadStart(() => { this.failed = '此浏览器仅供查看网页，未下载文件。'; })
        .onErrorReceive((event: OnErrorReceiveEvent) => {
          if (event.request.isMainFrame()) this.failed = '网页加载失败，网络或地址可能不可用。';
        }).onHttpErrorReceive((event: OnHttpErrorReceiveEvent) => {
          if (event.request.isMainFrame()) this.failed = '网页返回 HTTP ' + event.response.getResponseCode() + '。';
        })
      if (this.failed) {
        Text(this.failed).fontSize(14).height(48).width('100%').padding(8)
      }
    }.width('100%').height('100%').backgroundColor($r('app.color.start_bg'))
  }
}
