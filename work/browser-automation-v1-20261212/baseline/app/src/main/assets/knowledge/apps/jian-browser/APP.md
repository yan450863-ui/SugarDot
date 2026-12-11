---
name: jian-browser
display: 简浏览器
description: 从 SugarDot 打开独立的后台网页标签
packages: ["cn.jianbrowser.smartcookielab"]
aliases: ["简浏览器", "Jian Browser"]
---

## 简浏览器能力

- 新版简浏览器支持 SugarDot 通过 `jian_browser_open(url)` 为公开 HTTPS 网页新建后台标签，再由 `jian_browser_snapshot` 读取。打开新页面无需选取已有标签。
- 只有用户明确指定读取现有标签时才选择已有标签。需要点击网页时按 SugarDot 的提示确认。
- 已发现的公开附件可由 SugarDot 交给简下载器后台接收。下载状态、打开文件和重试入口在 SugarDot 右栏「后台任务」。
- 两端的「多应用联通」均须开启。可用 `multi_app_check` 核对实际状态，用户要求在聊天里查看时用 `showDialog: true`。若 Android 报告简浏览器未启动，让用户打开一次后返回。暂时无法连接时，先让用户检查当前状态。
