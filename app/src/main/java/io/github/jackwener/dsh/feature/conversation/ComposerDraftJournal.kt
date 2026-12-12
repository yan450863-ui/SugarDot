package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import android.graphics.BitmapFactory
import android.util.AtomicFile
import android.util.Base64
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Private draft storage, independent of the activity's saved-state lifetime. */
internal object ComposerDraftJournal {
    data class Draft(val text: String, val images: List<ImageAttachment>, val files: List<FileAttachment>)
    private data class Save(val context: Context, val id: String, val draft: Draft)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = ConcurrentHashMap<String, Save>()
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val lock = Mutex()
    private val forgotten = ConcurrentHashMap.newKeySet<String>()

    suspend fun forget(context: Context, id: String) = withContext(Dispatchers.IO) {
        forgotten.add(id)
        val boards = context.getSharedPreferences("board-drafts", 0)
        val changes = boards.edit()
        boards.all.keys.filter { it.startsWith("$id/") }.forEach { key ->
            boardPhoto(context,key).delete()
            changes.remove(key)
        }
        changes.apply()
        lock.withLock { pending.remove(id); file(context, id).delete() }
    }

    init {
        scope.launch {
            for (change in changes) {
                delay(350)
                pending.keys.toList().forEach { id ->
                    lock.withLock {
                        val save = pending.remove(id) ?: return@withLock
                        runCatching { write(save) }.onFailure {
                            android.util.Log.w("ComposerDraft", "draft unavailable: ${it.javaClass.simpleName}")
                        }
                    }
                }
            }
        }
    }

    fun capture(context: Context, state: ComposerState) {
        if (state.sessionId.isBlank() || state.sessionId in forgotten) return
        pending[state.sessionId] = Save(context.applicationContext, state.sessionId, Draft(state.text, state.images.toList(), state.files.toList()))
        changes.trySend(Unit)
    }

    suspend fun read(context: Context, id: String): Draft? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (id in forgotten) return@withLock null
            pending[id]?.draft ?: runCatching {
                val source = JSONObject(file(context, id).openRead().bufferedReader().use { it.readText() })
                val images = source.optJSONArray("images") ?: JSONArray()
                val files = source.optJSONArray("files") ?: JSONArray()
                Draft(source.optString("text"), (0 until images.length()).mapNotNull { index ->
                    val image = images.getJSONObject(index)
                    val base64 = image.getString("base64")
                    val bytes = Base64.decode(base64, Base64.NO_WRAP)
                    val thumb = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 8 })
                    thumb?.let { ImageAttachment(image.getString("mime"), base64, it) }
                }, (0 until files.length()).mapNotNull { index ->
                    val attachment = files.getJSONObject(index)
                    val path = attachment.getString("path")
                    if (File(path).isFile) FileAttachment(attachment.getString("name"), path, attachment.getLong("size")) else null
                })
            }.getOrNull()
        }
    }

    private fun file(context: Context, id: String): AtomicFile {
        val directory = File(context.filesDir, "composer-drafts").apply { mkdirs() }
        return AtomicFile(File(directory, WorkspaceFiles.digest(id.toByteArray()) + ".json"))
    }

    private fun write(save: Save) {
        val target = file(save.context, save.id)
        if (save.id in forgotten) { target.delete(); return }
        val draft = save.draft
        if (draft.text.isEmpty() && draft.images.isEmpty() && draft.files.isEmpty()) { target.delete(); return }
        val source = JSONObject().put("text", draft.text).put("images", JSONArray().apply {
            draft.images.forEach { put(JSONObject().put("mime", it.mime).put("base64", it.base64)) }
        }).put("files", JSONArray().apply {
            draft.files.forEach { put(JSONObject().put("name", it.name).put("path", it.path).put("size", it.size)) }
        })
        val output = target.startWrite()
        try { output.write(source.toString().toByteArray()); target.finishWrite(output) }
        catch (error: Throwable) { target.failWrite(output); throw error }
    }
}
