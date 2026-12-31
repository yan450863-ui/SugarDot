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
    @Test fun permissionExitMustBeTheLatestMainProcessExit() {
        val context = RuntimeEnvironment.getApplication()
        val manager = shadowOf(context.getSystemService(ActivityManager::class.java))
        fun exit(name: String, at: Long, reason: Int) = manager.addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder().setProcessName(name).setTimestamp(at).setReason(reason).build())
        exit(context.packageName + ":engine", 1L, ApplicationExitInfo.REASON_PERMISSION_CHANGE)
        assertNull(EngineDiagnostics.lastPermissionExit(context))
        exit(context.packageName, 2L, ApplicationExitInfo.REASON_PERMISSION_CHANGE)
        assertEquals(2L, EngineDiagnostics.lastPermissionExit(context))
        exit(context.packageName, 3L, ApplicationExitInfo.REASON_EXIT_SELF)
        assertNull(EngineDiagnostics.lastPermissionExit(context))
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
