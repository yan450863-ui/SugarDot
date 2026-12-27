---
name: sugardot-pair
description: 用户明确要求连接糖点手机、打开 SugarDot 配对码或共享当前 Codex 项目时使用。
---

在 Windows 上将当前 Codex 项目根目录作为工作目录，使用本技能目录下的 ../../codex-host.js 绝对路径。使用 PowerShell 的 Start-Process -FilePath (Get-Command node.exe).Source -ArgumentList ('"' + $absoluteScriptPath + '"') -WorkingDirectory $projectRoot -WindowStyle Hidden 启动。仅打开本机配对窗口，不读取、输出或转发配对码。不要选用用户主目录或磁盘根目录代替项目。若没有明确的项目目录，先询问。不要重复启动已有的窗口。

让用户核对窗口中显示的项目，在手机设置的远程主机页扫码，左侧栏底部切换到 Codex。关闭配对窗口会断开连接。使用电脑 Codex 额度，工具只读，审批留在电脑端。
