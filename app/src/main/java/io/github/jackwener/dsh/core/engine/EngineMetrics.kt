package io.github.jackwener.dsh.core.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import io.github.jackwener.dsh.core.session.Usage
import java.util.Locale
import kotlin.time.TimeSource

internal class EngineMetrics(private val clock: TimeSource = TimeSource.Monotonic) {
    companion object {
        val shared = EngineMetrics()
    }

    data class Memory(val appPssKiB: Int? = null, val enginePssKiB: Int? = null)

    data class Snapshot(
        val generation: Int = 0,
        val startupMillis: Long? = null,
        val firstSendMillis: Long? = null,
        val linuxStarts: Long = 0,
        val firstLinuxStartMillis: Long? = null,
        val lastLinuxStartMillis: Long? = null,
        val usage: Usage = Usage(),
        val memory: Memory = Memory(),
    ) {
        fun summary(): String = buildString {
            append("engine_gen=${generation.takeIf { it > 0 } ?: "na"}")
            append(" startup_ms=${startupMillis ?: "na"} first_send_ms=${firstSendMillis ?: "na"}")
            append(" linux_starts=$linuxStarts linux_first_ms=${firstLinuxStartMillis ?: "na"}")
            append(" linux_last_ms=${lastLinuxStartMillis ?: "na"}")
            append(" app_pss_kib=${memory.appPssKiB?.takeIf { it > 0 } ?: "na"}")
            append(" engine_pss_kib=${memory.enginePssKiB?.takeIf { it > 0 } ?: "na"}")
            append(" cache_read_tokens=${usage.cacheRead.takeIf { usage.cacheReported } ?: "na"}")
            append(" cache_reported_input_tokens=${usage.cacheReportedInput.takeIf { usage.cacheReported } ?: "na"}")
            append(" cache_hit_pct=${usage.cacheHitRate?.let { String.format(Locale.ROOT, "%.2f", it * 100) } ?: "na"}")
            append(" cache_missing_reports=${usage.missingCacheReports}")
        }
    }

    private var current = Snapshot()

    @Synchronized
    fun recordStartup(generation: Int, startupMillis: Long) {
        if (generation <= current.generation || startupMillis < 0) return
        current = Snapshot(generation, startupMillis)
    }

    fun beginSend(): (generation: Int) -> Unit {
        val start = clock.markNow()
        return { generation ->
            val elapsed = start.elapsedNow().inWholeMilliseconds
            synchronized(this) {
                if (generation > 0 && generation == current.generation && current.firstSendMillis == null) {
                    current = current.copy(firstSendMillis = elapsed)
                }
            }
        }
    }

    fun beginLinuxStart(): () -> Unit {
        val generation = synchronized(this) { current.generation }
        val start = clock.markNow()
        var ready = false
        return {
            val elapsed = start.elapsedNow().inWholeMilliseconds
            synchronized(this) {
                if (!ready && generation > 0 && generation == current.generation) {
                    ready = true
                    current = current.copy(
                        linuxStarts = current.linuxStarts + 1,
                        firstLinuxStartMillis = current.firstLinuxStartMillis ?: elapsed,
                        lastLinuxStartMillis = elapsed,
                    )
                }
            }
        }
    }

    @Synchronized
    fun recordUsage(generation: Int, usage: Usage?) {
        if (generation <= 0 || generation != current.generation) return
        val total = current.usage
        val sample = usage?.takeIf {
            it.cacheRead in 0..it.cacheReportedInput && it.cacheReportedInput <= Long.MAX_VALUE - total.cacheReportedInput
        } ?: Usage(missingCacheReports = 1)
        current = current.copy(usage = total + sample)
    }

    fun snapshot(readMemory: () -> Memory = { Memory() }): Snapshot {
        val before = synchronized(this) { current }
        val memory = try { readMemory() } catch (_: RuntimeException) { Memory() }
        return synchronized(this) {
            if (current.generation == before.generation) current.copy(memory = memory) else current
        }
    }

    fun summary(context: Context): String = snapshot {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return@snapshot Memory()
        val appPid = Process.myPid()
        val enginePid = manager.runningAppProcesses?.firstOrNull {
            it.uid == Process.myUid() && it.processName == context.packageName + ":engine" && it.pid != appPid
        }?.pid
        val pids = if (enginePid == null) intArrayOf(appPid) else intArrayOf(appPid, enginePid)
        val info = manager.getProcessMemoryInfo(pids)
        Memory(info.getOrNull(0)?.totalPss, info.getOrNull(1)?.totalPss)
    }.summary()
}
