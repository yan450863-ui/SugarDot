# SugarDot 3.1.8 整合记录

本批基于 GitHub `main` 的 `70ef021b`。功能整合点是 `27d5c5d`，位于独立分支 `dot/cloud-sync`；未改 `main`，未发布 APK。

## 主机怎么整合

先在 SugarDot 主机仓库执行：

```sh
git status --short
git fetch origin
git log --oneline HEAD..origin/dot/cloud-sync
git diff --stat HEAD...origin/dot/cloud-sync
```

有本地未提交改动时，先保留并处理自己的改动，不要覆盖或重置。主机分支没有独有提交时，可先在验证分支合入：`git merge --ff-only origin/dot/cloud-sync`。如提示不能快进，说明两边分叉，不要强推或用云端整个目录覆盖主机；在验证分支审查冲突并逐项合入。旧的 `649297c` 引擎修复已包含，不需要重复挑选。

## 改动清单

| 模块 | 行为变化与入口 | 关键代码 |
| --- | --- | --- |
| 引擎启动和后台画面 | 启动失败及时退出并清理；画面按需建屏，在本地对话结束、失败或取消后释放。无后台屏时不改为操作主屏；手动主屏需显式 `screen: "main"`，无人值守规则不能使用主屏。 | `core/engine/{EngineManager,EngineLaunch,LinuxEngineLauncher}.kt`、`core/capability/{AgentScreen,CapabilityHub}.kt`、`core/session/SessionStore.kt` |
| 任务和定时规则 | `/plan 任务` 只读调查并输出计划；`/goal 任务` 复用已有阶段待办，受现有权限、预算和停止条件限制。定时任务沿用安卓规则，增加持久化防重复、过期触发校验和一次性任务重排校验。 | `js/packages/plugin-guard/{task-mode,continuation}.js`、`core/trigger/TriggerHub.kt`、`core/data/Database.kt`；详见 [任务模式](TASK-MODES.md) |
| 首次安装 Linux 依赖 | 保留本地 ZIP 导入；识别到匹配的 ARM64 官方包才显示自动下载。支持取消和续传，校验下载哈希后交给原签名安装器。 | `feature/runtime/LinuxSetup.kt`、`core/engine/LinuxDependencyDownload.kt`、`core/update/UpdateFetch.kt` |
| GitHub 优化建议 | 保留浏览器提交；可验证 Issue 编号及开关状态。应用内登录/提交需为本仓库配置 GitHub App，授权过期后重登；提交结果不明不会自动重发。 | `core/feedback/GitHubFeedback*.kt`、`feature/settings/OptimizationFeedbackScreen.kt`；详见 [配置步骤](github-feedback.md) |
| 浏览器和隐私 | 本机书签可保存、打开、删除；按浏览器配置隔离清理指定站点数据。不读取 Cookie 内容，不把已知站点等同于已登录站点。 | `core/browser/{BrowserController,BrowserSavedPages}.kt`、`feature/browser/BrowserSiteDataDialog.kt` |

此前已在 `main` 的两条记忆端点配置缓存提交 `43bc4367`、`a8585b44` 不是本批新增。

## 验收

- 云端 119 项定向 JavaScript 测试通过、1 项跳过；27 项独立 JVM 测试通过。另验证了 SQLite 触发去重及真实官方 Linux ZIP 的哈希、签名，与 3.1.8 原版 APK 内置清单匹配。
- 全量 Android 测试已尝试，停在 SDK 平台/Build-Tools 安装及许可阶段；未验证 APK、真机 WebView、真实 OAuth 或内置引擎长任务。
- 主机优先验收：有/无 Shizuku 时的前后台控制、正常结束/取消/失败后预览是否释放；测试同一条定时规则不重复触发；首次安装切换本地导入与自动下载；清理指定站点不影响其他配置；配置 GitHub App 后再测试登录及真实回执。

## 提示词核对补丁

