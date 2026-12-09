# SugarDot

**Android AI Agent / 手机智能体 / 免 Root**

把资料、文件和工具交给手机里的小点。SugarDot 连接你选择的模型，在本机 Debian 环境运行命令和 Python，读取网页、处理项目文件，并把结果放回对话。

Android 10+ · ARM64 手机 / x86_64 模拟器 · Debian + PRoot · [Apache-2.0](LICENSE)

[下载 3.1.6](https://github.com/yan450863-ui/SugarDot/releases/tag/v3.1.6) · [安装](#安装) · [配套应用](#配套应用) · [构建](docs/BUILD-LINUX.md) · [反馈](https://github.com/yan450863-ui/SugarDot/issues)

首次安装：**APK + 同架构 v1 Linux 依赖**。已导入 v1 的设备只更新 APK。

| 首页 | 胶囊浏览器 | 图片预览 |
| --- | --- | --- |
| <img src="docs/screenshots/chat-home-3.1.5.png" alt="SugarDot 3.1.5 首页，120% 系统字号" width="260"> | <img src="docs/screenshots/browser-3.1.5.png" alt="SugarDot 3.1.5 胶囊浏览器，背景遮罩与标题工具栏" width="260"> | <img src="docs/screenshots/image-preview-3.1.5.png" alt="SugarDot 3.1.5 图片预览，双指放大后的实拍" width="260"> |

## 用手机完成任务

| 你想做什么 | 交给小点 |
| --- | --- |
| 查资料 | 搜索、阅读网页，附上来源；点开链接继续看 |
| 处理文件 | 在已授权目录读写文件，汇总 CSV、整理清单，预览和导出结果 |
| 运行工具 | 在本机 Debian 中执行 Shell、Python 和已安装的 Linux 命令，查看输出和退出码 |
| 继续项目 | 关联工作目录、配置项目指令、保存进度，在后续对话接着处理 |
| 看清过程 | 展开工具记录和命令，查看本轮用量、文件与任务状态 |
| 操作手机 | 按授予的权限读屏、点击；通过屏幕边缘的小点打开快捷对话 |

例如：`用 Python 汇总这份 CSV，生成表格文件。` 或 `查一下这个项目最近的更新，附来源链接。`

生成的文件保存在本机工作区。点对话标题进入「文件」，预览后可从「更多 → 导出到手机」复制到授权目录，内部原件保留。内外目录不自动同步。

## 3.1.5

- **更柔和的对话**：统一蓝紫背景、灰蓝文字和浅色快捷键，正文放大、重点字加粗；状态与用量收在紧凑的一行，长标题滚动显示。
- **胶囊预览**：主标题向两侧展开为浏览器工具栏，网页向下展开；后退、刷新直接可点，地址、复制网址、接管和标签页放进标题菜单。
- **图片直接放大**：文件预览内双指缩放、拖动，双击放大或还原；图片、SVG 与大图使用同一套手势。
- **统一控件**：沿用 Material 3 官方组件与SugarDot配色，文件预览共用标题胶囊，次要操作收进菜单。
- **账号入口**：保留 DeepSeek 官方入口，新增 ChatGPT / Codex 账号接入。后者的模型、工具和生图权限以实际授权结果为准，真实账号完整流程仍在验证。

[全部版本](https://github.com/yan450863-ui/SugarDot/releases) · [ChatGPT 账号接入说明](docs/CHATGPT-ACCOUNTS.md)

## 模型、记忆与扩展

- **自己选模型**：添加模型供应商、手动选择密钥，配置上下文与输出预算。内置 Magpie 管理模型路由和用量；搜索、生图可单独配置。
- **把内容画出来**：回复可展示互动图表与会话画布，点开查看流程、关系和已有图形。模型使用可用工具生成内容。
- **自己的记录**：主对话管理笔记、偏好、置顶事项与计划；本机记忆可查看、编辑和删除，相关内容可能随请求发送给所选模型。
- **继续或分支**：管理对话和下载任务，保留草稿与部分流式正文；普通对话可从回复开分支。
- **按需扩展**：通过现有插件、MCP 与配套应用接入更多能力。

## 配套应用

SugarDot可独立使用。需要更多网页、下载、文件和文档能力时，再连接配套应用。

| 应用 | 用途 | 下载 |
| --- | --- | --- |
| 简浏览器 2.21 | Gecko 浏览、多标签；Agent 可在独立后台标签读取网页，用户可旁观和接管 | [发行页](https://github.com/yan450863-ui/jian-app/releases/tag/browser-v2.21) |
| 简应用 1.7.6 | 后台下载、文件管理、文档工具和可选模块；返回进度与文件，文档可按授权调用SugarDot模型 | [发行页](https://github.com/yan450863-ui/jian-app/releases/tag/app-v1.7.6) |

各应用在「设置 → 多应用联通」分别开启连接，并检查版本、签名和授权。三款应用独立安装、各自保存数据；操作受当前权限和授权有效期约束。

## 安装

1. 打开 [3.1.5 发行页](https://github.com/yan450863-ui/SugarDot/releases/tag/v3.1.5)，手机选 ARM64，模拟器选 x86_64。
2. 安装 APK。首次启动导入**相同架构**的 v1 Linux 依赖 ZIP，建议预留至少 1.5 GB 存储。
3. 在设置中配置模型供应商，或打开官方账号入口，回到对话选择模型。
4. 需要文件、屏幕或跨应用操作时，再授予对应权限。

已使用同签名版本的设备可覆盖升级，保留会话和 v1 环境。应用内更新位于「设置 → 诊断与维护 → 应用更新」，也可使用 [最新发行页](https://github.com/yan450863-ui/SugarDot/releases/latest)。

固定证书 SHA-256：`7733d5dc51949ba56fb4981bc493dabffbe2043450113b34d19c2ba94a933910`。其他签名的历史包无法直接覆盖，迁移前先保存数据。详见[更新说明](docs/RELEASE.md)。

## 数据与权限

会话、项目和配置保存在手机。云模型请求会发送到你配置的服务；搜索、网页、插件和配套应用按各自功能联网。Linux 运行环境在本机，模型推理是否联网取决于所选服务。

本机脱敏可在发送前替换接入通道中识别到的密钥、令牌和密码，个人信息规则可选。图片像素、插件直接联网等不在文本规则的覆盖范围内。文件和手机操作遵循 Android 权限及SugarDot授权设置。

加密备份可保存会话、草稿、私有项目和部分配置，可选包含供应商密钥；不包含登录态、外部工作区、系统授权及配套应用数据。任务能否完成取决于模型、网络、文件、工具和设备权限。

## 开发

| 目录 | 内容 |
| --- | --- |
| `app/` | Android / Jetpack Compose 界面、会话和权限 |
| `js/` | Agent 引擎、工具与插件 |
| `native/linux-launcher/` | Debian / PRoot 启动器 |
| `third_party/magpie/` | 内置模型网关及 Android 适配 |
| `SugarDot-Memory/` | 本机记忆引擎 |
| `tools/` | 构建、依赖打包和发布 |

[Linux 构建说明](docs/BUILD-LINUX.md) · [问题反馈](https://github.com/yan450863-ui/SugarDot/issues)

SugarDot 基于 [DSH-Android](https://github.com/jackwener/DSH-Android) 独立维护，使用 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 和 [Magpie](https://github.com/yetone/magpie)。感谢上游项目及贡献者。

SugarDot 与 SugarDot Memory 采用 [Apache-2.0](LICENSE)，Magpie 保留 [MIT](third_party/magpie/LICENSE)，其他依赖见[第三方声明](docs/THIRD_PARTY-LINUX.md)。
