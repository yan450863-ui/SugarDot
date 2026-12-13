package io.github.jackwener.dsh.core.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class EngineIndexTest {
    private val abi = "arm64-v8a"
    private val backup = "https://updates.example.org/sugardot.json"

    @Test fun keepsPublishedArm64PathsAndRejectsOtherArchitecturesBeforeNetworkAccess() {
        val path = "updates/sugardot-engine-$abi.json"
        assertEquals(listOf(
            EngineIndexSource("https://raw.githubusercontent.com/yan450863-ui/SugarDot/main/$path"),
            EngineIndexSource("https://api.github.com/repos/yan450863-ui/SugarDot/contents/$path?ref=main", "application/vnd.github.raw+json"),
            EngineIndexSource("https://github.com/yan450863-ui/SugarDot/raw/refs/heads/main/$path"),
        ), EngineUpdateManifest.sources(abi))
        for (other in listOf("../unknown", "x86_64", "arm64")) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { fetchEngineIndex(other, indexUrl = backup) { error("unexpected request") } }
            }
        }
    }

    @Test fun validResponseOrDirectNotFoundStopsAfterFirstRequest() = runBlocking {
        var calls = 0
        assertEquals("index", fetchEngineIndex(abi) { calls++; "index" })
        assertEquals(1, calls)
        assertNull(fetchEngineIndex(abi) { calls++; throw UpdateHttpException(404, direct = true) })
        assertEquals(2, calls)
    }

    @Test fun primaryDnsFailureThenOfficialApiNotFoundMeansNoRelease() = runBlocking {
        val attempts = mutableListOf<String>()
        val result = fetchEngineIndex(abi) { source ->
            attempts += hostOf(source.url)
            if (attempts.size == 1) throw UnknownHostException()
            throw UpdateHttpException(404, direct = true)
        }
        assertNull(result)
        assertEquals(listOf("raw.githubusercontent.com", "api.github.com"), attempts)
    }

    @Test fun invalidAppInsideOptionalIndexStillTriesOfficialApi() = runBlocking {
        val calls = mutableListOf<String>()
        val result = fetchEngineIndex(abi, indexUrl = backup, verifyIndex = {
            throw UpdateManifest.Invalid("$.apk", "unexpected asset")
        }) { source ->
            calls += source.url
            when (source.url) {
                backup -> "invalid index"
                EngineUpdateManifest.sources(abi)[1].url -> "signed engine manifest"
                else -> throw UnknownHostException()
            }
        }
        assertEquals("signed engine manifest", result)
        assertEquals(listOf(EngineUpdateManifest.sources(abi)[0].url, backup, EngineUpdateManifest.sources(abi)[1].url), calls)
    }

    @Test fun hungPrimaryAndRateLimitedApiStillTryGithub() = runBlocking {
        var calls = 0
        val result = fetchEngineIndex(abi, timeoutMs = 100) {
            when (++calls) {
                1 -> awaitCancellation()
                2 -> throw UpdateHttpException(403, direct = true)
                else -> "signed document"
            }
        }
        assertEquals("signed document", result)
        assertEquals(3, calls)
    }

    @Test fun noMessageMatchingAndNoRedirected404AsSuccess() = runBlocking {
        var calls = 0
        val result = fetchEngineIndex(abi) {
            when (++calls) {
                1 -> throw IOException("HTTP 404")
                2 -> throw UpdateHttpException(404, direct = false)
                else -> "index"
            }
        }
        assertEquals("index", result)
    }

    @Test fun allSourcesUnreachablePreservePrimaryReason() {
        for ((problem, reason) in listOf(
            UnknownHostException() to EngineUpdateError.Dns, SocketTimeoutException() to EngineUpdateError.Timeout,
            SSLException("tls") to EngineUpdateError.Tls, ConnectException() to EngineUpdateError.Connect,
            UpdateHttpException(503, true) to EngineUpdateError.Http(503), IOException() to EngineUpdateError.Network,
        )) {
            var calls = 0
            val failure = assertThrows(IOException::class.java) {
                runBlocking { fetchEngineIndex(abi) { if (++calls == 1) throw problem else throw UpdateHttpException(403, true) } }
            }
            assertEquals(3, calls)
            assertEquals(reason, engineNetworkError(failure))
        }
    }

    @Test fun invalidIndexCannotBeReplacedWithNoRelease() {
        var calls = 0
        assertThrows(IllegalArgumentException::class.java) {
            val raw = runBlocking { fetchEngineIndex(abi) { calls++; """{"payload":"e30=","signature":"YQ=="}""" } }
            EngineUpdateManifest.parse(requireNotNull(raw), emptyList())
        }
        assertEquals(1, calls)
        assertThrows(OversizedManifest::class.java) {
            runBlocking { fetchEngineIndex(abi) { calls++; throw OversizedManifest(256) } }
        }
        assertEquals(2, calls)
    }

    @Test fun cancellationDoesNotFetchAnotherCopy() {
        var calls = 0
        assertThrows(CancellationException::class.java) {
            runBlocking { fetchEngineIndex(abi) { calls++; throw CancellationException() } }
        }
        assertEquals(1, calls)
    }
}
