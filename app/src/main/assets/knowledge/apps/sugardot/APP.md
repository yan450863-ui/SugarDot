---
name: sugardot
display: SugarDot
description: 小点对话、联网搜索、技能书和后台任务
packages: ["io.github.jackwener.dsh.linux.standalone", "io.github.jackwener.dsh.linux"]
aliases: ["糖点", "小点", "Sugar Dot"]
---

## SugarDot 能力

- 点击标题或向左滑动打开右栏，切换「信息」和「任务」。任务页可查看后台对话、下载进度和失败原因。点回复上方的执行摘要展开完整记录。右上角地球按钮打开浏览器。
- 要比较数据、画流程、做预算或收集选项时，按 `sugardot-inline-visual` 的示例在回复里展示。日常图示直接在对话里查看。需要共同编辑时再打开画布。表单的「放入输入栏」只生成草稿，用户发送后才会成为消息。组件不能代替工具授权。
- 点回复下方的扬声器朗读正文，再点一次停止。要把录音转为文字，可使用音频卡片选择本地文件并点「离线转录」。首次需下载或导入中文识别包。转录结果由用户选择是否放入输入栏。
- 「软件技能书」展示功能指南和可选技能。「联网搜索」可选择已就绪的 Magpie 整合搜索。
- 浏览器发现的附件用 `browser_download(downloadId)`，用户指定的公开 HTTPS 直链用 `browser_download(url)` 并由简下载器后台接收。SugarDot 保留操作确认，简应用的授权仍须有效。
- `jian_download_status` 按原任务编号查询状态。只有完成回执提供可用的文件路径。
