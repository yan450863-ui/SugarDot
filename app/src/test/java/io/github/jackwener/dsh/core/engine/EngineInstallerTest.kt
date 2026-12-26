package io.github.jackwener.dsh.core.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineInstallerTest {
    @get:Rule val temp = TemporaryFolder()

    private fun archive(vararg files: Pair<String, ByteArray>) = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            files.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
    }.toByteArray().inputStream()

    @Test fun extractsAdjacentAndMultiBufferFiles() {
        val dir = temp.newFolder("engine")
        val files = arrayOf("lib/a" to ByteArray(75005) { it.toByte() }, "lib/b" to byteArrayOf(9),
            "lib/sub/empty" to byteArrayOf(), "index" to byteArrayOf(1))
        unpackEngine(archive(*files), dir)
        files.forEach { (name, bytes) -> assertArrayEquals(bytes, File(dir, name).readBytes()) }
    }

    @Test fun rejectsSiblingSharingRootPrefix() {
        val dir = temp.newFolder("engine")
        val target = "../engine-other/bad"
        assertThrows(IllegalArgumentException::class.java) { unpackEngine(archive(target to byteArrayOf(1)), dir) }
        assertFalse(File(dir, target).exists())
    }
}
