package io.github.jackwener.dsh.core.engine

import io.github.jackwener.dsh.core.update.ATOM_ASSETS
import io.github.jackwener.dsh.core.update.ATOM_INDEX
import io.github.jackwener.dsh.core.update.ReleaseAsset
import io.github.jackwener.dsh.core.update.Sha256
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption
import java.security.cert.CertificateFactory
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LinuxV2Test {
    @get:Rule val temp = TemporaryFolder()
    private val files by lazy { temp.newFolder() }
    private val runtime get() = File(files, "linux-v2/runtime")
    private val cache get() = File(files, "linux-v2/packages")
    private val parts = mapOf("layers.json" to "signed", "base" to "debian", "python" to "expanded")
    private fun zip(entries: Map<String, String> = parts, prefix: String = "linux-v2/"): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, value) in entries) {
                val data = value.toByteArray()
                zip.putNextEntry(ZipEntry(prefix + name).apply {
                    method = ZipEntry.STORED
                    size = data.size.toLong()
                    crc = CRC32().apply { update(data) }.value
                    time = 1_800_000_000_000L
                })
                zip.write(data)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private val bundle = zip()
    private val descriptors = parts.map { (name, text) ->
        LinuxV2File(name, text.length.toLong(), Sha256.of(text.byteInputStream()), 10, 1)
    }
    private val manifest = LinuxV2Manifest("v2-test", descriptors.drop(1), descriptors.take(1),
        ReleaseAsset(bundle.size.toLong(), Sha256.of(bundle.inputStream()), listOf(LinuxV2Manifest.URL), "zip"))

    private fun kind(file: File) = when {
        file.isDirectory -> FileKind.DIRECTORY
        !file.exists() -> FileKind.NONE
        file.name in setOf("bin", "python3") || file.invariantSeparatorsPath.endsWith("/local/bin/node") -> FileKind.SYMLINK
        else -> FileKind.FILE
    }

    private fun store(m: LinuxV2Manifest = manifest, rename: (File, File) -> Boolean = File::renameTo) =
        LinuxV2Store(files, { m }, kind = ::kind, removeTree = { it.deleteRecursively() }, rename = rename)

    private fun load(bytes: ByteArray = bundle) = store().importPackage({ bytes.inputStream() }) { _, _ -> }
    @Test fun updateIndexAndRuntimeSwitchTogetherAfterSmoke() {
        assertTrue(LinuxV2Manifest.revision("4.0.10") > LinuxV2Manifest.revision("4.0.9"))
        for (invalid in listOf("4.0", "04.0.1", "4.-1.2", "4.0.1000000", "4.1.0/extra")) {
            assertThrows(IllegalArgumentException::class.java) { LinuxV2Manifest.revision(invalid) }
        }
        load()
        store().install(false, ::extract) {}
        val target = LinuxV2Manifest("new-id", descriptors.drop(1), descriptors.take(1), manifest.download, "4.0.1", "new-index")
        val next = store(target)
        next.importPackage({ bundle.inputStream() }) { _, _ -> }
        val index = File(runtime, LinuxV2Manifest.INDEX_FILE)
        assertThrows(IOException::class.java) { next.install(true, ::extract) { throw IOException("自检失败") } }
        assertEquals(runtime, store().installedRoot())
        assertFalse(index.exists())
        next.install(true, ::extract) { assertFalse(index.exists()) }
        assertEquals("new-index", index.readText())
        assertEquals(runtime, next.installedRoot())
        assertNull(store().installedRoot())
    }
    private var extracted = 0
    private fun extract(input: File, layer: LinuxV2File, target: File) {
        assertEquals(parts[layer.name], input.readText())
        extracted++
        val paths = if (layer.name == "base") listOf("opt/node/bin/node", "usr/local/bin/node", "usr/bin/bash", "usr/bin/git", "bin")
            else listOf("usr/bin/python3.13", "usr/bin/python3")
        for (path in paths) File(target, path).apply { parentFile!!.mkdirs(); writeText("ok") }
    }

    @Test fun queriesIgnoreLegacyTreesAndNeverInstallFromCache() {
        val old = File(files, "linux-runtime/old").apply { mkdirs() }
        File(files, "linux-packages").mkdir()
        assertNull(store().installedRoot())
        assertFalse(store().isPackageAvailable())
        assertFalse(File(files, "linux-v2").exists())
        val rejection = assertThrows(LinuxV2Exception::class.java) { load(zip(prefix = "linux-runtime/")) }
        assertTrue(rejection.message.orEmpty().contains("Linux v1"))
        assertTrue(rejection.message.orEmpty().contains("Linux v2"))
        assertThrows(LinuxDependencyMissingException::class.java) { store().install(false, ::extract) {} }
        load()
        assertTrue(store().isPackageAvailable())
        assertNull(store().installedRoot())
        assertFalse(runtime.exists())
        assertTrue(old.isDirectory)
        assertEquals(0, extracted)
    }

    @Test fun rejectsModifiedMissingExtraAndTrailingDataAndRetainsTheLastCache() {
        load()
        for (bytes in listOf(zip(parts + ("python" to "corrupt!")), zip(parts - "base"),
                zip(parts + ("../escape" to "no")), bundle + 42.toByte())) {
            assertThrows(IOException::class.java) { load(bytes) }
            assertEquals("expanded", File(cache, "python").readText())
        }
        assertFalse(File(cache.parentFile, "escape").exists())
        assertFalse(File(cache.parentFile, ".packages.pending").exists())
    }

    @Test fun initialInstallationPromotesOnlyAfterSmokeAndReusesHealthyRuntime() {
        load()
        assertThrows(IOException::class.java) { store().install(false, ::extract) { throw IOException("自检失败") } }
        assertFalse(runtime.exists())
        val installed = store().install(false, ::extract) { staged ->
            assertFalse(runtime.exists())
            assertTrue(File(staged, "usr/bin/python3.13").isFile)
        }
        assertEquals(runtime, installed)
        assertEquals(runtime, store().installedRoot())
        assertEquals(runtime, store().install(false, ::extract) { fail() })
        assertEquals(4, extracted)
    }

    @Test fun repairChecksEveryCachedFileEvenAtSameLengthBeforeTouchingRuntime() {
        load()
        val old = File(runtime, "old").apply { parentFile!!.mkdirs(); writeText("retain") }
        for ((name, bytes) in parts) {
            val file = File(cache, name)
            file.writeText("x".repeat(bytes.length))
            assertThrows(LinuxV2Exception::class.java) { store().install(true, ::extract) { fail() } }
            assertEquals(0, extracted)
            assertEquals("retain", old.readText())
            file.writeText(bytes)
        }
    }

    @Test fun damagedRuntimeRequiresExplicitRepairAndSurvivesFailedExtractionOrSmoke() {
        load()
        store().install(false, ::extract) {}
        File(runtime, "usr/bin/git").delete()
        val old = File(runtime, "old").apply { writeText("original") }
        assertNull(store().installedRoot())
        val error = assertThrows(LinuxV2Exception::class.java) { store().install(false, ::extract) { fail() } }
        assertTrue(error.message!!.contains("手动修复"))
        assertEquals(2, extracted)
        assertThrows(IOException::class.java) { store().install(true, { _, _, _ -> throw IOException() }) {} }
        assertThrows(IOException::class.java) { store().install(true, ::extract) { throw IOException("自检失败") } }
        assertEquals("original", old.readText())
        store().install(true, ::extract) { staged ->
            assertNotEquals(runtime, staged)
            assertEquals("original", old.readText())
        }
        assertFalse(old.exists())
        assertEquals(runtime, store().installedRoot())
    }

    @Test fun interruptedPromotionDoesNotTriggerAutomaticRepair() {
        load()
        val old = File(files, "linux-v2/.runtime.previous/old").apply { parentFile!!.mkdirs(); writeText("old") }
        assertNull(store().installedRoot())
        assertThrows(LinuxV2Exception::class.java) { store().install(false, ::extract) {} }
        assertThrows(IOException::class.java) { store().install(true, ::extract) { throw IOException() } }
        assertEquals("old", old.readText())
        assertEquals(runtime, store().install(true, ::extract) { assertTrue(old.isFile) })
        assertFalse(old.exists())
    }

    @Test fun renameFailureRestoresOriginalAndLeavesCacheIntact() {
        load()
        val old = File(runtime, "retained").apply { parentFile!!.mkdirs(); writeText("original") }
        val failing = store { from, to -> from.name != ".runtime.pending" && from.renameTo(to) }
        assertThrows(LinuxV2Exception::class.java) { failing.install(true, ::extract) {} }
        assertEquals("original", old.readText())
        assertTrue(store().isPackageAvailable())
        assertFalse(File(runtime.parentFile, ".runtime.pending").exists())
        assertFalse(File(runtime.parentFile, ".runtime.previous").exists())
    }

    @Test fun removalOnlyClearsManagedSlotsAndCanBeRepeatedWithoutAManifest() {
        val storage = LinuxV2Store(files, { error("卸载不依赖清单") }, ::kind, { it.deleteRecursively() })
        storage.remove()
        val root = File(files, "linux-v2")
        assertFalse(root.exists())
        load()
        store().install(false, ::extract) {}
        val keep = listOf("agent/session", "home/file", "linux-runtime/old", "linux-packages/old",
            "linux-v2/other", "linux-v2/.runtime.pending-other", "linux-v2/.install-lock").map {
            File(files, it).apply { parentFile!!.mkdirs(); writeText("保留") }
        }
        val slots = listOf("runtime", "packages", ".runtime.pending", ".runtime.previous",
            ".packages.pending", ".packages.previous").map {
            File(root, it).apply { mkdirs(); resolve("data").writeText("删除") }
        }
        repeat(2) {
            storage.remove()
            assertTrue(slots.none { it.exists() })
            assertTrue(keep.all { it.readText() == "保留" })
            assertFalse(store().isPackageAvailable())
        }
    }

    @Test fun removalHoldsTheInstallLockAndReleasesItOnFailure() {
        load()
        val lock = File(files, "linux-v2/.install-lock").toPath()
        FileChannel.open(lock, StandardOpenOption.WRITE).use { observer ->
            val storage = LinuxV2Store(files, { manifest }, ::kind, {
                assertThrows(OverlappingFileLockException::class.java) { observer.tryLock()?.close() }
                throw IOException("清理失败")
            })
            assertThrows(IOException::class.java) { storage.remove() }
            observer.tryLock().use { assertNotNull(it) }
        }
        store().remove()
        assertFalse(cache.exists())
    }

    @Test fun removalRefusesLinkedRootOrLockBeforeTouchingAnyChildren() {
        load()
        val root = File(files, "linux-v2")
        for (link in listOf(root, File(root, ".install-lock"))) {
            val storage = LinuxV2Store(files, { manifest }, kind = { file ->
                if (file == link) FileKind.SYMLINK else kind(file)
            }, removeTree = { fail("不应清理 $it") })
            assertThrows(LinuxV2Exception::class.java) { storage.remove() }
            assertTrue(cache.isDirectory)
        }
    }

    @Test fun linuxIndexPrefersIndependentChannelAndFallsBackOnIoFailure() {
        val primary = LinuxV2Manifest.INDEX_URL
        assertEquals("independent", LinuxDependencyDownload.fetchIndex { url, _ ->
            assertEquals(primary, url)
            "independent"
        })
        val calls = mutableListOf<String>()
        val raw = LinuxDependencyDownload.fetchIndex { url, _ ->
            calls += url
            when (url) {
                primary -> throw IOException("offline")
                ATOM_INDEX -> """{"tag_name":"v4.2.0","prerelease":false}"""
                else -> "snapshot"
            }
        }
        assertEquals(listOf(primary, ATOM_INDEX, "$ATOM_ASSETS/v4.2.0/linux-v2.json"), calls)
        assertEquals("snapshot", raw)
    }

    @Test fun linuxFallbackRejectsUnpublishedReleases() {
        for (flag in listOf("draft", "prerelease")) {
            assertThrows(LinuxV2Exception::class.java) {
                LinuxDependencyDownload.fetchIndex { url, _ ->
                    if (url == LinuxV2Manifest.INDEX_URL) throw IOException("offline")
                    assertEquals(ATOM_INDEX, url)
                    """{"tag_name":"v4.2.0","draft":${flag == "draft"},"prerelease":${flag == "prerelease"}}"""
                }
            }
        }
    }

    @Test fun linuxMirrorOnlyForThePublishedArchive() {
        val asset = LinuxDependencyDownload.artifactFor(LinuxV2Manifest.ABI)!!
        val urls = LinuxDependencyDownload.withMirror(asset).urls
        assertEquals(LinuxV2Manifest.URL, urls.first())
        assertTrue(urls.last().startsWith("https://atomgit.com/"))
        assertTrue(urls.last().endsWith("/v4.1.11/" + urls.first().substringAfterLast('/')))
        val future = asset.copy(sha256 = "a".repeat(64))
        assertEquals(future, LinuxDependencyDownload.withMirror(future))
    }

    @Test fun arm64OnlyAndSmokeUsesPreExpandedTools() {
        assertNull(LinuxDependencyDownload.artifactFor("x86_64"))
        assertTrue(LinuxDependencyDownload.artifactFor(LinuxV2Manifest.ABI)!!.urls.single().contains("/v4.0.0/DSH-Linux-Dependencies-v2-"))
        val command = LinuxRuntimeInstaller.smokeCommand.joinToString(" ")
        for (tool in listOf("/bin/bash", "/usr/bin/python3", "/usr/local/bin/node", "/usr/bin/git")) assertTrue(tool in command)
        assertFalse("dpkg" in command)
    }

    @Test fun realPythonTarPreservesExecutableAndInterpreterLink() {
        val tar = System.getenv("LINUX_V2_PYTHON_TAR")
        assumeTrue(tar != null)
        val modes = mutableMapOf<File, Int>()
        val links = mutableMapOf<File, String>()
        val fs = object : FsOps {
            override fun lstat(file: File) = when {
                file in links -> FileKind.SYMLINK
                file.isDirectory -> FileKind.DIRECTORY
                file.isFile -> FileKind.FILE
                else -> FileKind.NONE
            }
            override fun chmod(file: File, mode: Int) { modes[file] = mode }
            override fun symlink(target: String, link: File) { links[link] = target }
        }
        val stats = File(requireNotNull(tar)).inputStream().buffered().use { TarExtractor(fs).extract(it, files) }
        assertEquals(853, stats.entries)
        assertEquals(27_266_187L, stats.bytes)
        assertEquals(20, stats.symlinks)
        assertEquals("python3.13", links[File(files, "usr/bin/python3")])
        assertEquals(493, modes[File(files, "usr/bin/python3.13")])
        assertTrue(File(files, "usr/lib/python3.13/ensurepip/__init__.py").isFile)
        println("Linux v2 TarExtractor Python $stats")
    }

    /** Optional end-to-end publisher check. Inputs are the generated assets, ZIP and public certificate. */
    @Test fun verifiesAndImportsTheSignedReleaseAndRejectsTampering() {
        val output = System.getenv("LINUX_V2_OUT")
        val cert = System.getenv("LINUX_V2_CERT")
        assumeTrue(output != null && cert != null)
        val key = CertificateFactory.getInstance("X.509").generateCertificate(Base64.getDecoder().decode(cert).inputStream()).publicKey
        val assets = File(output, "engine-native-arm64/linux-v2")
        fun verified(change: String? = null, abi: String = LinuxV2Manifest.ABI) = LinuxV2Manifest.verify(abi, listOf(key)) { name ->
            val bytes = File(assets, name).readBytes()
            if (change == name) bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
            bytes
        }
        val release = verified()
        val index = File(output, "dependencies/linux-v2.json").readText()
        val fromIndex = LinuxV2Manifest.parseIndex(index, listOf(key))
        assertEquals(release.identity, fromIndex.identity)
        assertEquals(release.download, fromIndex.download)
        assertEquals(release.release, fromIndex.release)
        assertThrows(Exception::class.java) { LinuxV2Manifest.parseIndex(index, emptyList()) }
        assertThrows(Exception::class.java) { LinuxV2Manifest.parseIndex(index.replace("layers.json", "unknown"), listOf(key)) }
        assertEquals(LinuxDependencyDownload.artifactFor(LinuxV2Manifest.ABI), release.download)
        assertEquals(5, release.files.size)
        for (name in listOf("manifest.json", "manifest.json.sig", "layers.json", "download.json")) {
            assertThrows(Exception::class.java) { verified(name) }
        }
        assertThrows(IllegalArgumentException::class.java) { verified(abi = "x86_64") }
        val zip = File(output, "dependencies/" + release.download.urls.single().substringAfterLast('/'))
        assertEquals(release.download.size, zip.length())
        var percent = 0L
        val storage = store(release)
        storage.importPackage({ zip.inputStream() }) { done, total -> percent = done * 100 / total }
        assertEquals(100L, percent)
        assertTrue(storage.isPackageAvailable())
        assertNull(storage.installedRoot())
        println("Linux v2 signed ZIP verified and imported, ${zip.length()} bytes, ${release.layers.size} layers")
    }
}
