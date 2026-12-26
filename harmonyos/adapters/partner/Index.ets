import { PracticePage, PracticeStatus, practiceSource } from '../PracticeSource';

// Synthetic exercise content only. The UI and the authorized projection share the same page object.
function example(stem: string, options: string[]): PracticePage {
  return { mode: 'practice', protectedPage: false, complete: true, textOnly: true,
    allowAssist: true, allowExternal: true, allowSearch: false, kind: '单选题', stem: stem, options: options };
}

@Entry
@Component
struct Index {
  private pages: PracticePage[] = [example('下列哪个数是偶数？', ['9', '12', '17', '21']),
    example('水的化学式是什么？', ['H₂O', 'CO₂', 'NaCl', 'O₂']),
    example('一小时有多少分钟？', ['24', '30', '60', '90'])];
  @State index: number = 0;
  @State info: PracticeStatus = new PracticeStatus();
  onPageShow(): void {
    practiceSource.onChange = (status: PracticeStatus): void => { this.info = status; };
    practiceSource.setPage(this.pages[this.index]);
  }
  onPageHide(): void {
    practiceSource.onChange = undefined;
    practiceSource.setPage();
    this.info = new PracticeStatus();
  }
  build() {
    Scroll() {
      Column({ space: 14 }) {
        Text('原生练习 · 联调').fontSize(15).fontColor('#175D70').fontWeight(FontWeight.Medium)
        Text('单选题  ' + (this.index + 1) + ' / ' + this.pages.length).fontSize(17).fontColor('#527071')
        Text(this.pages[this.index].stem).fontSize(25).fontWeight(FontWeight.Bold).fontColor('#102D31').margin({bottom:8})
        ForEach(this.pages[this.index].options, (item: string, i: number) => {
          Text('ABCD'.charAt(i) + '     ' + item).fontSize(19).fontColor('#153F44').padding(16)
            .width('100%').backgroundColor('#FFFFFF').borderRadius(14)
        }, (item: string) => item)
        Button('下一题').width('100%').height(48).backgroundColor('#13685B').onClick(() => {
          this.index = (this.index + 1) % this.pages.length;
          practiceSource.setPage(this.pages[this.index]);
        })
        Divider().color('#D4DFDE').margin({top:10})
        Column({ space: 10 }) {
          Text(this.info.message).fontWeight(FontWeight.Medium).fontSize(17)
            .fontColor(this.info.allowed ? '#13685B' : '#244150')
          if (this.info.host) {
            Text('模型服务：' + this.info.host).fontSize(16).fontColor('#153F44')
            Text(this.info.search ? '联网搜索：开启' : '联网搜索：关闭').fontSize(14).fontColor('#486564')
          }
          if (this.info.allowed) {
            Button('撤销本次授权').width('100%').height(44).backgroundColor('#943628')
              .onClick(() => practiceSource.consent(false))
          } else {
            if (this.info.canAllow) {
              Button('允许本次练习点球直读').width('100%').height(44).backgroundColor('#13685B')
                .onClick(() => practiceSource.consent(true))
            }
            Button(this.info.host ? '重新核对' : '核对小点连接').width('100%').height(44)
              .enabled(this.info.canCheck).backgroundColor('#E0EEEA').fontColor('#175D50')
              .onClick(() => practiceSource.check())
          }
          Text('核对连接不发题。授权后，每次点球仅将本题和选项交给所示模型服务，可能计费。离开练习或关闭球后须重新授权，已发出的请求无法撤回。')
            .fontSize(14).lineHeight(22).fontColor('#486564')
        }.alignItems(HorizontalAlign.Start).width('100%').padding(16).backgroundColor('#FFFFFF').borderRadius(14)
      }.alignItems(HorizontalAlign.Start).width('100%').padding({top:44,bottom:36,left:22,right:22})
    }.backgroundColor('#F1F6F5').width('100%').height('100%')
  }
}
