package io.github.jackwener.dsh.core.engine

import io.github.jackwener.dsh.core.diagnostics.Redactor
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Crash evidence for the `:engine` process (review §12):
 *  - `files/logs/engine.log` is Node's stderr for the current run; each start rotates the previous
 *    runs to `engine.log.1` … `engine.log.3` (oldest dropped), so the log of a crashed run survives.
 *  - On every `:main` start and after each unexpected engine exit, [collectExitInfo] reads
 *    ActivityManager#getHistoricalProcessExitReasons for `:engine` (Android 11+) and stores each new
 *    record as `exit-<time>.txt`; for REASON_CRASH_NATIVE the tombstone (protobuf, Android 12+) is
 *    saved raw as `tombstone-<time>.pb` (decode with `pbtombstone` / ndk-stack) and its readable
 *    strings (cause, abort message, frames) are appended to the text record. The last 3 are kept.
 * Doctor / About shows the latest record and the log tail.
 */
object EngineDiagnostics {
    private const val TAG = "EngineDiagnostics"
    private const val KEEP_LOGS = 3
    private const val KEEP_EXITS = 3

    fun logsDir(context: Context) = File(context.filesDir, "logs").apply { mkdirs() }
    fun currentLog(context: Context) = File(logsDir(context), "engine.log")

    /** Runs in `:engine` before Node starts: engine.log → .1 → .2 → .3. Returns the fresh log file. */
    fun rotateLogs(context: Context): File {
        val dir = logsDir(context)
        File(dir, "engine.log.$KEEP_LOGS").delete()
        for (i in KEEP_LOGS - 1 downTo 1) File(dir, "engine.log.$i").takeIf { it.exists() }?.renameTo(File(dir, "engine.log.${i + 1}"))
        currentLog(context).takeIf { it.exists() }?.renameTo(File(dir, "engine.log.1"))
        return currentLog(context)
    }

    /** Tail of the newest non-empty engine log (current run, else the previous one). */
    fun logTail(context: Context, chars: Int): String? = runCatching {
        listOf(currentLog(context), File(logsDir(context), "engine.log.1"))
            .firstOrNull { it.exists() && it.length() > 0 }?.readText()?.let { Redactor.redactTail(it, chars) }?.trim()?.takeIf { it.isNotBlank() }
    }.getOrNull()

    // Rotation on restart moves the log that explains the interruption into engine.log.1.
    internal fun exportLogs(context: Context, bytesPerRun: Int): String {
        val dir = logsDir(context)
        return listOf("engine.log", "engine.log.1").mapNotNull { name ->
            val file = File(dir, name)
            val tail = EngineRunJournal.readTail(file, bytesPerRun) ?: return@mapNotNull null
            "$name (modified ${java.time.Instant.ofEpochMilli(file.lastModified())})\n$tail"
        }.joinToString("\n\n")
    }

    data class ExitRecord(val time: Long, val summary: String, val file: File)

    /** Newest saved exit records first. */
    fun exitRecords(context: Context): List<ExitRecord> =
        logsDir(context).listFiles { f -> f.name.startsWith("exit-") && f.name.endsWith(".txt") }.orEmpty()
            .sortedByDescending { it.name }
            .map { f -> ExitRecord(f.name.removePrefix("exit-").removeSuffix(".txt").toLongOrNull() ?: f.lastModified(), f.useLines { it.firstOrNull() } ?: "", f) }

    // An engine-only exit may be unrelated to a stale running flag from the previous app process.
    internal fun lastPermissionExit(context: Context): Long? {
        if (Build.VERSION.SDK_INT < 30) return null
        return runCatching {
            val main = context.packageName
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(main, 0, 32)
                .firstOrNull { it.processName == main }
                ?.takeIf { it.reason == ApplicationExitInfo.REASON_PERMISSION_CHANGE }?.timestamp
        }.getOrNull()
    }

