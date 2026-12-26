package io.github.jackwener.dsh.core.ecosystem

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class DownloadReconciliationTest {
    private val original = BackgroundDownload("local", "submission",
        io.github.jackwener.dsh.core.workspace.WorkspaceBinding("chat", null, "/private"), "turn",
        "https://example.org/report.pdf", "report.pdf", phase = DownloadPhase.Uncertain)

    @Test fun unknownAdmissionIsNeverReplayedByStatusOrManualCheck() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val journal = java.io.File(context.noBackupFilesDir, "background-downloads.json")
        journal.writeText(kotlinx.serialization.json.Json.encodeToString(listOf(original)))
        val reader = downloads()
        assertNull(reader.status("different-chat", original.id))
        reader.retry(original.id)
        val snapshot = requireNotNull(reader.status("chat", original.id))
        assertEquals("uncertain", snapshot.getString("status"))
        assertTrue(snapshot.getString("nextAction").contains("Do not submit"))
        assertEquals(original, reader.tasks.value.single())
    }

    @Test fun onlyAcceptedTasksWithHostIdCanResumePolling() {
        assertFalse(original.canReconcile)
        val admitted = original.copy(taskId = "f6000e2f-a0a4-4010-9509-cc509a274d17")
        assertTrue(admitted.canReconcile)
        assertTrue(admitted.copy(phase = DownloadPhase.AuthorizationRequired).canReconcile)
        assertFalse(admitted.copy(phase = DownloadPhase.Failed).canReconcile)
        assertFalse(admitted.copy(phase = DownloadPhase.Complete).canReconcile)
        for (code in listOf("BUSY", "UNAUTHORIZED", "REQUEST_CONFLICT", "INTERRUPTED", "INTERNAL_ERROR")) {
            val failure = assertThrows(BackgroundDownloads.DownloadState::class.java) {
                downloads().taskSnapshot(JSONObject().put("code", code), admitted = true)
            }
            assertEquals(DownloadPhase.Uncertain, failure.phase)
            assertTrue(failure.message!!.contains(code))
        }
    }

    private fun downloads(): BackgroundDownloads {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return BackgroundDownloads(context, JianDownloadClient(context, EcosystemActivityResults(), MultiAppAccess(context)), WorkspaceRepository(context))
    }

    @Test fun `a missing task remains uncertain and names the real host error`() {
        val failure = assertThrows(BackgroundDownloads.DownloadState::class.java) {
            downloads().taskSnapshot(JSONObject("""{"code":"TASK_NOT_FOUND"}"""), admitted = true)
        }
        assertEquals(DownloadPhase.Uncertain, failure.phase)
        assertTrue(failure.message!!.contains("TASK_NOT_FOUND"))
        assertFalse(failure.message!!.contains("模块"))
    }

    @Test fun `authorization expiry disabled links and malformed receipts stay distinct`() {
        val reader = downloads()
        val auth = assertThrows(BackgroundDownloads.DownloadState::class.java) {
            reader.taskSnapshot(JSONObject("""{"code":"AUTHORIZATION_REQUIRED"}"""), admitted = true)
        }
        assertEquals(DownloadPhase.AuthorizationRequired, auth.phase)
        val disabled = assertThrows(BackgroundDownloads.DownloadState::class.java) {
            reader.taskSnapshot(JSONObject("""{"code":"LINK_DISABLED"}"""))
        }
        assertEquals(DownloadPhase.Uncertain, disabled.phase)
        assertTrue(disabled.message!!.contains("联通已关闭"))
        val malformed = assertThrows(BackgroundDownloads.DownloadState::class.java) {
            reader.taskSnapshot(JSONObject("""{"code":"OK","task":{"capabilityId":"another-capability"}}"""))
        }
        assertEquals(DownloadPhase.Uncertain, malformed.phase)
    }
}
