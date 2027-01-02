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
import android.util.JsonReader
import android.util.JsonWriter
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Private draft storage, independent of the activity's saved-state lifetime. */
internal object ComposerDraftJournal {
    data class Draft(val text: String, val images: List<ImageAttachment>, val files: List<FileAttachment>,
        val components: List<DraftComponent> = emptyList())
    fun snapshot(state: ComposerState) =
        Draft(state.text, state.images.toList(), state.files.toList(), state.components.toList())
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
        pending[state.sessionId] = Save(context.applicationContext, state.sessionId, snapshot(state))
        changes.trySend(Unit)
    }

    suspend fun read(context: Context, id: String): Draft? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (id in forgotten) return@withLock null
            pending[id]?.draft ?: runCatching {
                JsonReader(file(context, id).openRead().bufferedReader()).use { readDraft(it) }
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
        if (draft.text.isEmpty() && draft.images.isEmpty() && draft.files.isEmpty() && draft.components.isEmpty()) { target.delete(); return }
        val output = target.startWrite()
        try {
            // AtomicFile owns the stream and must sync it after the JSON buffer is flushed.
            writeDraft(JsonWriter(output.bufferedWriter()), draft)
            target.finishWrite(output)
        } catch (error: Throwable) { target.failWrite(output); throw error }
    }

    internal fun writeDraft(out: JsonWriter, draft: Draft) = with(out) {
        beginObject().name("text").value(draft.text).name("images").beginArray()
        for (image in draft.images) {
            beginObject().name("mime").value(image.mime).name("base64").value(image.base64)
            if (image.boardId != null) name("board").value(image.boardId)
            endObject()
        }
        endArray().name("files").beginArray()
        for (file in draft.files) {
            beginObject().name("name").value(file.name).name("path").value(file.path).name("size").value(file.size).endObject()
        }
        endArray().name("components").beginArray()
        for (part in draft.components) {
            beginObject().name("label").value(part.label).name("body").value(part.body)
            if (part.boardId != null) name("board").value(part.boardId)
            if (part.request.isNotBlank()) name("request").value(part.request)
            endObject()
        }
        endArray().endObject()
        flush()
    }

    internal fun readDraft(input: JsonReader): Draft = with(input) {
        var text = ""
        val images = mutableListOf<ImageAttachment>()
        val files = mutableListOf<FileAttachment>()
        val components = mutableListOf<DraftComponent>()
        beginObject()
        while (hasNext()) when (nextName()) {
            "text" -> text = nextString()
            "images" -> {
                beginArray()
                while (hasNext()) {
                    var mime: String? = null
                    var base64: String? = null
                    var board: String? = null
                    beginObject()
                    while (hasNext()) when (nextName()) {
                        "mime" -> mime = nextString()
                        "base64" -> base64 = nextString()
                        "board" -> board = nextString()
                        else -> skipValue()
                    }
                    endObject()
                    val encoded = requireNotNull(base64)
                    val bytes = Base64.decode(encoded, Base64.NO_WRAP)
                    val thumb = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 8 })
                    // Restored images must pass the current privacy policy again.
                    if (thumb != null) images.add(ImageAttachment(requireNotNull(mime), encoded, thumb, boardId = board))
                }
                endArray()
            }
            "components" -> {
                beginArray()
                while (hasNext()) {
                    var label = ""
                    var body = ""
                    var board: String? = null
                    var request = ""
                    beginObject()
                    while (hasNext()) when (nextName()) {
                        "label" -> label = nextString()
                        "body" -> body = nextString()
                        "board" -> board = nextString()
                        "request" -> request = nextString()
                        else -> skipValue()
                    }
                    endObject()
                    if (label.isNotBlank() && body.isNotBlank()) components.add(DraftComponent(label, body, board, request))
                }
                endArray()
            }
            "files" -> {
                beginArray()
                while (hasNext()) {
                    var name: String? = null
                    var path: String? = null
                    var size: Long? = null
                    beginObject()
                    while (hasNext()) when (nextName()) {
                        "name" -> name = nextString()
                        "path" -> path = nextString()
                        "size" -> size = nextLong()
                        else -> skipValue()
                    }
                    endObject()
                    val storedPath = requireNotNull(path)
                    if (File(storedPath).isFile) files.add(FileAttachment(requireNotNull(name), storedPath, requireNotNull(size)))
                }
                endArray()
            }
            else -> skipValue()
        }
        endObject()
        Draft(text, images, files, components)
    }
}
