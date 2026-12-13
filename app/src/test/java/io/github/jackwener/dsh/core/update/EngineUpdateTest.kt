package io.github.jackwener.dsh.core.update

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EngineUpdateTest {
    @get:Rule val temp = TemporaryFolder()
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val host = EngineHost(UpdateManifest.SUGARDOT_PACKAGE, 111, "arm64-v8a", "b".repeat(64))
    private val version = "1.0-linux-arm64-test1"
    private fun verify(raw: String) = EngineUpdateManifest.parse(raw, listOf(keys.public))

    private fun envelope(payload: JsonObject): String {
        val bytes = payload.toString().toByteArray()
        val sig = Signature.getInstance("SHA256withRSA").run { initSign(keys.private); update(bytes); sign() }
        return buildJsonObject {
            put("payload", Base64.getEncoder().encodeToString(bytes))
            put("signature", Base64.getEncoder().encodeToString(sig))
        }.toString()
    }

    private fun archive(entries: Map<String, String> = mapOf(EnginePackageStore.ENTRY to "export default 1", "engine-version.txt" to version)): File {
        val zip = temp.newFile()
        ZipOutputStream(zip.outputStream()).use { out -> entries.forEach { (name, data) ->
            out.putNextEntry(ZipEntry(name)); out.write(data.toByteArray()); out.closeEntry()
        } }
        return zip
    }

    private fun payload(archive: File, revision: Long = 1, url: String? = null) = buildJsonObject {
        put("format", 1); put("revision", revision); put("version", version)
        put("packageName", host.packageName); put("hostVersionCode", host.code); put("abi", host.abi)
        put("baseEngineSha256", host.bundledSha)
        put("sha256", Sha256.of(archive)); put("size", archive.length())
        put("url", url ?: "${EngineUpdateManifest.REPO}/releases/download/agent-engine-$revision/SugarDot-Agent-$revision-${host.abi}.zip")
        putJsonObject("notes") { put("zh", "修复流式等待"); put("en", "Fix terminal stream wait") }
    }

    private fun manifest(archive: File, revision: Long = 1) = verify(envelope(payload(archive, revision)))
    private fun rejects(block: () -> Unit) {
        try { block(); fail("accepted an invalid engine update") }
        catch (expected: IllegalArgumentException) { /* validation boundary */ }
    }

    @Test fun authenticatesAllMetadataAndNotes() {
        val archive = archive()
        val raw = envelope(payload(archive))
        val m = verify(raw)
        assertEquals("修复流式等待", m.notesFor("zh"))
        assertEquals("Fix terminal stream wait", m.notesFor("fr"))
        val damaged = Json.parseToJsonElement(raw).jsonObject.toMutableMap()
        damaged["payload"] = JsonPrimitive(Base64.getEncoder().encodeToString(payload(archive, 2).toString().toByteArray()))
        rejects { verify(JsonObject(damaged).toString()) }
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        rejects { EngineUpdateManifest.parse(raw, listOf(other.public)) }
    }

    @Test fun refusesSignedForeignUrlsAndInvalidLimits() {
        val zip = archive()
        rejects { verify(envelope(payload(zip, url = "https://example.com/engine.zip"))) }
        for ((key, value) in listOf("size" to JsonPrimitive(EngineUpdateManifest.MAX_ARCHIVE + 1),
            "revision" to JsonPrimitive(0), "sha256" to JsonPrimitive("short"), "format" to JsonPrimitive(2))) {
            rejects { verify(envelope(JsonObject(payload(zip).toMutableMap().apply { put(key, value) }))) }
        }
    }

    @Test fun bindsTheApkVersionArchitectureAndBundledEngine() {
        val m = manifest(archive())
        assertTrue(m.fits(host))
        assertFalse(m.fits(host.copy(code = 112)))
        assertFalse(m.fits(host.copy(abi = "x86_64")))
        assertFalse(m.fits(host.copy(bundledSha = "c".repeat(64))))
        assertFalse(m.fits(host.copy(packageName = "other.app")))
        assertTrue(m.newerThan(0, host.bundledSha))
        assertFalse(m.newerThan(1, host.bundledSha))
        assertFalse(m.newerThan(2, host.bundledSha))
        assertFalse(m.newerThan(0, m.artifact.sha256))
    }

    @Test fun engineDownloadRequiresCurrentSignedOfferAndHost() {
        val zip = archive()
        val approved = manifest(zip, 2)
        assertTrue(verify(approved.raw).matchesApproval(approved, host))
        assertFalse(approved.matchesApproval(null, host))
        assertFalse(approved.matchesApproval(approved, host.copy(code = 112)))
        assertFalse(manifest(zip, 1).matchesApproval(approved, host))
        assertFalse(manifest(zip, 3).matchesApproval(approved, host))
        assertFalse(approved.copy(notes = emptyMap()).matchesApproval(approved, host))
    }

    @Test fun resumesDownloadAndOnlyActivatesAfterExplicitIdleBoundary() = runBlocking {
        val zip = archive()
        val m = manifest(zip)
        val root = temp.newFolder()
        val store = EnginePackageStore(root)
        store.downloads.mkdirs()
        val downloader = ApkDownloader(object : UpdateNet {
            override fun text(url: String) = m.raw
            override fun open(url: String, from: Long): RangeBody {
                assertEquals(17L, from)
                return RangeBody(from, zip.length(), zip.readBytes().drop(from.toInt()).toByteArray().inputStream())
            }
        }, retries = 0)
        downloader.partFile(store.downloads, m.artifact).writeBytes(zip.readBytes().take(17).toByteArray())
        val downloaded = downloader.download(m.artifact, store.downloads) { _, _ -> }
        store.prepare(m, downloaded)
        assertNull(store.selected(host, ::verify))
        assertEquals(m, EnginePackageStore(root).queued(host, ::verify))
        assertEquals(m, store.activate(host, ::verify))
        assertNull(store.queued(host, ::verify))
        assertEquals(m, EnginePackageStore(root).selected(host, ::verify))
    }

    @Test fun replacementDeletesOldEngineAndNeverFallsBackOnDamage() {
        val store = EnginePackageStore(temp.newFolder())
        val firstZip = archive()
        val first = manifest(firstZip)
        store.prepare(first, firstZip); store.activate(host, ::verify)
        val secondZip = archive(mapOf(EnginePackageStore.ENTRY to "export default 2", "engine-version.txt" to version))
        val second = manifest(secondZip, 2)
        store.prepare(second, secondZip)
        assertEquals(first, store.selected(host, ::verify))
        store.activate(host, ::verify)
        assertFalse(store.directory(first).exists())
        File(store.directory(second), ".installed").delete()
        rejects { store.selected(host, ::verify) }
    }

    @Test fun wrongDigestCannotChangeTheCurrentEngine() {
        val store = EnginePackageStore(temp.newFolder())
        val zip = archive()
        val m = manifest(zip)
        store.prepare(m, zip); store.activate(host, ::verify)
        zip.appendText("damaged")
        rejects { store.prepare(m, zip) }
        assertNull(store.queued(host, ::verify))
        assertEquals(m, store.selected(host, ::verify))
    }

    @Test fun badArchivePathsAndWrongVersionsNeverBecomePending() {
        val store = EnginePackageStore(temp.newFolder())
        for (entries in listOf(
            mapOf("../escaped" to "no", "engine-version.txt" to version),
            mapOf("/absolute" to "no"),
            mapOf("C:\\escaped" to "no"),
            mapOf("node_modules/other.js" to "no", "engine-version.txt" to version),
            mapOf(EnginePackageStore.ENTRY to "no", "engine-version.txt" to "wrong"),
        )) {
            val zip = archive(entries)
            rejects { store.prepare(manifest(zip), zip) }
            assertNull(store.queued(host, ::verify))
            assertNull(store.selected(host, ::verify))
        }
    }

    @Test fun newerApkIgnoresOldOverridesWithoutChangingThem() {
        val store = EnginePackageStore(temp.newFolder())
        val zip = archive()
        val m = manifest(zip)
        store.prepare(m, zip)
        assertNull(store.activate(host.copy(code = 112), ::verify))
        assertEquals(m, store.queued(host, ::verify))
        store.activate(host, ::verify)
        assertNull(store.selected(host.copy(code = 112), ::verify))
        assertEquals(m, store.selected(host, ::verify))
    }

    @Test fun canFinishAnActivationInterruptedAfterWritingCurrentMetadata() {
        val root = temp.newFolder()
        val store = EnginePackageStore(root)
        val zip = archive()
        val m = manifest(zip)
        store.prepare(m, zip); store.activate(host, ::verify)
        File(root, "pending.json").writeText(m.raw)
        assertEquals(m, EnginePackageStore(root).activate(host, ::verify))
        assertNull(store.queued(host, ::verify))
    }

    @Test fun refusesOldRevisionWithoutReplacingTheInstalledEngine() {
        val store = EnginePackageStore(temp.newFolder())
        val zip = archive()
        val newer = manifest(zip, 2)
        store.prepare(newer, zip); store.activate(host, ::verify)
        val oldZip = archive(mapOf(EnginePackageStore.ENTRY to "old", "engine-version.txt" to version))
        store.prepare(manifest(oldZip, 1), oldZip)
        rejects { store.activate(host, ::verify) }
        assertEquals(newer, store.selected(host, ::verify))
    }

    @Test fun publishingSignerProducesAManifestThePhoneCanVerify() {
        val root = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .first { File(it, "tools/EngineUpdateSigner.java").isFile }
        val folder = temp.newFolder()
        val suffix = if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
        fun tool(name: String) = File(System.getProperty("java.home"), "bin/$name$suffix").path
        fun run(args: List<String>, env: Map<String, String> = emptyMap()): Int {
            val process = ProcessBuilder(args).redirectErrorStream(true).apply { environment().putAll(env) }.start()
            assertTrue("publisher helper timed out", process.waitFor(45, TimeUnit.SECONDS))
            val output = process.inputStream.bufferedReader().readText()
            if (process.exitValue() != 0) assertTrue(output.isNotEmpty())
            return process.exitValue()
        }
        val store = File(folder, "synthetic.jks")
        val certFile = File(folder, "synthetic.cer")
        val password = "synthetic-test-password"
        assertEquals(0, run(listOf(tool("keytool"), "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-keysize", "2048",
            "-dname", "CN=Engine Test", "-validity", "1", "-keystore", store.path, "-storetype", "JKS",
            "-storepass", password, "-keypass", password, "-noprompt")))
        assertEquals(0, run(listOf(tool("keytool"), "-exportcert", "-alias", "test", "-keystore", store.path,
            "-storepass", password, "-file", certFile.path)))
        val cert = certFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val sha = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }
        val input = File(folder, "payload.json").apply { writeText(payload(archive()).toString()) }
        val signature = File(folder, "signature")
        val env = mapOf("JIAN_ECOSYSTEM_KEYSTORE" to store.path, "JIAN_ECOSYSTEM_STORE_PASSWORD" to password,
            "JIAN_ECOSYSTEM_KEY_ALIAS" to "test", "JIAN_ECOSYSTEM_KEY_PASSWORD" to password)
        val command = listOf(tool("java"), File(root, "tools/EngineUpdateSigner.java").path, input.path, signature.path)
        assertEquals(0, run(command + sha, env))
        val signed = buildJsonObject {
            put("payload", Base64.getEncoder().encodeToString(input.readBytes()))
            put("signature", Base64.getEncoder().encodeToString(signature.readBytes()))
        }.toString()
        assertTrue(EngineUpdateManifest.parse(signed, listOf(cert.publicKey)).fits(host))
        assertNotEquals(0, run(command + "0".repeat(64), env))
    }
}
