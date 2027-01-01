package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.provider.NetDiagnose
import io.github.jackwener.dsh.core.provider.NetCause
import io.github.jackwener.dsh.core.session.*
import io.github.jackwener.dsh.core.remote.RemoteErrors
import java.time.Instant

internal data class TurnDiagnostic(val source: String, val code: String, val title: String, val cause: String,
    val advice: String, val route: String? = null, val retry: Boolean = false, val suspect: Boolean = false) {
    val label get() = if (suspect) "疑似 · $source" else source
}
private val statusPattern = Regex("""(?i)(?:^\s*|\bHTTP(?:/[0-9.]+)?[ _:-]+|\bstatus(?:code)?[ :=]+|["']status["']\s*:\s*)([45]\d\d)\b""")
internal fun TurnError.modelHttpStatus(): Int? = if (kind != "llm") null else httpStatus?.takeIf { it in 400..599 }
    ?: statusPattern.find(code.orEmpty().take(96))?.groupValues?.get(1)?.toIntOrNull()
    ?: statusPattern.find(message.take(2048))?.groupValues?.get(1)?.toIntOrNull()

internal fun diagnoseTurn(e: TurnError): TurnDiagnostic {
    val message = e.message.take(2048)
    val key = e.code.orEmpty().take(96).uppercase()
    val status = e.modelHttpStatus()
    val code = status?.let { "HTTP $it" }
    fun issue(source: String, id: String, title: String, why: String, hint: String, route: String? = null,
              retry: Boolean = false, suspect: Boolean = false) = TurnDiagnostic(source, code ?: id, title, why, hint, route, retry, suspect)
    fun config(title: String, why: String, hint: String) = issue("账户与配置", "SD-C01", title, why, hint, "Model")
    fun unknown(title: String, why: String, hint: String) = issue("原因待确认", "SD-U01", title, why, hint)
    fun matches(vararg hints: String) = hints.any { key.equals(it, true) || (e.kind == "llm" && message.contains(it, true)) }
    if (e.kind == RemoteErrors.KIND) return issue("远程连接", "SD-R01", "远程主机请求失败", "未能完成远程会话。", "检查主机状态和连接设置。", "Remote", true, true)
    if (e.kind in setOf(MODEL_ROUTE_ERROR, MODEL_SETTINGS_PENDING)) return config("模型配置尚不可用", "当前模型线路未就绪。", "请检查所选模型和供应商，再重新发起请求。")
    if (e.kind in setOf("no_credentials", "no_key")) return config("缺少访问凭据", "当前模型没有可用的登录信息或密钥。", "在模型设置中完成登录或填写密钥。")
    if (e.kind == "engine_lost") return when (key) {
        "PACKAGE_UPDATED" -> issue("Android", "PACKAGE_UPDATED", "应用更新中断了本轮任务", "安装新版本时，Android 结束了旧版 SugarDot 进程。", "请先核对已完成的操作，再点“重试”继续任务。")
        "PERMISSION_CHANGE" -> issue("Android", "PERMISSION_CHANGE", "权限变更中断了本轮任务", "Android 因权限变更结束了应用进程。", "请先核对已完成的操作，再点“重试”继续任务。")
        else -> issue("SugarDot", "SD-E102", "引擎连接中断", "应用与运行引擎的连接已断开，退出原因尚未确认。", "请先核对执行记录。若问题反复出现，可导出诊断报告。")
    }
    if (e.kind == "engine" && status == null) return issue("SugarDot", "SD-E101", "引擎请求未完成", "本地调用未成功，尚不能确定是否为程序故障。", "请检查引擎状态与自检结果。", "About", suspect = true)
    val network = NetDiagnose.ofEngineError(e.code, message)?.cause ?: NetDiagnose.causeOf(key)
    if (network != NetCause.Other || key == "TRANSPORT") {
        val (why, hint) = when (network) {
            NetCause.Dns -> "域名解析失败。" to "检查接口地址、网络和 DNS。"
            NetCause.Tls -> "无法建立可信的加密连接。" to "核对设备时间及服务证书，不要关闭证书校验。"
            NetCause.Refused -> "目标地址拒绝了连接。" to "检查接口地址、端口与服务状态。"
            else -> "请求未能正常到达服务或连接中断。" to "检查网络、代理和服务地址。"
        }
        return issue("网络与设备", "SD-N01", "连接模型服务失败", why, hint, retry = network != NetCause.Tls, suspect = true)
    }
    return when {
        matches("invalid_api_key", "invalid api key", "ACCOUNT_TOKEN_INVALID", "ACCOUNT_SIGN_IN_REQUIRED") -> config("身份验证未通过", "服务返回凭据无效或需要登录。", "重新登录或检查密钥所属的供应商。")
        matches("ACCOUNT_QUOTA", "insufficient_quota", "insufficient balance", "quota exhausted", "余额不足") -> config("可用额度不足", "服务报告额度或余额不足。", "检查额度、账单和套餐，不要连续重试。")
        matches("MODEL_NOT_AVAILABLE", "model access denied", "insufficient_permissions") -> config("当前账户无访问权限", "服务未允许本次模型访问。", "确认模型已开通，或改用已授权模型。")
        matches("context_length_exceeded", "maximum context length", "context window exceeded") -> config("上下文超过模型限制", "消息和历史内容超出了可用容量。", "精简附件、压缩上下文或选择更大窗口的模型。")
        matches("unsupported_tools", "does not support tools", "does not support images") -> config("模型不支持本次输入", "模型不支持所请求的工具或图片能力。", "移除不支持的内容，或选择兼容模型。")
        key == "MALFORMED_RESPONSE" || message.trimStart().startsWith("<html", true) -> unknown("响应格式不兼容", "返回内容不是预期的模型响应。", "核对接口协议与地址，必要时联系供应商。")
        matches("empty_response", "empty response", "stream interrupted", "stream ended unexpectedly") -> unknown("回复为空或中断", "没有收到完整的模型输出。", "先检查已执行的步骤，再决定是否继续。")
        status == 401 -> config("身份验证失败", "服务未接受本次身份验证。", "检查登录状态、密钥和接口地址。")
        status == 402 -> config("服务要求付费", "请求被服务的付费条件阻止。", "核对账户套餐与计费状态。")
        status == 403 && matches("ip blocked", "country not supported", "unsupported_country", "region not supported") -> issue("上游服务", "SD-L02", "服务访问范围受限", "服务返回地区或网络访问限制。", "核对服务可用范围，或联系供应商。")
        status == 403 -> unknown("服务拒绝访问", "服务未说明是账户权限还是访问策略限制。", "先核对访问资格；无需仅凭 403 更换密钥。")
        status == 409 -> unknown("请求状态冲突", "服务报告本次请求与当前状态冲突。", "先确认上一次请求是否完成，避免重复提交。")
        status == 429 && matches("concurrent", "并发") -> issue("上游服务", "SD-L03", "同时发起的请求过多", "服务提示达到并发限制。", "等待现有请求结束后再试。")
        status == 429 || key == "RATE_LIMIT_EXCEEDED" -> issue("上游服务", "SD-L01", "请求受到限制", "可能达到频率、并发或配额限制。", "等待限制解除；持续出现时核对额度与并发。", suspect = true)
        status == 404 -> config("接口或模型未找到", "服务未找到所请求的资源。", "核对接口路径和模型名称。")
        status == 413 -> unknown("请求内容过大", "请求超过服务允许的大小。", "减少附件或缩短输入。")
        status in setOf(400, 422) -> unknown("请求未被接受", "参数或内容可能不符合接口要求。", "检查协议、模型能力和输入格式。")
        status in setOf(500, 502, 503, 504) -> issue("上游服务", "SD-S01", "暂时收不到模型回复", when (status) {
            502 -> "网关未获得有效的上游响应。"
            503 -> "服务暂时不可用。"
            504 -> "网关等待上游响应超时。"
            else -> "服务端处理请求时发生错误。"
        }, "先不用改密钥。稍后重试，或检查供应商状态。", "Model", true, true)
        status == 408 -> unknown("请求超时", "服务等待请求超时。", "检查连接并核实请求状态。")
        else -> unknown("本次请求未完成", "现有信息不足以定位故障来源。", "核对执行记录；如反复出现，可分享脱敏报告。")
    }
}

