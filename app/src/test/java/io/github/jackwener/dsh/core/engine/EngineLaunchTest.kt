package io.github.jackwener.dsh.core.engine

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineLaunchTest {
    @Test fun returnsReplyWithoutDisposingIt() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val disposed = CompletableDeferred<String>()
            val result = awaitEngineLaunch(scope, CompletableDeferred<Unit>(), 2_000,
                dispose = { value: String -> disposed.complete(value) }) { "reply" }
            assertEquals("reply", result)
            assertTrue(!disposed.isCompleted)
        } finally {
            scope.cancel()
        }
    }

    @Test fun binderDeathUnblocksLaunchAndDisposesLateReply() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val gate = CountDownLatch(1)
        try {
            val entered = CompletableDeferred<Unit>()
            val death = CompletableDeferred<Unit>()
            val disposed = CompletableDeferred<String>()
            val wait = async {
                runCatching {
                    awaitEngineLaunch(scope, death, 8_000,
                        dispose = { value: String -> disposed.complete(value) }) {
                        entered.complete(Unit)
                        check(gate.await(8, TimeUnit.SECONDS))
                        "late reply"
                    }
                }.exceptionOrNull()
            }
            withTimeout(3_000) { entered.await() }
            death.complete(Unit)
            assertEquals("engine service disconnected during launch", withTimeout(3_000) { wait.await() }?.message)
            gate.countDown()
            assertEquals("late reply", withTimeout(3_000) { disposed.await() })
        } finally {
            gate.countDown()
            scope.cancel()
        }
    }

    @Test fun timeoutDoesNotWaitForSynchronousLaunchToReturn() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val gate = CountDownLatch(1)
        try {
            val failure = runCatching {
                awaitEngineLaunch(scope, CompletableDeferred<Unit>(), 100, dispose = { _: String -> }) {
                    check(gate.await(8, TimeUnit.SECONDS))
                    "late reply"
                }
            }.exceptionOrNull()
            assertTrue(failure is TimeoutCancellationException)
        } finally {
            gate.countDown()
            scope.cancel()
        }
    }
}
