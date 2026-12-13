package io.github.jackwener.dsh.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.zip.ZipInputStream

class LegacyLinuxTest {
    private val base = "ada3f8ab46275ea9d34e3988b9f7c23e0cf7349404425ab41e6cd71b94e72dec"
    private val python = "9cd1e86b693f31073e3e68c8ba50f9c5924e3c4960496bb40f78f593a852f81a"
    private val arm = "base-$base-python-$python"
    private val x64 = "base-32a11fc432afb0d1f61c9d52a9455dd924520b9c1b29aaef53d6f1e5f2c27688-" +
        "python-e20520b4fcba03f159b80a9b52f858f992e4f7261b793baa03d2428ee8f3e295"
    private val other = "base-$base-python-${"4".repeat(64)}"
    private val marker = ".dsh-base-installed"
    private val manifest = "legacy-linux-manifest.json"
    private val files = Node()
    private val runtime = files.mkdir("linux-runtime").apply { file(".install-lock", "") }
    private val store = LegacyLinuxStore(files)

    @Test fun `absent runtime never creates files or opens a destination`() {
        files.children.clear()
        assertEquals(LegacyLinuxInfo(0, false), store.inspect())
        assertThrows(IOException::class.java) { store.export { error("opened an empty export") } }
        store.clear(confirmed = true)
        assertTrue(files.children.isEmpty())
    }

    @Test fun `a self consistent unknown release sharing the base hash is not v1`() {
        val v2 = install(other)
        assertEquals(LegacyLinuxInfo(0, false), store.inspect())
        store.clear(confirmed = true)
        assertTrue(v2.untouched())
        assertTrue(runtime.children[other] === v2)
        assertFalse(runtime.listed)
    }

    @Test fun `inspect counts both v1 architectures and link text but never opens the user files`() {
        val root = install(arm)
        install(x64)
        val data = root.mkdir("home").file("个人笔记", "测试内容")
        val link = root.link("sdcard", "/storage/emulated/0")
        val binariesAndMarker = 129L + "node".length + "python".length
        assertEquals(LegacyLinuxInfo(binariesAndMarker * 2 + data.metadata.size + link.metadata.size, true), store.inspect())
        assertFalse(data.read)
        assertFalse(link.read)
        assertFalse(root.writable)
        assertFalse(runtime.locked)
    }

    @Test fun `ZIP records arbitrary personal files empty directories modes and link targets`() {
        val root = install(arm)
        val notes = root.mkdir("root").mkdir(".local").mkdir("自建文件")
        val contents = ByteArray(150_000) { (it % 197).toByte() }
        notes.file("日记\".dat", "").apply {
            data = contents
            metadata = metadata.copy(mode = 0b110_000_000, size = data.size.toLong())
        }
        root.mkdir("home").mkdir("empty")
        val links = mapOf("sdcard" to "/storage/emulated/0", "loop" to ".", "outside" to "../../home/secret",
            "broken" to "missing\n\"note", "bin" to "usr/bin")
        links.forEach { (name, target) -> root.link(name, target) }
        val output = ByteArrayOutputStream()
        store.export { output }
        val zip = unzip(output)
        val prefix = "rootfs/$arm"
        assertEquals(manifest, zip.keys.last())
        assertTrue(zip.keys.all { it == manifest || it.startsWith("$prefix/") })
        assertTrue("$prefix/home/empty/" in zip)
        assertArrayEquals(contents, zip["$prefix/root/.local/自建文件/日记\".dat"])
        assertEquals("$base\n$python", zip.getValue("$prefix/$marker").decodeToString())
        val json = Json.parseToJsonElement(zip.getValue(manifest).decodeToString()).jsonObject
        val records = json.getValue("entries").jsonArray.map { it.jsonObject }
            .associateBy { it.getValue("path").jsonPrimitive.content }
        assertEquals(links.size + zip.size - 1, records.size)
        assertEquals("384", records.getValue("$prefix/root/.local/自建文件/日记\".dat")["mode"].toString())
        links.forEach { (name, target) ->
            assertFalse("$prefix/$name" in zip)
            val record = records.getValue("$prefix/$name")
            assertEquals("symlink", record.getValue("type").jsonPrimitive.content)
            assertEquals(target, record.getValue("target").jsonPrimitive.content)
            assertFalse(root[name].read)
        }
        assertTrue(root.children.isNotEmpty())
        assertFalse(runtime.locked)
    }

