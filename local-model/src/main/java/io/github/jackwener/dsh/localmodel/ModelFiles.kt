package io.github.jackwener.dsh.localmodel

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest

class ModelFiles(private val context: Context) {
    val directory = File(context.filesDir, "model").apply { mkdirs() }
    val model = File(directory, ModelSpec.FILE)
    private val partial = File(directory, "download.part")
    private val marker = File(directory, "verified.sha256")
    private val history = AtomicFile(File(context.filesDir, "conversation.json"))

    fun ready(): Boolean = model.length() == ModelSpec.BYTES &&
        marker.exists() && marker.readText().trim() == ModelSpec.SHA256

    suspend fun download(
        client: OkHttpClient,
        activeCall: (Call?) -> Unit,
        progress: (Work, Long) -> Unit,
    ) {
        if (partial.length() > ModelSpec.BYTES) partial.delete()
        val offset = partial.length()
        checkSpace(ModelSpec.BYTES - offset)
        if (offset < ModelSpec.BYTES) {
            val request = Request.Builder().url(ModelSpec.URL).header("Accept-Encoding", "identity")
            if (offset > 0) request.header("Range", "bytes=$offset-")
            val call = client.newCall(request.build())
            activeCall(call)
            try {
                currentCoroutineContext().ensureActive()
                call.execute().use { response ->
                    require(response.isSuccessful) { "下载失败（HTTP ${response.code}），可重试续传" }
                    val append = response.code == 206
                    if (append) ModelSpec.validateRange(response.header("Content-Range"), offset)
                    val expected = if (append) ModelSpec.BYTES - offset else ModelSpec.BYTES
                    val body = response.body ?: error("下载内容为空")
                    require(body.contentLength() < 0 || body.contentLength() == expected) { "模型下载大小不符" }
                    if (!append) checkSpace(ModelSpec.BYTES - partial.length())
                    body.byteStream().use { input ->
                        FileOutputStream(partial, append).use { output ->
                            copy(input, output, if (append) offset else 0, Work.DOWNLOAD, progress)
                        }
                    }
                }
            } finally {
                activeCall(null)
            }
        }
        verifyAndInstall(partial, progress)
    }

    suspend fun import(uri: Uri, progress: (Work, Long) -> Unit) {
        checkSpace(ModelSpec.BYTES)
        val temporary = File(directory, "import.part")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temporary).use { output -> copy(input, output, 0, Work.IMPORT, progress) }
            } ?: error("无法打开模型文件")
            verifyAndInstall(temporary, progress)
        } finally {
            temporary.delete()
        }
    }

    private fun checkSpace(bytes: Long) {
        require(directory.usableSpace > bytes + 200L * 1024 * 1024) { "存储空间不足，需约 3 GB 可用空间" }
    }

    private suspend fun copy(
        input: InputStream,
        output: FileOutputStream,
        initial: Long,
        work: Work,
        progress: (Work, Long) -> Unit,
    ) {
        val buffer = ByteArray(256 * 1024)
        var total = initial
        var lastReport = 0L
        progress(work, total)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= ModelSpec.BYTES) { "文件大小超出所选模型" }
            output.write(buffer, 0, count)
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastReport >= 200) {
                progress(work, total)
                lastReport = now
            }
        }
        output.fd.sync()
        require(total == ModelSpec.BYTES) { "文件不完整，可重试下载或重新导入" }
    }

    private suspend fun verifyAndInstall(file: File, progress: (Work, Long) -> Unit) {
        require(file.length() == ModelSpec.BYTES) { "模型大小不符" }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            var total = 0L
            var lastReport = 0L
            progress(Work.VERIFY, 0)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
                total += count
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastReport >= 200) {
                    progress(Work.VERIFY, total)
                    lastReport = now
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != ModelSpec.SHA256) {
            file.delete()
            error("模型校验失败，请重新下载或导入 UD-Q4_K_XL 版本")
        }
        currentCoroutineContext().ensureActive()
        check(file.renameTo(model)) { "模型保存失败" }
        marker.writeText(ModelSpec.SHA256)
    }

    suspend fun attachment(uri: Uri): Attachment {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: "文本附件"
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= ModelSpec.MAX_TEXT_BYTES) { "附件超过 8 MB" }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: error("无法读取附件")
        return Attachment(name, ModelSpec.decodeText(bytes))
    }

    fun readHistory(): List<ChatMessage> {
        if (!history.baseFile.exists()) return emptyList()
        val array = JSONArray(history.openRead().bufferedReader().use { it.readText() })
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            val attachment = item.optJSONObject("attachment")?.let {
                Attachment(it.getString("name"), it.getString("text"))
            }
            ChatMessage(item.getString("id"), item.getString("role"), item.getString("text"), attachment)
        }
    }

    fun saveHistory(messages: List<ChatMessage>) {
        val array = JSONArray()
        messages.forEach { message ->
            array.put(JSONObject().put("id", message.id).put("role", message.role).put("text", message.text).apply {
                message.attachment?.let { put("attachment", JSONObject().put("name", it.name).put("text", it.text)) }
            })
        }
        val output = history.startWrite()
        try {
            output.write(array.toString().toByteArray(Charsets.UTF_8))
            history.finishWrite(output)
        } catch (exception: Exception) {
            history.failWrite(output)
            throw exception
        }
    }
}
