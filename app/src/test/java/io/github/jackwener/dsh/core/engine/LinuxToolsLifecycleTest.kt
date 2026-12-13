package io.github.jackwener.dsh.core.engine

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxToolsLifecycleTest {
    @Test fun maintenanceExcludesStartupAndOtherMaintenanceEvenFromAnotherThread() {
        LinuxToolsLifecycleState().use { gate ->
            val entered = CountDownLatch(1)
            val finish = CountDownLatch(1)
            val maintenance = thread {
                gate.whileIdle {
                    entered.countDown()
                    finish.await(5, TimeUnit.SECONDS)
                }
            }
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                assertThrows(LinuxToolsBusyException::class.java) { gate.acquire() }
                assertThrows(LinuxToolsBusyException::class.java) { gate.whileIdle { error("overlap") } }
            } finally {
                finish.countDown()
                maintenance.join(3_000)
            }
            assertFalse(maintenance.isAlive)
            gate.acquire().use { assertEquals(1, gate.active.value) }
        }
    }

    @Test fun onlyLastExitAllowsMaintenanceAndExceptionAlwaysReleasesTheReservation() {
        LinuxToolsLifecycleState().use { gate ->
            val first = gate.acquire()
            val second = gate.acquire()
            assertEquals(2, gate.active.value)
            first.close()
            first.close()
            assertEquals(1, gate.active.value)
            assertThrows(LinuxToolsBusyException::class.java) { gate.whileIdle { error("repair began") } }
            second.close()
            assertThrows(IllegalArgumentException::class.java) { gate.whileIdle { throw IllegalArgumentException() } }
            assertEquals(0, gate.active.value)
            assertEquals(42, gate.whileIdle { 42 })
        }
    }

    @Test fun cacheIsReleasedOnlyAfterAnUninterruptedIdlePeriod() {
        assertEquals(600_000L, LinuxToolsLifecycle.IDLE_CACHE_RELEASE_MS)
        val purged = CountDownLatch(1)
        val calls = AtomicInteger()
        LinuxToolsLifecycleState(100) { calls.incrementAndGet(); purged.countDown() }.use { gate ->
            gate.acquire().use { gate.registerCacheDirectory(File("linux-tools")) }
            gate.acquire().use { assertFalse(purged.await(170, TimeUnit.MILLISECONDS)) }
            assertTrue(purged.await(3, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
        }
    }
}
