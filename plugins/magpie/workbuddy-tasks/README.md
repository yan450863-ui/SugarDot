# WorkBuddy 云端任务 · Magpie 插件

这是 Magpie 工具插件，不模拟登录，不使用桌面登录文件，不是聊天模型供应商。基于 [WorkBuddy 官方 Open API](https://open.workbuddy.cn/docs/openapi) 的云端任务创建、按 ID 查询。首版不读取历史、不跟随 ACP 链接，也不把任务鉴权票据返回给 Agent。

## 使用

1. 在 WorkBuddy 开放平台登记第三方应用并完成用户授权。将该应用取得的个人授权 access token 注入 **独立、单用户**的 Magpie 宿主的 SUGARDOT_WORKBUDDY_ACCESS_TOKEN 环境变量。查询使用 user.task.readable；创建另需 user.task.invokable。不要把 token 写进插件、插件安装命令、对话或日志。令牌刷新由取得授权的应用负责，本包不处理 OAuth 回调。
2. 在支持工具插件的完整 Magpie 中，从目录安装本文件夹（例如 magpie plugin add ./plugins/magpie/workbuddy-tasks）；启用 Magpie 的「Plugin tools」。手机的内置精简 Magpie 不会直接加载本包。SugarDot 可通过现有的 MCP 配置连接这台完整 Magpie，优先给单一插件的地址（以 Magpie 复制出来的地址为准），跨设备用加密连接与专用访问密钥。
3. 默认只暴露 task_status。仅在单用户宿主、并给客户端设置了「每次调用 create_task 都询问」后，才在宿主设置 SUGARDOT_WORKBUDDY_ENABLE_CREATE=1 并重启插件宿主。禁止在共享工具服务上用一个人的 token 给多个用户；没有逐次确认的客户端保持默认只读。
4. 创建不自动重试，不在未知结果后另发一个任务。遇到提交结果未确认，先到 WorkBuddy 检查，避免重复执行。

## 更新

固定包版本，先在单独配置里通过加载与状态测试，再替换现用版本。现用版本留一份便于回滚；插件目录、宿主的凭据及 Android APK 版本相互独立。新版改变授权范围时需要重新确认。离线测试使用本地模拟请求，不连接 WorkBuddy。
