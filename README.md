<p align="center"><img src="docs/demo420/mark.svg" width="84" alt=""></p>
<h1 align="center">SugarDot 糖点</h1>
<p align="center"><strong>能操作手机的开源 AI 助手</strong><br>在手机上做应用，继续电脑上的对话。</p>
<p align="center"><a href="https://github.com/yan450863-ui/SugarDot/releases/latest"><strong>下载 Android 版</strong></a>　·　<a href="#安装">快速开始</a>　·　<a href="https://jian.sugardot.top/">官网</a></p>

## 用中文做一个记账网页

<p align="center"><img src="docs/demo420/ledger.gif" width="800" alt="糖点中文对话、局域网 DeepSeek 生成的两版网页，以及浏览器记账操作"></p>

<p align="center">Android 模拟器截图演示 · 45 秒</p>

糖点会话中断后，改用局域网 DeepSeek 接口生成两版网页，在模拟器浏览器中试用。

## 两种用法

**手机独立使用**　安装糖点，选好模型就能开始对话。查资料、整理文件或写代码都可以在手机上完成。构建 APK 需要[增强模块](#增强模块)。

**连接电脑**　下载 [Windows 连接助手](https://github.com/yan450863-ui/SugarDot/releases/latest/download/SugarDotBridge.exe)，在同一局域网扫码配对，接着处理 Codex 或 DSH NEXT 的任务。[配对与文件夹共享](js/packages/dsh-next-remote-bridge/docs/DETAIL.md)

> 仅配对可信手机。已配对手机可将 Codex 对话切换到完全访问，执行命令和修改共享文件夹以外的文件。升级前请检查电脑上的配对设备，按需限制或移除。

## 功能一览

![糖点中文提问、工具调用与浏览器预览](docs/demo420/features.png)

[隐私与权限](#隐私与权限) · [手机自动化](#手机自动化) · [网页与文件](#网页文件与模型) · [会话与任务](#会话与任务) · [配套应用](#配套应用)

## 安装

Android 10 及以上 · ARM64 · 免 Root。日常对话无需开启无障碍服务。

1. 打开[最新发行页](https://github.com/yan450863-ui/SugarDot/releases/latest)，选择「安卓手机安装包（ARM64 APK）」。旧版发行页可按 `.apk` 后缀查找。只在手机上使用糖点，下载这一项即可。
2. 安装后打开「设置 → 模型服务」，登录支持的模型服务，或填写 OpenAI 兼容接口地址和密钥。获取模型列表，选择默认模型。使用远程模型需要联网，费用取决于服务商。
3. 发一句「午餐 28 元，地铁 6 元，帮我按类别汇总今天的开销。」

### 增强模块

打开「设置 → 增强模块」。**联网搜索**已内置，网页和图片搜索无需安装或配置搜索密钥。**Linux v2** 和**编程工具**按需安装。可选模块装好后，「安装」变为「更新」。想暂时停用可关闭开关，确定不再需要时再点「卸载」。

- **Linux v2** 提供 Bash、Git 和 Python。以 4.1.0 为例，ARM64 主程序约 167 MiB，Linux v2 下载包约 103 MB，安装 Linux 建议预留至少 1.5 GB。这不含编程工具和项目缓存。
- **编程工具**需要 ARM64 版 Linux v2。V1 可构建简单的 Java 调试包，V2 增加 Kotlin、Gradle 和 Android SDK。在线安装 V2 时，请先阅读并同意 SDK 条款。糖点会从 Google SDK、Gradle、Debian 和 GitHub 下载约 488 MB，校验通过后安装。**已安装匹配的 V2 无需重新下载。** 项目能否构建还取决于 Gradle、插件、SDK 版本及所需依赖。
- **本地导入**使用页面共用的「导入」入口。选择匹配的 `DSH-Linux-Dependencies-v2-arm64-v8a.zip`、`SugarDot-Android-Java-1.zip` 或 `SugarDot-Android-2.zip`，糖点会识别对应的模块和版本。请核对来源、版本和设备架构。

需要签名时，在「增强模块 → 编程工具」内打开 APK 签名，手动选择未签名 APK 和自己的证书。请保管好私钥、密钥库和密码，不要发给模型。更新已有应用前先核对签名证书是否一致。

<details>
<summary>升级、校验与新手指引</summary>

在「设置 → 关于」打开「新手指引」或检查更新。也可下载同签名 APK 覆盖安装，保留会话和模型配置。内置引擎随糖点更新。旧版 Linux v1 已停用，清理前请先导出需要的文件。

开启更新提醒后，应用启动进入前台时会自动检查更新。也可在「设置 → 关于」手动检查。应用支持 GitHub 和 AtomGit 双源下载。手动下载时，请核对「附件校验值」中的 SHA-256。

</details>

## 手机自动化

**糖点能在其他 App 里做什么？** 在系统和目标应用允许的页面上，糖点可以打开应用、读取界面元素、点按按钮、滚动列表和填写文本。你可以在「设置 → 应用授权与手机能力」查看授权状态，按任务开启所需权限。

| 想做的事 | 可以这样试 | 使用条件 |
| --- | --- | --- |
| 在手机上查设置 | 打开系统设置，搜索“字体大小”，找到入口就停下，不修改设置。 | 读取控件和点按可使用 SugarDot 无障碍服务 |
| 在其他 App 中整理信息 | 在当前页面向下滚动一次，把可见的商品名称和价格整理成表。 | 页面需允许读取，先确认可见信息适合交给所选模型 |
| 在后台屏操作应用 | 在后台屏打开计算器，算一下 240 加 600。 | 需要已授权的 Shizuku，且系统与目标应用支持后台屏 |

**微信、外卖等应用能用吗？** 可以尝试查找入口、浏览列表、填写草稿等步骤。应用版本、登录状态、受保护页面和系统限制都会影响结果。涉及验证码、发送消息、提交订单或付款时，建议让糖点停在确认前，由你核对并完成。具体应用的全流程兼容性需要在你的设备上验证。

可查看[应用启动实现](app/src/main/java/io/github/jackwener/dsh/core/capability/tools/AppTools.kt)、[屏幕读取与操作实现](app/src/main/java/io/github/jackwener/dsh/core/capability/tools/ScreenTools.kt)和[权限说明](app/src/main/java/io/github/jackwener/dsh/feature/settings/PermissionCatalog.kt)。

## 网页、文件与模型

- **查资料**　让糖点比较几个网页的内容，列出差异和来源。需要沿用浏览器登录状态时，可按需连接[简浏览器](#配套应用)。
- **处理文件**　工作区可预览 PDF、CSV、Excel 和压缩包目录。图片可以圈选和标注。会话、草稿与附件独立保存，重新打开后可继续工作。
- **按任务选模型**　在「默认能力」中调整供应商和模型优先级，选择自动切换或锁定首选。图片理解、图片生成和视频生成可以分别选模，实际可用性取决于服务商。
- **连接电脑**　可扫码连接同一局域网内的 DSH NEXT，电脑端插件需单独安装。详见 [4.0.2 发行说明](https://github.com/yan450863-ui/SugarDot/releases/tag/v4.0.2)。

## 隐私与权限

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

**哪些数据仍会发出？** 使用远程模型时，服务商会收到处理后的请求和必要的认证凭据。文本和图片识别都可能漏判或误判。图片脱敏只遮盖识别出的敏感文字，不保证遮盖人脸、二维码或其他视觉内容。未接入的图片通道、音频、网页 GET 地址、Shell 和第三方插件自行发起的请求不在统一脱敏范围内。发送前请检查附件和页面内容。

**如何控制手机访问？** 在「设置 → 应用授权与手机能力」中按任务管理屏幕操作、文件、通知等能力。关闭应用内的能力开关后，如需撤销系统授权，请到 Android 系统设置中操作。

[隐私说明](docs/PRIVACY.md) · [默认配置测试用例](app/src/test/java/io/github/jackwener/dsh/core/privacy/PrivacyConfigTest.kt) · [本地脱敏源码](js/packages/bundle-android/privacy-core.mjs) · [请求处理测试](js/test/privacy-fetch.test.mjs)

## 维护与反馈

[正式版与更新记录](https://github.com/yan450863-ui/SugarDot/releases) · [主分支提交](https://github.com/yan450863-ui/SugarDot/commits/main/) · [已关闭的问题](https://github.com/yan450863-ui/SugarDot/issues?q=is%3Aissue%20is%3Aclosed) · [使用讨论](https://github.com/yan450863-ui/SugarDot/discussions) · [提交问题](https://github.com/yan450863-ui/SugarDot/issues/new/choose)

**设备兼容性**　项目曾在 Android 16 的 ARM64 手机上测试。HarmonyOS 5 及以上的安卓兼容环境尚未完成验证。已有 HarmonyOS 6 用户反馈安装 Python 时出现 `signal 11`，原因仍在排查。遇到此问题无需反复下载已校验的依赖包。

**分享实测或报告问题**　请写明 SugarDot 版本、机型、系统版本、目标 App 版本、操作步骤、预期和实际结果。若使用兼容环境，请附上兼容应用版本。可在「设置 → 关于」生成诊断报告。公开提交前请检查并移除密钥、账号、个人文件、聊天内容和截图中的隐私信息。

<details>
<summary>更多交互示例（早期版本）</summary>

| 分步填写活动安排 | 把导图带到画布里 | 播放录音并在本机转录 |
| --- | --- | --- |
| ![在表单里选择户外并勾选伞和水](docs/screenshots/form-3.1.15.png) | ![水果店分工导图进入可编辑画布](docs/screenshots/board-3.1.15.png) | ![暂停播放并查看合成样例的转录文字](docs/screenshots/audio-3.1.15.png) |
| 日期和时间用系统选择器填写。 | 移动节点时连线跟随，可撤销、恢复和导出。 | 首次使用需下载或导入约 42 MB 的中文识别包。 |

试试让糖点「按人数和人均费用做个可调的预算，再让我选择时间、地点和携带物品」。拖动人数滑块就能重算总价。点「放入输入栏」后，还能修改内容再发送。

回复支持公式、代码高亮、多组趋势和甘特图。长回复里的第四个及后续图示可以点开查看。

### 在对话里查看和比较数据

| 看趋势和变化 | 对比不同方案 | 在表格里查找 |
| --- | --- | --- |
| ![下载量与延迟的变化趋势](docs/screenshots/overview-3.1.14.png) | ![速度、成本与离线使用对比](docs/screenshots/compare-3.1.14.png) | ![在名称列搜索 H 得到一条记录](docs/screenshots/filter-3.1.14.png) |
| 点指标查看上期数值和历史记录。 | 点「仅看差异」隐藏相同项。 | 选择搜索范围，点行查看详情。 |

以上是同一条示例回复的真机截图。示例中，启动时间从 820 毫秒缩短到 640 毫秒，点「查看差值」可以把下降 21.95% 换算成减少 180 毫秒。原值为零时只显示差值。

表格支持按表头切换升序、降序和原顺序。长按可以复制单元格、整行或整张表。打开画布即可添加文字、图形和箭头，调整描边、填充和图层。

</details>

## 会话与任务

点击会话标题打开右侧面板，顶部可以切换「信息」和「任务」。向左滑动聊天页面可直接查看后台任务。

- **信息**里可以查看运行轨迹、上下文用量、工作区和余额，调整思考深度与权限。打开计划模式后，下一条消息会使用计划模式。
- **任务**里可以查看下载进度和后台对话，点击「回到对话」继续处理。
- **笔记、记忆和计划**在信息页底部。手动添加的记忆保存在本机，不会自动发送给模型。

标题右侧的盾牌和圆环分别打开权限与上下文详情。展开输入栏即可选择模型。

执行时可以看到当前步骤和耗时。完成后，点摘要展开工具记录、结果和错误。需要你确认的操作会单独显示。点回复下方的扬声器朗读正文，再点一次停止。

## 配套应用

连接 Codex 无需插件。使用 DSH NEXT 时，在连接助手的「插件管理」打开内置插件目录，在 DSH NEXT 中安装并启用插件，再回到助手首页扫码连接。

在 SugarDot 与配套应用的设置中开启「多应用联通」。首次安装后先打开一次配套应用。可在[简系列发行页](https://github.com/yan450863-ui/jian-app/releases)查看可用版本。

- **简浏览器**支持为当前任务选择浏览空间。「专用 AI 空间」独立保存网站登录，「通用空间」沿用日常浏览登录。可以直接说「用 AI 空间打开这个网页」，也可以等选择卡出现后点选或取消。访问已打开的标签仍需单独授权。旧版简浏览器不支持专用空间时会提示升级。
- **简应用**可提供文件处理、网页模块和后台下载。实际可用功能取决于已安装版本和授权，下载进度可在任务面板查看。

## 从源码构建

构建环境和依赖来源记录在 [构建说明](docs/BUILD-LINUX.md)。版本配置见 [`tools/release.properties`](tools/release.properties)。正式构建使用固定签名和共享入口。

```powershell
.\tools\build-linux.ps1 -Architecture arm64 -BuildType Release `
  -Toolchains T:\ -JavaHome C:\path\to\jdk-21 `
  -NpmCli C:\path\to\npm-cli.js `
  -GoExe C:\path\to\go.exe -Publish
```

## 开源许可

主项目和记忆引擎使用 [Apache-2.0](LICENSE)。Magpie 及其他第三方组件保留各自许可，完整清单见 [第三方许可](docs/THIRD_PARTY-LINUX.md)。
