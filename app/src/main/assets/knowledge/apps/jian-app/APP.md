---
name: jian-app
display: 简应用
description: 简应用模块、网页模块运行台、简下载器与公开附件后台保存
packages: ["cn.jianapp.offline"]
aliases: ["简下载器", "Jian App", "Jian Downloader"]
---

## 简应用能力

- `jian_app_modules` 提供当前模块与可调用能力。「下载公开附件」仅接受无需登录的公开链接，含凭据、查询参数或非公开地址会被拒绝。
- 按用户明确要求制作网页小程序时，使用 `jian_module_install` 提交完整的离线 HTML/CSS/JavaScript 模块；它是一次性安装，不是 APK，也不是把代码存成普通文件。先调用 `load_tools` 加载 `apps` 工具组，再阅读 `jian_module_install` 与 `jian_module_inspect` 的参数说明。中文界面也需给控件加清楚的短标签和无障碍名称，校验输入，保留空状态并在保存后立即更新显示。
- 新模块使用唯一 `user.*` ID、版本 1；更新先用 `jian_module_inspect` 读取现有模块，保持原 ID 和稳定的 `localStorage` 键，将版本递增 1。必须一次提交完整 schema 2 对象：`schema`、`id`、`name`、`version`、`html`（仅 body 内容片段）、`css`、`js`，整个对象不超过 128 KiB。JS 在 DOM 就绪后执行，用 `addEventListener` 绑定事件；禁止 script 标签、内联事件属性、CDN、网络请求、外链导航、原生设备 API、凭据和私人数据。模块间 localStorage 隔离。
- `jian_module_install` 要求简应用安装了支持 schema 2 的宿主，且两端多应用联通已启用。缺少宿主或连接时不要声称已制作安装；说明需更新简应用或开启联通。只有收到匹配的安装回执后才确认安装，并原样提供回执中的「打开简应用模块」链接。
- 糖点默认用内置下载器独立保存公开附件，无需安装简应用或开启多应用联通。用户要求下载时，在本地对话中用 `browser_download(url)` 提交不含凭据和查询参数的公开 HTTPS 直链，或用 `browser_download(downloadId)` 提交浏览器提供的附件编号，二选一。按应用提示确认，用户拒绝后停止。
- 「设置 → 下载中心」显示全部下载，可选开启「优先使用简应用下载」（默认关闭）。右栏「任务」只显示当前对话的下载。以回执的 `source` 为准，`built_in` 表示糖点内置，`jian_app` 表示简应用。
- 选择简应用下载时，两端须开启「多应用联通」。用 `multi_app_check` 核对状态。若提交前提示缺少授权，在「设置 → 多应用联通 → 授权下载」处理；若已有任务，按原任务提示补授权并续接。
- 两种下载均在发起对话中用 `jian_download_status(downloadId)` 查询原编号。排队或下载中不能报成功。结果未知、超时或待核对时只查原任务，不可重新提交、换下载器重下或另建任务。若简应用未返回任务编号，按提示在简应用中核对。仅在明确失败后从原任务重试。回执为 `status=complete` 且有 `path` 时才报告成功，用户可在任务中打开文件。
