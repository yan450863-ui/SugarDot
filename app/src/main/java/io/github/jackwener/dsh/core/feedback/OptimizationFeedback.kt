package io.github.jackwener.dsh.core.feedback

import android.content.Context
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

@ConsistentCopyVisibility
data class OptimizationDraft private constructor(val title: String, val body: String) {
    data class Handoff(val url: String, val copyBody: Boolean)

    fun handoff(): Handoff {
        val withTitle = "$ISSUE_URL?title=${encode(title)}"
        val withBody = "$withTitle&body=${encode(body)}"
        return if (withBody.length <= MAX_PREFILL_URL) Handoff(withBody, false) else Handoff(withTitle, true)
    }

    companion object {
        const val MAX_TITLE = 100
        const val MAX_BODY_CHARS = 12000
        private const val MAX_PREFILL_URL = 5000
        private const val ISSUE_URL = "https://github.com/yan450863-ui/SugarDot/issues/new"

        fun from(title: String, body: String): OptimizationDraft? {
            val summary = title.trim()
            val description = body.replace("\r\n", "\n").replace('\r', '\n').trim()
            if (summary.isEmpty() || description.isEmpty() || summary.codePointCount(0, summary.length) > MAX_TITLE ||
                description.codePointCount(0, description.length) > MAX_BODY_CHARS ||
                summary.any { it.isISOControl() } ||
                description.any { it.isISOControl() && it != '\n' && it != '\t' }) return null
            return OptimizationDraft(summary, description)
        }

        private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name())
    }
}

@Singleton
class OptimizationDraftStore @Inject constructor(@ApplicationContext context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "optimization-draft.json"))
    private val mutex = Mutex()

    suspend fun read(): OptimizationDraft? = withContext(Dispatchers.IO) { mutex.withLock { readFile() } }

    suspend fun save(draft: OptimizationDraft): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previous = readFile()
            if (previous != null) return@withLock previous == draft
            val bytes = JSONObject().put("title", draft.title).put("body", draft.body).toString().toByteArray()
            val output = file.startWrite()
            try {
                output.write(bytes)
                file.finishWrite(output)
            } catch (error: Exception) {
                file.failWrite(output)
                throw error
            }
            true
        }
    }

    suspend fun discard(draft: OptimizationDraft) = withContext(Dispatchers.IO) {
        mutex.withLock { if (readFile() == draft) file.delete() }
    }

    private fun readFile(): OptimizationDraft? {
        val bytes = try { file.readFully() } catch (_: FileNotFoundException) { return null }
        val json = JSONObject(String(bytes, Charsets.UTF_8))
        return requireNotNull(OptimizationDraft.from(json.getString("title"), json.getString("body")))
    }
}
