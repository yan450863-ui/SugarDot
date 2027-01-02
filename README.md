<p align="center"><img src="docs/demo420/mark.svg" width="62" alt=""></p>
<h1 align="center">sugardot</h1>

<p align="center"><strong>免 Root 的 Android AI 助手</strong><br>在对话里用图表和表单交流。<br>在手机上开发应用、打包 APK、安装和更新。<br>内置联网搜索与多图源，支持视觉脱敏。<br>可接入多家模型供应商。</p>

<p align="center">
  <a href="https://github.com/yan450863-ui/SugarDot/releases/latest"><img src="https://img.shields.io/github/v/release/yan450863-ui/SugarDot?label=Release&amp;color=2563eb" alt="最新正式版"></a>
  <a href="#安装"><img src="https://img.shields.io/badge/Android-10%2B-16836b" alt="Android 10 及以上"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-7654c4" alt="Apache 2.0 开源许可"></a>
</p>

<p align="center"><a href="https://github.com/yan450863-ui/SugarDot/releases/latest"><strong>下载 Android 版</strong></a>　·　<a href="#安装">快速开始</a>　·　<a href="https://jian.sugardot.top/">官网</a></p>

<p align="center"><img src="docs/demo420/overview.webp" width="600" alt="从手机对话到可视化图表和应用打包"></p>

## 可视化交流

把账单变成趋势图，把出行计划做成能改人数、自动重算的预算表。也可以用表单收集偏好，用思维导图整理分工。　[看交互示例 →](docs/features/visual.md)

<p align="center"><img src="docs/demo420/camping-4.2.1.png" width="46%" alt="露营预算调到 6 人，合计 780 元"> <img src="docs/demo420/traffic-4.2.1.png" width="46%" alt="交通费折线图，12 月多花 140 元"></p>

## 随身编程与 APK 打包

从一句需求开始，在手机上写代码、编译、签名并安装应用。想给单词卡加个错词本？在原项目里改好，沿用签名重新打包就能覆盖安装。　[看开发流程 →](docs/features/android.md)

## 增强视觉脱敏

开启后，糖点在本机识别并遮盖图片和截图中的敏感文字。发送前还可以替换消息里的密钥、密码和自定义脱敏词。　[查看保护范围 →](docs/features/privacy.md)

## 内置联网搜索与多图源

查开放时间、对比预约条件、找展厅照片，一次提问就能得到带来源的对照表和图片画廊。网页和图片搜索无需另配搜索密钥。　[看图文检索 →](docs/features/search.md)

## 多供应商模型接入

支持 DeepSeek、ChatGPT 和兼容 OpenAI 的接口。对话、识图、生图、视频生成可以分别选模型，纯文字模型也能请识图模型代读图片。　[看接入方式 →](docs/features/models.md)

## 手机自动化与后台屏

授权后，让糖点跨应用读取商品规格、换算单价，或定时整理报价。支持后台屏的设备还能让糖点在另一块屏幕上操作，主屏留给你。　[看自动化示例 →](docs/features/phone.md)

## 网页制作

说出想做的工具，再边用边改。比如先做一张收支明细表，再加环形图，每记一笔就能看到分类占比的变化。　[看记账示例 →](docs/features/web.md)

<p align="center"><img src="docs/demo420/ledger.gif" width="420" alt="糖点提问、DeepSeek 生成网页与浏览器记账演示"></p>

## 子代理协作与持续任务

筹备团建时，让多个子代理同时查交通、场地和餐费，再汇总成人均预算。长任务可以按计划逐项核验，途中也能暂停、调整和继续。　[看任务分工 →](docs/features/agents.md)

## 文件、录音与数据分析

在工作区预览 PDF、PPTX 和 SVG，把会议录音转成带负责人和截止日期的待办，或对比两份 CSV 账单找出超支项。　[看处理示例 →](docs/features/files.md)

## 电脑互联

扫码接续电脑上的 Codex 或 DSH NEXT 对话。用手机发设计稿，让电脑修改项目、运行测试，再从手机查看改动。　[看连接步骤 →](docs/features/remote.md)

<p align="center"><img src="docs/demo420/devices.webp" width="520" alt="手机与电脑共享项目文件、接续任务"></p>

> 仅配对可信手机。已配对手机可将 Codex 对话切换到完全访问，执行命令和修改共享文件夹以外的文件。升级前请检查电脑上的配对设备，按需限制或移除。

<details>
<summary>如何连接 Windows 电脑</summary>

