# SugarDot

**手机里的 AI Agent，让小点帮你查资料、处理文件、运行工具。**

SugarDot 在 Android 上运行本机 Debian 环境，连接你选择的模型，把网页、文件和命令放进同一个可继续的工作区。免 Root，支持 Android 10 及以上的 ARM64 手机。

![SugarDot 功能概览](docs/screenshots/sugardot-overview.svg)

[下载最新版](https://github.com/yan450863-ui/SugarDot/releases/latest) · [安装说明](#安装) · [配套应用](#配套应用) · [更新记录](https://github.com/yan450863-ui/SugarDot/releases) · [反馈问题](https://github.com/yan450863-ui/SugarDot/issues)

## 在对话里查看和比较数据

把数据发给小点，试试「比较三种方案的速度和成本，标出各自的优势，再列出启动时间的变化」。结果可以直接在回复里查看。

| 看趋势和变化 | 对比不同方案 | 在表格里查找 |
| --- | --- | --- |
| ![下载量与延迟的变化趋势](docs/screenshots/overview-3.1.14.png) | ![速度、成本与离线使用对比](docs/screenshots/compare-3.1.14.png) | ![在名称列搜索 H 得到一条记录](docs/screenshots/filter-3.1.14.png) |
| 点指标查看上期数值和历史记录。 | 点「仅看差异」隐藏相同项。 | 选择搜索范围，点行查看详情。 |

以上为同一条示例回复的真机截图。启动时间从 820 毫秒缩短到 640 毫秒，点「查看差值」就能把下降 21.95% 换算成减少 180 毫秒。原值为零时只显示差值。

表格支持按表头切换升序、降序和原顺序。长按可以复制单元格、整行或整张表。需要共同修改图形时，打开画布即可添加文字、图形和箭头，调整描边、填充和图层。

## 会话与任务

点击会话标题打开右侧面板，顶部可以切换「信息」和「任务」。向左滑动聊天页面可直接查看后台任务。

- **信息**里可以查看运行轨迹、上下文用量、工作区和余额，调整思考深度与权限。打开计划模式后，下一条消息会使用计划模式。
- **任务**里可以查看下载进度和后台对话，点击「回到对话」继续处理。
- **笔记、记忆和计划**在信息页底部。手动添加的记忆保存在本机，不会自动发送给模型。

标题右侧的盾牌和圆环分别打开权限与上下文详情。展开输入栏即可选择模型。

## 核心能力

- **连续对话工作区**  会话、草稿、附件和任务上下文独立保存，重新打开后可以继续工作。
- **模型服务自由配置**  支持官方登录、自定义 OpenAI 兼容服务和多种模型选择方式。
- **手机上的 Linux 工具箱**  通过 Debian + PRoot + Linux Node.js 提供 Bash、Git、Python 与项目文件操作。
- **网页与文件协作**  可在授权范围内读取网页、处理文件，并把结果整理成图表、卡片和画布内容。
- **清晰的结果呈现**  将命令输出、过程状态、代码、图片和结构化结果分开显示，减少互相遮挡。
- **本地隐私控制**  凭据保存在 Android 安全存储中，发送前脱敏默认关闭，可按需要启用。

## 配套应用

在 SugarDot 与配套应用的设置中开启「多应用联通」。首次安装后先打开一次配套应用。可在[简系列发行页](https://github.com/yan450863-ui/jian-app/releases)查看可用版本。

- **简浏览器**支持为当前任务选择浏览空间。「专用 AI 空间」独立保存网站登录，「通用空间」沿用日常浏览登录。可以直接说「用 AI 空间打开这个网页」，也可以等选择卡出现后点选或取消。访问已打开的标签仍需单独授权。旧版简浏览器不支持专用空间时会提示升级。
- **简应用**可提供文件处理、网页模块和后台下载。实际可用功能取决于已安装版本和授权，下载进度可在任务面板查看。

## 安装

当前公开发行面向 **ARM64 Android 设备**。已有用户可以在应用内检查更新，或从[最新发行页](https://github.com/yan450863-ui/SugarDot/releases/latest)下载同签名 APK 覆盖安装，保留会话、模型配置和已安装的 v1 环境。

1. 安装 `DSH-Android-Linux-<版本号>-standalone-arm64-v8a-release.apk`。
2. 首次启动时按提示自动下载 Linux 依赖，也可以从同一发行页下载 `DSH-Linux-Dependencies-v1-arm64-v8a.zip` 并选择「本地导入」。
3. 在“设置 → 模型服务”中登录官方服务，或填写兼容接口地址和密钥。
4. 获取模型并选择默认模型，然后开始对话。

下载遇到问题时，请核对文件名、下载大小和发行页 `SHA256SUMS.txt` 中的校验值。

## 系统要求

- Android 10 或更高版本
- ARM64-v8a 设备
- 首次安装 Linux 依赖需要约 100 MB 可用空间，运行任务还需要额外工作空间
- 网络连接用于下载依赖、登录服务和调用远程模型

## 从源码构建

构建环境和依赖来源记录在 [`docs/BUILD-LINUX.md`](docs/BUILD-LINUX.md)。正式构建使用固定签名、版本配置和共享入口。

```powershell
.\tools\build-linux.ps1 -Architecture arm64 -BuildType Release `
  -Toolchains T:\ -JavaHome C:\path\to\jdk-21 `
  -NpmCli C:\path\to\npm-cli.js `
  -GoExe C:\path\to\go.exe -Publish
```

版本唯一来源是 [`tools/release.properties`](tools/release.properties)。发布前请阅读项目根目录的 `AGENTS.md` 与 `协作.md`。

## 隐私与权限

SugarDot 需要的权限取决于实际使用的功能。文件、通知、无障碍、屏幕操作和网页访问都可以从应用设置中分别管理。未启用的功能不会因为安装应用而自动开启。详细说明见 [`docs/PRIVACY.md`](docs/PRIVACY.md)。

## 开源许可

主项目和记忆引擎使用 Apache-2.0。Magpie 及其他第三方组件保留各自许可，完整清单见 [`docs/THIRD_PARTY-LINUX.md`](docs/THIRD_PARTY-LINUX.md)。

## 反馈

请在 [Issues](https://github.com/yan450863-ui/SugarDot/issues) 中附上版本号、设备架构、复现步骤和相关日志。不要上传 API 密钥、个人文件或完整会话内容。
