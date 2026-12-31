package io.github.jackwener.dsh.core.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class EngineRunJournalTest {
    @Test fun malformedExitDiagnosticsCannotInterruptSessionRecoveryOrTurnIntoSuccess() {
        val context = RuntimeEnvironment.getApplication()
        val id = EngineRunJournal.newId()
        EngineRunJournal.record(context, id, EngineRunJournal.Phase.Starting)
        val exit = File(EngineDiagnostics.logsDir(context), "engine-runs/$id/ChildExited.json")
        for (value in listOf("null", "false", "{}", "\"unknown\"", "1.5", "4294967296", "\"0\"")) {
            exit.writeText("""{"phase":"ChildExited","exitCode":$value}""")
            assertNull(EngineRunJournal.exitCode(context, id))
        }
        exit.writeText("""{"phase":"TransportLost","exitCode":0}""")
        assertNull(EngineRunJournal.exitCode(context, id))
        exit.writeText("{\"phase\":")
        assertNull(EngineRunJournal.exitCode(context, id))
        // Each process reports ChildExited only once. A later engine owns a different run ID.
        val next = EngineRunJournal.newId()
        EngineRunJournal.record(context, next, EngineRunJournal.Phase.TransportLost, "sdk_connection_closed")
        EngineRunJournal.record(context, next, EngineRunJournal.Phase.ChildExited, "child_completed", 0)
        assertEquals(0, EngineRunJournal.exitCode(context, next))
        assertNull(EngineRunJournal.exitCode(context, id))
    }

    @Test fun keepsErrorsAcrossManyRestartsAndPrunesOnlyExpiredEvents() {
        val context = RuntimeEnvironment.getApplication()
        val id = EngineRunJournal.newId()
        EngineRunJournal.record(context, id, EngineRunJournal.Phase.Starting)
        val start = File(EngineDiagnostics.logsDir(context), "engine-runs/$id/Starting.json")
        val old = System.currentTimeMillis() - EngineDiagnostics.DAY_MS - 1000
        start.writeText("""{"phase":"Starting","at":$old,"reason":"expired"}""")
        start.setLastModified(old)
        EngineRunJournal.record(context, id, EngineRunJournal.Phase.TransportLost, "recent_disconnect")
        EngineDiagnostics.currentLog(context).writeText("fatal engine error password=CANARY")
        repeat(10) {
            EngineRunJournal.record(context, EngineRunJournal.newId(), EngineRunJournal.Phase.Starting)
            EngineDiagnostics.rotateLogs(context).writeText("restart $it")
        }
        val report = requireNotNull(EngineRunJournal.report(context))
        assertTrue(report.contains("recent_disconnect"))
        assertFalse(start.exists() || report.contains("expired"))
        val logs = EngineDiagnostics.exportLogs(context, 4096)
        assertTrue(logs.contains("fatal engine error"))
        assertFalse(logs.contains("CANARY"))
    }

    @Test fun recordsChildExitForItsOwnRunAndMasksLogTail() {
        val context = RuntimeEnvironment.getApplication()
        val id = EngineRunJournal.newId()
        val newId = EngineRunJournal.newId()
        val privateValue = "demo" + "-private-fixture"
        val stderr = File(context.cacheDir, "journal-stderr.log").apply {
            writeText("old line\n".repeat(550) + "password=$privateValue\nlast diagnostic\n")
        }
        EngineRunJournal.record(context, id, EngineRunJournal.Phase.Starting)
        EngineRunJournal.record(context, id, EngineRunJournal.Phase.ChildExited, "child_failed", 47, stderr)
        EngineRunJournal.record(context, newId, EngineRunJournal.Phase.Starting)
        EngineRunJournal.record(context, newId, EngineRunJournal.Phase.StartFailed, "startup_timeout:binding")

        assertEquals(47, EngineRunJournal.exitCode(context, id))
        assertNull(EngineRunJournal.exitCode(context, newId))
        val report = requireNotNull(EngineRunJournal.report(context))
        assertTrue(report.contains("startup_timeout:binding"))
        assertTrue(report.contains("child_failed · exit=47"))
        assertTrue(report.contains("last diagnostic"))
        assertTrue(report.contains("password=<redacted>"))
        assertFalse(report.contains(privateValue))
    }
}
