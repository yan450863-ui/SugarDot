package io.github.jackwener.dsh.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File

class TarExtractorTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `extracts files and preserves Linux links without following them`() {
        val target = temporary.newFolder()
        val fs = TestFs()
        val archive = entry("usr/bin/node", contents = "node") +
            entry("usr/local/bin/node", type = '2', link = "/usr/bin/node") + ByteArray(1024)

        val stats = TarExtractor(fs).extract(archive.inputStream(), target)

        assertEquals("node", File(target, "usr/bin/node").readText())
        assertEquals("/usr/bin/node", fs.links[File(target, "usr/local/bin/node").path])
        assertEquals(TarExtractor.Stats(2, 1, 0, 1, 4), stats)
    }

    @Test fun `rejects traversal and writes through a preceding symlink`() {
        val target = temporary.newFolder()
        val fs = TestFs()
        for (name in listOf("../escape", "/absolute", "nested/../../escape")) {
            assertThrows(ArchiveException::class.java) {
                TarExtractor(fs).extract(entry(name, contents = "bad").inputStream(), target)
            }
        }
        val archive = entry("linked", type = '2', link = "../outside") +
            entry("linked/file", contents = "bad")
        assertThrows(ArchiveException::class.java) {
            TarExtractor(fs).extract(archive.inputStream(), target)
        }
        assertFalse(File(target.parentFile, "escape").exists())
    }

    @Test fun `rejects incomplete contents and oversized binary sizes`() {
        val target = temporary.newFolder()
        val archive = entry("file", contents = "contents")
        assertThrows(EOFException::class.java) {
            TarExtractor(TestFs()).extract(archive.copyOf(514).inputStream(), target)
        }
        val overflow = entry("overflow").copyOf(512)
        overflow[124] = 0x80.toByte()
        overflow[125] = 1
        checksum(overflow)
        assertThrows(ArchiveException::class.java) {
            TarExtractor(TestFs()).extract(overflow.inputStream(), temporary.newFolder())
        }
    }

    @Test fun `second layer appends files beneath existing directories and rejects replacements`() {
        val target = temporary.newFolder()
        val fs = TestFs()
        TarExtractor(fs).extract(entry("opt/node/bin/node", contents = "node").inputStream(), target)
        val layer = entry("opt/dsh-python/packages/python.deb", contents = "deb")
        val stats = TarExtractor(fs).extract(layer.inputStream(), target)
        assertEquals("node", File(target, "opt/node/bin/node").readText())
        assertEquals("deb", File(target, "opt/dsh-python/packages/python.deb").readText())
        assertEquals(3L, stats.bytes)
        assertThrows(ArchiveException::class.java) {
            TarExtractor(fs).extract(entry("opt", type = '2', link = "../outside").inputStream(), target)
        }
        assertThrows(ArchiveException::class.java) {
            TarExtractor(fs).extract(entry("opt/node/bin/node", contents = "replaced").inputStream(), target)
        }
    }

    private class TestFs : FsOps {
        val links = mutableMapOf<String, String>()
        override fun lstat(file: File) = when {
            file.path in links -> FileKind.SYMLINK
            file.isDirectory -> FileKind.DIRECTORY
            file.isFile -> FileKind.FILE
            else -> FileKind.NONE
        }
        override fun symlink(target: String, link: File) { links[link.path] = target }
        override fun chmod(file: File, mode: Int) = Unit
    }

    private fun entry(name: String, type: Char = '0', link: String = "", contents: String = ""): ByteArray {
        val header = ByteArray(512)
        val data = contents.toByteArray()
        name.toByteArray().copyInto(header)
        "0000755".toByteArray().copyInto(header, 100)
        data.size.toString(8).padStart(11, '0').toByteArray().copyInto(header, 124)
        header[156] = type.code.toByte()
        link.toByteArray().copyInto(header, 157)
        checksum(header)
        return ByteArrayOutputStream().apply {
            write(header)
            write(data)
            write(ByteArray((512 - data.size % 512) % 512))
        }.toByteArray()
    }

    private fun checksum(header: ByteArray) {
        (148 until 156).forEach { header[it] = ' '.code.toByte() }
        val sum = header.sumOf { it.toInt() and 255 }
        (sum.toString(8).padStart(6, '0') + "\u0000 ").toByteArray().copyInto(header, 148)
    }
}
