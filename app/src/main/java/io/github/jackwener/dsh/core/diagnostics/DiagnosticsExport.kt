package io.github.jackwener.dsh.core.diagnostics

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import io.github.jackwener.dsh.core.engine.EngineDiagnostics
import io.github.jackwener.dsh.core.engine.EngineRunJournal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Explicit local export. Both entry points report success only after publishing in Downloads. */
object DiagnosticsExport {
    const val FOLDER = "DSH-Android"
    private const val LOG_BYTES_PER_RUN = 100_000

    fun text(report: String, logTail: String?, exitReport: String? = null, engineRuns: String? = null): String = buildString {
        append(Redactor.redact(report).trimEnd())
        exitReport?.takeIf { it.isNotBlank() }?.let {
            append("\n\n== Android process exits ==\n").append(Redactor.redact(it).trimEnd())
        }
        engineRuns?.takeIf { it.isNotBlank() }?.let {
            append("\n\n== Linux engine lifecycle ==\n").append(Redactor.redact(it).trimEnd())
        }
        append("\n\n== engine log (tail) ==\n")
        append(logTail?.takeIf { it.isNotBlank() }?.let(Redactor::redact) ?: "(no engine log)")
        if (!endsWith('\n')) append('\n')
    }

    fun fileName(now: Long = System.currentTimeMillis()): String =
        "dsh-diagnostics-" + SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(now)) + ".txt"

    /** Writes the export; returns the path to show (e.g. `Download/DSH-Android/dsh-diagnostics-….txt`). */
    fun export(context: Context, report: String): String {
        val exitReport = if (Build.VERSION.SDK_INT >= 30) {
            EngineDiagnostics.appExitReport(context) ?: "(system process exits unavailable)"
        } else "(requires Android 11 or later)"
        val body = text(report, EngineDiagnostics.exportLogs(context, LOG_BYTES_PER_RUN), exitReport, EngineRunJournal.report(context)).toByteArray()
        val name = fileName()
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore refused the file")
        try {
            resolver.openOutputStream(uri)?.use { it.write(body) } ?: error("MediaStore gave no stream")
            val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, published, null, null) > 0)
        } catch (failure: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw failure
        }
        return "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/$name"
    }
}
