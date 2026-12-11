package io.github.jackwener.dsh.localmodel

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

object ModelSpec {
    const val FILE = "Qwen3.5-4B-UD-Q4_K_XL.gguf"
    const val BYTES = 2_912_109_728L
    const val SHA256 = "b252c5610a42ca82d20fe2a12813e9d069eed89292907e26c783eeb0bc961bc7"
    const val URL = "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/" +
        "e87f176479d0855a907a41277aca2f8ee7a09523/$FILE"
    const val CONTEXT = 262_144
    const val OUTPUT = 4_096
    const val MAX_TEXT_BYTES = 8 * 1024 * 1024
    const val LOAD_TIMEOUT_MILLIS = 10 * 60 * 1000L

    fun outputBudget(promptTokens: Int): Int {
        require(promptTokens >= 0 && promptTokens <= CONTEXT - OUTPUT) {
            "上下文超限（$promptTokens / ${CONTEXT - OUTPUT}），请新建对话或缩短附件"
        }
        return OUTPUT
    }

    fun validateRange(header: String?, offset: Long) {
        val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(header.orEmpty())
            ?: error("下载服务器未返回有效续传范围，请重试")
        val (start, end, total) = match.destructured
        require(start.toLong() == offset && end.toLong() in offset until BYTES && total.toLong() == BYTES) {
            "下载续传范围不一致，请重试"
        }
    }

    fun decodeText(bytes: ByteArray): String {
        require(bytes.size <= MAX_TEXT_BYTES) { "附件超过 8 MB" }
        val encoding = when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE
            else -> Charsets.UTF_8
        }
        val text = try {
            encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            charset("GB18030").newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        }.removePrefix("\uFEFF")
        require(!text.contains('\u0000')) { "请选择文本文件" }
        return text
    }
}

data class Attachment(val name: String, val text: String)

data class ChatMessage(
    val id: String,
    val role: String,
    val text: String,
    val attachment: Attachment? = null,
) {
    fun content(): String = attachment?.let { "$text\n\n[${it.name}]\n${it.text}" } ?: text
}

enum class Work { NONE, DOWNLOAD, IMPORT, VERIFY, LOAD, ATTACH, PREPARE, GENERATE }

enum class InferenceBackend(val label: String, val device: String, val gpuLayers: String) {
    CPU("CPU", "none", "0"), VULKAN("GPU", "Vulkan0", "all")
}

data class LocalState(
    val modelReady: Boolean = false,
    val loaded: Boolean = false,
    val work: Work = Work.NONE,
    val bytes: Long = 0,
    val error: String? = null,
    val messages: List<ChatMessage> = emptyList(),
    val attachment: Attachment? = null,
    val draft: String = "",
    val promptTokens: Int? = null,
    val tokensPerSecond: Double? = null,
    val historyReady: Boolean = false,
    val loadPhase: LoadPhase = LoadPhase.START,
    val loadSeconds: Int = 0,
    val backend: InferenceBackend = InferenceBackend.CPU,
) {
    val busy get() = work != Work.NONE
    val status: String get() = when (work) {
        Work.DOWNLOAD -> "下载中 ${(bytes * 100 / ModelSpec.BYTES).coerceIn(0, 100)}%"
        Work.IMPORT -> "导入中 ${(bytes * 100 / ModelSpec.BYTES).coerceIn(0, 100)}%"
        Work.VERIFY -> "校验中 ${(bytes * 100 / ModelSpec.BYTES).coerceIn(0, 100)}%"
        Work.LOAD -> "${loadPhase.label} · ${loadSeconds / 60}:${(loadSeconds % 60).toString().padStart(2, '0')}"
        Work.ATTACH -> "读取附件"
        Work.PREPARE -> "计算上下文"
        Work.GENERATE -> "生成中"
        Work.NONE -> if (loaded) "已就绪" else if (modelReady) "未加载" else "未安装模型"
    }
}
