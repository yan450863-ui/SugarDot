# Magpie 借鉴与上游跟进

当前基线为官方 **v0.1.5168**，源码提交 **6479b22951e2e84e742492c3f7bc96c0e646ab39**，MIT。SugarDot维护分支为 tangdian/linux-arm64。固定源码、原版验签记录和本轮开发位于 [Magpie 官方集成目录](../../构建资料/Magpie官方集成/原版基线.md)。[官方发布页](https://github.com/yetone/magpie/releases/tag/v0.1.5168) · [固定源码](https://github.com/yetone/magpie/tree/6479b22951e2e84e742492c3f7bc96c0e646ab39)

| SugarDot功能 | 借鉴或复用的 Magpie 实现 | SugarDot适配与上游升级时要核对的行为 |
|---|---|---|
| 旧版供应商设置 | 参考官方提交 7b6a571a36bc9be3ba342bae19d93afa81d38911 的供应商预设和模型目录组织 | SugarDot旧版仍保存自己的供应商 ID、手选密钥与验证状态。旧配置继续可用。 |
| 旧版隐私保护 | 参考上述提交的 internal/redact 和 internal/gateway/redact.go | 旧独立出口的 JS 脱敏继续遵守SugarDot设置。涉及新旧规则迁移时比较工具参数、SSE、签名思考及失效时是否阻止发送。见 [SugarDot旧版脱敏](PRIVACY.md)。 |
| 自定义供应商、多个 Key、模型目录 | internal/provider/provider.go 的 Save 和 All，keys.go 的 AddKey，models.go 的 ListAll 和 Catalog，internal/routes 的路由策略 | 原生表单通过私有管理接口读写。聊天和标题选择实时读取 Magpie 的供应商和模型目录，提供给SugarDot选择器的是内存记录。上游 Key 留在 Magpie。升级复验多 Key、供应商启停、带斜线的模型 ID、重启和旧数据回滚。 |
| 自动检测和接口选择 | internal/provider/detect.go 的 Detect、DetectModels、DetectDecide 和 DetectBase | 常用设置显示地址、密钥、检测结果和模型列表。折叠区设置各协议独立地址、按模型检测、自定义模型列表地址、媒体协议和余额。升级复验 Chat Completions、Responses、Anthropic Messages、Gemini 和 System One 的探测及地址归一化。 |
| 聊天协议、流式和工具调用 | internal/gateway/gateway.go 的模型端点和 IR，internal/gateway/fallback.go 的故障转移 | Kotlin 和 Node 通过 Android 私有 Unix 套接字使用模型服务。SugarDot保留会话和工具执行。升级复验并行工具 ID、用量字段、取消和流式开始后的故障行为。 |
| 联网搜索 | internal/gateway/search.go 的 webSearch、search_api.go 的搜索上游 | Android 在同一个私有套接字上提供 `/android/search`，只允许受鉴权的就绪检查和搜索调用。引擎用就绪结果确定工具是否可用，搜索词先经过SugarDot脱敏。该接口复用 Magpie 已配置的来源，外部 Magpie 继续使用原来的 MCP 协议。 |
| 生图 | internal/gateway/draw.go 的 Drawer、Drawers、images，internal/provider/modelkind.go 的模型类型，image_fetch_guard.go 的图片下载防护 | 模型出现在原生设置的自动、指定和关闭选项中。支持登记未出现在聊天目录中的图片模型。原生预览解码输出并渲染。SugarDot保留聊天工具和落盘。升级复验自动选模、异步上游、模型停用、响应格式和失败反馈。图片编辑仍缺少移动端入口。 |
| 脱敏 | internal/redact、internal/masking、internal/gwmw，以及 draw.go 的提示词处理 | 内置模型请求由 Magpie 处理规则、个人信息和自定义词。Android 的直接旧供应商继续使用自己的既有保护。升级检查开关默认值、占位符、工具参数还原和脱敏统计。 |
| 标题模型 | 复用统一模型列表与聊天端点。internal/gateway/codex_titles.go 是用于对照的 Codex 客户端实现 | SugarDot控制首轮完成后的调用和标题写回，固定或跟随模型。标题可选择 Magpie 目录中的具体模型。升级验证自动标题、重命名取消和固定主对话。Codex 专用 HTTP 路由保留在上游，不作为SugarDot会话入口。 |
| 鉴权、密钥和生命周期 | 复用 gateway.Server.Handler 与 provider 原有原子文件写入 | cmd/tangdian-magpie 通过随机名称的抽象 Unix 套接字提供受限接口，分离管理和模型令牌。供应商配置用 Android Keystore 起源的密钥加密。SugarDot launcher 在 PRoot 内启动服务和检查进程。升级复验资产摘要、后台外联、进程退出与异常恢复。 |

## 手机使用整合搜索

- 「联网搜索 → 走网关 → Magpie 整合搜索」直接调用内置 Magpie。复用「模型服务」里的内置供应商和凭据，不另填地址或 Key。没有合格来源时明确提示，不静默换成公网搜索。
- 「联网搜索 → 自动」也可以把 Magpie 整合搜索设为自选来源并调整优先级。Magpie 内部按上游能力和已有配置选用或回退，不保证每次并行查询所有供应商。桌面服务器上已有专门的搜索 API 和排序，可继续在服务器配置，再通过外部 Magpie 网关使用；手机没有复制该控制面板。

## 插件和新增搜索来源的边界

- 桌面 Magpie 入口加载上游完整插件注册表；SugarDot 打包受限的 tangdian-magpie 入口，不启动桌面完整插件生态。手机已单独支持本地请求插件（`magpie.hooks` Bun 异步钩子、`magpie.middleware` / `magpie.gateway` 同步 JS 中间件），规则、包限制与对话工具见 [Magpie 手机请求插件](MAGPIE-PLUGINS-MOBILE.md)。
- 本地请求插件不等于桌面供应商插件：含 `main`/`exports`/`provider`/`pi` 等字段的包、原生模块依赖和桌面配置页不支持。升级 Magpie 时复验 ZIP 静态检查、Bun 钩子宿主、中间件链和 `plugins.json` 启停重载。
- DeepSeek 官方 Search API 是 SugarDot 现有统一联网搜索插件新增的独立来源，用单独密钥和固定官方地址，不改 Magpie 插件 API、二进制或配置格式。自动模式可调原生和自选来源的先后；配置为 DeepSeek 时，如果前面的来源没结果，可继续用已就绪的内置 Magpie。鉴权、余额等错误直接提示，不悄悄改用其他服务。
- SugarDot「扩展」同时管理 DSH 插件、技能和 Magpie 请求插件，三者的清单格式、运行时和工具参数不同，接入时按 `package.json` 区分。

## 后续升级

2026-12-06 的 ChatGPT 试接入通过原生账号卡开放内置 ChatGPT 与 Codex 登录，沿用 Magpie 的授权、刷新、模型与生图代码。移动端账号与活动 Codex 凭据接入现有加密密钥。升级时核对账号发现、加密读写、取消、切换、移除与原生模型目录的联动。[账号接入](CHATGPT-ACCOUNTS.md)

1. 从官方发布页记录候选标签、完整提交、许可证与 CLI 验签结果。保留已经验证的基线，再从官方提交创建候选维护分支。
2. 按表核对上游函数及测试，优先将上游修复合入原模块。Android 保留原生交互、密钥保护、进程管理与数据兼容的最小接缝。若上游提供等价接口，移除已可复用的适配。
3. 跑定向用例和合成供应商合同。确认来源、模型 ID、加密文件向前和回滚、网关权限、流式还原、默认生图、标题与旧会话。再产出独立 ARM64 候选包验收，更新本页基线和验收记录。
4. 发版时随包保留 MIT 和第三方声明。升级由SugarDot发版流程纳入，运行中的侧车交由SugarDot管理。

