package io.github.jackwener.dsh.feature.quick

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import io.github.jackwener.dsh.feature.conversation.ComposerState
import io.github.jackwener.dsh.feature.conversation.ImageAttachment
import io.github.jackwener.dsh.service.DshAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files

private const val MAX_FILES = 4
private const val MAX_FILE_BYTES = 24L * 1024 * 1024

internal enum class QuickDraftKind { Image, Pdf, Link }

internal data class SharedDraftInput(val text: String, val uris: List<Uri>, val mime: String?)

internal data class StagedAttachment(val file: File, private val directory: File) {
    val name: String get() = file.name
    fun discard() { file.delete(); directory.delete() }
}

internal class QuickDraft(val isScreen: Boolean, val originalTarget: String) {
    var target by mutableStateOf(originalTarget)
    val receiptId = java.util.UUID.randomUUID().toString()
    val composer = ComposerState()
    val staged = mutableStateListOf<StagedAttachment>()
    var kind: QuickDraftKind? by mutableStateOf(if (isScreen) QuickDraftKind.Image else null)
    var error by mutableStateOf<Int?>(null)
    var sendFailed by mutableStateOf(false)
    var busy by mutableStateOf(false)
    private var preset: String? = null
    private var originalQuestion: String? = null
    private var screenRemoved by mutableStateOf(false)
    var captureError by mutableStateOf<Int?>(null)
        private set
    val hasContent: Boolean get() = !composer.isEmpty || staged.isNotEmpty()

    private fun isPlainQuestion(source: ComposerState) = source.sessionId == originalTarget && source.editing == null &&
        source.images.isEmpty() && source.files.isEmpty() && source.pending == 0 && source.text.isNotBlank()

    fun startScreen(source: ComposerState, prompt: String?) {
        if (isPlainQuestion(source)) {
            originalQuestion = source.text
            composer.text = source.text
        }
        if (prompt != null) applyPreset(prompt)
    }

    fun applyPreset(text: String) {
        val previous = preset
        val existing = composer.text
        composer.text = if (previous != null && existing.startsWith(previous)) text + existing.removePrefix(previous)
            else if (existing.isNotBlank()) "$text\n\n$existing" else text
        preset = text
    }

    fun replaceScreen(image: ImageAttachment) {
        check(isScreen)
        composer.images.clear()
        composer.images += image
        screenRemoved = false
        captureError = null
        error = null
    }

    fun captureFailed(message: Int) {
        captureError = message
    }

    fun removeImage(image: ImageAttachment) {
        if (busy || !composer.images.remove(image) || !isScreen) return
        screenRemoved = true
        captureError = null
        if (error == R.string.quick_draft_vision_required) error = null
        clearPreset()
    }

    fun clearPreset() {
        preset?.let { prefix ->
            composer.text = if (composer.text == prefix) "" else composer.text.removePrefix("$prefix\n\n")
        }
        preset = null
    }

    fun canSend(acceptsImages: Boolean): Boolean = !busy && hasContent && composer.pending == 0 &&
        (composer.images.isEmpty() || acceptsImages) &&
        (!isScreen || composer.images.isNotEmpty() || (screenRemoved && captureError == null))

    fun outgoingImages() = composer.images.map { it.mime to it.base64 }

    fun consumeQuestion(source: ComposerState): Boolean {
        if (!isPlainQuestion(source) || source.text != originalQuestion) return false
        source.text = ""
        return true
    }

    fun discard() {
        staged.forEach(StagedAttachment::discard)
        staged.clear()
        composer.clear()
    }
}

class QuickDraftState : ViewModel() {
    internal var captureSource: DshAccessibilityService.QuickSource? = null
    internal var active by mutableStateOf<QuickDraft?>(null)
        private set
    private var pendingShare: SharedDraftInput? by mutableStateOf(null)

    internal fun accept(input: SharedDraftInput, originalTarget: String) {
        // A new Android share must not silently replace an already open draft.
        if (active == null) {
            active = QuickDraft(isScreen = false, originalTarget)
            pendingShare = input
        }
    }

    internal fun takeShare() = pendingShare.also { pendingShare = null }

