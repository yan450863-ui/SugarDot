# 本地文本、图片与屏幕视觉脱敏

**图片脱敏默认关闭。** 在「设置 → 隐私保护」同时开启「发送前脱敏」和「图片脱敏」后，聊天图片、内置浏览器截图询问和已接入的屏幕工具使用本机 OCR 读取文字，结合本机识别模型及规则遮盖检测到的敏感文字区域。远程模型仍会收到处理后的画面。没有识别到文字时，画面可能原样发出。请先核对图片，人脸、二维码及背景细节需自行检查或裁剪。

[图片处理代码](../app/src/main/java/io/github/jackwener/dsh/core/privacy/PrivacyRepository.kt) · [屏幕工具](../app/src/main/java/io/github/jackwener/dsh/core/capability/tools/ScreenTools.kt)

## 文本脱敏

在「设置 → 隐私保护」中，新安装默认开启「发送前脱敏」，默认关闭「个人信息」。已有配置会保留用户的选择。保存成功后从下一次请求生效。已开始的请求继续使用发送时的处理状态。

[Android 配置读取逻辑](../app/src/main/java/io/github/jackwener/dsh/core/privacy/PrivacyRepository.kt) · [默认值与已有配置测试](../app/src/test/java/io/github/jackwener/dsh/core/privacy/PrivacyConfigTest.kt)

## 处理范围

已接入的模型适配器在发送 JSON 请求前调用同一个本地处理函数，覆盖 llm-service-lite 的 Chat Completions、Responses、Anthropic Messages，以及 DeepSeek 官方密钥与账号共用的 Messages 适配器。DeepSeek 默认搜索和新搜索插件通过同一出口处理关键词。

发送前识别常见 API Key、Bearer 令牌、私钥、密码字段和连接串中的密码。打开个人信息后，加入邮箱、中国手机号、带校验的身份证号与银行卡号规则。规则可能遗漏或误判。

处理文本来自用户消息、模型可见的文件内容和工具结果。协议中的模型标识、工具名称、调用 ID、Schema 结构、认证信息与编码媒体按其用途保留。工具参数里的业务字段单独处理。

HTTP 认证头及服务需要的正文认证凭据仍用于连接对应服务。未接入图片脱敏的画面、音频、网页 GET 地址、Shell 自行发出的网络请求、第三方插件自行联网以及原有翻译外联均未被此模块统一接管。本模块不提供进程网络隔离，也不保护本地会话日志免于其他同权限代码读取。

## 本地数据与还原

同一原值在同一安装内产生稳定的占位文本，减少历史变化。随机种子由 Android Keystore 加密保存，原值与占位文本的对应表只在引擎内存中保存。界面仅保存配置，不写入匹配到的原文。

普通回复和工具参数在本机还原。流式响应按选择项、内容块与工具调用分别缓冲短占位尾部，处理跨网络分片及 JSON 转义。思考内容保留占位文本以兼容后续签名。旧会话中的签名内容若含必须替换的敏感原文，会阻止发送并提示新建会话。

引擎重启后，对应表由后续完整请求中的本地原文重建。仅存在于上游加密状态或已压缩掉的历史中的占位文本，可能无法还原，模块不会推测原值。关闭开关后的当前进程仍可还原先前已建立的对应关系。

配置、种子、受保护 JSON 或响应处理失败时，请求停止并返回通用错误，错误文本不包含被处理的原文。内存表、文本长度、JSON 深度和流事件大小均有上限。检测并非完备的敏感信息识别。

## 供应商统计

「设置 → 隐私保护」显示本机引擎从本版本开始累计的模型和搜索请求。内置 DeepSeek 的账户和官方密钥共用一个模型供应商条目。Magpie、Tavily 和 DeepSeek 搜索单独显示。若模型通过网关转发，按手机配置的网关供应商统计。

收到 HTTP 2xx 后，开启脱敏的请求计为一次检查，按是否替换分为已脱敏和未命中。一个值在多个位置被实际替换时，按位置累计。关闭脱敏的请求收到 HTTP 2xx 后计入原样发送。HTTP 错误、连接异常及本地阻止单独计数。成功计数反映 HTTP 状态，后续流式中断或服务正文报错不改变已记录的状态。Magpie 搜索仅统计实际工具调用。

统计文件只保存供应商标识、类型和计数。统计跨重启保留，可手动刷新或清零。清零前已经开始的请求不会补入新一轮计数。已有供应商保留原标识，新建供应商使用不重复的标识，避免继承已删除供应商的数据。

## 接入与验证

实现位于 `js/packages/bundle-android/privacy-core.mjs` 和 `privacy-fetch.mjs`。补丁 `js/patches/25-local-privacy-fetch.patch` 接入模型及默认搜索发送边界。新搜索插件通过引擎注册的共享函数接入，使用独立的搜索实现负责实际服务请求。搜索关键词先作为 JSON 经过本机脱敏，再由严格的 HTTPS 白名单转成 GET 地址。直接搜索引擎不接收 Magpie 或其他供应商凭据，也禁止跟随重定向。免密钥联网搜索可能会把脱敏后的关键词发送给对应网站。

Android 存储实现为 `core/privacy/PrivacyRepository.kt`，界面为 `feature/settings/PrivacySettings.kt`。配置通过原子文件替换保存，种子创建使用跨进程文件锁。配置损坏或既有种子不可读时拒绝静默创建关闭配置。

运行 `node --test js/test/privacy-core.test.mjs js/test/privacy-fetch.test.mjs js/test/privacy-search.test.mjs js/test/privacy-stats.test.mjs` 检查脱敏、还原、异常处理和统计。测试只使用合成数据与本地模拟服务。

## 参考来源

设计和规则参考 `yetone/magpie` 提交 `7b6a571a36bc9be3ba342bae19d93afa81d38911` 的 `internal/redact` 与 `internal/gateway/redact.go`。本地 JavaScript 实现适配当前 Android/Node 架构，未加入 Magpie 的本地识别模型下载。Magpie 的 MIT 许可如下。

MIT License

Copyright (c) 2026 yetone

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
