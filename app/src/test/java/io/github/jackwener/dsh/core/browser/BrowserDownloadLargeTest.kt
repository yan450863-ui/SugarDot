package io.github.jackwener.dsh.core.browser

import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import okio.source
import org.junit.Assert.*
import org.junit.Test

class BrowserDownloadLargeTest {
    @get:Rule val temp = TemporaryFolder()
    private val origin = "https://github.com/org/app/releases/download/v1/app.apk".toHttpUrl()
    private val signed = "https://release-assets.githubusercontent.com/file?sig=test"

    @Test fun streamsPast100MiBWithoutACompanion() = runBlocking {
        val size = 101L shl 20
        val input = object : InputStream() {
            var left = size
            override fun read(): Int = error("Expected buffered reads")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left == 0L) return -1
                val count = minOf(left, len.toLong()).toInt()
                b.fill(0x5a, off, off + count)
                left -= count
                return count
            }
        }
        val client = browserDownloadClient().newBuilder().addInterceptor { chain ->
            val response = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            when (chain.request().url) {
                origin -> response.code(302).message("Found").header("Location", signed).body("".toResponseBody()).build()
                signed.toHttpUrl() -> response.code(200).message("OK")
                    .body(input.source().buffer().asResponseBody(contentLength = size)).build()
                else -> throw IOException("Unexpected redirect")
            }
        }.build()
        // Exercise real disk writes even on Windows JDKs that cannot identify a file for publication.
        val saved = temp.newFile("test.apk")
        Files.newOutputStream(saved.toPath()).use { output ->
            assertEquals(size, client.downloadAttachment(origin, output))
        }
        assertEquals(size, saved.length())
        RandomAccessFile(saved, "r").use {
            it.seek(size - 1)
            assertEquals(0x5a, it.read())
        }
    }

    @Test fun publicationRequiresFileIdentity() = runBlocking {
        val root = temp.root.canonicalFile
        val target = BrowserDownloadTarget("fixture", root.path)
        var hasKey = false
        var recorded = false
        val result = runCatching {
            publishBrowserDownload(target, "test.zip", {}, write = { staged ->
                staged.writeText("complete")
                hasKey = Files.readAttributes(staged.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey() != null
            }, record = { recorded = true })
        }
        assertEquals(hasKey, recorded)
        if (hasKey) {
            val saved = result.getOrThrow()
            assertEquals(root.resolve("downloads/test.zip"), saved)
            assertEquals("complete", saved.readText())
        } else {
            assertEquals("The download file identity is unavailable", result.exceptionOrNull()?.message)
            assertTrue(target.directory(false).listFiles()!!.isEmpty())
        }
    }

    @Test fun signedGithubRedirectStaysOnReleaseHosts() {
        assertEquals(signed.toHttpUrl(), attachmentRedirect(origin, signed))
        val latest = "https://github.com/org/app/releases/latest/download/app.apk"
        assertEquals(signed.toHttpUrl(), attachmentRedirect(latest.toHttpUrl(), signed))
        assertEquals(latest, browserDownloadHandoff(signed, latest))
        assertEquals(origin.toString(), browserDownloadHandoff(signed, origin.toString()))
        assertNull(browserDownloadHandoff(signed, signed))
        assertNull(browserDownloadHandoff(signed, "https://github.com/org/app/tree/releases/download/v1/app.apk"))
        assertNull(browserDownloadHandoff("https://other.example.org/file?sig=test", origin.toString()))
        assertNull(browserDownloadHandoff("https://other.example.org/file", origin.toString()))
        assertNull(attachmentRedirect(origin, "https://other.example.org/file?sig=test"))
        assertNull(attachmentRedirect("https://example.org/other".toHttpUrl(), signed))
        assertNull(attachmentRedirect(origin, signed.replace("https:", "http:")))
    }
}
