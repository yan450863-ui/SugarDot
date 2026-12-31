package io.github.jackwener.dsh.core.remote

import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RelayTunnelTest {
    @Test fun androidClientToNodeWorker() {
        val script = System.getenv("SUGAR_RELAY_FIXTURE")
        val endpoint = System.getenv("SUGAR_RELAY_TEST")
        assumeTrue(script != null && endpoint?.startsWith("ws://127.0.0.1:") == true)
        val proc = ProcessBuilder("node", script).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val pipe = proc.inputStream.bufferedReader()
            val key = checkNotNull(pipe.readLine())
            val password = checkNotNull(pipe.readLine())
            val grant = checkNotNull(pipe.readLine())
            RelayTunnel(grant, "$endpoint/phone").use { tunnel ->
                tunnel.awaitHost()
                val target = SshTarget("127.0.0.1", tunnel.port, "phone", password, trustedHostKey = key)
                val launch = RemoteRuntime.Launch("relay-test", "", "dsh", "", "", emptyList())
                runBlocking {
                    withTimeout(20000) {
                        RemoteRuntime.start(target, launch, scope, { _, _ -> error("No reverse RPC") }, { _, _ -> }, {}).use { rt ->
                            assertTrue(rt.desktop && rt.assistants)
                            assertTrue(rt.peer.request("desktop/capabilities").jsonObject["codex"] == JsonPrimitive(true))
                        }
                    }
                }
            }
        } finally {
            scope.cancel()
            proc.outputStream.close()
            proc.destroy()
        }
    }
}
