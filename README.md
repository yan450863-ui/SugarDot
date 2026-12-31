<p align="center"><img src="docs/demo420/mark.svg" width="84" alt=""></p>
<h1 align="center">SugarDot 糖点</h1>
<p align="center">用中文让 AI 操作手机、查资料、处理文件，也能接着电脑上的对话工作。</p>
<p align="center"><a href="https://github.com/yan450863-ui/SugarDot/releases/latest"><strong>下载 Android 版</strong></a>　·　<a href="#安装">快速开始</a>　·　<a href="https://jian.sugardot.top/">官网</a></p>

## 01　制作网页

> 帮我做一个记账网页，能记收入和支出，按月统计。把分类支出画成环形图。

在浏览器里记一笔 28 元的餐饮支出，总支出从 **166.50 元** 变成 **194.50 元**，餐饮支出从 32 元变成 60 元。

<p align="center"><img src="docs/demo420/ledger.gif" width="680" alt="从中文提问到两版记账网页，再到录入餐饮支出的过程"></p>

Android 模拟器截图演示 · 45 秒。糖点会话中断后，两版网页由局域网 DeepSeek 接口生成，记账操作在 Chrome 中完成。

## 02　操作手机

> 打开系统设置，搜索“字体大小”。找到入口就停下，别改设置。

糖点可以打开应用、滚动列表、点按和输入。找到入口后，你可以自己选择字号。

在「设置 → 应用授权与手机能力」按需开启无障碍服务。发送消息、下单或付款前，请让糖点停下，由你核对并完成。

<details>
<summary>后台屏与操作限制</summary>

系统和应用支持后台屏时，授权 Shizuku 后可以试试“在后台屏打开计算器，算 240 加 600”。登录状态和受保护页面可能限制操作。

可查看[应用启动实现](app/src/main/java/io/github/jackwener/dsh/core/capability/tools/AppTools.kt)、[屏幕读取与操作实现](app/src/main/java/io/github/jackwener/dsh/core/capability/tools/ScreenTools.kt)和[权限说明](app/src/main/java/io/github/jackwener/dsh/feature/settings/PermissionCatalog.kt)。

</details>

## 03　查资料

> 查一下这两款手机的官网，把重量、电池容量和价格列成表，附上来源。

发出两款手机的型号，糖点会联网查找资料。你可以逐项比较参数，再打开来源链接核对原文。需要沿用网站登录状态时，可连接[简浏览器](#配套应用)。

## 04　整理文件

> 按类别汇总这份账单，列出金额最大的三笔支出。

把账单作为附件发给糖点。你可以在工作区预览 CSV、Excel 和 PDF，对照原始记录检查汇总结果。

## 05　查看任务进度

> 在聊天页向左滑动。

你可以看到下载进度和后台对话。点「回到对话」继续处理。需要排查错误时，点执行摘要查看每一步的操作和结果。

<details>
<summary>切换模型与管理会话</summary>

展开输入栏可以切换模型。在「默认能力」中可以为图片理解、图片生成和视频生成分别选模型。

点击会话标题打开右侧面板，顶部可以切换「信息」和「任务」。向左滑动聊天页面可直接查看后台任务。

- **信息**里可以查看运行轨迹、上下文用量、工作区和余额，调整思考深度与权限。打开计划模式后，下一条消息会使用计划模式。
- **任务**里可以查看下载进度和后台对话，点击「回到对话」继续处理。
- **笔记、记忆和计划**在信息页底部。手动添加的记忆保存在本机，不会自动发送给模型。

</details>

## 06　连接电脑

> 接着电脑上刚才的对话，告诉我还有哪些文件没改完。

1. 在 Windows 上打开[连接助手](https://github.com/yan450863-ui/SugarDot/releases/latest/download/SugarDotBridge.exe)，让手机和电脑连入同一局域网。
2. 用糖点扫码配对，选择电脑上的 Codex 或 DSH NEXT 对话。
3. 在手机上继续提问，查看电脑端的执行结果。[查看配对与共享步骤](js/packages/dsh-next-remote-bridge/docs/DETAIL.md)

> 仅配对可信手机。已配对手机可将 Codex 对话切换到完全访问，执行命令和修改共享文件夹以外的文件。升级前请检查电脑上的配对设备，按需限制或移除。

连接 Codex 无需插件。使用 DSH NEXT 时，在连接助手的「插件管理」打开内置插件目录，在 DSH NEXT 中安装并启用插件，再回到助手首页扫码连接。

## 安装

Android 10 及以上 · ARM64 · 免 Root。普通对话无需开启无障碍服务。

1. 从[最新发行页](https://github.com/yan450863-ui/SugarDot/releases/latest)下载并安装 ARM64 APK。
2. 打开「设置 → 模型服务」，登录服务商或填写兼容接口地址和密钥，获取模型列表并选择默认模型。
3. 新建对话，试试“午餐 28 元，地铁 6 元，今天一共花了多少？”

使用远程模型需要联网，费用由服务商决定。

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

在「设置 → 关于」打开「新手指引」或检查更新。也可下载同签名 APK 覆盖安装，保留会话和模型配置。内置引擎随糖点更新。旧版 Linux v1 已停用，清理前请先导出需要的文件。

开启更新提醒后，应用启动进入前台时会自动检查更新。也可在「设置 → 关于」手动检查。应用支持 GitHub 和 AtomGit 双源下载。手动下载时，请核对「附件校验值」中的 SHA-256。

</details>

## 配套应用

在 SugarDot 与配套应用的设置中开启「多应用联通」。首次安装后先打开一次配套应用。可在[简系列发行页](https://github.com/yan450863-ui/jian-app/releases)查看可用版本。

- **简浏览器**支持为当前任务选择浏览空间。「专用 AI 空间」独立保存网站登录，「通用空间」沿用日常浏览登录。可以直接说「用 AI 空间打开这个网页」，也可以等选择卡出现后点选或取消。访问已打开的标签仍需单独授权。旧版简浏览器不支持专用空间时会提示升级。
- **简应用**可提供文件处理、网页模块和后台下载。实际可用功能取决于已安装版本和授权，下载进度可在任务面板查看。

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
