package io.github.jackwener.dsh.core.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import io.github.jackwener.dsh.core.engine.EngineDiagnostics
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class DiagnosticFileTest {
    @Test fun onlyLatestMainExitExplainsInterruptedTurn() {
        val context = RuntimeEnvironment.getApplication()
        val manager = shadowOf(context.getSystemService(ActivityManager::class.java))
        fun exit(name: String, at: Long, reason: Int) = manager.addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder().setProcessName(name).setTimestamp(at).setReason(reason).build())
        exit(context.packageName + ":engine", 1L, ApplicationExitInfo.REASON_PERMISSION_CHANGE)
        assertNull(EngineDiagnostics.lastMainExit(context))
        exit(context.packageName, 2L, ApplicationExitInfo.REASON_PERMISSION_CHANGE)
        assertEquals(EngineDiagnostics.MainExit(2L, "PERMISSION_CHANGE"), EngineDiagnostics.lastMainExit(context))
        exit(context.packageName, 3L, ApplicationExitInfo.REASON_PACKAGE_UPDATED)
        assertEquals(EngineDiagnostics.MainExit(3L, "PACKAGE_UPDATED"), EngineDiagnostics.lastMainExit(context))
        exit(context.packageName, 4L, ApplicationExitInfo.REASON_EXIT_SELF)
        assertNull(EngineDiagnostics.lastMainExit(context))
    }

    @Test fun retainsBothProcessesForOneDayAndIgnoresDuplicateImports() {
        val context = RuntimeEnvironment.getApplication()
        val dir = EngineDiagnostics.logsDir(context)
        val manager = shadowOf(context.getSystemService(ActivityManager::class.java))
        val now = System.currentTimeMillis()
        val old = now - EngineDiagnostics.DAY_MS - 1
        fun exit(name: String, at: Long, reason: Int) = manager.addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder().setProcessName(name).setTimestamp(at).setReason(reason).build())
        exit(context.packageName, now, ApplicationExitInfo.REASON_CRASH)
        exit(context.packageName, old, ApplicationExitInfo.REASON_ANR)
        repeat(5) { exit(context.packageName + ":engine", now - it * 1000, ApplicationExitInfo.REASON_PERMISSION_CHANGE) }
        val expired = listOf("exit-$old.txt", "app-exit-$old.txt", "logcat-$old.txt", "tombstone-$old.pb", "errors-$old.txt")
        expired.forEach { File(dir, it).writeText("expired") }
        File(dir, "tombstone-$now.pb").writeText("binary")
        assertEquals(0, EngineDiagnostics.collectExitInfo(context))
        val report = EngineDiagnostics.appExitReport(context)
        assertEquals(5, EngineDiagnostics.exitRecords(context).size)
        assertEquals(5, Regex("PERMISSION_CHANGE").findAll(report).count())
        assertTrue(report.contains("CRASH (Java)"))
        assertFalse(report.contains("expired") || report.contains("ANR") || report.contains("binary"))
        assertTrue(expired.none { File(dir, it).exists() })
        assertTrue(File(dir, "tombstone-$now.pb").exists())
    }

    @Test fun filtersAndRedactsSystemErrorsEvenWhenAndroidHasDroppedThem() {
        val dir = EngineDiagnostics.logsDir(RuntimeEnvironment.getApplication())
        val at = java.time.Instant.parse("2026-12-31T23:59:59.100Z").toEpochMilli()
        val line = "2026-12-31 23:59:59.100  1234  1234 E AndroidRuntime: password=CANARY"
        val safe = EngineDiagnostics.updateErrors(dir, "$line\n$line", at)
        assertTrue(safe.contains("password=<redacted>"))
        assertFalse(File(dir, "system-errors.txt").readText().contains("CANARY"))
        assertEquals(1, safe.lines().size)
        assertEquals(safe, EngineDiagnostics.updateErrors(dir, "", at))
        assertEquals("", EngineDiagnostics.updateErrors(dir, line, at + 1))
        assertFalse(File(dir, "system-errors.txt").exists())
    }

    @Test fun publishesRedactedTurnAndRemovesFailedDownload() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.cacheDir, "test-export.txt")
        var pending = false
        var reject = false
        val downloads = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "text/plain"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?) = null
            override fun insert(uri: Uri, values: ContentValues?): Uri {
                assertEquals(MediaStore.Downloads.EXTERNAL_CONTENT_URI, uri)
                assertEquals("Download/DSH-Android", values?.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
                pending = values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 1
                return Uri.withAppendedPath(uri, "42")
            }
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                check(pending)
                if (reject) throw java.io.FileNotFoundException()
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_WRITE_ONLY)
            }
            override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
                pending = values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) != 0
                return 1
            }
            override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
                pending = false
                return 1
            }
        }
        downloads.attachInfo(context, android.content.pm.ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", downloads)
        EngineDiagnostics.currentLog(context).writeText("exit status 1\nAuthorization: Bearer CANARY")
        EngineDiagnostics.rotateLogs(context).writeText("restarted\npassword=CANARY")
        val path = DiagnosticsExport.export(context, "SD-E102")
        assertTrue(path.startsWith("Download/DSH-Android/dsh-diagnostics-"))
        assertFalse(pending)
        val text = file.readText()
        assertTrue(text.contains("SD-E102") && text.contains("exit status 1") && text.contains("Android process exits"))
        assertTrue(text.contains("engine.log.1") && text.contains("restarted"))
        assertFalse(text.contains("CANARY"))
        reject = true
        assertTrue(runCatching { DiagnosticsExport.export(context, "test") }.isFailure)
        assertFalse(pending)
    }
}
