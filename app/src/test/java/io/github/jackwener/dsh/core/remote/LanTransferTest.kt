package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.session.automaticToolApproval
import io.github.jackwener.dsh.core.session.canGrantToolForSession
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class LanTransferTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun chatPresetIsTheOnlyWriteGate() {
        for (tool in listOf("lan_fetch", "peer_send", "lan_run", "lan_cancel")) {
            assertEquals(false,automaticToolApproval(PermissionPreset.ReadOnly,tool,Risk.write))
            assertNull(automaticToolApproval(PermissionPreset.Ask,tool,Risk.write))
            assertEquals(true,automaticToolApproval(PermissionPreset.Full,tool,Risk.write))
            assertFalse(canGrantToolForSession(tool,Risk.write,false))
        }
    }

    @Test fun malformedReceiptsNeverComplete() = runBlocking {
        for (bad in listOf("../bad","/tmp/demo","a\\b","bad:demo","a/../c","a/.env"))
            assertTrue(runCatching { lanName(bad) }.isFailure)
        for ((next,hash) in listOf(2 to "wrong", 1 to "wrong")) {
            val transfer = LanTransfer { _,_ -> buildJsonObject {
                put("size",1); put("offset",next); put("data","AQ=="); put("sha256",hash)
            } }
            assertTrue(runCatching { transfer.download("test.pdf",ByteArrayOutputStream()) }.exceptionOrNull() is LanFailure)
        }
    }

    @Test fun refuseForgedOrMisroutedReceipts() {
        val tools = LanCapabilities(java.util.UUID.randomUUID().toString(), listOf("zip","video","check_js")).checked()
        val job = LanReceipt("test","zip","done",100,1,file="SugarDot-Output/" + java.util.UUID.randomUUID() + "/files.zip",size=10)
        assertEquals(job,job.checked(tools,"test","zip"))
        assertThrows(IllegalArgumentException::class.java) { job.checked(tools,"other",null) }
        assertThrows(IllegalArgumentException::class.java) { job.copy(progress=0).checked(tools,null,null) }
        assertThrows(IllegalArgumentException::class.java) { job.copy(file="SugarDot-Output/../files.zip").checked(tools,null,null) }
        assertThrows(IllegalArgumentException::class.java) { job.copy(kind="check_js").checked(tools,null,null) }
        assertThrows(IllegalArgumentException::class.java) { checkJobArgs(tools,"cancel",buildJsonObject { put("request","test"); put("room","other") }) }
    }

    @Test fun slideshowAcceptsOnlyImageInputsAndVideoReceipt() {
        val tools = LanCapabilities(java.util.UUID.randomUUID().toString(),listOf("zip","video","slideshow")).checked()
        fun submit(paths: List<String>) = checkJobArgs(tools,"start",buildJsonObject {
            put("request","slides")
            put("kind","slideshow")
            putJsonArray("paths") { paths.forEach { add(it) } }
        })
        submit(listOf("test.png","中文.jpeg","test.WEBP"))
        assertThrows(IllegalArgumentException::class.java) { submit(listOf("test.mp4")) }
        assertThrows(IllegalArgumentException::class.java) { submit(List(13) { "$it.jpg" }) }
        val base = "SugarDot-Output/" + java.util.UUID.randomUUID() + "/"
        val result = LanReceipt("slides","slideshow","done",100,1,file=base+"video.mp4",size=8912)
        assertEquals(result,result.checked(tools,"slides","slideshow"))
        assertThrows(IllegalArgumentException::class.java) { result.copy(file=base+"files.zip").checked(tools,null,null) }
    }

    @Test fun phoneAndWindowsOverPrivateInterface() = exercise(false)
    @Test fun desktopJobReconnectAndReadBack() = exercise(true)
    private fun exercise(recipes: Boolean) {
        val script = System.getenv("SUGARDOT_LAN_HOST_SCRIPT")
        assumeTrue(!script.isNullOrEmpty())
        val root = temp.newFolder("lan-check")
        val bytes = ByteArray(800004) { (it % 253).toByte() }
        val file = File(root,"测试视频.mp4").apply { writeBytes(bytes) }
        val builder = ProcessBuilder("node",script)
        builder.environment()["SUGARDOT_LAN_FIXTURE"] = root.canonicalPath
        builder.environment()["SUGARDOT_TEST_RECIPES"] = if (recipes) "1" else "0"
        val proc = builder.start()
        try {
            runBlocking {
                withTimeout(40000) {
                    val pipe = proc.inputStream.bufferedReader()
                    val qr = RemotePairing.parse(pipe.readLine() ?: error("No test host"))
                    assertTrue(qr.filesOnly)
                    val (host, secrets) = qr.exchange("test")
                    assertEquals(32, host.deviceGroup.length)
                    assertEquals(43, secrets.relay?.length)
                    proc.outputStream.apply { write(1); flush() }
                    val next = RemotePairing.parse(pipe.readLine())
                    val (same, saved) = next.exchange(host.id, host.copy(relayEnabled = false), secrets.password)
                    assertTrue(same.user == host.user && !same.relayEnabled && saved.password == null && saved.relay == secrets.relay)
                    assertFalse(host.shareApiKey || host.workspaceHost || host.desktopBridge || host.canRestoreDsh())
                    val ssh = SshTarget(host.host,host.port,host.user,password=secrets.password,trustedHostKey=host.hostKey)
                    val files = LanFiles(RuntimeEnvironment.getApplication()) { ssh }
                    val link = files.select("one",host)
                    assertEquals(root.name,link.folder)
                    assertEquals(recipes,link.tools != null)
                    val task = buildJsonObject {
                        put("kind","zip"); put("request","archive")
                        putJsonArray("paths") { add(file.name) }
                    }
                    assertTrue(runCatching { files.jobs("one",link,"start",task) { false } }.isFailure)
                    if (recipes) {
                        val accepted = files.jobs("one",link,"start",task) { true }.single()
                        files.forget("one")
                        val other = files.select("two",host)
                        assertTrue(files.jobs("two",other,"status",buildJsonObject {}) { true }.isEmpty())
                        val resumed = files.select("one",host)
                        val query = buildJsonObject { put("request","archive") }
                        var latest = files.jobs("one",resumed,"status",query) { true }.single()
                        while (latest.ongoing) {
                            kotlinx.coroutines.delay(200)
                            latest = files.jobs("one",resumed,"status",query) { true }.single()
                        }
                        assertEquals("done",latest.state)
                        assertEquals(accepted.created,latest.created)
                        assertEquals(latest,files.jobs("one",resumed,"start",task) { true }.single())
                        if (System.getenv("SUGARDOT_LAN_OFFLINE_TEST") == "1") {
                            assertEquals("Qwen3.5-2B-local",resumed.tools?.model)
                            val ask = buildJsonObject {
                                put("request","offline1"); put("kind","ask_model")
                                put("prompt","Compute 18 plus 24. Reply with digits only.")
                            }
                            val acceptedModel = files.jobs("one",resumed,"start",ask) { true }.single()
                            var answer = acceptedModel
                            while (answer.ongoing) {
                                kotlinx.coroutines.delay(500)
                                answer = files.jobs("one",resumed,"status",buildJsonObject { put("request","offline1") }) { true }.single()
                            }
                            assertEquals("done",answer.state)
                            assertEquals("42",answer.reply?.trim())
                            println("Verified local Qwen3.5-2B response on Windows via phone transport: 42")
                        }
                        java.util.zip.ZipFile(File(root,latest.file!!)).use { zip ->
                            assertArrayEquals(bytes,zip.getInputStream(zip.getEntry(file.name)).use { it.readBytes() })
                        }
                        files.forget("one")
                        return@withTimeout
                    }
                    assertTrue(runCatching { files.jobs("one",link,"start",task) { true } }.isFailure)
                    assertTrue(runCatching { files.find("other",link,"") }.isFailure)
                    assertEquals(file.name,files.find("one",link,"视频").files.single().path)
                    assertTrue(runCatching { files.fetch("one",link,file.name,{false}) }.isFailure)
                    val scope = this
                    val rt = RemoteRuntime.start(ssh, RemoteRuntime.Launch("test","","files","","",emptyList()),
                        scope,{_,_->error("Unexpected request")},{_,_->},{})
                    try {
                        assertTrue(rt.filesOnly)
                        val transfer = LanTransfer { method, payload -> rt.peer.request(method,payload).jsonObject }
                        val out=ByteArrayOutputStream()
                        assertEquals(bytes.size.toLong(), transfer.download(file.name,out))
                        assertArrayEquals(bytes,out.toByteArray())
                        val dest=transfer.upload("手机回传.mp4",bytes.size.toLong(),bytes.inputStream())
                        assertArrayEquals(bytes,File(root,dest).readBytes())
                    } finally { rt.close() }
                    files.forget("one")
                    assertTrue(runCatching { files.find("one",link,"") }.isFailure)
                }
            }
        } finally { proc.outputStream.close(); proc.destroyForcibly().waitFor() }
    }
}
