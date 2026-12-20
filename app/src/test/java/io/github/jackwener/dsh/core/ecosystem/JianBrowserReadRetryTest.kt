package io.github.jackwener.dsh.core.ecosystem

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class JianBrowserReadRetryTest {
    @Test fun busyReadUsesBrowserDelayAndThenReturnsTheFreshPage() = runBlocking {
        var calls = 0
        val waits = mutableListOf<Long>()

        val result = retryJianBrowserRead(
            request = {
                calls++
                if (calls == 1) JianBrowserReadCall.Busy(350L)
                else JianBrowserReadCall.Success("fresh page")
            },
            wait = { waits += it },
        )

        assertEquals(JianBrowserReadResult.Success("fresh page"), result)
        assertEquals(2, calls)
        assertEquals(listOf(350L), waits)
    }

    @Test fun missingOrOutOfRangeHintsAreBounded() {
        assertEquals(250L, jianBrowserBusyRetryDelayMs(null))
        assertEquals(250L, jianBrowserBusyRetryDelayMs(0L))
        assertEquals(50L, jianBrowserBusyRetryDelayMs(1L))
        assertEquals(1_000L, jianBrowserBusyRetryDelayMs(60_000L))
    }

    @Test fun repeatedBusyStopsAfterFourRetries() = runBlocking {
        var calls = 0
        val waits = mutableListOf<Long>()

        val result = retryJianBrowserRead(
            request = {
                calls++
                JianBrowserReadCall.Busy(350L)
            },
            wait = { waits += it },
        )

        assertEquals(JianBrowserReadResult.BusyExhausted(4, 350L), result)
        assertEquals(5, calls)
        assertEquals(listOf(350L, 350L, 350L, 350L), waits)
    }

    @Test fun unavailableBridgeIsNotRetried() = runBlocking {
        var calls = 0
        val result = retryJianBrowserRead<String>(
            request = {
                calls++
                JianBrowserReadCall.Unavailable
            },
            wait = { error("Unavailable Binder calls must not be retried as BUSY") },
        )

        assertEquals(JianBrowserReadResult.Unavailable, result)
        assertEquals(1, calls)
    }
}
