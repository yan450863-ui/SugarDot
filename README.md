# SugarDot

**手机里的 AI Agent，让小点帮你查资料、处理文件、运行工具。**

SugarDot 在 Android 上运行本机 Debian 环境，连接你选择的模型，把网页、文件和命令放进同一个对话。免 Root，支持 Android 10 及以上的 ARM64 手机。

[下载 3.1.10](https://github.com/yan450863-ui/SugarDot/releases/tag/v3.1.10) · [安装](#安装) · [更新记录](https://github.com/yan450863-ui/SugarDot/releases) · [反馈](https://github.com/yan450863-ui/SugarDot/issues)

| 首页 | 设置 | 模型服务 |
| --- | --- | --- |
| <img src="docs/screenshots/home-3.1.7.png" width="260" alt="SugarDot 3.1.7 首页实拍"> | <img src="docs/screenshots/settings-3.1.7.png" width="260" alt="SugarDot 3.1.7 设置实拍"> | <img src="docs/screenshots/models-3.1.7.png" width="260" alt="SugarDot 3.1.7 模型服务实拍"> |

截图来自 3.1.7 模拟器，列表中的服务为测试配置。

## 能做什么

| 场景 | 能力 |
| --- | --- |
| 查资料 | 联网搜索、读取网页、整理来源；在对话中打开网页继续查看 |
| 处理文件 | 在授权目录读写文件，使用 Python 整理 CSV、生成文件，预览和导出结果 |
| 运行命令 | 在本机 Debian 中运行 Shell、Python 和已安装工具，查看执行过程与结果 |
| 继续项目 | 关联工作目录和项目指令，保存进度，恢复对话或从回复创建分支 |
| 看图与生图 | 查看图片和 SVG，展开图表与会话画布；生图使用单独配置的图片模型 |
| 操作手机 | 按授权读屏、点击，通过悬浮小点唤起快捷对话 |

可以试试：`用 Python 汇总这份 CSV，生成一份表格。` 或 `查一下这个项目最近的更新，附上来源。`

生成的文件保存在本机工作区。从对话标题进入文件列表，预览后导出到手机授权目录。内部工作区与外部目录不自动同步。

## 3.1.10 更新

- 模型服务改为“获取模型”，拉取列表后不再自动检测。
- 整理思考强度、GitHub 登录和 DeepSeek 账号操作入口。
- 关于页增加 Agent 执行引擎更新，下载校验后在任务空闲时覆盖启用。
- 完善简浏览器视口和滚动回执，接入简应用网页模块安装与打开；需配套应用支持相应接口。

## 模型与扩展

模型服务支持 OpenAI 兼容接口和 Responses，保留 ChatGPT / Codex、DeepSeek 官方账号入口。内置 Magpie 管理模型目录、路由和用量；搜索与生图可单独配置。账号能用哪些模型和工具，以服务端权限与实际授权为准。

扩展页集中管理技能和插件。主对话可保存本机笔记、偏好和计划；记忆可查看、修改、删除。模型、网络和工具是否可用，会影响任务结果。

## 安装

1. 在 [3.1.10 发行页](https://github.com/yan450863-ui/SugarDot/releases/tag/v3.1.10) 下载 ARM64 APK。
2. 首次安装时可在应用内自动从 GitHub 下载 **ARM64 v1 Linux 依赖 ZIP**，也可手动下载后选择「本地导入」。建议预留至少 1.5 GB 空间。
3. 在「设置 → 模型服务」登录支持的账号或添加 API 服务，再选择模型开始对话。
4. 根据任务需要授予文件、屏幕或跨应用权限。

已有同签名 SugarDot 可以覆盖安装，保留会话、设置和已导入的 v1 环境，只需更新 APK。后续公开发行仅提供 ARM64。

应用内可从「设置 → 关于」检查更新，也可直接打开[最新发行页](https://github.com/yan450863-ui/SugarDot/releases/latest)。历史不同签名的安装无法直接覆盖，迁移前请保存重要数据。

## 配套应用

SugarDot 可以独立使用，需要额外的网页、下载和文档能力时再连接配套应用。

| 应用 | 用途 | 入口 |
| --- | --- | --- |
| 简浏览器 | Gecko 网页浏览、多标签，授权读页与网页操作 | [发行与更新](https://github.com/yan450863-ui/jian-app/releases?q=browser-v) |
| 简应用 | 后台下载、文件管理、文档及可选模块 | [发行与更新](https://github.com/yan450863-ui/jian-app/releases?q=app-v) |

各应用需在「多应用联通」中分别开启连接，检查接口、签名及授权。已有网页的访问、任务页共享和免重复确认需要兼容的配套版本及有效授权。

## 数据与权限

会话、项目和配置保存在手机。模型请求会发送到配置的服务；搜索、网页和插件按功能联网。本机运行 Linux 工具不代表模型在本机推理。

权限模式控制工具审批，Android 系统权限和配套应用授权仍分别生效。本机文本脱敏可处理接入通道中识别到的敏感内容，图片像素和插件直接联网不在文本规则覆盖范围内。

加密备份支持会话、草稿、私有项目和部分配置，可选包含供应商密钥；不包含账号登录态、外部目录、系统权限和配套应用数据。

## 开发与许可

| 目录 | 内容 |
| --- | --- |
| `app/` | Android / Jetpack Compose 界面、会话与权限 |
| `js/` | Agent 引擎、工具与插件 |
| `native/linux-launcher/` | Debian / PRoot 启动器 |
| `third_party/magpie/` | 模型网关及 Android 适配 |
| `SugarDot-Memory/` | 本机记忆引擎 |
| `tools/` | 构建、依赖打包和发布 |

[构建说明](docs/BUILD-LINUX.md) · [账号接入](docs/CHATGPT-ACCOUNTS.md) · [第三方声明](docs/THIRD_PARTY-LINUX.md)

基于 [DSH-Android](https://github.com/jackwener/DSH-Android) 独立维护，使用 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 和 [Magpie](https://github.com/yetone/magpie)。感谢上游项目及贡献者。

SugarDot 与 SugarDot Memory 使用 [Apache-2.0](LICENSE)，Magpie 保留 [MIT](third_party/magpie/LICENSE)，其他依赖沿用原许可。
