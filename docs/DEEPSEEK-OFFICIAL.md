# SugarDot：DeepSeek 官方接入

## 用法

1. 设置首页打开首张「DeepSeek 官方」账号卡。账号状态和余额在页面上方，登录通过系统浏览器授权。模型可选择账号或 API Key，账号余额支持刷新、充值和查看用量。
2. 回到当前对话，在原模型菜单里选择「DeepSeek 官方」下的模型。这不会修改设置里的固定默认模型。沿用应用现有的“新对话沿用最近选择”规则。
3. 在「DeepSeek 官方」里保存独立搜索 Key，只保存凭据，不启用或切换联网搜索。随后在「联网搜索 → 独立搜索 → DeepSeek 独立搜索」手动选择并保存。自动和自动备用均不会调用 DeepSeek 官方搜索；旧的 DeepSeek 自动备用设置视为无备用，原 Key 保留。手动选择可供任何模型使用，按成功请求数扣平台余额。
4. 官方页的「设为官方搜索」是手动选择的快捷入口：保存搜索 Key 后，点击即切到独立搜索；不会立即发出搜索请求，也不会打开已关闭的联网搜索总开关。已选中时显示当前状态。
5. 账号登录区显示账号余额。使用模型 Key 或独立搜索 Key 时，相应区域可读取并刷新该 Key 所属账户的总余额、充值和赠送余额。余额查询使用 [DeepSeek 官方接口](https://api-docs.deepseek.com/zh-cn/api/get-user-balance/)，不发出搜索请求；读取失败不显示为零。

## 实现与边界

- 复用 APK 原有 AccountRepository、浏览器回调、DSH 引擎凭据与账号组件。官方模型恢复两条一方 Messages 路由，绑定 api.deepseek.com 的官方地址；手动选择账号或 Key 时不借用另一种凭据。不读取其他客户端账号或 Cookie，不经 Magpie 转交官方凭据。
- 原生官服消息经过现有隐私脱敏层；只放行官方 Messages 地址，拒绝跳转。图片等二进制不应被描述为已脱敏。不更改现有 Magpie 配置和固定模型设置；已有手动 DeepSeek 独立搜索继续保留。
- API Key 属于开放平台计费，不是把聊天 App 的免费额度或订阅挪给 SugarDot。端侧没有引入新的第三方 SDK。

## 设计和接口依据

- 官方登录入口使用 [DeepSeek 官方鲸鱼图标](https://github.com/deepseek-ai/awesome-deepseek-integration/blob/main/docs/_logo%20svg/ICON.svg)，保留原路径、比例与颜色，离线随包。仅标识所接入的服务，遵循 [品牌素材使用规范](https://github.com/deepseek-ai/awesome-deepseek-integration/blob/main/docs/_logo%20svg/guidelines.md)，不表示与 DeepSeek 有合作或背书。

- [官方 API 入门](https://api-docs.deepseek.com/zh-cn/) 与 [Harness 官方账号服务](https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/subsystems/account.zh.md)
- [DSH Go 的账号／供应商设计](https://github.com/ccch1mneyyy/dsh-Go/blob/main/docs/guide/en/02-models.md)；保留本地 DSH-Android 浏览器授权实现，不复制其他客户端的登录凭据。
- [DeepSeek 搜索计费](https://api-docs.deepseek.com/zh-cn/guides/search/#计费)：模型服务端搜和读不另计工具费，结果算模型输入 Token；独立 Search 或 Fetch 为 ¥5／1,000 次有结果的成功请求。

Android Debug 已编译；浏览器回调、账号／Key 路由隔离、对话模型切换、搜索配置共 30 项 JVM 定向测试通过，Node 联网和脱敏定向 35 项通过。锁定版本中的两个官方模型适配器均接受指定官方地址；未使用真实账号跑这组测试。

追加独立搜索入口后，Android 21 项与 Node 23 项定向回归通过，覆盖旧自动备用失效、自动不调用官服、手动选择有效。

追加官方搜索快捷选择与余额后，Android 25 项（含余额解析、授权和搜索选择）与 Node 23 项回归通过。

本次未打包、未发布。下个候选构建时必须重建引擎，不能使用旧的禁用官方路由的引擎缓存。在手机上分别验官方浏览器登录回跳、充值/赠送余额、用量页、Key 模式、发送一条文本、官方页快捷切换（不改变总开关）、按 Key 查余额、显式独立搜索以及切回自动时跳过 DeepSeek、切回 Magpie 及退出后官服会话提示。真实授权和计费未验；不要通过聊天转交用户的密码或 Key。