internal fun operationStatus(states: List<ToolState>): String {
    val done = states.count { it == ToolState.Done }
    return when {
        states.isEmpty() -> "本段未记录工具调用"
        states.all { it == ToolState.Rejected } -> "工具请求均已拒绝"
        done == states.size -> "工具返回成功 $done 项 · 请核对实际结果，勿重复操作"
        else -> "工具成功 $done/${states.size} · 其他结果待核实，勿重复操作"
    }
}

// Export only our own descriptions and typed fields; never the model body, request, headers or stack.
internal fun diagnosticReport(issue: TurnDiagnostic, status: String, turn: Turn) = buildString {
    appendLine("SugarDot ${io.github.jackwener.dsh.BuildConfig.VERSION_NAME} · Android ${android.os.Build.VERSION.SDK_INT}")
    appendLine("${issue.label} · ${issue.code} · ${issue.title}")
    appendLine(issue.cause); appendLine(issue.advice); appendLine(status)
    turn.endTime?.takeIf { it > 0 }?.let { end ->
        appendLine("结束 UTC：${Instant.ofEpochMilli(end)}")
        if (turn.startTime in 1L..end) appendLine("本段耗时：${end - turn.startTime} ms")
    }
    turn.firstTokenLatencyMs?.let { appendLine("首次响应（含思考和工具）：$it ms") }
    turn.firstTextLatencyMs?.let { appendLine("首段正文：$it ms") }
    append("未包含对话、原始错误、地址或密钥。")
}