    @Test fun `cancelled clear does not even open the runtime`() {
        val root = install(arm)
        store.clear(confirmed = false)
        assertTrue(files.untouched())
        assertTrue(runtime.children[arm] === root)
    }

    @Test fun `confirmed clear makes parents writable first and unlinks only the recognized trees`() {
        val ignored = listOf("agent", "home", "dsh-home", "workspaces", "linux-packages", "linux-v2")
        ignored.forEach { files.mkdir(it).file("secret", "private") }
        install(other)
        val root = install(arm)
        root.link("external", "../../agent")
        root.mkdir("root").file("personal", "notes")
        install(x64)
        store.clear(confirmed = true)
        assertEquals(setOf(".install-lock", other), runtime.children.keys)
        assertTrue(runtime[other].untouched())
        assertTrue(ignored.all { files[it].untouched() && "secret" in files[it].children })
        assertEquals(setOf("linux-runtime"), files.lookups)
        assertEquals(marker, root.removed.last())
        assertEquals(LegacyLinuxInfo(0, false), store.inspect())
        store.clear(confirmed = true)
    }

    @Test fun `destination must be external to SugarDot and use the current user content provider`() {
        val app = "io.github.jackwener.dsh.linux.standalone"
        val provider = "com.android.externalstorage.documents"
        validateLegacyLinuxDestination(app, "content", provider)
        for (authority in listOf(null, "", "$app.workspace", "$app.files", "10@$provider", "0@$app.workspace")) {
            assertThrows(IOException::class.java) { validateLegacyLinuxDestination(app, "content", authority) }
        }
        assertThrows(IOException::class.java) { validateLegacyLinuxDestination(app, "file", provider) }
    }

    @Test fun `destination failure propagates releases the lock and leaves v1 untouched`() {
        val root = install(arm)
        val before = store.inspect()
        val output = object : OutputStream() {
            override fun write(value: Int) { throw IOException("full") }
        }
        assertThrows(IOException::class.java) { store.export { output } }
        assertFalse(runtime.locked)
        assertFalse(root.writable)
        assertTrue(root.removed.isEmpty())
        assertEquals(before, store.inspect())
    }

    @Test fun `reject linked parents roots markers locks and intermediate binary directories`() {
        val root = install(arm)
        for ((parent, name) in listOf(files to "linux-runtime", runtime to arm, runtime to ".install-lock",
            root to marker, root to "usr", root["opt"] to "node", root["usr"]["bin"] to "python3.13")) {
            val saved = parent[name]
            val link = parent.link(name, "../../agent")
            assertRefusal()
            assertFalse(link.read || link.listed || link.writable)
            parent.children[name] = saved
        }
    }

    @Test fun `one damaged installation prevents any mutation of the other`() {
        val good = install(arm)
        val bad = install(x64)
        bad.file(marker, "$base\n$python")
        assertRefusal()
        bad.children.remove(marker)
        assertRefusal()
        assertFalse(good.writable)
        assertTrue(good.removed.isEmpty())
    }

    @Test fun `foreign owners mounts hard links special files and unsafe names fail before opening output`() {
        val root = install(arm)
        val user = root.file("user", "personal")
        val ordinary = user.metadata
        for (invalid in listOf(ordinary.copy(uid = 20001), ordinary.copy(device = 99), ordinary.copy(links = 2),
            ordinary.copy(kind = LegacyLinuxKind.OTHER), ordinary.copy(size = -1))) {
            user.metadata = invalid
            assertRefusal()
        }
        user.metadata = ordinary
        for (invalid in listOf("..", "../outside", "\\absolute", "/absolute", "a\u0000b")) {
            root.file(invalid, "unsafe")
            assertRefusal()
            root.children.remove(invalid)
        }
        assertFalse(user.read)
        assertFalse(root.writable)
    }

    @Test fun `export stops if a path is replaced or a file length changes while copying`() {
        val root = install(arm)
        val data = root.file("user", "notes")
        assertThrows(IOException::class.java) {
            store.export { root.link("user", "../../agent"); ByteArrayOutputStream() }
        }
        assertFalse(root["user"].read)
        root.children["user"] = data
        for (changed in listOf("n", "notes grew")) {
            data.data = changed.toByteArray()
            val output = ByteArrayOutputStream()
            assertThrows(IOException::class.java) { store.export { output } }
            assertFalse(manifest in unzip(output))
        }
        assertFalse(runtime.locked)
        assertFalse(root.writable)
    }

