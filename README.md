# 糖点Dot · SugarDot

糖点是一个运行在 Android 手机上、能在授权范围内执行任务的开源助手。你可以让它查资料、读网页、整理文件，或用悬浮糖点快速发起对话。手机内置 Debian 运行环境，可执行命令和 Python 脚本，无需 root。

**当前源码版本：2.1** · Android 10 及以上 · ARM64 手机 · [Apache-2.0](LICENSE)

[安装与更新](#安装与更新) · [从源码构建](docs/BUILD-LINUX.md) · [问题反馈](https://github.com/yan450863-ui/SugarDot/issues)

## 糖点能做什么

- **对话与项目**：主对话、项目对话和临时对话各有独立的指令。主对话可在本机保存并管理表层记忆；临时对话退出后不进历史，也不能调用工具或读取其他数据。
- **网页与搜索**：模型可用内置搜索找资料，也可在会话浏览器里读取网页。回复中的链接可在独立弹窗查看；需要登录或验证时，可手动接管会话浏览器。
- **文件与 Linux**：在授权目录内整理文件、预览常见文本和图片，并用 Debian 环境执行命令。轨迹页区分应用内部目录和授权的外部目录。
- **手机操作**：从屏幕边缘的悬浮糖点打开快捷对话。读屏、点击等能力取决于你授予的系统权限，可在设置里管理。
- **模型与隐私**：内置 Magpie 管理供应商、模型、路由和用量。普通版使用你自己配置的模型服务；新配置默认开启发送前脱敏，可在设置中调整规则。

## 安装与更新

从 [GitHub Releases：2.1 普通版](https://github.com/yan450863-ui/SugarDot/releases/tag/v2.1) 下载 ARM64 APK。首次安装所需的 v1 Linux 依赖在 [2.0.2 发布页](https://github.com/yan450863-ui/SugarDot/releases/tag/v2.0.2)。已导入 v1 依赖的用户只需下载 APK。也可按 [Linux 构建说明](docs/BUILD-LINUX.md) 自行构建。

1. 在 Android 10 及以上的 ARM64 手机上安装 APK，首次打开时导入对应的 v1 Linux 依赖包。
2. 在「设置 → 模型服务」添加供应商，检测接口并选择要启用的模型，再回到对话选择模型。
3. 后续在「设置 → 高级 → 应用更新」检查 GitHub 更新，或选择同签名的新版本 APK。v1 依赖未变时无需重新导入。更多细节见[应用更新说明](docs/RELEASE.md)。

2.1 加入表层记忆和互动图表，优化搜索与聊天输入，并将会话浏览器恢复为弹窗。完整更新和补丁更新可分别设置提醒。

## 源码结构

| 目录 | 用途 |
| --- | --- |
| `app/` | Android 应用、Compose 界面、会话和权限管理 |
| `js/` | Android 引擎适配、工具和插件 |
| `native/linux-launcher/` | Debian 与 PRoot 的启动器 |
| `third_party/magpie/` | 内置模型网关及 Android 适配 |
| [`SugarDot-Memory/`](SugarDot-Memory/) | 主对话的本机记忆引擎 |
| `tools/` | 构建、依赖打包和发布脚本 |

## 致谢与许可证

糖点Dot 基于 [DSH-Android](https://github.com/jackwener/DSH-Android) 独立维护，使用 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 和 [Magpie](https://github.com/yetone/magpie)。感谢各上游项目的贡献者。

糖点Dot 和 SugarDot Memory 采用 [Apache License 2.0](LICENSE)。Magpie 保留 [MIT 许可证](third_party/magpie/LICENSE)，其他依赖见[第三方声明](docs/THIRD_PARTY-LINUX.md)。
