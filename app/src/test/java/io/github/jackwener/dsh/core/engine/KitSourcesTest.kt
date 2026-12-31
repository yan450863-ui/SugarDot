package io.github.jackwener.dsh.core.engine

import io.github.jackwener.dsh.core.update.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue

class KitSourcesTest {
    @Test fun onlyMissingModuleUsesPreviousRelease() {
        val calls = mutableListOf<String>()
        val json = atomModuleIndex(KitSources.FILE) { url, _ ->
            calls += url
            when (url) {
                ATOM_INDEX -> """{"tag_name":"v4.2.1","prerelease":false}"""
                "$ATOM_ASSETS/v4.2.1/${KitSources.FILE}" -> throw UpdateHttpException(404, true)
                else -> "signed index"
            }
        }
        assertEquals("signed index", json)
        assertEquals("$ATOM_ASSETS/v4.2.0/${KitSources.FILE}", calls.last())
        assertThrows(UpdateHttpException::class.java) {
            moduleIndex("latest", "previous") { url, _ ->
                assertEquals("latest", url)
                throw UpdateHttpException(403, true)
            }
        }
    }

    @get:Rule val temp = TemporaryFolder()
    private val host = "https://dl.google.com/"
    private fun part(name: String, text: String = "data", url: String = host + name, size: Long = text.length.toLong()) =
        buildJsonObject {
            put("file", name)
            put("size", size)
            put("sha256", Sha256.of(text.byteInputStream()))
            putJsonArray("urls") { add(url) }
        }

    private fun manifest(vararg parts: JsonObject, revision: Int = KitSources.BASE) = buildJsonObject {
        put("kind", "sugardot-android-kit-v2")
        put("abi", "arm64-v8a")
        put("revision", revision)
        put("minCode", 159)
        put("components", JsonArray(parts.toList()))
    }

    @Test fun bundledManifestParsesAndRequiresCompatibleApp() {
        val file = sequenceOf("src/main/assets", "app/src/main/assets").map { File(it, KitSources.FILE) }.first { it.isFile }
        val data = Json.parseToJsonElement(file.readText()).jsonObject
        val minCode = data.getValue("minCode").jsonPrimitive.int
        val bundled = KitSources.parse(data, minCode)
        assertEquals("V2", bundled.displayVersion)
        assertTrue("gradle-9.8.2-bin.zip" in bundled.parts)
        assertEquals(data.getValue("components").jsonArray.sumOf { it.jsonObject.getValue("size").jsonPrimitive.long }, bundled.size)
        assertThrows(KitAppUpdateRequired::class.java) { KitSources.parse(data, minCode - 1) }
    }

    @Test fun invalidNamesOriginsAndSizeLimitsAreRejected() {
        val max = 256L shl 20
        val full = Array(3) { part("part$it", size = max) }
        assertEquals(3 * max, KitSources.parse(manifest(*full), 159).size)
        for (data in listOf(
            manifest(part("../x")), manifest(part("x"), part("x")), manifest(part("x", size = max + 1)),
            manifest(*full, part("extra")), manifest(part("x", url = "http://dl.google.com/x")),
            manifest(part("x", url = "https://github.com/other/repo/releases/download/v1/x")),
            manifest(part("x", url = host + "path/../x")),
        )) assertThrows(IllegalArgumentException::class.java) { KitSources.parse(data, 159) }
    }

    @Test fun signatureBindsContentAndSignedUpdatesCannotChangeLayoutOrRollback() {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val base = KitSources.parse(manifest(part("sdk")), 159)
        val next = manifest(part("sdk", "new"), revision = 3)
        fun verify(data: JsonObject, signed: JsonObject = data, installed: KitSources = base): KitSources {
            val signature = Signature.getInstance("SHA256withRSA").run {
                initSign(keys.private)
                update(signed.toString().toByteArray())
                sign()
            }
            val encoder = Base64.getEncoder()
            val raw = buildJsonObject {
                put("payload", encoder.encodeToString(data.toString().toByteArray()))
                put("signature", encoder.encodeToString(signature))
            }
            return KitSources.verify(raw.toString(), listOf(keys.public), installed, 159)
        }
        val updated = verify(next)
        assertEquals("V2.1", updated.displayVersion)
        assertEquals(updated, verify(next, installed = updated))
        val tampered = manifest(part("sdk", "bad"), revision = 3)
        assertThrows(IllegalArgumentException::class.java) { verify(tampered, signed = next) }
        assertThrows(IllegalArgumentException::class.java) { verify(tampered, installed = updated) }
        assertThrows(IllegalArgumentException::class.java) { verify(manifest(part("sdk")), installed = updated) }
        assertThrows(IllegalArgumentException::class.java) { verify(manifest(part("other"), revision = 3)) }
    }

    private class Net(private val contents: String) : UpdateNet {
        val calls = ConcurrentLinkedQueue<Pair<String, Long>>()
        override fun text(url: String): String = error("No index request expected")
        override fun open(url: String, from: Long): RangeBody {
            calls.add(url to from)
            return RangeBody(from, contents.length.toLong(), contents.drop(from.toInt()).byteInputStream())
        }
    }

    @Test fun cachedAndPartialComponentsCountOnceAndResumeFromTheirOwnOffsets() = runBlocking {
        val plan = KitSources.parse(manifest(part("sdk", "old"), part("tools")), 159)
        val net = Net("data")
        val downloader = ReleaseDownloader(net, retries = 0)
        val sdk = downloader.finalFile(temp.newFolder("sdk"), plan.parts.getValue("sdk"))
        sdk.writeText("old")
        downloader.partFile(temp.newFolder("tools"), plan.parts.getValue("tools")).writeText("da")
        val progress = mutableListOf<Pair<Long, Long>>()
        val files = KitDownload.fetch(temp.root, plan, downloader) { done, total -> progress.add(done to total) }
        assertEquals(listOf(host + "tools" to 2L), net.calls.toList())
        assertEquals(sdk, files.getValue("sdk"))
        assertEquals("data", files.getValue("tools").readText())
        assertEquals(listOf(5L to 7L, 7L to 7L), progress.distinct())
    }

    @Test fun sameLengthCorruptCacheAndResponseCannotBecomeAnInstalledComponent() {
        val plan = KitSources.parse(manifest(part("sdk", "old"), part("tools")), 159)
        val part = plan.parts.getValue("tools")
        val net = Net("fake")
        val downloader = ReleaseDownloader(net, retries = 0)
        val sdk = downloader.finalFile(temp.newFolder("sdk"), plan.parts.getValue("sdk")).apply { writeText("old") }
        val dir = temp.newFolder("tools")
        val done = downloader.finalFile(dir, part).apply { writeText("junk") }
        val error = assertThrows(IOException::class.java) {
            runBlocking { KitDownload.fetch(temp.root, plan, downloader) { _, _ -> } }
        }
        assertEquals(listOf(host + "tools" to 0L), net.calls.toList())
        assertTrue(error.message.orEmpty().contains("tools 校验失败"))
        assertEquals("old", sdk.readText())
        assertFalse(done.exists())
        assertFalse(downloader.partFile(dir, part).exists())
    }
}