- `phone.js`：只推荐当前实际存在的启动、接管工具；已有简浏览器标签的 `selectExistingTab` 只能传给 `jian_browser_snapshot`。无人值守提示明确禁止操作主屏，并要求把触发内容当作数据。
- `tasks.js`、`data/recovery.json`：区分回执已完成、后台任务已受理、写入结果未知。继续任务先查原回执，避免重复下载、发送或提交。
- `behavior.js`：用户要求只看最终结果时，不发开场和阶段进度。不改人物设定、权限或界面。
- 提示词回归：定向 145 项通过，1 项跳过。未用真机或真实上游模型做提示词行为验收。

## 引擎复核补丁

- 移除启动超时辅助函数中不兼容的 `onAwait` 导入；它是 `Deferred` 的成员。用项目版本 Kotlin 复现旧代码编译错误，修复后单独编译通过，启动成功、服务断连后清理迟到回执、启动超时三项 JVM 测试均通过。
- 以上验证的是启动链路。App 退到后台、未开启引擎常驻且没有活动任务时，约 5 分钟的正常空闲回收保留。执行中意外停止的具体原因需要 Android 退出记录；尚未做整包或真机验收。

## 模型选择面板补丁

- 恢复「思考强度」滑块在模型列表下方的固定底部区域；拖动时的档位标签在该区域内显示，不再越过面板边缘。「管理」和确认按钮仍在顶部，模型档位及保存逻辑不变。

## 撤除旧内测

- 删除旧内测供应商、提示、构建参数、引擎请求通道和专用工具分支。既有聊天记录不改；原来选中已下线模型的会话需先手动换模型，不会静默转发到付费线路。

## GitHub 登录入口调整

- 设置首页「模型服务」正下方新增「GitHub 登录」。优化建议页保留草稿确认、公开提交与 Issue 回执；未配置 GitHub App 时继续走浏览器提交流程。

## 对话提交 GitHub 建议

- 已连接 GitHub 时，可明确要求在当前对话提交一个公开 SugarDot Issue。「全部权限」直接提交，「操作需确认」使用原有对话确认卡，「仅查看」及无人值守不提交。普通讨论仍只存草稿。
- GitHub 授权页优先用系统浏览器的应用内标签，不与模型控制的浏览器共享登录。发送结果以实际 Issue 编号和链接为准。

## 真机反馈：浏览器、后台预览和权限

- 简浏览器快照暂时失败时保留原标签授权，但清空过期元素编号；重复读取同一地址不替换有效任务标签。空元素返回受限状态及下一步，不生成虚假 ID。「未启动」指向「多应用联通 → 打开简浏览器」。
- 简浏览器 2.23 还需配套补丁（独立提交，不随 SugarDot APK 生效）：用户选中当前普通标签后再交给后台，增加安全可见元素识别和零视口诊断。首次选择、同源边界、点击前的快照及可见性校验仍保留。
- 后台预览按当前会话和显示屏取帧，过期或黑帧回到占位提示；后台帧不可用时不盲操作、不绕过系统保护。运行文案和悬浮状态使用实际屏幕目标，不再用是否存在虚拟屏推断。
- 全部权限：明确指定 SugarDot GitHub 仓库时直接提交，不重复弹卡；操作需确认只批准本次公开 Issue，拒绝后同轮不重问。短信和通知回复只使用一次操作确认卡，禁止无人值守发送；用户明确勾选的插件逐次询问继续生效。并发工具共享同一项未完成的 Android 权限申请，不缓存授权。
- 简应用下载能力未授权时，全部权限不先弹 SugarDot 的单文件确认。保留首次独立授权与用户明确开启的逐文件确认。
- 画布不重写已有三类布局告警。打包核对 APK 实际嵌入引擎并记录摘要；搜索空结果区分「无候选」和「候选全被过滤」，不自动追加付费调用。
- 以上为源码和定向回归验证。Android 整包、实际设备上的 Gecko 后台视口、真实账户登录及公开提交仍需验收。
