# 项目现状

项目版本：0.1.0
最近实质修改日期：2026-12-02

SugarDot Memory v0.1.0 已完成 Windows x64 独立版开发和本机 Web 验证。支持 SQLite 原文、中文及日期召回、90%/40% 后台归档、卷章节、10% 表层笔记、流式试聊和作用域导入导出。

解压 [Windows x64 r2](release/SugarDot-Memory-0.1.0-windows-x64-r2.zip)，双击 `启动.cmd`。默认使用本机模拟聊天。构建方式见 [README](README.md)，接入契约见 [API 文档](docs/api.md)。

13 项后端测试和 7 项 Edge 流程通过，实时水位自动归档已单独实测。100 万条消息和 10 万条结构化记忆的选择性热检索 p95 为 17.40 ms。解包体积 16.03 MB，空闲工作集 61.25 MB，超过 50 MB 软目标。真实模型、64K/128K 评估及手机 Agent 集成待后续任务。[测试报告](TEST_REPORT.md)
