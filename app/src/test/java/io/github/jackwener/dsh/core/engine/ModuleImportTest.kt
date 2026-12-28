package io.github.jackwener.dsh.core.engine

import io.github.jackwener.dsh.core.engine.ModuleImport.Fingerprint
import io.github.jackwener.dsh.core.engine.ModuleImport.Kind
import io.github.jackwener.dsh.core.engine.ProgrammingKit.Version
import io.github.jackwener.dsh.core.update.ReleaseAsset
import io.github.jackwener.dsh.core.update.Sha256
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class ModuleImportTest {
    @Test fun linuxAndBothKitsRequireExactLengthAndDigest() {
        val linux = ReleaseAsset(321L, "a".repeat(64), emptyList(), "zip")
        for ((id, kind) in listOf(
            Fingerprint(linux.size, linux.sha256) to Kind.Linux,
            Fingerprint(Version.V1.size, Version.V1.hash) to Kind.Java,
            Fingerprint(Version.V2.size, Version.V2.hash) to Kind.Android,
        )) {
            assertEquals(kind, ModuleImport.identify(id, linux))
            assertNull(ModuleImport.identify(id.copy(size = id.size - 1), linux))
            assertNull(ModuleImport.identify(id.copy(sha256 = "0".repeat(64)), linux))
        }
    }

    @Test fun exactLimitIsAcceptedAndOverflowIsNeverWrittenOrCounted() {
        val bytes = ByteArray(128 * 1024 + 1) { it.toByte() }
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        val size = bytes.size.toLong()
        val id = ModuleImport.copy(bytes.inputStream(), output, size) { progress.add(it) }
        assertEquals(Fingerprint(size, Sha256.of(bytes.inputStream())), id)
        assertArrayEquals(bytes, output.toByteArray())
        assertEquals(size, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> a < b })

        output.reset()
        progress.clear()
        assertThrows(IllegalArgumentException::class.java) {
            ModuleImport.copy(bytes.inputStream(), output, size - 1) { progress.add(it) }
        }
        assertTrue(output.size() < bytes.size)
        assertEquals(output.size().toLong(), progress.lastOrNull() ?: 0L)
        assertTrue(progress.all { it < size })
    }
}
