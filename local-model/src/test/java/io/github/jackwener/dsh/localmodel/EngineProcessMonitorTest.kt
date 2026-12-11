package io.github.jackwener.dsh.localmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream

class EngineProcessMonitorTest {
    @Test fun closedAndroidPipeReturnsTheExitInsteadOfThrowing() {
        val child = StubProcess(object : InputStream() {
            override fun read(): Int = throw InterruptedIOException("read interrupted by close() on another thread")
        }, alive = false, code = 2)

        val exit = monitorEngineProcess(child) {}

        assertEquals(2, exit.code)
        assertTrue(exit.outputError.orEmpty().contains("read interrupted"))
        assertTrue(child.waited)
    }

    @Test fun aBrokenPipeStopsARunningChildAndReapsIt() {
        val child = StubProcess(object : InputStream() {
            override fun read(): Int = throw InterruptedIOException("stream closed")
        }, alive = true, code = 137)

        val exit = monitorEngineProcess(child) {}

        assertEquals(137, exit.code)
        assertTrue(child.destroyed)
        assertTrue(child.waited)
        assertFalse(child.isAlive)
    }

    @Test fun startupFailureKeepsTheNativeErrorAndExitCode() {
        val lines = mutableListOf<String>()
        val child = StubProcess(ByteArrayInputStream("model loading failed\ninvalid option\n".toByteArray()), false, 1)

        val exit = monitorEngineProcess(child, lines::add)

        assertEquals(listOf("model loading failed", "invalid option"), lines)
        assertEquals(1, exit.code)
        assertEquals(null, exit.outputError)
    }

    private class StubProcess(private val output: InputStream, private var alive: Boolean, private val code: Int) : Process() {
        var destroyed = false
        var waited = false
        override fun getInputStream(): InputStream = output
        override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun isAlive(): Boolean = alive
        override fun exitValue(): Int = code
        override fun waitFor(): Int {
            waited = true
            alive = false
            return code
        }
        override fun destroy() { destroyed = true; alive = false }
        override fun destroyForcibly(): Process { destroy(); return this }
    }
}
