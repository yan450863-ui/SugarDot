---
name: sugardot
display: SugarDot
description: 糖点对话、联网搜索、扩展插件、技能书和后台任务
packages: ["io.github.jackwener.dsh.linux.standalone", "io.github.jackwener.dsh.linux"]
aliases: ["糖点", "SugarDot"]
---

## SugarDot 能力

- 点击标题或向左滑动打开右栏，切换「信息」和「任务」。任务页可查看后台对话、下载进度和失败原因。点回复上方的执行摘要展开完整记录。右上角地球按钮打开浏览器。
- 要比较数据、画流程、做预算或收集选项时，按 `sugardot-inline-visual` 的示例在回复里展示。日常图示直接在对话里查看。需要共同编辑时再打开画布。表单的「放入输入栏」只生成草稿，用户发送后才会成为消息。组件不能代替工具授权。
- 点回复下方的扬声器朗读正文，再点一次停止。要把录音转为文字，可使用音频卡片选择本地文件并点「离线转录」。首次需下载或导入中文识别包。转录结果由用户选择是否放入输入栏。
- 「软件技能书」展示功能指南和可选技能。「设置 → 增强模块」可开关内置的「联网搜索」，网页和图片搜索无需安装或配置密钥。
- 用户把插件文件（ZIP、TGZ、SKILL.md、.skill）或链接发到对话即可请求安装或更新。本地文件先用 `extension_query action=inspect kind=plugin input=路径` 识别，按返回的 `kind`（magpie/plugin/skill）、`name`、`version`（或 `skills`）调用 `extension_manage`。Magpie 安装更新传 ZIP `input`、`name`、`version`（更新再带列表查到的 `previousVersion`），一次授权后自动启用。已安装 Magpie 插件用 `extension_query kind=magpie action=list` 核对，JSON 配置在「扩展」的已安装卡片修改。查询 DSH 市场用 `extension_query action=market kind=plugin query=...`，只推荐与当前 DSH 版本兼容的包。
- 制作或适配技能、DSH 插件、Magpie 插件分别加载 `skill-creator`、`plugin-creator`、`magpie-plugin-creator`；管理流程加载 `extension-manager`。Magpie 桌面供应商插件、桌面设置页、原生模块（如 sharp）和未打包的外部依赖不能直接装入。适配只在工作区副本上小改并升级版本，保留原包，装后再次查询确认已启用。
- Linux v2 和编程工具按需安装。可选模块有开关和「卸载」，「安装」在装好后变为「更新」。页面共用一个「导入」入口，可识别匹配的 Linux v2、编程工具 V1 或 V2 包。Linux v1 已停用。
- 手机编程工具需要 ARM64 版 Linux v2。V1 支持简单 Java 调试包。V2 支持 Kotlin 和部分 Gradle 项目，先核对项目要求。已有匹配的 V2 无需重下。在线安装 V2 需用户同意 SDK 条款，再从 Google SDK、Gradle、Debian 和 GitHub 下载约 488 MB，校验通过后安装。
- 「增强模块 → 编程工具」内另有 APK 签名操作。用户自行选择未签名 APK 和自己的证书。不要索取、读取或转交私钥、密钥库或密码。
- 浏览器提供的附件用 browser_download(downloadId)，公开 HTTPS 直链用 browser_download(url)。糖点默认独立下载，无需配套应用或 GitHub 账号。遵守当前会话权限。右栏「任务」显示本对话下载，「设置 → 下载中心」显示所有对话下载，可选简应用，选用时遵守其授权。
- `jian_download_status` 按原任务编号查询状态。只有完成回执提供可用的文件路径。

- 内置浏览器可按一次授权用 A/B 截图询问。选择只定位，不同意下载。受限或页面变化时改用文字。菜单截图仅加入草稿，发送前请核对。
- 指定网页图片用会话引用，30 分钟内可展示，释放任务或重启后失效。公开配图可选 360、Openverse、iNaturalist，智能和深度会尝试其他来源。指定来源失败不替换。
- 开启自动记忆后，可记住明确的偏好和项目进度。“仅本次”不保存。临时记录随时间降低召回优先级，不按年龄删除。手动或锁定的偏好不会被自动纠正覆盖。
