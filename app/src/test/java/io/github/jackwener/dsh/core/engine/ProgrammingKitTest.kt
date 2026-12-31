package io.github.jackwener.dsh.core.engine

import io.github.jackwener.dsh.core.engine.ProgrammingKit.State
import io.github.jackwener.dsh.core.engine.ProgrammingKit.Version
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class ProgrammingKitTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun stagingKeepsIndependentDownloadsAndMovesOnlyThePrivateImport() {
        val cache = temporary.newFile("component.bin").apply { writeText("download") }
        val home = temporary.newFolder("android-kit")
        val part = File(home, "component")
        ProgrammingKit.stageInput(cache, part, disposable = false)
        assertEquals("download", part.readText())
        part.writeText("changed")
        assertEquals("download", cache.readText())

        val original = temporary.newFile("chosen.zip").apply { writeText("archive") }
        val copy = original.copyTo(File(temporary.root, "module-import.zip"))
        val input = File(home, "kit.zip")
        ProgrammingKit.stageInput(copy, input, disposable = true)
        assertFalse(copy.exists())
        assertEquals(original.readText(), input.readText())
    }

    private val opt by lazy { temporary.newFolder("opt") }
    private val links = mutableSetOf<File>()
    private val store by lazy {
        ProgrammingKit.Store(temporary.root, lstat = { file ->
            when {
                file in links -> FileKind.SYMLINK
                file.isDirectory -> FileKind.DIRECTORY
                file.isFile -> FileKind.FILE
                else -> FileKind.NONE
            }
        }, removeTree = { file ->
            check(file.toPath().startsWith(opt.toPath()) && file != opt)
            check(file.deleteRecursively())
        })
    }

    private fun prepare(version: Version, dir: File = File(opt, version.directory)): File {
        check(dir.mkdir())
        File(dir, "ready").writeText(version.hash)
        val jars = listOf("android.jar", "apksigner.jar", "d8.jar") + if (version == Version.V2) listOf(
            "gradle/lib/gradle-launcher-9.8.2.jar", "sdk/platforms/android-36/android.jar", "sdk/build-tools/36.0.0/dexdump",
        ) else emptyList()
        for (path in jars) File(dir, path).apply { parentFile!!.mkdirs(); writeText("jar") }
        return dir
    }

    @Test fun upgradeKeepsV1AndRemovalRestoresItsOriginalSigningKey() {
        assertEquals(State.Missing, ProgrammingKit.state(null))
        val v1 = prepare(Version.V1)
        val original = File(v1, "debug.jks").apply { writeText("original") }
        assertEquals(State.Installed, store.versions().state)
        assertTrue(store.versions().accepts(Version.V2))
        assertFalse(store.versions().accepts(Version.V1))
        store.stage(Version.V2, KitSources.BASE) { prepare(Version.V2, it) }
        val v2 = File(opt, Version.V2.directory)
        assertEquals(Version.V2, store.versions().active)
        assertFalse(store.versions().accepts(Version.V2))
        assertThrows(IllegalStateException::class.java) { store.remove(Version.V1) }
        store.remove(Version.V2)
        assertFalse(v2.exists())
        assertEquals("original", original.readText())
        assertEquals(Version.V1, store.versions().active)
        assertEquals(State.Installed, store.versions().state)
        store.remove(Version.V1)
        assertEquals(State.Missing, store.versions().state)
        assertEquals("original", File(opt, "sugar-android-debug.jks").readText())
    }

    @Test fun v2AloneCanBeRemovedWithoutOverwritingExistingKey() {
        val v2 = prepare(Version.V2)
        val key = File(v2, "debug.jks").apply { writeText("local") }
        val saved = File(opt, "sugar-android-debug.jks").apply { writeText("saved") }
        assertThrows(IllegalStateException::class.java) { store.remove(Version.V2) }
        assertEquals("saved", saved.readText())
        assertEquals("local", key.readText())
        assertEquals(State.Installed, store.versions().state)
        check(saved.delete())
        store.remove(Version.V2)
        assertEquals(State.Missing, store.versions().state)
        assertEquals("local", saved.readText())
    }

    @Test fun incompleteV2NeverMasksInstalledV1OrPassesAsSuccessfulUpgrade() {
        prepare(Version.V1)
        val v2 = prepare(Version.V2)
        for (path in listOf("gradle/lib/gradle-launcher-9.8.2.jar", "sdk/platforms/android-36/android.jar", "d8.jar")) {
            val jar = File(v2, path)
            check(jar.delete())
            assertEquals(State.Broken, store.inspect(Version.V2))
            assertEquals(Version.V1, store.versions().active)
            assertEquals(State.Installed, store.versions().state)
            jar.writeText("jar")
        }
        File(v2, "ready").writeText(Version.V1.hash)
        assertEquals(State.Broken, store.inspect(Version.V2))
        assertEquals(Version.V2, store.versions().removable)
        store.remove(Version.V2)
        assertEquals(Version.V1, store.versions().active)
    }

    @Test fun markersAndIntermediateDirectoriesMustNotBeLinks() {
        val v2 = prepare(Version.V2)
        for (path in listOf("ready", "gradle/lib", "sdk", "sdk/platforms/android-36/android.jar")) {
            links.add(File(v2, path))
            assertEquals(State.Broken, store.versions().state)
            links.clear()
        }
        assertEquals(State.Installed, store.versions().state)
        File(v2, "ready").appendText("\n")
        assertEquals(State.Broken, store.versions().state)
    }

    @Test fun incompleteGradleSdkDoesNotReplaceWorkingV1() {
        prepare(Version.V1)
        val v2 = prepare(Version.V2)
        assertTrue(File(v2, "sdk/build-tools/36.0.0/dexdump").delete())
        assertEquals(State.Broken, store.versions().v2)
        assertEquals(Version.V1, store.versions().active)
    }

    @Test fun stagedUpdatePreservesLocalKeyAndOnlyAcceptsNewerRevisions() {
        val dir = prepare(Version.V2)
        val key = File(dir, "debug.jks").apply { writeText("original") }
        assertEquals(KitSources.BASE, store.versions().revision)
        val revision = KitSources.BASE + 1
        store.stage(Version.V2, revision) { next ->
            prepare(Version.V2, next)
            File(next, ".revision").writeText(revision.toString())
            assertEquals("original", key.readText())
        }
        val installed = store.versions()
        assertEquals(Version.V2, installed.active)
        assertEquals(revision, installed.revision)
        assertEquals("original", key.readText())
        assertTrue(installed.accepts(Version.V2, revision + 1))
        for (older in listOf(KitSources.BASE, revision)) {
            assertThrows(IllegalStateException::class.java) {
                store.stage(Version.V2, older) { fail("Rejected update reached preparation") }
            }
        }
    }

    @Test fun failedPreparationIncompleteKitAndKeyConflictKeepTheLiveCompiler() {
        val dir = prepare(Version.V2)
        val key = File(dir, "debug.jks").apply { writeText("original") }
        val marker = File(dir, "android.jar").apply { writeText("live") }
        fun rejected(change: (File) -> Unit) {
            assertThrows(IllegalStateException::class.java) {
                store.stage(Version.V2, KitSources.BASE + 1) { next -> change(prepare(Version.V2, next)) }
            }
            assertEquals("original", key.readText())
            assertEquals("live", marker.readText())
            assertEquals(Version.V2, store.versions().active)
            assertFalse(File(opt, ".${dir.name}.pending").exists())
        }
        rejected { error("interrupted") }
        rejected { assertTrue(File(it, "d8.jar").delete()) }
        rejected { File(it, "debug.jks").writeText("foreign") }
    }

    @Test fun invalidRevisionFallsBackToV1AndAllowsRepair() {
        prepare(Version.V1)
        val receipt = File(prepare(Version.V2), ".revision")
        for (value in listOf("1", "100000", "bad")) {
            receipt.writeText(value)
            val state = store.versions()
            assertEquals(State.Broken, state.v2)
            assertEquals(Version.V1, state.active)
            assertTrue(state.accepts(Version.V2))
        }
    }

    @Test fun archiveMustMatchBothPinnedSizeAndDigest() {
        assertEquals(Version.V1, ProgrammingKit.identify(172768031L, Version.V1.hash))
        assertNull(ProgrammingKit.identify(Version.V1.size, Version.V2.hash))
        assertNull(ProgrammingKit.identify(Version.V2.size, Version.V1.hash))
        assertEquals(Version.V2, ProgrammingKit.identify(Version.V2.size, Version.V2.hash))
        assertThrows(IllegalArgumentException::class.java) {
            ProgrammingKit.copyVerified("short".byteInputStream(), ByteArrayOutputStream())
        }
    }
}
