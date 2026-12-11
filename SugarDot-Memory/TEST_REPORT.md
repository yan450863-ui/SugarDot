# SugarDot Memory v0.1.0 验收记录

验收日期为 2026-12-02。Windows x64 独立支线使用本机 Web 测试页。模型协议用回环地址上的合成端点验证，测试数据均为合成数据。

## 构建和运行

- Windows 11 专业版 x64，Build 26200，AMD Ryzen 7 9700X（8 核 16 线程），系统报告的总物理内存为 33,461,665,792 字节，工作盘为本地 NTFS。Rust 1.92.0 MSVC，Edge 158.0.4370.45。
- [Windows x64 发布包](release/SugarDot-Memory-0.1.0-windows-x64-r2.zip)为 6,807,979 字节，解包后 16,031,085 字节。已验证 SHA-256、PE x64 架构及包内启动入口。解包体积满足 100,000,000 字节硬上限和 10–30 MB 软目标。[校验值](release/SugarDot-Memory-0.1.0-windows-x64-r2.zip.sha256) · [包体验证](target/verification/host-browser-r2/package-report.json)
- 在全新数据目录启动已解包的程序，首次监听后和无请求空闲 12 秒后的 Windows 进程工作集均为 61,251,584 字节。空闲工作集超出 50 MB 软目标。
- `cargo fmt --all --check`、`cargo clippy --offline --locked --workspace --all-targets`、`cargo test --offline --locked --workspace` 均通过。后端共 13 项测试。已从解包目录运行 Edge 验证，共 7 项流程，浏览器未记录页面异常，服务标准错误为空。[浏览器记录](target/verification/host-browser-r2/browser-report.json) · [归档截图](target/verification/host-browser-r2/主机前端-压缩.png)

## P0 验收矩阵

| 项 | 实测结果 | 待验证 |
|---|---|---|
| A 构建 | Windows x64 已解包启动。未接真实模型时可流式试聊、停止、保存、检索，后端可脱离 UI 调用 | 空闲工作集软目标未达 |
| B 压缩水位 | `B=1000` 时 899 不触发、900 触发，验证了最新 400 token 保护和整轮边界。解包服务自动归档在 4,160 token 时无任务，在 4,680 token 时触发，保留最近 2,080 token，归档后的原文可检索。Edge 手动归档验证 32/32 分片和卷章节。合成 HTTP 429 后按 `Retry-After` 重试并提交。验证了从持久化分片恢复、删除已冻结来源使任务失效以及无整理模型时的待归档降级。[实时归档记录](target/verification/realtime-r2/realtime-report.json) | 真实断电、长工具输出与持续聊天交错的组合场景 |
| C 多级目录 | 卷/章/节、原文、主题与按月索引、中文单字/二字、时间过滤及明确日期自动召回均有定向覆盖。回环 Embedding 验证了关键词未命中时的语义结果与来源 | 跨卷、误导性目录标题和长分页的组合用例 |
| D 表层 | 默认 128K 预设中容量为 12,800 token。验证了写入、超额、版本冲突、锁定和关闭模型自主编辑。Edge 验证了带来源的深层提升、归档和保留锁定项的回滚 | 切换到较小容量后的界面提示、网页伪指令经模型工具调用的端到端场景 |
| E 真实性 | 合成玩笑保持原性质，拒绝将其提升为用户事实或 `verified`。更正后默认检索新值，显式历史过滤可查旧值 | 反讽、梦境和虚构混合对话的真实模型评估 |
| F 删除和隔离 | 验证了作用域隔离、删除来源及相关索引和表层历史、冻结后删除、无痕无落盘、导出导入往返与本机备份恢复 | 异常断电与真实服务凭据管理不在本轮实测范围 |
| G 容量 | 100 万条消息、10 万条结构化记忆已写入并核对。220 次热检索 p95 为 17.40 ms，低于该查询形状的 200 ms 参考值 | 高匹配率中文关键词、向量大库和长时间运行 |
| H 真实模型 | `NOT RUN` | 需授权的真实模型配置。包括至少 20 例跨会话回忆和真实 64K / 128K 上下文 |

## 容量实测

| 测量 | 结果 |
|---|---:|
| 夹具写入时间 | 115.54 s |
| 消息写入吞吐，含每十条一条结构化记忆 | 8,655 条/s |
| 热检索 p50 / p95 | 15.79 / 17.40 ms |
| WAL 检查点后的数据库文件 | 1,731,473,408 字节 |
| 基准进程结束前的工作集 | 64,233,472 字节 |
| 独立模拟归档样本 | 64 条输入，51 条提交，54.52 ms，935 条/s |

热检索使用同一作用域内的选择性关键词，20 次预热后记录 220 次，并逐次核对来源 ID。归档吞吐来自另一个小规模固定夹具，使用确定性模拟整理模型。[容量原始记录](target/verification/capacity-r2-1000000/capacity-result.json)

首次大库运行完成写入后，消息检索走了日期索引外层循环，单条诊断查询耗时约 31 秒。调整为先通过 FTS5 取得候选，再按原有条件匹配消息。同一诊断查询约 16 毫秒，随后按修正后的发布构建重新生成并测量上表数据。

## 实现边界

- 自动时间召回处理聊天中单个明确的完整日期。日期按主机时区解释，图书馆和 API 可显式指定起止时间。
- 可选向量索引由用户按批补建。已验证兼容接口的流式分片、使用量、后台 JSON 重试，以及二维向量逆序返回时按索引映射。P1 的向量规模优化、75% 预整理与 Android 适配留待后续。
- 数据库和备份体积独立于程序包体。删除操作处理当前数据库的相关记录。已有备份、导出和服务端副本的边界见 [架构说明](docs/architecture.md)。

## 复现

解压发布包，双击 `启动.cmd` 打开本机测试页。源码目录可用 `scripts\build.ps1 -Name SugarDot-Memory-0.1.0-windows-x64-local` 构建独立的本地包。Edge 流程脚本位于 [scripts/verify-ui.cjs](scripts/verify-ui.cjs)。用新的输出目录运行容量夹具。

```powershell
.\scripts\cargo.ps1 build --offline --locked --release --target x86_64-pc-windows-msvc --example capacity
.\target\x86_64-pc-windows-msvc\release\examples\capacity.exe .\target\verification\capacity-local 1000000
```
