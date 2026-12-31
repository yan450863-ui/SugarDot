<p align="center"><img src="docs/demo420/mark.svg" width="84" alt=""></p>
<h1 align="center">SugarDot 糖点</h1>
<p align="center"><strong>可视化交流 · 随身编程 · 手机自动化</strong></p>
<p align="center">在对话里动手改方案，在手机上做出能安装、能更新的安卓应用。</p>
<p align="center"><a href="https://github.com/yan450863-ui/SugarDot/releases/latest"><strong>下载 Android 版</strong></a>　·　<a href="#安装">快速开始</a>　·　<a href="https://jian.sugardot.top/">官网</a></p>

## 可视化交流｜边看、边改、接着聊

> 周末去露营，车费一共 300 元，餐费每人 80 元。做个能调人数的预算，再让我选日期和要带的东西。

糖点可以在回复里给出**能拖动的滑块和能勾选的表单**。把人数从 4 人调到 6 人，总预算就从 **620 元** 变成 **780 元**。

选好日期，勾上帐篷和饮用水，点「放入输入栏」，再补一句“预算别超过 900 元，剩下的钱够租几顶帐篷？”就能接着聊。

<p align="center"><img src="docs/screenshots/form-3.1.15.png" width="260" alt="在对话表单里选择活动类型和携带物品">　<img src="docs/screenshots/board-3.1.15.png" width="260" alt="把分工导图放进画布，拖动节点调整关系"></p>
<p align="center"><sub>活动表单与可编辑画布 · 早期版本实拍</sub></p>

- **比较方案**　点「仅看差异」，把相同的参数收起来。点开趋势图上的指标，查看上期数值和变化幅度。
- **一起画图**　让糖点把分工画成导图，在画布里拖动节点，连线会跟着移动。改好后可以直接导出。

## 随身编程｜从一句话到手机里的应用

> 做个背单词的安卓应用。正面显示单词，点一下翻到释义，答错的词留到下一轮。

1. **制作**　糖点在手机上创建项目，写出单词卡、翻面和错词记录功能。
2. **打包**　让糖点编译项目。如果编译报错，可以根据日志修改后重试。构建成功后得到 APK 安装包。
3. **安装**　打开已签名的 APK，在安卓系统中确认安装。打开应用，试着翻一张卡、答错一道题，看看下一轮会不会再出现。
4. **更新**　回到原对话说“加一个只复习错词的按钮”。糖点在原项目上修改并重新打包。保持包名和签名一致、提高版本号，再确认覆盖安装，就能用上新功能。

以上是开发示例。手机端构建需要 Linux 和编程工具，支持范围及签名方法见[安装](#安装)。

## 让糖点替你操作其他 App

> 看看这页咖啡豆，再往下翻一屏。按每 100 克的价格排个序，不要下单。

糖点可以滚动商品列表、点开详情，读取价格和规格，再换算成同一个单位。比如 250 克卖 48 元，500 克卖 89 元，哪包划算？

| 规格 | 每 100 克 |
| --- | ---: |
| 500 克 | **17.80 元** |
| 250 克 | 19.20 元 |

大袋每百克便宜 1.40 元。能读取和操作哪些页面取决于授权和应用限制。下单、付款或发送消息前，请留给自己确认。

## 做一个能直接用的网页

> 做个记账网页，收入和支出分开统计，再用环形图显示钱花在哪儿了。

在浏览器里记一笔 28 元的午餐，餐饮支出从 32 元变成 60 元，总支出从 **166.50 元** 变成 **194.50 元**。

<p align="center"><img src="docs/demo420/ledger.gif" width="680" alt="从中文提问到两版记账网页，再到录入餐饮支出"></p>

45 秒模拟器截图演示。糖点会话中断后，两版网页由局域网 DeepSeek 接口生成，记账操作在 Chrome 中完成。

## 把会议录音整理成待办清单

> 找出谁要做什么、哪天交。没说截止日期的就留空。

糖点能在本机把中文录音转成文字。把转写稿交给模型，会上说的“周五前小陈把报价发过来”就能整理成一条待办。

**小陈 · 发送报价 · 周五前**

首次转写需要中文识别包。使用远程模型整理时，提交的文字会发给服务商。

## 从账单里找出多花的钱

> 对比这两个月的账单，列出涨得最多的三类开销和对应的交易。

发来两份 CSV 账单，让糖点按类别汇总，画出支出趋势。比如交通费从 180 元涨到 320 元，你可以继续问“多出的 140 元里，打车占了多少？”再在表格里逐笔核对。

<details>
<summary>查看早期版本的录音和数据图表实拍</summary>

<img src="docs/screenshots/audio-3.1.15.png" width="300" alt="录音与本机转写">
<img src="docs/screenshots/overview-3.1.14.png" width="300" alt="点开指标查看变化">

</details>

## 查多个网站，整理成一份对比

> 查查这三家博物馆周一开不开、要不要预约，附上各自的官方入口。

糖点能联网搜索、阅读网页，把开放时间、预约要求和来源链接放在一起。信息有出入时，可以点回原公告核实。需要登录的网站可配合[简浏览器](#配套应用)使用。

## 出门后，接着电脑上的项目做

> 接着刚才电脑上的项目，把导出按钮移到右上角。改完跑一下测试，告诉我哪些文件变了。

手机可以接续电脑上已有的 Codex 或 DSH NEXT 对话。代码留在电脑上，你在手机上查看修改和测试结果。测试没通过时，可以接着让它排查原因。


> 仅配对可信手机。已配对手机可将 Codex 对话切换到完全访问，执行命令和修改共享文件夹以外的文件。升级前请检查电脑上的配对设备，按需限制或移除。

<details>
<summary>如何连接 Windows 电脑</summary>

1. 在 Windows 上打开[连接助手](https://github.com/yan450863-ui/SugarDot/releases/latest/download/SugarDotBridge.exe)，让手机和电脑连入同一局域网。
2. 用糖点扫码配对，选择电脑上的 Codex 或 DSH NEXT 对话。
3. 在手机上继续提问，查看电脑端的执行结果。[查看配对与共享步骤](js/packages/dsh-next-remote-bridge/docs/DETAIL.md)

连接 Codex 无需插件。使用 DSH NEXT 时，在连接助手的「插件管理」打开内置插件目录，在 DSH NEXT 中安装并启用插件，再回到助手首页扫码连接。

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
