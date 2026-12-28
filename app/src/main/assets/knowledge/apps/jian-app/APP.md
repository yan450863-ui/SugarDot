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
- 从 SugarDot 保存公开 HTTPS 直链使用 `browser_download(url)`，按 SugarDot 的提示完成本次确认。首次或授权过期时，可按原任务提示进入简应用授权，返回后继续原任务。
- 简下载器后台接收，SugarDot 右栏「后台任务」显示进度和结果。排队或下载中尚无完成回执，原任务成功后可在右栏打开文件。
- 两端的「多应用联通」均须开启。用 `multi_app_check` 查询实际授权状态。若下载待核对或授权已过期，先处理原任务，再用 `jian_download_status` 查询同一个 `downloadId`。操作需确认时由应用显示本次授权卡，完全访问可直接执行有效授权内的后台下载。不要再口头询问。
