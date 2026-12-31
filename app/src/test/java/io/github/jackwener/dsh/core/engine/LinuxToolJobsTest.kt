package io.github.jackwener.dsh.core.engine

import io.github.jackwener.dsh.core.capability.Content
import io.github.jackwener.dsh.core.capability.str
import io.github.jackwener.dsh.core.capability.tools.LinuxExecArgs
import io.github.jackwener.dsh.core.capability.tools.joinUntilSteer
import io.github.jackwener.dsh.core.capability.tools.linuxTaskId
import io.github.jackwener.dsh.core.capability.tools.receipt
import io.github.jackwener.dsh.core.capability.tools.stream
import io.github.jackwener.dsh.core.session.LoggedEvent
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.SteerMessage
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LinuxToolJobsTest {
    @get:Rule val folder = TemporaryFolder()
    private val workspace by lazy { LinuxToolWorkspace.resolve(folder.root, null, null) }

    private class Child(stdout: String = "", stderr: String = "", val exit: Int = 0, running: Boolean = false) : Process() {
        val alive = CountDownLatch(if (running) 1 else 0)
        val stdin = ByteArrayOutputStream()
        private val out = stdout.byteInputStream()
        private val err = stderr.byteInputStream()
        override fun getOutputStream() = stdin
        override fun getInputStream() = out
        override fun getErrorStream() = err
        override fun waitFor(): Int { alive.await(); return exit }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = alive.await(timeout, unit)
        override fun exitValue(): Int = if (alive.count == 0L) exit else throw IllegalThreadStateException()
        override fun destroy() = alive.countDown()
        fun started() = LinuxEngineLauncher.Started(this, Int.MAX_VALUE)
    }

    @After fun noProcessLeaks() { assertEquals(0, LinuxToolsLifecycle.active.value) }

    @Test fun dismissalSurvivesConcurrentCallsAndDoesNotReplayWhenInstalled() = runBlocking<Unit> {
        var installed = false
        val requests = AtomicInteger()
        val launches = AtomicInteger()
        val jobs = LinuxToolJobs({ folder.root.takeIf { installed } }, {
            requests.incrementAndGet()
            LinuxExtension.requestInstall()
        }, { _, _, _ -> launches.incrementAndGet(); Child().started() })
        suspend fun attempt(session: String, task: Long, call: String) =
            jobs.execute(session, task, call, workspace, "git --version", 5000, true) { true }
        LinuxExtension.dismiss()
        try {
            val first = attempt("a", 1, "first")
            assertEquals("not_executed", first.result.status)
            assertEquals("linux_not_installed", first.receipt(0, 64, true).errorCode)
            assertEquals(LinuxExtension.Request.Install, LinuxExtension.request.value)
            LinuxExtension.dismiss()
            (1..3).map { n -> async { attempt("a", 1, "retry$n") } }.awaitAll()
            assertNull(LinuxExtension.request.value)
            assertEquals(1, requests.get())
            attempt("a", 2, "next")
            attempt("b", 1, "first")
            assertEquals(3, requests.get())
            installed = true
            assertTrue(runCatching { attempt("a", 1, "first") }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(0, launches.get())
            attempt("a", 3, "new-request").worker.join()
            assertEquals(1, launches.get())
        } finally { LinuxExtension.dismiss() }
    }

    @Test fun acceptedSteerReleasesPollWithoutCancellingJob() = runBlocking {
        val job = CompletableDeferred<Unit>()
        val live = MutableStateFlow(SessionLive("s", running = true).withSteer(SteerMessage("id", "wait")))
        val poll = launch { job.joinUntilSteer(live) }
        kotlinx.coroutines.yield()
        assertTrue(poll.isActive)
        live.value = live.value.steerAccepted("id", "msg")
        withTimeout(2000) { poll.join() }
        assertTrue(job.isActive)
        job.complete(Unit)
        live.value = SessionLive("s")
        withTimeout(2000) { job.joinUntilSteer(live) }
    }

    @Test fun taskKeyIgnoresSteersAndRecoveryButChangesOnNextUserTurn() {
        fun event(seq: Long, text: String? = null) = LoggedEvent(seq, if (text == null) "turn/start" else "user/message", seq,
            buildJsonObject { if (text != null) { putJsonObject("source") { put("kind", "user") }; put("content", text) } })
        val steered = listOf(event(10), event(11, "测试"), event(12, "继续"))
        val recovered = steered + listOf(event(14), event(15, "[DSH] continue"), event(16, "插话"))
        assertEquals(10L, linuxTaskId(steered))
        assertEquals(10L, linuxTaskId(recovered))
        assertEquals(17L, linuxTaskId(recovered + listOf(event(17), event(18, "新任务"))))
    }

    @Test fun permissionChangeAndStartupFailureNeverReportSuccessOrLeakALease() = runBlocking<Unit> {
        val jobs = LinuxToolJobs({ folder.root }, { error("not missing") }, { _, _, _ -> throw IOException("start failed") })
        val denied = jobs.execute("a", 1, "deny", workspace, "pwd", 5000, false) { false }
        assertEquals("not_authorized", denied.result.error)
        val failure = jobs.execute("a", 1, "fail", workspace, "pwd", 5000, true) { true }
        assertEquals("linux_failed", failure.result.error)
        assertFalse(failure.receipt(0, 100, execution = true).ok)
    }

    @Test fun gateCoversInstalledRootLookupAndProcessExitAndMeasuresOnlyReadiness() = runBlocking<Unit> {
        val metrics = EngineMetrics.shared
        metrics.recordStartup(metrics.snapshot().generation + 1, 0)
        val child = Child("hello", "problem", 7)
        val jobs = LinuxToolJobs({
            assertEquals(1, LinuxToolsLifecycle.active.value)
            assertThrows(LinuxToolsBusyException::class.java) { LinuxToolsLifecycle.whileIdle { error("unsafe") } }
            folder.root
        }, { error("not missing") }, { _, _, command ->
            assertEquals("git --version", command)
            assertEquals(0L, metrics.snapshot().linuxStarts)
            child.started()
        })
        val entry = jobs.execute("a", 1, "read", workspace, "git --version", 5000, false) { true }
        assertEquals(1L, metrics.snapshot().linuxStarts)
        val receipt = entry.receipt(0, 20, execution = true)
        assertEquals("linux_exit", receipt.errorCode)
        val json = Json.parseToJsonElement((receipt.content.single() as Content.Text).text).jsonObject
        assertEquals("7", json.str("exit_code"))
        assertEquals("hello", json.str("stdout"))
        assertEquals("problem", json.str("stderr"))
        assertEquals(0, LinuxToolsLifecycle.whileIdle { child.stdin.size() })
    }

    @Test fun backgroundStreamsChunksWhileRunningAndFinishesWithASessionScopedReceipt() = runBlocking<Unit> {
        val child = Child("a".repeat(20_000), running = true)
        val jobs = LinuxToolJobs({ folder.root }, {}, { _, _, _ -> child.started() }, retentionMs = 150)
        val entry = jobs.execute("a", 1, "bg", workspace, "pwd", 10_000, true) { true }
        val chunks = mutableListOf<JsonObject>()
        val first = CompletableDeferred<Unit>()
        val stream = launch { entry.stream { chunks += it; first.complete(Unit) } }
        try {
            withTimeout(3_000) { first.await() }
            assertEquals("running", chunks.first().str("status"))
            assertEquals(1, LinuxToolsLifecycle.active.value)
            assertNull(jobs.find("b", entry.id))
            jobs.cancel("b", "bg")
            assertTrue(child.isAlive)
        } finally { child.destroy(); entry.worker.join() }
        withTimeout(3_000) { stream.join() }
        assertEquals("exited", chunks.last().str("status"))
        assertTrue(chunks.all { it.str("sessionId") == "a" && it.str("callId") == "bg" && it.str("job_id") == entry.id })
        assertTrue(chunks.zipWithNext().all { (a, b) -> a.str("next_offset") == b.str("offset") })
        assertEquals(20_000, chunks.sumOf { it.str("stdout")!!.length })
        withTimeout(3_000) { while (jobs.find("a", entry.id) != null) delay(20) }
    }

    @Test fun timeoutAndCancellationReapBeforeMaintenanceCanProceed() = runBlocking<Unit> {
        val child = Child(running = true)
        val jobs = LinuxToolJobs({ folder.root }, {}, { _, _, _ -> child.started() })
        val entry = jobs.execute("a", 1, "slow", workspace, "sleep 10", 100, false) { true }
        assertEquals("timeout", entry.result.status)
        LinuxToolsLifecycle.whileIdle { assertFalse(child.isAlive) }
    }

    @Test fun backgroundCancellationByCallAndEngineDetachAreScopedAndReapBothChildren() = runBlocking<Unit> {
        val children = listOf(Child(running = true), Child(running = true))
        val jobs = LinuxToolJobs({ folder.root }, {}, { _, _, cmd -> children[cmd.toInt()].started() })
        val entries = children.indices.map { jobs.execute("chat", 1, "id$it", workspace, "$it", 10_000, true) { true } }
        try {
            jobs.cancel("chat", "id0")
            assertFalse(entries[1].worker.isCancelled)
            jobs.cancel(null)
            withTimeout(5_000) { entries.forEach { it.worker.join() } }
            assertTrue(entries.all { it.result.status == "cancelled" })
            assertTrue(children.none { it.isAlive })
        } finally { children.forEach { it.destroy() }; entries.forEach { it.worker.cancelAndJoin() } }
    }

    @Test fun cancelledForegroundWaitAlsoCancelsTheProcess() = runBlocking<Unit> {
        val child = Child(running = true)
        val jobs = LinuxToolJobs({ folder.root }, {}, { _, _, _ -> child.started() })
        val ready = CompletableDeferred<Unit>()
        val wait = launch { jobs.execute("a", 1, "slow", workspace, "sleep 10", 10_000, false, { ready.complete(Unit) }) { true } }
        withTimeout(3_000) { ready.await() }
        wait.cancelAndJoin()
        assertFalse(child.isAlive)
    }

    @Test fun strictlyTypedExecutionArgumentsAndBoundedTimeouts() {
        fun parse(text: String) = LinuxExecArgs.parse(Json.parseToJsonElement(text).jsonObject)
        assertEquals(60_000L, parse("""{"command":"pwd"}""").timeoutMs)
        assertEquals(3_600_000L, parse("""{"command":"pwd","timeout_s":3600,"run_in_background":true}""").timeoutMs)
        for (field in listOf("\"timeout_s\":241", "\"timeout_s\":0", "\"run_in_background\":\"true\"", "\"cwd\":42", "\"env\":{}")) {
            assertThrows(IllegalArgumentException::class.java) { parse("""{"command":"pwd",$field}""") }
        }
    }
}
