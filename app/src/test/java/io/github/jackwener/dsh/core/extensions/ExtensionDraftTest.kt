package io.github.jackwener.dsh.core.extensions

import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Test

class ExtensionDraftTest {
    private val draft = ExtensionDraft("demo-test", "a: b", "line 1\n'hello'", false)
    private fun files(d: ExtensionDraft): Map<String, String> {
        val bytes = ByteArrayOutputStream().also { d.writeTo(it) }.toByteArray()
        return ZipInputStream(bytes.inputStream()).use { z -> generateSequence { z.nextEntry }.associate { it.name to z.readBytes().decodeToString() } }
    }
    @Test fun skill() {
        assertEquals("---\nname: \"demo-test\"\ndescription: \"a: b\"\n---\n\nline 1\n'hello'\n", files(draft)["demo-test/SKILL.md"])
        assertFalse(draft.copy(name = "../test").valid)
    }
    @Test fun plugin() {
        val entries = files(draft.copy(plugin = true))
        assertTrue(entries.getValue("package.json").contains("./cordis.patch.yml"))
        assertTrue(entries.getValue("cordis.patch.yml").contains("'demo-test'"))
        assertTrue(entries.getValue("index.js").contains("return \"line 1\\n'hello'\""))
    }
}
