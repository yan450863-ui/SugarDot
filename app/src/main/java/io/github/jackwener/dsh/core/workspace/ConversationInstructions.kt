package io.github.jackwener.dsh.core.workspace

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ConversationInstructions internal constructor(private val directory: File) {
    @Inject constructor(@ApplicationContext context: Context) : this(File(context.filesDir, "dsh-home/android/conversation-instructions"))

    private val lock = Mutex()

    suspend fun read(sessionId: String): String = withContext(Dispatchers.IO) {
        lock.withLock { readFile(file(sessionId)) }
    }

    /** An empty or whitespace-only edit removes this conversation's instruction. */
    suspend fun write(sessionId: String, text: String) = withContext(Dispatchers.IO) {
        lock.withLock { writeFile(file(sessionId), text) }
    }

    internal suspend fun inherit(parentId: String, childId: String) = withContext(Dispatchers.IO) {
        require(parentId != childId)
        lock.withLock { writeFile(file(childId), readFile(file(parentId))) }
    }

    private fun file(sessionId: String): File {
        require(sessionId.isNotBlank())
        return File(directory, "${WorkspaceFiles.digest(sessionId.toByteArray(Charsets.UTF_8))}.md")
    }

    private fun readFile(file: File): String = try {
        val path = file.toPath()
        check(Files.size(path) <= MAX_BYTES) { "Conversation instructions exceed 64 KiB" }
        String(Files.readAllBytes(path), Charsets.UTF_8)
    } catch (_: NoSuchFileException) {
        ""
    }

    private fun writeFile(file: File, text: String) {
        val path = file.toPath()
        if (text.isBlank()) {
            Files.deleteIfExists(path)
            return
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "Conversation instructions exceed 64 KiB" }
        Files.createDirectories(directory.toPath())
        val temporary = Files.createTempFile(directory.toPath(), ".instructions-", ".tmp")
        try {
            Files.write(temporary, bytes)
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    companion object {
        const val MAX_BYTES = 64 * 1024
    }
}