    /** Read on explicit export only; never add UI exits to the engine's recovery history. */
    @androidx.annotation.RequiresApi(30)
    internal fun appExitReport(context: Context): String? = runCatching {
        val main = context.packageName
        val engine = "$main:engine"
        val manager = context.getSystemService(ActivityManager::class.java)
        val exits = manager.getHistoricalProcessExitReasons(main, 0, 32)
        val mainExits = exits.filter { it.processName == main }.take(KEEP_EXITS)
        val engineExits = exits.filter { it.processName == engine }.take(KEEP_EXITS)
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US)
        val crash = mainExits.firstOrNull { it.reason == ApplicationExitInfo.REASON_CRASH }
        buildString {
            listOf(main to mainExits, engine to engineExits).forEach { (process, records) ->
                appendLine(process)
                if (records.isEmpty()) appendLine("  (no recorded exits)")
                records.forEach { info ->
                    appendLine("  ${time.format(Date(info.timestamp))}  ${reasonName(info.reason)} " +
                        "(reason=${info.reason}, status=${info.status}, pid=${info.pid}, importance=${info.importance})")
                    info.description?.takeIf { it.isNotBlank() }?.let {
                        appendLine("    " + Redactor.redact(it).take(300))
                    }
                }
            }
            if (crash != null) {
                appendLine("Main process Java crash (pid=${crash.pid}):")
                val stack = mainCrashLog(crash.pid, main)
                appendLine(stack.ifEmpty { "  (no matching crash stack available)" })
            }
        }
    }.onFailure { Log.w(TAG, "app exit report unavailable", it) }.getOrNull()

    private fun mainCrashLog(pid: Int, processName: String): String = runCatching {
        val process = ProcessBuilder("logcat", "-b", "crash", "-d", "-t", "400", "-v", "threadtime", "AndroidRuntime:E", "*:S")
            .redirectErrorStream(true).start()
        val raw = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor()
        val crash = filterLogcatForPid(raw, pid, 400).substringAfterLast("FATAL EXCEPTION:", "")
        val processHeader = "Process: $processName, PID: $pid"
        if (crash.lineSequence().drop(1).firstOrNull()?.substringAfter("AndroidRuntime:")?.trim() != processHeader) ""
        else Redactor.redact("FATAL EXCEPTION:$crash").lineSequence().take(48).joinToString("\n") { it.take(400) }
    }.getOrDefault("")

    /**
     * Imports `:engine` exit reasons recorded by the system since the last call. Safe to call from
     * any thread. Returns how many of them were native crashes (SIGSEGV / SIGBUS / SIGILL: what a
     * V8 JIT fault looks like, #66).
     */
    @Synchronized fun collectExitInfo(context: Context): Int {
        if (Build.VERSION.SDK_INT < 30) return 0
        return runCatching {
            val am = context.getSystemService(ActivityManager::class.java)
            val dir = logsDir(context)
            val marker = File(dir, ".exit-seen")
            val seen = marker.takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull() ?: 0L
            val engine = context.packageName + ":engine"
            val fresh = am.getHistoricalProcessExitReasons(context.packageName, 0, 16)
                .filter { it.processName == engine && it.timestamp > seen }
                .sortedBy { it.timestamp }
            val crashes = fresh.filter { save(dir, it) && isNativeCrash(it.reason, it.status) }.map { it.timestamp }
            if (crashes.isNotEmpty()) {
                val times = mergeCrashTimes(readCrashTimes(dir), crashes)
                File(dir, ".native-crashes").writeText(times.joinToString("\n"))
            }
            fresh.maxOfOrNull { it.timestamp }?.let { marker.writeText(it.toString()) }
            prune(dir)
            crashes.size
        }.onFailure { Log.w(TAG, "exit info unavailable", it) }.getOrDefault(0)
    }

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
    private fun save(dir: File, info: ApplicationExitInfo): Boolean {
        val ts = info.timestamp
        val reason = reasonName(info.reason)
        // User/app-initiated exits (our own idle shutdown kills the process) are not crashes.
        if (info.reason == ApplicationExitInfo.REASON_EXIT_SELF && info.status == 0) return false
        if (info.reason == ApplicationExitInfo.REASON_USER_REQUESTED) return false
        // EngineService kills its own process after Node exits normally; it leaves this marker first.
        File(dir, ".clean-${info.pid}").let { if (it.exists()) { it.delete(); return false } }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ts))
        val text = StringBuilder()
        text.append("$time  $reason").append(if (info.reason == ApplicationExitInfo.REASON_SIGNALED || info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) " (signal ${info.status})" else " (status ${info.status})")
        info.description?.let { text.append(" — ").append(it) }
        text.append('\n')
        text.append("pid=${info.pid} importance=${info.importance} pss=${info.pss}kB rss=${info.rss}kB\n")
        val trace = runCatching { info.traceInputStream?.use { it.readBytes() } }.getOrNull()
        if (trace != null && trace.isNotEmpty()) {
            if (info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                File(dir, "tombstone-$ts.pb").writeBytes(trace)
                text.append("\ntombstone-$ts.pb (protobuf; decode with pbtombstone or ndk-stack). Readable strings:\n")
                printableStrings(trace).take(120).forEach { text.append(it).append('\n') }
            } else {
                text.append('\n').append(Redactor.redact(String(trace, Charsets.UTF_8)).take(64_000))
            }
        }
        if (trace == null || trace.isEmpty()) {
            // A SIGSEGV that never reached the tombstone writer leaves nothing to decode (#66):
            // the threadtime crash/main buffers are then the only evidence of where it died.
            val crashLog = Redactor.redact(crashSlice(info.pid))
            if (crashLog.isEmpty()) {
                text.append("\nno system trace and no logcat lines for pid ").append(info.pid).append('\n')
            } else {
                File(dir, "logcat-$ts.txt").writeText(crashLog)
                text.append("\nno system trace; logcat-$ts.txt:")
                crashLog.lineSequence().take(20).forEach { text.append("\n  ").append(it) }
                text.append('\n')
            }
        }
        val safeText = Redactor.redact(text.toString())
        File(dir, "exit-$ts.txt").writeText(safeText)
        Log.w(TAG, "engine exit recorded: " + safeText.lineSequence().first())
        return true
    }


    /** `logcat -d` crash + main buffers, filtered to one (already dead) pid. Best effort, bounded. */
    private fun crashSlice(pid: Int): String = runCatching {
        val process = ProcessBuilder("logcat", "-b", "crash", "-b", "main", "-d", "-v", "threadtime")
            .redirectErrorStream(true).start()
        val raw = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor()
        filterLogcatForPid(raw, pid)
    }.onFailure { Log.w(TAG, "logcat slice unavailable", it) }.getOrDefault("")

    /**
     * The lines `logcat -v threadtime` logged for [pid], last [maxLines] kept. threadtime is
     * `MM-DD HH:MM:SS.mmm PID TID LEVEL TAG: message`, so the third whitespace-separated column is
     * the pid; `--pid` cannot be used because the process is already gone by the time we read.
     */
    internal fun filterLogcatForPid(raw: String, pid: Int, maxLines: Int = 200): String =
        raw.lineSequence()
            .filter { line -> line.trim().split(WHITESPACE).getOrNull(2) == pid.toString() }
            .toList().takeLast(maxLines).joinToString("\n")

    private val WHITESPACE = Regex("\\s+")

    private fun prune(dir: File) {
        listOf("exit-" to ".txt", "tombstone-" to ".pb", "logcat-" to ".txt").forEach { (prefix, suffix) ->
            dir.listFiles { f -> f.name.startsWith(prefix) && f.name.endsWith(suffix) }.orEmpty()
                .sortedByDescending { it.name }.drop(KEEP_EXITS).forEach { it.delete() }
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
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        else -> "reason $r"
    }
}