1. 在 Windows 上打开[连接助手](https://github.com/yan450863-ui/SugarDot/releases/download/v4.3.3/SugarDotBridge.exe)，让手机和电脑连入同一局域网。
2. 用 sugardot 扫码配对，选择电脑上的 Codex 或 DSH NEXT 对话。
3. 在手机上继续提问，查看电脑端的执行结果。[查看配对与共享步骤](js/packages/dsh-next-remote-bridge/docs/DETAIL.md)

连接 Codex 无需插件。使用 [DSH NEXT 插件](https://github.com/yan450863-ui/SugarDot/releases/download/v4.3.3/sugardot-remote-bridge-1.13.0-lan.19.tgz)时，在连接助手的「插件管理」打开内置插件目录，在 DSH NEXT 中安装并启用插件，再回到助手首页扫码连接。

</details>

## 安装

Android 10 及以上 · ARM64 · 免 Root。普通对话无需开启无障碍服务。

1. 从[最新发行页](https://github.com/yan450863-ui/SugarDot/releases/latest)下载并安装 ARM64 APK。
2. 打开「设置 → 模型服务」，登录服务商或填写兼容接口地址和密钥，获取模型列表并选择默认模型。
3. 新建对话，试试“午餐 28 元，地铁 6 元，今天一共花了多少？”

使用远程模型需要联网，费用由服务商决定。

<details>
<summary>手机操作与后台屏权限</summary>

在「设置 → 应用授权与手机能力」按需开启无障碍服务。

系统和应用支持后台屏时，授权 Shizuku 后可以试试“在后台屏打开计算器，算 240 加 600”。登录状态和受保护页面可能限制操作。

可查看[应用启动实现](app/src/main/java/io/github/jackwener/dsh/core/capability/tools/AppTools.kt)、[屏幕读取与操作实现](app/src/main/java/io/github/jackwener/dsh/core/capability/tools/ScreenTools.kt)和[权限说明](app/src/main/java/io/github/jackwener/dsh/feature/settings/PermissionCatalog.kt)。

</details>

<details>
<summary>增强模块与 APK 构建</summary>

打开「设置 → 增强模块」。**联网搜索**已内置，网页和图片搜索无需安装或配置搜索密钥。**Linux v2** 和**编程工具**按需安装。可选模块装好后，「安装」变为「更新」。想暂时停用可关闭开关，确定不再需要时再点「卸载」。

- **Linux v2** 提供 Bash、Git 和 Python。以 4.1.0 为例，ARM64 主程序约 167 MiB，Linux v2 下载包约 103 MB，安装 Linux 建议预留至少 1.5 GB。这不含编程工具和项目缓存。
- **编程工具**需要 ARM64 版 Linux v2。V1 可构建简单的 Java 调试包，V2 增加 Kotlin、Gradle 和 Android SDK。在线安装 V2 时，请先阅读并同意 SDK 条款。糖点会从 Google SDK、Gradle、Debian 和 GitHub 下载约 488 MB，校验通过后安装。**已安装匹配的 V2 无需重新下载。** 项目能否构建还取决于 Gradle、插件、SDK 版本及所需依赖。
- **本地导入**使用页面共用的「导入」入口。选择匹配的 `DSH-Linux-Dependencies-v2-arm64-v8a.zip`、`SugarDot-Android-Java-1.zip` 或 `SugarDot-Android-2.zip`，糖点会识别对应的模块和版本。请核对来源、版本和设备架构。

需要签名时，在「增强模块 → 编程工具」内打开 APK 签名，手动选择未签名 APK 和自己的证书。请保管好私钥、密钥库和密码，不要发给模型。更新已有应用前先核对签名证书是否一致。

</details>

<details>
<summary>升级、校验与新手指引</summary>

在「设置 → 关于」打开「新手指引」或检查更新。也可下载同签名 APK 覆盖安装，保留会话和模型配置。内置引擎随 sugardot 更新。旧版 Linux v1 已停用，清理前请先导出需要的文件。

开启更新提醒后，应用启动进入前台时会自动检查更新。也可在「设置 → 关于」手动检查。应用支持 GitHub 和 AtomGit 双源下载。手动下载时，请核对「附件校验值」中的 SHA-256。

</details>

## 配套应用

在 SugarDot 与配套应用的设置中开启「多应用联通」。首次安装后先打开一次配套应用。

- **[简浏览器](https://github.com/yan450863-ui/jian-browser/releases/latest)**　支持为当前任务选择浏览空间。「专用 AI 空间」独立保存网站登录，「通用空间」沿用日常浏览登录。可以直接说「用 AI 空间打开这个网页」，也可以等选择卡出现后点选或取消。访问已打开的标签仍需单独授权。旧版简浏览器不支持专用空间时会提示升级。
- **[简应用](https://github.com/yan450863-ui/jian-app/releases/latest)**　可提供文件处理、网页模块和后台下载。实际可用功能取决于已安装版本和授权，下载进度可在任务面板查看。

## 隐私与权限

**哪些数据仍会发出？** 使用远程模型时，服务商会收到处理后的请求和必要的认证凭据。文本和图片识别都可能漏判或误判。图片脱敏只遮盖识别出的敏感文字，不保证遮盖人脸、二维码或其他视觉内容。未接入的图片通道、音频、网页 GET 地址、Shell 和第三方插件自行发起的请求不在统一脱敏范围内。发送前请检查附件和页面内容。

**如何控制手机访问？** 在「设置 → 应用授权与手机能力」中按任务管理屏幕操作、文件、通知等能力。关闭应用内的能力开关后，如需撤销系统授权，请到 Android 系统设置中操作。

<details>
<summary>查看脱敏范围、默认开关与设置截图</summary>

在「设置 → 隐私保护」中，你可以查看本机脱敏流程、调整规则，并按服务查看检查和替换次数。修改从下一次请求生效，升级时沿用已保存的选择。

<img src="docs/screenshots/privacy-flow-4.0.4.png" width="460" alt="发送前在本机脱敏，再发往模型或搜索服务">

- **密钥与密码 · 新装默认开启**　「发送前脱敏」检查消息、模型可见的文件文本和工具结果。识别到的敏感值会被替换，普通回复中的对应占位符在本机还原。
- **图片与屏幕视觉脱敏 · 默认关闭**　在本机识别画面文字，再用本机识别模型和规则判断哪些区域需要遮盖。内置 AstrLink Guard，可调整遮盖格子大小。关闭开关不会还原草稿中已经遮盖的内容。
- **个人信息 · 默认关闭**　按需开启后，额外识别邮箱、中国大陆手机号及通过校验的身份证号和银行卡号。
- **自定义脱敏词**　可逐行添加项目代号等词语，由内置 Magpie 网关应用。直连的 Bing、DuckDuckGo、新闻和专门检索均通过本机内置规则保护关键词。
- **验证码通知**　识别出的验证码通知会对模型和自动化隐藏，这项保护独立于「发送前脱敏」开关。

<details>
<summary>查看自定义脱敏词和验证码通知的真机界面</summary>

<img src="docs/screenshots/privacy-controls-4.0.4.png" width="460" alt="自定义脱敏词输入框与验证码通知保护说明">

</details>

以上为 SugarDot 4.0.4 在 Android 16 上的真机截图，已裁去状态栏和使用统计。

</details>

[隐私说明](docs/PRIVACY.md) · [默认配置测试用例](app/src/test/java/io/github/jackwener/dsh/core/privacy/PrivacyConfigTest.kt) · [本地脱敏源码](js/packages/bundle-android/privacy-core.mjs) · [请求处理测试](js/test/privacy-fetch.test.mjs)

## 维护与反馈

[正式版与更新记录](https://github.com/yan450863-ui/SugarDot/releases) · [主分支提交](https://github.com/yan450863-ui/SugarDot/commits/main/) · [已关闭的问题](https://github.com/yan450863-ui/SugarDot/issues?q=is%3Aissue%20is%3Aclosed) · [使用讨论](https://github.com/yan450863-ui/SugarDot/discussions) · [提交问题](https://github.com/yan450863-ui/SugarDot/issues/new/choose)

**设备兼容性**　项目曾在 Android 16 的 ARM64 手机上测试。HarmonyOS 5 及以上的安卓兼容环境尚未完成验证。已有 HarmonyOS 6 用户反馈安装 Python 时出现 `signal 11`，原因仍在排查。遇到此问题无需反复下载已校验的依赖包。

**分享实测或报告问题**　请写明 SugarDot 版本、机型、系统版本、目标 App 版本、操作步骤、预期和实际结果。若使用兼容环境，请附上兼容应用版本。可在「设置 → 关于」生成诊断报告。公开提交前请检查并移除密钥、账号、个人文件、聊天内容和截图中的隐私信息。

<details>
<summary>从源码构建</summary>

构建环境和依赖来源记录在 [构建说明](docs/BUILD-LINUX.md)。版本配置见 [`tools/release.properties`](tools/release.properties)。正式构建使用固定签名和共享入口。

```powershell
.\tools\build-linux.ps1 -Architecture arm64 -BuildType Release `
  -Toolchains T:\ -JavaHome C:\path\to\jdk-21 `
  -NpmCli C:\path\to\npm-cli.js `
  -GoExe C:\path\to\go.exe -Publish
```

</details>

## 开源许可

主项目和记忆引擎使用 [Apache-2.0](LICENSE)。Magpie 及其他第三方组件保留各自许可，完整清单见 [第三方许可](docs/THIRD_PARTY-LINUX.md)。
