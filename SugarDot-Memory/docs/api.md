# 本机 API v1

默认主机 `127.0.0.1:8765`。浏览器访问首页取得 HttpOnly 本机会话。独立客户端启动服务时可指定 `--token-file <私有目录中的新文件>`，使用 `Authorization: Bearer ...`。写接口为 UTF-8 JSON，分页返回 `items` 和 `next_cursor`。错误包含 `code`、`message`、`retryable`、`request_id`。

| 路径 | 方法 | 入参和主要返回 |
|---|---|---|
| `/health` | GET | API 和数据库版本 |
| `/v1/stats` | GET | `scope_id,conversation_id`，返回落盘、预算和模型统计 |
| `/v1/messages` | POST | `id,scope_id,conversation_id,turn_id,role,content`。可选 `kind,state,created_at,complete_turn`。支持 `Idempotency-Key` |
| `/v1/messages` | GET | `scope_id,conversation_id,cursor,limit` |
| `/v1/messages/{id}` | GET/PATCH/DELETE | 作用域指定读取、更正和删除。更正用 `expected_revision,content,kind?` |
| `/v1/messages/{id}/revisions` | GET | 分页读取更正前版本，旧版本仅在显式读取时返回 |
| `/v1/context/build` | POST | `scope_id,conversation_id,current_input` 或 `current_message_id`，可选 `model_profile,limits`。返回消息、预算分区、召回轨迹、归档状态和 revision |
| `/v1/chat/completions` | POST | `scope_id,conversation_id,input`，可选 `incognito,include_fiction,kind`。SSE 事件 `context,delta,usage,surface,done,error`，关闭连接会停止 |
| `/v1/memory/search` | POST | `scope_id,query,filters,depth,limit`，过滤 `from,to,tag,conversation_id,include_fiction,historical` |
| `/v1/memories`、`/v1/memories/{id}` | GET、PATCH/DELETE | 独立记忆分页，修改标签、别名、来源、锁定和内容。删除模式为 `mute` 或 `forget` |
| `/v1/library/nodes/{id}` | GET | 读取一个目录节点 |
| `/v1/library/nodes/{id}/children`、`.../source` | GET | 逐级读取，根用 `root`。支持 `scope_id,cursor,limit`，来源另支持 `token_limit` |
| `/v1/library/topics`、`/v1/library/calendar` | GET | 主题和按月目录 |
| `/v1/memory/related`、`/v1/memory/timeline` | POST | `scope_id,id,limit?` 或 `scope_id,from,to,cursor?,limit?`，时间用 Unix 毫秒 |
| `/v1/memory/embeddings/index` | POST | `scope_id,limit?`，对获授权内容补建一批向量 |
| `/v1/surface` | GET/PATCH | `scope_id`，修改需 `expected_revision,reason,operations`。支持 `append,edit,delete,archive,rewrite,lock,auto_edit` |
| `/v1/surface/revisions`、`/v1/surface/rollback` | GET、POST | 版本分页或提交 `expected_revision,to_revision,reason` |
| `/v1/jobs/compact`、`/v1/jobs` | POST、GET | `scope_id,conversation_id` 触发或分页查看归档，触发返回 `job_id` |
| `/v1/jobs/{id}/retry`、`/v1/jobs/{id}/cancel` | POST | 显式重试或取消，用 `scope_id` 查询参数 |
| `/v1/export`、`/v1/import` | POST | 导出 `scope_id`，导入 `{scope_id,bundle}` 到新的作用域 |
| `/v1/settings` | GET/PATCH | 读取设置和生效规则，提交 `{settings,write_credentials?}`。密钥只写 |
| `/v1/settings/conversation` | GET/PATCH | 读取或修改 `scope_id,conversation_id,allow_background` |
| `/v1/backup` | POST | 本机数据库快照，返回备份路径 |

## PowerShell 客户端

先使用 `--token-file` 启动服务，传入已确认的私有 token 文件。

```powershell
$token = (Get-Content -LiteralPath '.\session.token' -Raw).Trim()
$headers = @{ Authorization = "Bearer $token"; 'Idempotency-Key' = 'coffee-001' }
$message = @{
    id = 'coffee-001'
    scope_id = 'example'
    conversation_id = 'chat'
    turn_id = 'coffee'
    role = 'user'
    content = '南山咖啡在杭州。'
    kind = 'explicit_memory'
    complete_turn = $true
} | ConvertTo-Json
Invoke-RestMethod -Uri 'http://127.0.0.1:8765/v1/messages' -Method Post `
    -Headers $headers -ContentType 'application/json; charset=utf-8' -Body $message
```

```powershell
curl.exe -sS 'http://127.0.0.1:8765/health'
curl.exe -sS -H "Authorization: Bearer $token" 'http://127.0.0.1:8765/v1/memories?scope_id=example'
```

Rust 示例从 `memory_core::ContextRequest`、`memory_core::Storage` 和 `build_context` 开始。HTTP 示例由 `memory-server/tests/http_flow.rs` 作为独立客户端运行。导出 DTO 为 `memory_storage::PortableExport`，含 `schema_version`、对 `contents` 的 SHA-256 和来源关系，导入时重新校验整个作用域。
