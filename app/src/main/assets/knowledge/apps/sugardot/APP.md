---
name: sugardot
display: SugarDot
description: 小点对话、联网搜索、技能书和后台任务
packages: ["io.github.jackwener.dsh.linux.standalone", "io.github.jackwener.dsh.linux"]
aliases: ["糖点", "小点", "Sugar Dot"]
---

## SugarDot 能力

- 对话左滑会打开右栏，「后台任务」显示下载执行方、进度、失败原因和重试，完成后可以打开文件。右上角地球按钮打开悬浮窗浏览器。
- 「软件技能书」展示功能指南和可选技能。「联网搜索」可选择已就绪的 Magpie 整合搜索。
- 浏览器发现的附件用 `browser_download(downloadId)`，用户指定的公开 HTTPS 直链用 `browser_download(url)` 并由简下载器后台接收。SugarDot 保留操作确认，简应用的授权仍须有效。
- `jian_download_status` 按原任务编号查询状态。只有完成回执提供可用的文件路径。
