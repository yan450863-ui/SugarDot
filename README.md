# SugarDot

SugarDot 是开源 Android AI Agent。小点可以用你选择的模型查资料、处理项目文件、运行 Linux 工具，并在对话中展示工作结果。

**当前版本 3.0.0** · Android 10 及以上 · ARM64 手机 · [Apache-2.0](LICENSE)

[安装与更新](#安装与更新) · [配套应用](#配套应用) · [从源码构建](docs/BUILD-LINUX.md) · [问题反馈](https://github.com/yan450863-ui/SugarDot/issues)

## 配套应用

| 应用 | 能力 | 官方入口 |
| --- | --- | --- |
| 简浏览器 2.19 | Gecko 网页浏览。可在独立后台标签读取公开 HTTPS 网页，现有标签和网页点击按授权处理。 | [下载与更新说明](https://github.com/yan450863-ui/jian-app/releases/tag/browser-v2.19) |
| 简应用 1.7.4 | 简下载器、文件与文档工具、可选模块。可在后台接收公开附件，SugarDot 右栏显示进度和结果。 | [下载与更新说明](https://github.com/yan450863-ui/jian-app/releases/tag/app-v1.7.4) |

三款应用统一沿用 SugarDot 2.7 已有的签名，只维护这一套版本。自动联动需适用的用户授权。SugarDot 2.7 可直接覆盖升级。已安装其他签名的旧包时，先按对应应用发行说明保留数据并迁移。

## 隐私、脱敏、可视化与记忆

- **权限由你决定**：文件访问和手机操作都受应用设置与 Android 授权约束。临时对话退出后不保留历史，也无法访问项目和手机数据。
- **发送前在本机脱敏**：新配置默认开启，对已接入的模型和搜索文本请求替换识别到的密钥、令牌和密码。个人信息规则可按需开启，识别到的验证码通知对模型和自动化隐藏。规则有覆盖边界，图片内文字、网页访问和插件直接联网需要单独保护。
- **在聊天中查看互动图表**：使用内置模板把数据变成折线、横条、环形图或表格。可点选数据、切换明细或对横条排序。
- **由你管理表层记忆**：在主对话明确要求「请记住」一项偏好，模型保存成功后可供后续主对话参考。笔记保存在手机，设置内可以查看、修改和删除。相关笔记在主对话可能随请求发给所选模型。

## 其他能力

- **网页与搜索**：模型可用内置搜索找资料，也可在会话浏览器里读取网页。回复中的链接可在独立弹窗查看；需要登录或验证时，可手动接管会话浏览器。
- **项目与 Linux**：主对话和项目对话可配置指令。在授权目录中管理文件、预览文本和图片，并用内置 Debian 运行命令和 Python，无需 root。
- **手机操作**：从屏幕边缘的悬浮糖点打开快捷对话。读屏、点击等能力取决于你授予的系统权限，可在设置里管理。
- **模型服务**：使用你自己配置的模型服务。内置 Magpie 管理供应商、路由和用量。

## 安装与更新

从 [3.0.0 发行页](https://github.com/yan450863-ui/SugarDot/releases/tag/v3.0.0) 下载对应设备的 APK 和首次安装所需的 v1 Linux 依赖。ARM64 用于手机，x86_64 用于对应架构的模拟器。已导入 v1 依赖的用户只需下载 APK。后续版本使用 [统一更新入口](https://github.com/yan450863-ui/SugarDot/releases/latest)。也可按 [Linux 构建说明](docs/BUILD-LINUX.md) 自行构建。

所有后续更新均核对 SugarDot 2.7 的证书指纹 `7733d5dc51949ba56fb4981bc493dabffbe2043450113b34d19c2ba94a933910`。三款应用各自安装、各自保存数据，通过授权后的接口衔接能力。

1. 在 Android 10 及以上的 ARM64 手机上安装 APK，首次打开时导入对应的 v1 Linux 依赖包。
2. 在「设置 → 模型服务」添加供应商，检测接口并选择要启用的模型，再回到对话选择模型。
3. 后续在「设置 → 高级 → 应用更新」检查 GitHub 更新，或选择同签名的新版本 APK。完整更新和补丁提醒可分别设置。更多细节见[应用更新说明](docs/RELEASE.md)。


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
