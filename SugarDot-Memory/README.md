# SugarDot Memory v0.1

糖点的独立长期记忆后端。Windows x64 程序内置 SQLite 和本机测试页。测试页提供试聊、来源检索、表层笔记、上下文检查、归档和数据管理。

## Windows 运行

解压发布 ZIP 后双击 `启动.cmd`。浏览器打开 `http://127.0.0.1:8765/`。数据默认位于 `%LOCALAPPDATA%\SugarDot Memory`。关闭服务窗口即可停止。并行开隔离数据库可在终端执行 `.\sugardot-memory.exe --port 8766 --data-dir .\sandbox --open`。

初始聊天模式是确定性本地模拟，归档和向量默认关闭。要跑完整模拟链路，在「设置」将后台整理改成「本地模拟」，保存后到「压缩」载入合成对话。合成对话写到自动新建的 `lab-*` 作用域。可以等即时水位触发，也可以设为手动后点击「整理旧对话」。在「图书馆」展开卷、章、节并定位消息来源。

## 接入模型

聊天、整理和向量接口各自配置。OpenAI 兼容接口填写形如 `http://127.0.0.1:11434/v1` 的基地址和实际模型 ID。远端接口使用 HTTPS，须显式勾选数据发送授权。可在「设置」排除当前会话的整理和向量处理。向量模型配置实际维度，保存后可到「统计」补建向量索引，每次最多 32 项。

可输入本次进程使用的密钥，或在高级配置里填写指向环境变量的 `key_env`。`tokenizer_file` 指向本机 tokenizer JSON，`tokenizer_model` 必须与对应模型 ID 一致。没有匹配配置时使用 UTF-8 字节估算与保守余量。支持工具调用的聊天模型可启用 `chat.tools`。整理模型可按兼容性启用 `memory.structured_json`。

## 编译和验收

在 Windows x64 主机使用 MSVC x64 和 Windows SDK。

```powershell
.\scripts\setup-rust.ps1
.\scripts\build.ps1
.\scripts\run.ps1 -Open
```

工具链和下载缓存保存在工程的 `.toolchain` 下。发布 ZIP 和 SHA-256 文件位于 `release`。运行边界见 [架构](docs/architecture.md)、[接口](docs/api.md) 和 [规则](docs/memory-rules.md)。验收结果记录在源码目录的 `TEST_REPORT.md`。