    internal fun showScreen(source: ComposerState, prompt: String?): QuickDraft {
        check(active == null)
        return QuickDraft(isScreen = true, originalTarget = source.sessionId).also {
            it.startScreen(source, prompt)
            active = it
        }
    }

    internal fun clear() {
        active?.discard()
        active = null
        pendingShare = null
    }

    override fun onCleared() = clear()
}

internal fun Intent.sharedDraftInput(ownPackage: String): SharedDraftInput? {
    if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return null
    @Suppress("DEPRECATION")
    val extras = if (action == Intent.ACTION_SEND) listOfNotNull(getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        else getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
    val clip = clipData?.let { items -> (0 until items.itemCount.coerceAtMost(MAX_FILES)).mapNotNull { items.getItemAt(it).uri } }.orEmpty()
    val uris = (extras.asSequence() + clip.asSequence()).filter {
        it.scheme == ContentResolver.SCHEME_CONTENT &&
            it.authority?.substringAfterLast('@')?.let { authority -> authority != ownPackage && !authority.startsWith("$ownPackage.") } == true
    }
        .distinct().take(MAX_FILES + 1).toList()
    val text = listOfNotNull(getCharSequenceExtra(Intent.EXTRA_SUBJECT), getCharSequenceExtra(Intent.EXTRA_TEXT))
        .map { it.toString().take(64_000) }.distinct().joinToString("\n").trim()
    return SharedDraftInput(text, uris, type)
}

internal fun draftKind(mime: String?, name: String, text: String): QuickDraftKind? = when {
    mime?.startsWith("image/") == true -> QuickDraftKind.Image
    mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true) -> QuickDraftKind.Pdf
    text.lineSequence().any { it.trim().startsWith("https://", true) || it.trim().startsWith("http://", true) } -> QuickDraftKind.Link
    else -> null
}

internal fun draftFileName(name: String?): String = name.orEmpty()
    .map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }.joinToString("").trim().trimStart('.')
    .take(160).ifBlank { "attachment" }

internal suspend fun stageAttachments(context: Context, uris: List<Uri>): List<StagedAttachment> = withContext(Dispatchers.IO) {
    if (uris.size > MAX_FILES) throw IOException("Too many attachments")
    val stage = File(context.cacheDir, "quick-drafts").apply { mkdirs() }
    // Android can kill a process without cancelling the draft. Reclaim only old private staging files.
    val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
    stage.listFiles()?.filter { it.name.startsWith("shared-") && it.isDirectory && it.lastModified() < cutoff }?.forEach { old ->
        old.listFiles()?.filter(File::isFile)?.forEach { it.delete() }
        old.delete()
    }
    val staged = mutableListOf<StagedAttachment>()
    try {
        uris.forEach { uri ->
            currentCoroutineContext().ensureActive()
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            val directory = Files.createTempDirectory(stage.toPath(), "shared-").toFile()
            val file = File(directory, draftFileName(name))
            staged += StagedAttachment(file, directory)
            val source = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot read shared attachment")
            source.use { input -> file.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                var copied = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    copied += n
                    if (copied > MAX_FILE_BYTES) throw IOException("Shared attachment exceeds limit")
                    output.write(buffer, 0, n)
                }
            } }
        }
        staged
    } catch (error: Throwable) {
        staged.forEach(StagedAttachment::discard)
        throw error
    }
}

internal suspend fun prepareQuickSend(
    context: Context, root: File?, text: String, staged: List<StagedAttachment>,
): String = withContext(Dispatchers.IO) {
    if (staged.isEmpty()) return@withContext text.trim()
    requireNotNull(root)
    val imported = mutableListOf<File>()
    try {
        staged.forEach { attachment ->
            currentCoroutineContext().ensureActive()
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", attachment.file)
            val entry = WorkspaceFiles.importUri(context, root, uri, "attachments")
            imported += File(root, entry.relativePath)
        }
        currentCoroutineContext().ensureActive()
        (listOf(text.trim()) + imported.map { context.getString(R.string.attached_file, it.path) })
            .filter(String::isNotBlank).joinToString("\n")
    } catch (error: Throwable) {
        withContext(NonCancellable) { imported.forEach { it.delete() } }
        throw error
    }
}
