package io.github.jackwener.dsh.core.remote

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal const val LAN_LIMIT = 512L * 1024 * 1024
private const val CHUNK = 384 * 1024
private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

@Serializable
internal data class LanEntry(val path: String, val size: Long, val modified: Long)
@Serializable
internal data class LanPage(val files: List<LanEntry>, val limited: Boolean)

internal class LanFailure(message: String) : Exception(message)
private fun checkLan(ok: Boolean) {
    if (!ok) throw LanFailure("文件或回执已变化，传输未确认。请先检查两端文件。")
}

internal fun lanName(relative: String): String = checkedFileName(relative, 24)

// The bridge counts project path segments after resolving the virtual drive prefix.
internal fun desktopFileName(path: String): String {
    val relative = if (path.startsWith("@drives/")) {
        val drive = path.removePrefix("@drives/")
        checkLan(drive.length >= 3 && drive[0] in 'A'..'Z' && drive[1] == '/')
        drive.drop(2)
    } else path
    return checkedFileName(relative, 48)
}

private fun checkedFileName(relative: String, maxParts: Int): String {
    val parts = relative.split('/')
    checkLan(relative.length <= 2048 && parts.size in 1..maxParts && parts.all {
        it.isNotBlank() && it.length <= 240 && !it.startsWith('.') && !it.endsWith('.') && !it.endsWith(' ') &&
            it.none { c -> c.isISOControl() || c in "<>:\"\\|?*" || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069' }
    })
    return parts.last()
}

// Only small receipts or filenames cross into chat. Bytes stay in this channel.
internal class LanTransfer(private val request: suspend (String, JsonObject) -> JsonObject) {
    internal suspend fun call(op: String, params: JsonObject = buildJsonObject {}): JsonObject {
        val reply = request("lan/$op", params)
        when (reply["error"]?.jsonPrimitive?.content) {
            null -> return reply
            "size" -> throw LanFailure("文件超过 512 MB。")
            "disconnected" -> throw LanFailure("电脑已断开，请检查共享状态。")
            "busy" -> throw LanFailure("另一项传输正在进行。")
            "stale" -> throw LanFailure("电脑共享已重启，请重新选择电脑。不要重复提交任务。")
            "missing" -> throw LanFailure("当前对话没有这项任务，请先核对原任务编号。")
            "conflict" -> throw LanFailure("这个编号已用于其他任务，请先查看原任务。")
            "invalid" -> throw LanFailure("电脑不支持这项任务或参数不正确。")
            "limit" -> throw LanFailure("本次共享的任务数已达上限，请在电脑上核对任务。")
            "unsupported" -> throw LanFailure("请更新电脑连接助手并选择局域网文件。")
            else -> throw LanFailure("文件不可用，请检查文件名、格式和共享位置。")
        }
    }
    suspend fun info(): Pair<String,LanCapabilities?> {
        val reply = call("info")
        checkLan(reply["version"] == JsonPrimitive(1) && reply["limit"] == JsonPrimitive(LAN_LIMIT))
        val folder = reply.getValue("folder").jsonPrimitive.content.take(120)
        val tools = reply["tools"]?.let { Json.decodeFromJsonElement<LanCapabilities>(it).checked() }
        return folder to tools
    }
    suspend fun find(query: String): LanPage {
        checkLan(query.length <= 120)
        val page = Json.decodeFromJsonElement<LanPage>(call("find", buildJsonObject { put("query", query) }))
        checkLan(page.files.size <= 40)
        for (entry in page.files) {
            lanName(entry.path)
            checkLan(entry.size >= 0)
        }
        return page
    }

    suspend fun download(path: String, output: OutputStream, progress: (Long,Long) -> Unit = {_,_->}): Long {
        lanName(path)
        return readChunks(path, output, LAN_LIMIT, progress)
    }

    suspend fun readFile(path: String, output: OutputStream, limit: Long, progress: (Long,Long) -> Unit): Long {
        desktopFileName(path)
        return readChunks(path, output, limit, progress)
    }

    private suspend fun readChunks(path: String, output: OutputStream, limit: Long, progress: (Long,Long) -> Unit): Long {
        val hash = MessageDigest.getInstance("SHA-256")
        var offset = 0L
        var size = -1L
        while (true) {
            val block = call(if (offset == 0L) "fetch" else "next", buildJsonObject {
                if (offset == 0L) put("path", path)
                put("offset", offset)
            })
            val total = block.getValue("size").jsonPrimitive.long
            if (size == -1L) size = total
            checkLan(size == total && size in 0..limit)
            val encoded = block.getValue("data").jsonPrimitive.content
            checkLan(encoded.length <= CHUNK * 4 / 3)
            val bytes = Base64.getDecoder().decode(encoded)
            checkLan(bytes.size.toLong() == minOf(CHUNK.toLong(), size - offset))
            offset += bytes.size
            checkLan(block["offset"] == JsonPrimitive(offset))
            output.write(bytes)
            hash.update(bytes)
            progress(offset, size)
            if (offset == size) {
                checkLan(block["sha256"] == JsonPrimitive(hash.hex()))
                return size
            }
        }
    }

    suspend fun upload(name: String, size: Long, input: InputStream, progress: (Long,Long) -> Unit = {_,_->}): String {
        checkLan(name == lanName(name) && name.length <= 160 && size in -1L..LAN_LIMIT)
        val start = call("uploadStart", buildJsonObject { put("name", name); put("size", size) })
        val upload = start.getValue("uploadId").jsonPrimitive.content
        checkLan(start["accepted"] == JsonPrimitive(true) && start["offset"] == JsonPrimitive(0) && upload.isNotEmpty())
        var offset = 0L
        val hash = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(CHUNK)
        while (true) {
            val n = input.read(bytes)
            if (n < 0) break
            checkLan(n > 0 && offset + n <= LAN_LIMIT && (size < 0 || offset + n <= size))
            val reply = call("uploadChunk", buildJsonObject {
                put("uploadId", upload); put("offset", offset)
                put("data", Base64.getEncoder().encodeToString(if (n == CHUNK) bytes else bytes.copyOf(n)))
            })
            hash.update(bytes, 0, n)
            offset += n
            checkLan(reply["accepted"] == JsonPrimitive(true) && reply["offset"] == JsonPrimitive(offset))
            progress(offset,size)
        }
        checkLan(size < 0 || size == offset)
        val finish = call("uploadFinish", buildJsonObject {
            put("uploadId", upload); put("offset", offset); put("sha256", hash.hex())
        })
        val path = finish.getValue("path").jsonPrimitive.content
        checkLan(finish["accepted"] == JsonPrimitive(true) && finish["offset"] == JsonPrimitive(offset) &&
            path.startsWith("SugarDot-Inbox/phone-") && path.count { it == '/' } == 2 && lanName(path) == name)
        return path
    }
}
