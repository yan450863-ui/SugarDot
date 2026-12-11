# 架构

## 模块

| 模块 | 职责 |
|---|---|
| `memory-core` | DTO、作用域契约、压缩水位、上下文预算、表层笔记版本规则、模型和分词接口 |
| `memory-storage` | 事务、SQLite 通用迁移和分区索引、版本和任务、导入导出 |
| `memory-providers` | OpenAI 兼容 SSE / JSON、Embedding、确定性模拟、外部 tokenizer |
| `memory-worker` | 冻结来源、分片、模型调用、校验、恢复和归档事务 |
| `memory-server` | 本机身份校验、HTTP 路由、SSE 聊天桥接和资源组调度 |
| `memory-web` | 静态测试页，由服务可执行文件内嵌提供 |

Core 通过 `Storage`、`ModelProvider`、`EmbeddingProvider`、`TokenCounter` 和 `Clock` 契约交互。SQLite schema、HTTP 合约和导出合约独立标记版本，当前均为 1。未来可由 Android 的 HTTP 客户端或原生适配器调用这组契约。

## 存储和归档

消息由作用域、会话、序列和轮次关联。相同作用域中的同 ID 重放按写入内容校验。生成中会定期保存草稿，取消或重启后以中断状态保留。消息、归档、索引、规则和派生记录都有来源约束。

SQLite 使用 WAL、外键和 secure-delete，临时表保留在进程内存中。FTS5 为原文、派生条目分别维护索引。中文按单字、二字和三字词元索引，作用域也是索引条件。新输出按规则版本、冻结的原文 ID 和摘要哈希隔离。归档只提交完整轮次，同一作用域同一时刻只有一个活动归档任务。分片以原文为主，重叠部分只作参考。网络调用不跨数据库事务。

来源更正或删除会移除相关归档、任务暂存、索引、向量、表层历史和召回轨迹。存有原始来源的剩余轮次可进入待归档再次整理。本机备份是数据库副本，作用域导出是独立的数据快照。旧备份、其他导出文件、文件系统残留和已发送给模型服务的数据各自管理。进程创建的备份可在停止服务后用一份新数据目录恢复，将备份复制成该目录的 `memory.sqlite3`。

## 运行依赖

采用 Rust 1.92 的 `x86_64-pc-windows-msvc` 工具链。Axum、Tokio 和 Reqwest 提供 HTTP 与异步执行，rusqlite 0.43 内置 SQLite 3.54.1。Hugging Face tokenizer 可加载本地 JSON。所有版本由 `Cargo.lock` 固定，程序运行所需资源随包提供。
