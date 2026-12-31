package io.github.jackwener.dsh.core.engine

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import io.github.jackwener.dsh.core.diagnostics.DiagnosticsReport
import io.github.jackwener.dsh.core.diagnostics.Redactor
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local crash evidence for the main and engine processes. Only engine failures affect recovery. */
object EngineDiagnostics {
    private const val TAG = "EngineDiagnostics"
    private const val KEEP_LOGS = 3
    internal const val DAY_MS = 24 * 60 * 60_000L
    private const val REPORT_LIMIT = 256_000
    private val evidence = Regex("""(?:app-)?(exit|logcat|tombstone|errors)-(\d+)\.(?:txt|pb)""")
    private val logTime = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).withZone(java.time.ZoneOffset.UTC)

    fun logsDir(context: Context) = File(context.filesDir, "logs").apply { mkdirs() }
    fun currentLog(context: Context) = File(logsDir(context), "engine.log")

    /** Runs in `:engine` before Node starts: engine.log → .1 → .2 → .3. Returns the fresh log file. */
    fun rotateLogs(context: Context): File {
        val dir = logsDir(context)
        val previous = currentLog(context)
        if (previous.isFile && previous.lastModified() >= System.currentTimeMillis() - DAY_MS) {
            val errors = DiagnosticsReport.errorLines(EngineRunJournal.readTail(previous, 20_000))
            if (errors.isNotEmpty()) runCatching { File(dir, "errors-${previous.lastModified()}.txt").writeText(errors.joinToString("\n")) }
        }
        File(dir, "engine.log.$KEEP_LOGS").delete()
        for (i in KEEP_LOGS - 1 downTo 1) File(dir, "engine.log.$i").takeIf { it.exists() }?.renameTo(File(dir, "engine.log.${i + 1}"))
        if (previous.exists()) previous.renameTo(File(dir, "engine.log.1"))
        return previous
    }

    /** Tail of the newest non-empty engine log (current run, else the previous one). */
    fun logTail(context: Context, chars: Int): String? = runCatching {
        listOf(currentLog(context), File(logsDir(context), "engine.log.1"))
            .firstOrNull { it.lastModified() >= System.currentTimeMillis() - DAY_MS && it.length() > 0 }?.readText()?.let { Redactor.redactTail(it, chars) }?.trim()?.takeIf { it.isNotBlank() }
    }.getOrNull()

    // Rotation on restart moves the log that explains the interruption into engine.log.1.
    internal fun exportLogs(context: Context, bytesPerRun: Int): String {
        val dir = logsDir(context)
        val since = System.currentTimeMillis() - DAY_MS
        val logs = listOf("engine.log", "engine.log.1").mapNotNull { name ->
            val file = File(dir, name)
            if (file.lastModified() < since) return@mapNotNull null
            val tail = EngineRunJournal.readTail(file, bytesPerRun) ?: return@mapNotNull null
            "$name (modified ${java.time.Instant.ofEpochMilli(file.lastModified())})\n$tail"
        }.joinToString("\n\n")
        val errors = savedFiles(dir, since, "errors").asSequence().map { (file, at) ->
            "engine errors ${java.time.Instant.ofEpochMilli(at)}\n${file.readText()}"
        }
        return listOf(logs, bounded(errors)).filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    data class ExitRecord(val time: Long, val summary: String, val file: File)

    /** Newest saved exit records first. */
    fun exitRecords(context: Context): List<ExitRecord> =
        savedFiles(logsDir(context), System.currentTimeMillis() - DAY_MS, "exit")
            .filter { (file, _) -> file.name.startsWith("exit-") }
            .mapNotNull { (file, at) -> runCatching { ExitRecord(at, file.useLines { it.firstOrNull() }.orEmpty(), file) }.getOrNull() }

    // An engine-only exit may be unrelated to a stale running flag from the previous app process.
    internal data class MainExit(val time: Long, val code: String)

    internal fun lastMainExit(context: Context): MainExit? {
        if (Build.VERSION.SDK_INT < 30) return null
        return runCatching {
            val main = context.packageName
            val exit = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(main, 0, 32)
                .firstOrNull { it.processName == main } ?: return@runCatching null
            when (exit.reason) {
                ApplicationExitInfo.REASON_PERMISSION_CHANGE, ApplicationExitInfo.REASON_PACKAGE_UPDATED ->
                    MainExit(exit.timestamp, reasonName(exit.reason))
                else -> null
            }
        }.getOrNull()
    }

    @Synchronized internal fun appExitReport(context: Context): String {
        collectExitInfo(context)
        val dir = logsDir(context)
        val since = System.currentTimeMillis() - DAY_MS
        val records = savedFiles(dir, since, "exit").asSequence().map { (file, _) ->
            val process = if (file.name.startsWith("app-")) context.packageName else context.packageName + ":engine"
            "$process\n" + file.readText()
        }
        val errors = File(dir, "system-errors.txt")
        return buildString {
            appendLine("Last 24 hours · ${java.time.ZoneId.systemDefault()}")
            appendLine(bounded(records).ifEmpty { if (Build.VERSION.SDK_INT < 30) "(exit history requires Android 11)" else "(no recorded abnormal exits)" })
            if (errors.isFile) append("\n== App logcat errors (UTC) ==\n").append(errors.readText())
        }
    }

    private fun bounded(entries: Sequence<String>) = buildString {
        for (entry in entries) {
            if (length + entry.length > REPORT_LIMIT) {
                appendLine("[older details omitted]")
                break
            }
            appendLine(entry.trimEnd()).appendLine()
        }
    }.trimEnd()

    // Read only this app's error/fatal messages. Android may already have discarded older lines.
    private fun systemErrors(): String = runCatching {
        val process = ProcessBuilder("logcat", "-b", "crash", "-b", "main", "-b", "system", "-d", "-t", "800",
            "--uid=${android.os.Process.myUid()}", "-v", "threadtime,year", "*:E")
            .apply { environment()["TZ"] = "UTC" }.redirectErrorStream(true).start()
        process.inputStream.bufferedReader().use { it.readText() }.also { process.waitFor() }
    }.getOrDefault("")

    internal fun updateErrors(dir: File, raw: String, since: Long): String {
        val file = File(dir, "system-errors.txt")
        val cutoff = logTime.format(java.time.Instant.ofEpochMilli(since))
        val old = if (file.isFile) file.readLines() else emptyList()
        val fresh = raw.lineSequence().filter { it.length > 23 && it[4] == '-' && it.take(23) >= cutoff }
            .map { Redactor.redact(it).take(1200) }.toList()
        val lines = (old.filter { it.take(23) >= cutoff } + fresh).distinct().sortedBy { it.take(23) }.takeLast(800)
        if (lines.isEmpty()) file.delete() else if (lines != old) file.writeText(lines.joinToString("\n"))
        return lines.joinToString("\n")
    }

    @Synchronized fun collectExitInfo(context: Context): Int = runCatching {
        val dir = logsDir(context)
        val since = System.currentTimeMillis() - DAY_MS
        EngineRunJournal.prune(context, since)
        val errors = updateErrors(dir, systemErrors(), since)
        if (Build.VERSION.SDK_INT < 30) {
            prune(dir, since)
            return@runCatching 0
        }
        val main = context.packageName
        val history = runCatching {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(main, 0, 64)
        }.getOrDefault(emptyList())
        val crashes = mutableListOf<Long>()
        for (info in history) {
            val engine = info.processName == "$main:engine"
            if ((!engine && info.processName != main) || info.timestamp < since) continue
            if (save(dir, info, engine, errors) && engine && isNativeCrash(info.reason, info.status)) crashes += info.timestamp
        }
        prune(dir, since)
        if (crashes.isNotEmpty()) {
            val times = mergeCrashTimes(readCrashTimes(dir), crashes)
            File(dir, ".native-crashes").writeText(times.joinToString("\n"))
        }
        crashes.size
    }.onFailure { Log.w(TAG, "exit info unavailable", it) }.getOrDefault(0)

    // A doctor or application startup can import exits before the engine death callback (#66).
    private fun readCrashTimes(dir: File) = runCatching {
        File(dir, ".native-crashes").readLines().mapNotNull { it.toLongOrNull() }
    }.getOrDefault(emptyList())

    internal fun mergeCrashTimes(old: List<Long>, new: List<Long>) = (old + new).distinct().sorted().takeLast(16)

    @Synchronized fun recentNativeCrashes(context: Context, now: Long): Int {
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        return readCrashTimes(logsDir(context)).count { it in maxOf(installed, now - RestartPolicy.WINDOW_MS)..now }
    }

    /** A crash signal of the native code itself (not a kill): SIGILL 4, SIGBUS 7, SIGSEGV 11. */
    internal fun isNativeCrash(reason: Int, status: Int) =
        reason == ApplicationExitInfo.REASON_SIGNALED && status in setOf(4, 7, 11) || reason == ApplicationExitInfo.REASON_CRASH_NATIVE

    /** Keep system exits for diagnosis. Only native crashes count toward compatibility mode. */
    @androidx.annotation.RequiresApi(30)
    private fun save(dir: File, info: ApplicationExitInfo, engine: Boolean, errors: String): Boolean {
        val ts = info.timestamp
        val prefix = if (engine) "" else "app-"
        val record = File(dir, "${prefix}exit-$ts.txt")
        if (record.exists()) return false
        val reason = reasonName(info.reason)
        // User/app-initiated exits (our own idle shutdown kills the process) are not crashes.
        if (info.reason == ApplicationExitInfo.REASON_EXIT_SELF && info.status == 0) return false
        if (info.reason == ApplicationExitInfo.REASON_USER_REQUESTED) return false
        // EngineService kills its own process after Node exits normally; it leaves this marker first.
        if (engine && kotlin.math.abs(File(dir, ".clean-${info.pid}").lastModified() - ts) < 60_000L) return false
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date(ts))
        val text = StringBuilder()
        text.append("$time  $reason").append(if (info.reason == ApplicationExitInfo.REASON_SIGNALED || info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) " (signal ${info.status})" else " (status ${info.status})")
        info.description?.let { text.append(" — ").append(it) }
        text.append('\n')
        text.append("reason=${info.reason} pid=${info.pid} importance=${info.importance} pss=${info.pss}kB rss=${info.rss}kB\n")
        val trace = runCatching { info.traceInputStream?.use { it.readBytes() } }.getOrNull()
        if (trace != null && trace.isNotEmpty()) {
            if (info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                if (engine && trace.size <= 2_000_000) File(dir, "tombstone-$ts.pb").writeBytes(trace)
                text.append("\nNative trace (readable strings):\n")
                printableStrings(trace).take(120).forEach { text.append(it).append('\n') }
            } else {
                text.append('\n').append(Redactor.redact(String(trace, Charsets.UTF_8)).take(64_000))
            }
        }
        val start = logTime.format(java.time.Instant.ofEpochMilli(ts - 60_000))
        val end = logTime.format(java.time.Instant.ofEpochMilli(ts + 1000))
        val slice = filterLogcatForPid(errors, info.pid, 48).lineSequence()
            .filter { it.take(23) in start..end }.joinToString("\n")
        if (slice.isNotEmpty()) text.append("\nlogcat (E/F, UTC):\n").append(slice)
        val safeText = Redactor.redact(text.toString()).take(80_000)
        record.writeText(safeText)
        return true
    }

    /**
     * The lines `logcat -v threadtime` logged for [pid], last [maxLines] kept. threadtime is
     * `MM-DD HH:MM:SS.mmm PID TID LEVEL TAG: message`, so the third whitespace-separated column is
     * the pid unless a timezone offset is present.
     */
    internal fun filterLogcatForPid(raw: String, pid: Int, maxLines: Int = 200): String =
        raw.lineSequence()
            .filter { line ->
                val columns = line.trim().split(WHITESPACE, limit = 5)
                val third = columns.getOrNull(2)
                val hasZone = third?.startsWith('+') == true || third?.startsWith('-') == true
                columns.getOrNull(if (hasZone) 3 else 2) == pid.toString()
            }
            .toList().takeLast(maxLines).joinToString("\n")

    private val WHITESPACE = Regex("\\s+")

    private fun savedFiles(dir: File, since: Long, kind: String) = dir.listFiles().orEmpty().mapNotNull { file ->
        val match = evidence.matchEntire(file.name) ?: return@mapNotNull null
        val at = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
        if (match.groupValues[1] == kind && at >= since) file to at else null
    }.sortedByDescending { it.second }

    internal fun prune(dir: File, since: Long) {
        val files = dir.listFiles().orEmpty()
        for (file in files) {
            val at = evidence.matchEntire(file.name)?.groupValues?.get(2)?.toLongOrNull()
                ?: if (file.name.startsWith("engine.log.") || file.name.startsWith(".clean-")) file.lastModified() else continue
            if (at < since) file.delete()
        }
        // Binary traces are optional and can dwarf all text evidence in a crash loop.
        var bytes = 0L
        for (file in files.filter { it.name.startsWith("tombstone-") && it.extension == "pb" }.sortedByDescending { it.name }) {
            bytes += file.length()
            if (bytes > 16L * 1024 * 1024) file.delete()
        }
    }

    /** UTF-8 runs of printable characters (≥ 6), which in a tombstone carry cause, abort message and frame names. */
    internal fun printableStrings(bytes: ByteArray): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        fun flush() { if (cur.length >= 6) out += cur.toString(); cur.setLength(0) }
        for (b in bytes) {
            val c = b.toInt() and 0xff
            if (c in 0x20..0x7e) cur.append(c.toChar()) else flush()
        }
        flush()
        return out.distinct()
    }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_CRASH -> "CRASH (Java)"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        else -> "reason $r"
    }
}
