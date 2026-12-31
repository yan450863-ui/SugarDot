package io.github.jackwener.dsh.feature.conversation

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.designsystem.tableBodyHeight
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class PhotoStoreTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val root get() = File(app.cacheDir, "public-previews-v1")
    private fun put(id: String, expires: Long = Long.MAX_VALUE) {
        val image = ByteArrayOutputStream().apply { write(ByteArray(100) { 7 }) }
        PhotoStore.put(app, id, "credit", "https://example.org/", image, 12, 12, expires)
    }

    @Test fun bufferedPreviewPreservesLargePayloadAndVariableLengthHeader() {
        val bytes = ByteArray(256 * 1024 + 13) { it.toByte() }
        val out = ByteArrayOutputStream().apply { write(bytes) }
        PhotoStore.put(app, "large", "图片 · 🌲", null, out, 960, 800, Long.MAX_VALUE)
        val preview = PhotoStore.get(app, "large")!!
        assertEquals("图片 · 🌲", preview.title)
        assertNull(preview.page)
        assertArrayEquals(bytes, preview.bytes)
        val file = File(root, "large")
        java.io.RandomAccessFile(file, "rw").use { it.setLength(file.length() - bytes.size) }
        assertNull(PhotoStore.get(app, "large"))
        assertFalse(file.exists())
    }

    @Test fun replacementsAndEvictionsDoNotInflateCleanup() {
        put("replaced")
        put("replaced")
        put("evicted")
        assertTrue(File(root, "evicted").delete())
        val size = File(root, "replaced").length()
        assertEquals(PhotoStore.Usage(size, size), PhotoStore.usage(app))
        assertEquals(size, PhotoStore.clearUnused(app))
        assertEquals(PhotoStore.Usage(0, 0), PhotoStore.usage(app))
    }

    @Test fun manualCleanupCountsOnlyRemovedPreviewsAndLeavesDraftsAlone() {
        val draft = File(app.cacheDir, "quick-drafts").apply { mkdirs() }.resolve("draft").apply { writeText("keep") }
        put("reading")
        put("unused")
        val size = File(root,"unused").length()
        PhotoStore.pin("reading", 1)
        try {
            assertEquals(PhotoStore.Usage(2 * size, size), PhotoStore.usage(app))
            assertEquals(size, PhotoStore.clearUnused(app))
            assertEquals(PhotoStore.Usage(size, 0), PhotoStore.usage(app))
            assertEquals(0L, PhotoStore.clearUnused(app))
            assertNotNull(PhotoStore.get(app, "reading"))
            assertFalse(File(root,"unused").exists())
            assertEquals("keep", draft.readText())
        } finally { PhotoStore.pin("reading", -1) }
    }

    @Test fun expiredReferencesRemainBoundToTheirOwnConversation() {
        for (i in 1..3) {
            val photo = ReplyPart.Photo("trees", "树林", imageRef = "img_$i")
            val key = PhotoStore.key("first", photo)!!
            put(key)
            assertNull(PhotoStore.key("", photo))
            assertNull(PhotoStore.get(app, PhotoStore.key("second", photo)!!))
            val read = PhotoStore.get(app, key)!!
            assertEquals("credit", read.title)
            assertArrayEquals(ByteArray(100) { 7 }, read.bytes)
        }
        assertEquals(3, root.listFiles()!!.size)
    }

    @Test fun capEvictsOldestAndSkipsPinnedAndProjectFiles() {
        val project = File(app.filesDir, "manual").apply { writeText("keep") }
        val now = System.currentTimeMillis()
        for ((i,key) in listOf("active", "old", "new").withIndex()) {
            put(key)
            File(root,key).setLastModified(now - (3 - i) * 10000)
        }
        PhotoStore.pin("active",1)
        try {
            PhotoStore.sweep(root, now, 100000L, File(root,"new").length() * 5 / 2 + 1)
            assertFalse(File(root,"old").exists())
            assertTrue(File(root,"new").exists())
            PhotoStore.sweep(root, now, 5000L, Long.MAX_VALUE)
            assertTrue(File(root,"active").exists())
            assertFalse(File(root,"new").exists())
            assertEquals("keep", project.readText())
        } finally { PhotoStore.pin("active",-1) }
    }

    @Test fun sourceDeadlineAndTruncatedEntryAreRejected() {
        put("past", 1L)
        assertNull(PhotoStore.get(app,"past"))
        File(root,"broken").writeText("short")
        assertNull(PhotoStore.get(app,"broken"))
    }

    @Test fun longestPageReservesBodyHeightIncludingDividers() {
        val heights = intArrayOf(40,40,40,40,40,40,40,40,40,40,40,280)
        assertEquals(363, tableBodyHeight(heights,8,1))
        heights[11] = 40
        assertEquals(328, tableBodyHeight(heights,8,1))
    }

    @Test fun architecturePreservesFourRanksAndElevenArrows() {
        val nodes = (0..8).map { KnowledgeNode("$it", "label$it", "", "") }
        val edges = (1..4).flatMap { listOf(KnowledgeLink("0","$it"), KnowledgeLink("$it","5")) } +
            (6..8).map { KnowledgeLink("5","$it") }
        val graph = KnowledgeGraph("architecture", "test", nodes, edges, "")
        val layers = graph.layers()
        assertEquals(listOf(1,4,1,3), layers.map { it.size })
        assertEquals(11, graph.edges.size)
        assertEquals(nodes, layers.flatten())
    }
}
