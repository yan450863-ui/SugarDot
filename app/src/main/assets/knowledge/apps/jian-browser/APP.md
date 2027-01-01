---
name: jian-browser
display: 简浏览器
description: 使用统一工具操作 Gecko 后台网页
packages: ["cn.jianbrowser.smartcookielab"]
aliases: ["简浏览器", "Jian Browser"]
---

## 简浏览器后台任务

- `browser_open(source="jian_browser", url)` 默认在专用 AI 空间新建 HTTPS 后台任务页。用户指定通用空间时由糖点请求授权。确需日常登录时可传 `requestGeneral=true` 请求授权，拒绝即停止。后续 `browser_read`、`browser_act`、`browser_wait`、`browser_release` 都传相同来源。用户指定已有标签时才使用 `selectExistingTab=true`。
- 按 `query`、`role`、`section` 和 `nextCursor` 定位控件。每次操作引用最新 `snapshotId` 与 `elementId`；填写、选择、勾选、按键、滚动和返回共用 `browser_act`。表单提交须显式设置 `submit=true`。
- 每步核对新快照及 `verified`、`effect`。旧元素重新读取，未知提交不重复，滚动到边界就停止。密码、验证码、支付、跨源框架和真实输入阻塞交由用户；Gecko 截图暂未开放，不能暗中切换到内置浏览器。
- 使用简浏览器时，糖点与简浏览器均须开启「多应用联通」。可用 `multi_app_check` 核对实际状态，用户要求在聊天里查看时用 `showDialog: true`。若 Android 报告简浏览器未启动，让用户打开一次后返回。
- 用户要求保存公开附件时，用 `browser_download(downloadId)` 提交浏览器提供的编号，或用 `browser_download(url)` 提交不含凭据和查询参数的公开 HTTPS 直链。糖点默认用内置下载器独立下载，无需简应用或多应用联通。网页所用的浏览器不决定下载器。
- 「设置 → 下载中心」显示全部下载，可选开启「优先使用简应用下载」（默认关闭）。右栏「任务」只显示当前对话的下载。仅简应用下载需要简应用联通与授权，已有任务按提示补授权后继续。
- 在发起对话中用原编号调用 `jian_download_status(downloadId)`，糖点内置和简应用下载都适用。结果未知、超时或待核对时只查原任务，不可重复提交、重新点击下载或换下载器重下。明确失败后才可从原任务重试。只有回执为 `status=complete` 且含保存路径 `path` 时才报告成功。
