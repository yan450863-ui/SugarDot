package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import io.github.jackwener.dsh.core.diagnostics.Redactor
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import org.json.JSONObject

/** Process diagnostics for the embedded engine. Only the session event log can settle a turn. */
internal object EngineRunJournal {
    const val RUN_ID = "engine_run_id"
    private const val TAIL_BYTES = 4_096
    private val idFormat = Regex("[0-9]+-[0-9a-f-]{36}")

    enum class Phase {
        Starting, Ready, StopRequested, StartFailed, ChildExited, TransportLost
    }

    fun newId(): String = "${System.currentTimeMillis()}-${UUID.randomUUID()}"

    private fun root(context: Context) = File(EngineDiagnostics.logsDir(context), "engine-runs")

    // Each event has its own atomic file. The main and engine processes never replace each other's records.
    fun record(context: Context, id: String?, phase: Phase, reason: String? = null,
               exitCode: Int? = null, log: File? = null) {
        if (id == null || !idFormat.matches(id)) return
        runCatching {
            val directory = File(root(context), id)
            check(directory.isDirectory || directory.mkdirs())
            val event = JSONObject().put("at", System.currentTimeMillis()).put("phase", phase.name)
            if (reason != null) event.put("reason", reason)
            if (exitCode != null) event.put("exitCode", exitCode)
            readTail(log)?.let { event.put("stderrTail", it) }
            val file = AtomicFile(File(directory, "${phase.name}.json"))
            val out = file.startWrite()
            try {
                out.write(event.toString().toByteArray(Charsets.UTF_8))
                file.finishWrite(out)
            } catch (error: Exception) {
                file.failWrite(out)
                throw error
            }
            if (phase == Phase.Starting) {
                prune(context, System.currentTimeMillis() - EngineDiagnostics.DAY_MS)
            }
        }.onFailure { Log.w("EngineRunJournal", "Could not record engine phase ${phase.name}") }
    }

    // A missing, partially written or corrupt diagnostic must never prevent onEngineLost from
    // reaching the sessions. In particular JSONObject.getInt can throw or coerce a bogus value.
    fun exitCode(context: Context, id: String?): Int? {
        if (id == null || !idFormat.matches(id)) return null
        return runCatching {
            val event = read(File(File(root(context), id), "${Phase.ChildExited.name}.json"))
            event?.childExitCode()
        }.getOrNull()
    }

    private fun JSONObject.childExitCode(): Int? =
        if (opt("phase") == Phase.ChildExited.name) opt("exitCode") as? Int else null

    fun prune(context: Context, since: Long) {
        for (run in runs(context)) {
            run.listFiles().orEmpty().filter { it.name.endsWith(".json") && it.lastModified() < since }.forEach { it.delete() }
            if (run.list().isNullOrEmpty()) run.delete()
        }
    }

    fun report(context: Context): String? {
        val since = System.currentTimeMillis() - EngineDiagnostics.DAY_MS
        return runs(context).asSequence().mapNotNull { run ->
            val events = Phase.entries.mapNotNull { phase -> read(File(run, "${phase.name}.json")) }
                .filter { it.optLong("at") >= since }.sortedBy { it.optLong("at") }
            if (events.isEmpty()) return@mapNotNull null
            buildString {
                append("run ").append(run.name.substringBefore('-')).append('\n')
                for (event in events) {
                    if (event.has("at")) append(java.time.Instant.ofEpochMilli(event.getLong("at"))).append(' ')
                    append(event.optString("phase"))
                    if (event.has("reason")) append(" · ").append(event.optString("reason"))
                    event.childExitCode()?.let { append(" · exit=").append(it) }
                    append('\n')
                    if (event.has("stderrTail")) append(event.optString("stderrTail")).append('\n')
                }
            }.trimEnd()
        }.take(256).joinToString("\n\n").take(256_000).ifBlank { null }
    }

    private fun runs(context: Context): List<File> = root(context).listFiles()
        .orEmpty().filter { it.isDirectory && idFormat.matches(it.name) }.sortedByDescending { it.name }

    private fun read(file: File): JSONObject? = runCatching {
        if (!file.isFile || file.length() > 32_768) return@runCatching null
        JSONObject(file.readText())
    }.getOrNull()

    internal fun readTail(file: File?, limit: Int = TAIL_BYTES): String? = runCatching {
        if (file == null || !file.isFile) return@runCatching null
        RandomAccessFile(file, "r").use { handle ->
            val size = handle.length()
            val count = minOf(size, limit.toLong()).toInt()
            handle.seek(size - count)
            val bytes = ByteArray(count).also(handle::readFully)
            val tail = String(bytes, Charsets.UTF_8)
            // A partial leading line might have lost the credential label needed by the redactor.
            val text = if (size > count) tail.substringAfter('\n', "") else tail
            text.trim().takeIf { it.isNotBlank() }?.let(Redactor::redact)
        }
    }.getOrNull()
}
