package io.github.jackwener.dsh.feature.runtime

internal fun setupFailure(detail: String, cached: Boolean): String {
    val reason = when {
        Regex("signal\\s+11\\b|SIGSEGV", RegexOption.IGNORE_CASE).containsMatchIn(detail) ->
            "安装进程意外退出，可能与系统兼容性有关。若在鸿蒙的安卓兼容环境中运行，糖点的 Linux 环境可能无法启动。若重试仍失败，请反馈机型、系统版本和错误详情。"
        "空间不足" in detail || "ENOSPC" in detail || "No space left" in detail ->
            "存储空间不足。请清理手机存储，预留至少 1.5 GB 后重试。"
        "校验" in detail || "不匹配" in detail || "损坏" in detail || "缺少必要文件" in detail || "完整性" in detail ->
            return "依赖包未通过校验。请重新获取与当前版本和设备匹配的官方 ZIP，选择「本地导入」。"
        "Python" in detail -> "安装 Python 时遇到问题。请重试，若仍失败，请反馈机型、系统版本和错误详情。"
        "GitHub" in detail -> "无法从 GitHub 下载依赖包。请检查网络，或在其他设备下载配套 ZIP 后选择「本地导入」。"
        "ABI" in detail -> "当前设备架构可能不受支持，请核对安装包和手机型号。"
        else -> "未能完成安装。请检查所选的 ZIP 文件和可用空间，重试后仍失败可查看错误详情。"
    }
    return if (cached) "$reason\n\n已保留依赖包，点「继续安装」即可重试。" else reason
}