    @Test fun `busy installation and cancellation during preflight are read only`() {
        val root = install(arm)
        runtime.locked = true
        assertThrows(IOException::class.java) { store.clear(confirmed = true) }
        runtime.locked = false
        var remaining = 4
        val cancelling = LegacyLinuxStore(files) { if (--remaining == 0) throw CancellationException() }
        assertThrows(CancellationException::class.java) { cancelling.clear(confirmed = true) }
        assertFalse(runtime.locked)
        assertTrue(root.removed.isEmpty())
        assertFalse(root.writable)
    }

    private fun install(directory: String): Node = runtime.mkdir(directory).apply {
        file(marker, directory.removePrefix("base-").replace("-python-", "\n"))
        mkdir("opt").mkdir("node").mkdir("bin").file("node", "node")
        mkdir("usr").mkdir("bin").file("python3.13", "python")
    }

    private fun assertRefusal() {
        assertThrows(IOException::class.java) { store.inspect() }
        assertThrows(IOException::class.java) { store.export { error("opened a destination before validation") } }
        assertThrows(IOException::class.java) { store.clear(confirmed = true) }
        assertTrue(runtime.removed.isEmpty())
        assertFalse(runtime.locked)
    }

    private fun unzip(output: ByteArrayOutputStream) = ZipInputStream(output.toByteArray().inputStream()).use { zip ->
        buildMap {
            while (true) {
                val item = zip.nextEntry ?: break
                put(item.name, zip.readBytes())
            }
        }
    }

    /** Pure in-memory directories. Every operation asserts its kind, so a link can never act as a file or directory. */
    private class Node(kind: LegacyLinuxKind = LegacyLinuxKind.DIRECTORY, var data: ByteArray = byteArrayOf()) : LegacyLinuxDirectory {
        override var metadata = LegacyLinuxStat(kind, 1, System.identityHashCode(this).toLong(), 1, data.size.toLong(),
            0b101_000_000, 10001, 10001, 1000, 0, 1001, 0)
        val children = linkedMapOf<String, Node>()
        val removed = mutableListOf<String>()
        val lookups = mutableSetOf<String>()
        var writable = false
        var listed = false
        var read = false
        var locked = false

        fun untouched() = !listed && !read && !writable && lookups.isEmpty() && removed.isEmpty()
        operator fun get(name: String) = children.getValue(name)
        fun mkdir(name: String) = Node().also { children[name] = it }
        fun file(name: String, value: String) = Node(LegacyLinuxKind.FILE, value.toByteArray()).also { children[name] = it }
        fun link(name: String, target: String) = Node(LegacyLinuxKind.SYMLINK, target.toByteArray()).also { children[name] = it }

        override fun stat(name: String): LegacyLinuxStat? {
            lookups += name
            return children[name]?.metadata
        }
        override fun names(): List<String> {
            listed = true
            return children.keys.toList()
        }
        override fun directory(name: String, expected: LegacyLinuxStat): Node {
            check(get(name).metadata == expected && expected.kind == LegacyLinuxKind.DIRECTORY)
            return get(name)
        }
        override fun readLink(name: String): String {
            check(get(name).metadata.kind == LegacyLinuxKind.SYMLINK)
            return get(name).data.decodeToString()
        }
        override fun input(name: String, expected: LegacyLinuxStat): ByteArrayInputStream {
            check(get(name).metadata == expected && expected.kind == LegacyLinuxKind.FILE)
            get(name).read = true
            return get(name).data.inputStream()
        }
        override fun lock(name: String, expected: LegacyLinuxStat): Closeable {
            check(get(name).metadata == expected && expected.kind == LegacyLinuxKind.FILE)
            if (locked) throw IOException("busy")
            locked = true
            return Closeable { locked = false }
        }
        override fun makeWritable() { writable = true }
        override fun remove(name: String) {
            check(writable || locked)
            check(get(name).children.isEmpty())
            removed += name
            children.remove(name)
            metadata = metadata.copy(modified = metadata.modified + 1)
        }
        override fun close() = Unit
    }
}
