---
name: jian-browser
display: 简浏览器
description: 使用统一工具操作 Gecko 后台网页
packages: ["cn.jianbrowser.smartcookielab"]
aliases: ["简浏览器", "Jian Browser"]
---

## 简浏览器后台任务

- `browser_open(source="jian_browser", url)` 新建 HTTPS 后台任务页；后续 `browser_read`、`browser_act`、`browser_wait`、`browser_release` 都传相同来源。用户指定已有标签时才使用 `selectExistingTab=true`。
- 按 `query`、`role`、`section` 和 `nextCursor` 定位控件。每次操作引用最新 `snapshotId` 与 `elementId`；填写、选择、勾选、按键、滚动和返回共用 `browser_act`。表单提交须显式设置 `submit=true`。
- 每步核对新快照及 `verified`、`effect`。旧元素重新读取，未知提交不重复，滚动到边界就停止。密码、验证码、支付、跨源框架和真实输入阻塞交由用户；Gecko 截图暂未开放，不能暗中切换到内置浏览器。
- 已发现的公开附件可由 SugarDot 交给简下载器后台接收。下载状态、打开文件和重试入口在 SugarDot 右栏「后台任务」。
- 两端的「多应用联通」均须开启。可用 `multi_app_check` 核对实际状态，用户要求在聊天里查看时用 `showDialog: true`。若 Android 报告简浏览器未启动，让用户打开一次后返回。暂时无法连接时，先让用户检查当前状态。
