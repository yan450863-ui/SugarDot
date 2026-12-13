package io.github.jackwener.dsh.core.update

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.UnknownHostException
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
    private val host = EngineHost(UpdateManifest.SUGARDOT_PACKAGE, 118, UpdateManifest.ARM64, "b".repeat(64), ANDROID_ENGINE_RUNTIME)
    private val version = "0.2.2-rc.5-android-arm64-0123456789"
    private fun verify(raw: String) = EngineUpdateManifest.parse(raw, listOf(keys.public))
    private fun storeFor(root: File, installed: EngineHost = host) = EnginePackageStore(root, installed, ::verify)

    private fun envelope(payload: JsonObject): String {
        val bytes = payload.toString().toByteArray()
        val sig = Signature.getInstance("SHA256withRSA").run { initSign(keys.private); update(bytes); sign() }
        return buildJsonObject {
            put("payload", Base64.getEncoder().encodeToString(bytes))
            put("signature", Base64.getEncoder().encodeToString(sig))
        }.toString()
    }

    private val bundle = mapOf(
        EnginePackageStore.ENTRY to "export default 1",
        EnginePackageStore.PRELOAD to "'use strict'",
        "engine-version.txt" to version,
    )

    private fun archive(entries: Map<String, String> = bundle): File {
        val zip = temp.newFile()
        ZipOutputStream(zip.outputStream()).use { out -> entries.forEach { (name, data) ->
            out.putNextEntry(ZipEntry(name)); out.write(data.toByteArray()); out.closeEntry()
        } }
        return zip
    }

    private fun payload(archive: File, revision: Long = 1, url: String? = null) = buildJsonObject {
        put("format", 2); put("revision", revision); put("version", version)
        put("packageName", host.packageName); put("hostVersionCode", host.code); put("abi", host.abi)
        put("runtime", host.runtime)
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
        assertEquals("android-node24-v1", m.host.runtime)
        assertEquals("zip", m.artifact.extension)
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
            "revision" to JsonPrimitive(0), "sha256" to JsonPrimitive("short"), "format" to JsonPrimitive(1),
            "packageName" to JsonPrimitive("other.package"), "hostVersionCode" to JsonPrimitive(0),
            "hostVersionCode" to JsonPrimitive("118"), "baseEngineSha256" to JsonPrimitive("bad"),
            "sha256" to JsonPrimitive(host.bundledSha), "revision" to JsonPrimitive(2),
            "runtime" to JsonPrimitive("linux-node24-v1"), "version" to JsonPrimitive("0.2.2-rc.5-linux-arm64-0123456789"),
            "version" to JsonPrimitive("0.2.2-rc.5-android-arm64-012345678"),
            "version" to JsonPrimitive("0.2.2-rc.5-android-x64-0123456789"),
            "version" to JsonPrimitive("0.2.2-rc.6-android-arm64-0123456789"),
            "version" to JsonPrimitive("0.2.2-rc.5-android-arm64-012345678Z"),
            "abi" to JsonPrimitive("x86_64"))) {
            rejects { verify(envelope(JsonObject(payload(zip).toMutableMap().apply { put(key, value) }))) }
        }
        rejects { verify(envelope(JsonObject(payload(zip).toMutableMap().apply { remove("runtime") }))) }
        rejects { verify(envelope(JsonObject(payload(zip).toMutableMap().apply {
            put("version", JsonPrimitive("0.2.2-rc.5-android-x64-0123456789"))
            put("abi", JsonPrimitive("x86_64"))
            put("url", JsonPrimitive("${EngineUpdateManifest.REPO}/releases/download/agent-engine-1/SugarDot-Agent-1-x86_64.zip"))
        }))) }
    }

    @Test fun onlyOfficialNativeArm64HostsMayLoadUpdates() {
        assertTrue(EngineUpdateManifest.supports(host, version))
        assertFalse(EngineUpdateManifest.supports(host, version.replace("android", "linux")))
        assertFalse(EngineUpdateManifest.supports(host.copy(abi = "x86_64"), version))
        assertFalse(EngineUpdateManifest.supports(host.copy(packageName = "${host.packageName}.enginecheck"), version))
        assertFalse(EngineUpdateManifest.supports(host.copy(bundledSha = ""), version))
    }

    @Test fun bindsTheApkVersionArchitectureAndBundledEngine() {
        val m = manifest(archive())
        assertTrue(m.fits(host))
        assertFalse(m.fits(host.copy(code = 119)))
        assertFalse(m.fits(host.copy(abi = "x86_64")))
        assertFalse(m.fits(host.copy(bundledSha = "c".repeat(64))))
        assertFalse(m.fits(host.copy(packageName = "other.app")))
        assertFalse(m.fits(host.copy(runtime = "linux-node24-v1")))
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
        assertFalse(approved.matchesApproval(approved, host.copy(code = 119)))
        assertFalse(manifest(zip, 1).matchesApproval(approved, host))
        assertFalse(manifest(zip, 3).matchesApproval(approved, host))
        assertFalse(approved.copy(notes = emptyMap()).matchesApproval(approved, host))
    }

    @Test fun signedBackupKeepsTheIndependentSignatureRuntimeAndRevisionChecks() = runBlocking {
        val mirror = "https://updates.example.org/sugardot.json"
        val apk = "DSH-Android-Linux-4.0.0-standalone-${host.abi}-release.apk"
        val app = Json.parseToJsonElement("""{"format":1,"packageName":"${host.packageName}","versionCode":118,
            "versionName":"4.0.0","minSdk":29,"signerSha256":"${"b".repeat(64)}",
            "apk":{"name":"$apk","size":1234,"sha256":"${"a".repeat(64)}",
            "urls":["${EngineUpdateManifest.REPO}/releases/download/v4.0.0/$apk"]}}""")
        suspend fun mirrored(engine: String): String {
            val index = envelope(buildJsonObject {
                put("kind", "sugardot-release-v1"); put("issuedAt", 1000); put("expiresAt", 2000)
                put("app", app); put("engine", engine)
            })
            return requireNotNull(fetchEngineIndex(host.abi, indexUrl = mirror, verifyIndex = {
                verifyUpdateIndex(it, listOf(keys.public), 1500).also { signed -> signed.app.requireAtLeast(host.code) }
            }) { if (it.url == mirror) index else throw UnknownHostException() })
        }
        val store = storeFor(temp.newFolder())
        val zip = archive()
        val approved = manifest(zip, 2)
        val result = store.offer(mirrored("\n${approved.raw}\n"))
        assertTrue(requireNotNull(result).matchesApproval(approved, host))
        val old = mirrored(manifest(zip, 1).raw)
        val linux = mirrored(envelope(JsonObject(payload(zip, 3) + ("runtime" to JsonPrimitive("linux-node24-v1")))))
        val unsigned = mirrored(payload(zip, 3).toString())
        rejects { store.offer(old) }
        rejects { store.offer(linux) }
        rejects { store.offer(unsigned) }
        assertEquals(approved, store.offer(approved.raw))
    }

    @Test fun resumesDownloadAndOnlyActivatesAfterExplicitIdleBoundary() = runBlocking {
        val zip = archive()
        val m = manifest(zip)
        val root = temp.newFolder()
        val store = storeFor(root)
        store.downloads.mkdirs()
        val downloader = ReleaseDownloader(object : UpdateNet {
            override fun text(url: String) = m.raw
            override fun open(url: String, from: Long): RangeBody {
                assertEquals("https://github.com/yan450863-ui/SugarDot/releases/download/agent-engine-1/SugarDot-Agent-1-${host.abi}.zip", url)
                assertEquals(17L, from)
                return RangeBody(from, zip.length(), zip.readBytes().drop(from.toInt()).toByteArray().inputStream())
            }
        }, retries = 0)
        downloader.partFile(store.downloads, m.artifact).writeBytes(zip.readBytes().take(17).toByteArray())
        val downloaded = downloader.download(m.artifact, store.downloads) { _, _ -> }
        assertEquals("${m.artifact.sha256}.zip", downloaded.name)
        store.prepare(m, downloaded)
        assertNull(store.selected())
        assertEquals(m, storeFor(root).queued())
        assertEquals(m, store.activate())
        assertNull(store.queued())
        assertEquals(m, storeFor(root).selected())
    }

    @Test fun replacementDeletesOldEngineAndNeverFallsBackOnDamage() {
        val store = storeFor(temp.newFolder())
        val firstZip = archive()
        val first = manifest(firstZip)
        store.prepare(first, firstZip); store.activate()
        val secondZip = archive(bundle + (EnginePackageStore.ENTRY to "export default 2"))
        val second = manifest(secondZip, 2)
        store.prepare(second, secondZip)
        assertEquals(first, store.selected())
        store.activate()
        assertFalse(store.directory(first).exists())
        File(store.directory(second), ".installed").delete()
        rejects { store.selected() }
    }

    @Test fun wrongDigestCannotChangeTheCurrentEngine() {
        val store = storeFor(temp.newFolder())
        val zip = archive()
        val m = manifest(zip)
        store.prepare(m, zip); store.activate()
        zip.appendText("damaged")
        rejects { store.prepare(m, zip) }
        assertNull(store.queued())
        assertEquals(m, store.selected())
    }

    @Test fun badArchivePathsAndWrongVersionsNeverBecomePending() {
        for (entries in listOf(
            bundle + ("../escaped" to "no"),
            bundle + ("/absolute" to "no"),
            bundle + ("C:\\escaped" to "no"),
            bundle + ("./.installed" to "no"),
            bundle + ("./engine-version.txt" to version),
            bundle + ("bin/glibc/system.node" to "linux"),
            bundle + ("lib/libvips.so.8" to "linux"),
            bundle - "engine-version.txt",
            bundle + ("engine-version.txt" to "wrong"),
        )) {
            val store = storeFor(temp.newFolder())
            val zip = archive(entries)
            rejects { store.prepare(manifest(zip), zip) }
            assertNull(store.queued())
            assertNull(store.selected())
        }
    }

    @Test fun missingEmptyOrDirectoryLaunchScriptsNeverReplaceCurrentEngine() {
        for (script in listOf(EnginePackageStore.ENTRY, EnginePackageStore.PRELOAD)) {
            for (entries in listOf(bundle - script, bundle + (script to ""), bundle - script + ("$script/" to ""))) {
                val store = storeFor(temp.newFolder())
                val first = archive()
                val active = manifest(first)
                store.prepare(active, first)
                store.activate()
                val invalid = archive(entries)
                val candidate = manifest(invalid, 2)
                rejects { store.prepare(candidate, invalid) }
                assertNull(store.queued())
                assertFalse(store.directory(candidate).exists())
                assertEquals(active, store.selected())
            }
        }
    }

    @Test fun cachedLaunchScriptsAreRecheckedOnReuseActivationAndStartup() {
        for (script in listOf(EnginePackageStore.ENTRY, EnginePackageStore.PRELOAD)) {
            val root = temp.newFolder()
            val store = storeFor(root)
            val zip = archive()
            val m = manifest(zip)
            store.prepare(m, zip)
            val file = File(store.directory(m), script)
            file.writeText("")
            rejects { store.prepare(m, zip) }
            rejects { storeFor(root).queued() }
            rejects { storeFor(root).activate() }
            assertNull(store.selected())
            file.writeText(bundle.getValue(script))
            assertEquals(m, store.activate())
            assertTrue(file.delete())
            rejects { storeFor(root).selected() }
        }
    }

    @Test fun newerApkIgnoresOldOverridesWithoutChangingThem() {
        val root = temp.newFolder()
        val store = storeFor(root)
        val other = storeFor(root, host.copy(code = 119))
        val zip = archive()
        val m = manifest(zip)
        assertFalse(requireNotNull(other.offer(m.raw)).fits(host.copy(code = 119)))
        rejects { other.prepare(m, zip) }
        store.prepare(m, zip)
        assertNull(other.activate())
        assertEquals(m, store.queued())
        store.activate()
        assertNull(other.selected())
        assertEquals(m, store.selected())
    }

    @Test fun engineCacheIdentitySeparatesRuntimeHostArchitectureAndBundledEngine() {
        val files = temp.newFolder()
        val root = engineUpdateStoreRoot(files, host)
        assertNotEquals(root, engineUpdateStoreRoot(files, host.copy(runtime = "linux-node24-v1")))
        assertNotEquals(root, engineUpdateStoreRoot(files, host.copy(code = host.code + 1)))
        assertNotEquals(root, engineUpdateStoreRoot(files, host.copy(abi = "x86_64")))
        assertNotEquals(root, engineUpdateStoreRoot(files, host.copy(bundledSha = "c".repeat(64))))
        assertTrue(root.path.contains(ANDROID_ENGINE_RUNTIME))
        val legacy = File(files, "engine-updates").apply { mkdirs() }
        val old = envelope(JsonObject(payload(archive()).toMutableMap().apply {
            remove("runtime")
            put("format", JsonPrimitive(1))
            put("version", JsonPrimitive(version.replace("android", "linux")))
        }))
        File(legacy, "pending.json").writeText(old)
        File(legacy, "current.json").writeText(old)
        File(legacy, "downloads").mkdirs()
        File(legacy, "downloads/old.part").writeText("old")
        val native = storeFor(root)
        assertNull(native.selected())
        assertNull(native.queued())
        assertNull(native.activate())
        assertFalse(native.downloads.exists())
        rejects { native.offer(old) }
    }

    @Test fun rechecksTheCachedVersionBeforeSwitchAndOnStartup() {
        val root = temp.newFolder()
        val store = storeFor(root)
        val zip = archive()
        val m = manifest(zip)
        store.prepare(m, zip)
        val cached = File(store.directory(m), "engine-version.txt")
        cached.writeText(version.replace("android", "linux"))
        rejects { store.prepare(m, zip) }
        rejects { store.queued() }
        rejects { store.activate() }
        assertNull(store.selected())
        cached.writeText(version)
        store.activate()
        cached.writeText(version.replace("arm64", "x64"))
        rejects { storeFor(root).selected() }
    }

    @Test fun canFinishAnActivationInterruptedAfterWritingCurrentMetadata() {
        val root = temp.newFolder()
        val store = storeFor(root)
        val zip = archive()
        val m = manifest(zip)
        store.prepare(m, zip); store.activate()
        File(root, "pending.json").writeText(m.raw)
        assertNull(storeFor(root).activate())
        assertEquals(m, store.selected())
        assertNull(store.queued())
        assertFalse(File(root, "pending.json").exists())
    }

    @Test fun refusesOldRevisionWithoutReplacingTheInstalledEngine() {
        val root = temp.newFolder()
        val store = storeFor(root)
        val zip = archive()
        val newer = manifest(zip, 2)
        store.prepare(newer, zip); store.activate()
        val oldZip = archive(bundle + (EnginePackageStore.ENTRY to "old"))
        val old = manifest(oldZip, 1)
        assertNull(store.offer(old.raw))
        rejects { store.prepare(old, oldZip) }
        rejects { store.prepare(manifest(oldZip, 2), oldZip) }
        rejects { store.prepare(manifest(zip, 3), zip) }
        File(root, "pending.json").writeText(old.raw)
        assertNull(store.queued())
        assertNull(store.activate())
        assertEquals(newer, store.selected())
    }

    @Test fun seenRevisionSurvivesRestartAndRejectsReplaysBeforeDownloadOrActivation() {
        val root = temp.newFolder()
        val store = storeFor(root)
        val zip = archive()
        val older = manifest(zip, 5)
        val newest = manifest(zip, 6)
        store.prepare(older, zip)
        assertEquals(newest, store.offer(newest.raw))
        val restarted = storeFor(root)
        rejects { restarted.offer(older.raw) }
        rejects { restarted.offer(manifest(archive(bundle + (EnginePackageStore.ENTRY to "other")), 6).raw) }
        rejects { restarted.prepare(older, zip) }
        assertNull(restarted.queued())
        assertNull(restarted.activate())
        assertEquals(newest, restarted.offer(newest.raw))
        restarted.prepare(newest, zip)
        assertEquals(newest, restarted.activate())
    }

    @Test fun publishingSignerProducesAManifestThePhoneCanVerify() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "tools/EngineUpdateSigner.java").isFile }
        val folder = temp.newFolder()
        val suffix = if (System.getProperty("os.name").orEmpty().startsWith("Windows")) ".exe" else ""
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
