---
name: jian-app
display: 简应用
description: 模块目录、简下载器与公开附件后台保存
packages: ["cn.jianapp.offline"]
aliases: ["简下载器", "Jian App", "Jian Downloader"]
---

- `jian_app_modules` 提供当前模块与可调用能力。「下载公开附件」仅接受无需登录的公开链接，含凭据、查询参数或非公开地址会被拒绝。
- 从 SugarDot 保存公开 HTTPS 直链使用 `browser_download(url)`，按 SugarDot 的提示完成本次确认。首次或授权过期时，可按原任务提示进入简应用授权，返回后继续原任务。
- 简下载器后台接收，SugarDot 右栏「后台任务」显示进度和结果。排队或下载中尚无完成回执，原任务成功后可在右栏打开文件。
- 两端的「多应用联通」均须开启。用 `multi_app_check` 查询实际授权状态。若下载待核对或授权已过期，先处理原任务，再用 `jian_download_status` 查询同一个 `downloadId`。普通授权保留当前动作的确认，完全访问沿用现有设置和有效期。
