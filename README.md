# SugarDot

**手机里的 AI Agent，让小点帮你查资料、处理文件、运行工具。**

SugarDot 在 Android 上运行本机 Debian 环境，连接你选择的模型，把网页、文件和命令放进同一个可继续的工作区。免 Root，支持 Android 10 及以上的 ARM64 手机。

![SugarDot 功能概览](docs/screenshots/sugardot-overview.svg)

[下载最新版](https://github.com/yan450863-ui/SugarDot/releases) · [安装说明](#安装) · [更新记录](https://github.com/yan450863-ui/SugarDot/releases) · [反馈问题](https://github.com/yan450863-ui/SugarDot/issues)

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

## 截图

| 对话工作区 | 模型与设置 |
| --- | --- |
| ![Chat](docs/screenshots/chat-home-3.1.5.png) | ![Settings](docs/screenshots/settings-3.1.7.png) |

| 模型服务 | 网页与文件结果 |
| --- | --- |
| ![Models](docs/screenshots/models-3.1.7.png) | ![Browser](docs/screenshots/browser-3.1.5.png) |

截图用于展示主要流程。真实可用的模型、网页和文件能力取决于已配置的服务与授权。

## 安装

当前公开发行面向 **ARM64 Android 设备**。从 [Releases](https://github.com/yan450863-ui/SugarDot/releases) 下载同一版本的 APK 和 Linux 依赖包。

1. 安装 `DSH-Android-Linux-<version>-arm64-v8a-release.apk`。
2. 首次启动时导入或下载对应版本的 `DSH-Linux-Dependencies`。
3. 在“设置 → 模型服务”中登录官方服务，或填写兼容接口地址和密钥。
4. 获取模型并选择默认模型，然后开始对话。

应用更新会保留会话、模型配置和已经导入的依赖。APK 与依赖包必须使用同一版本说明中的组合。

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
