package io.github.jackwener.dsh.core.browser

import java.io.InputStream
import java.nio.file.Files
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.buffer
import okio.source
import org.junit.Assert.*
import org.junit.Test

class BrowserDownloadLargeTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun streamsPast100MiBWithoutACompanion() = runBlocking {
        val size = 101L shl 20
        val input = object : InputStream() {
            var left = size
            override fun read(): Int = error("Expected buffered reads")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left == 0L) return -1
                return minOf(left, len.toLong()).also { left -= it }.toInt()
            }
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).code(200).message("OK").protocol(Protocol.HTTP_1_1)
                .body(input.source().buffer().asResponseBody(contentLength = size)).build()
        }.build()
        val root = temp.root.canonicalFile
        val target = BrowserDownloadTarget("fixture", root.path)
        val saved = publishBrowserDownload(target, "test.zip", {}, write = { staged ->
            Files.newOutputStream(staged.toPath()).use { output ->
                assertEquals(size, client.downloadAttachment("https://example.org/test.zip".toHttpUrl(), output))
            }
        }, record = { assertEquals(size, it.length()) })
        assertEquals(root.resolve("downloads/test.zip"), saved)
        assertEquals(size, saved.length())
    }

    @Test fun signedGithubRedirectStaysOnReleaseHosts() {
        val origin = "https://github.com/org/app/releases/download/v1/app.apk".toHttpUrl()
        val signed = "https://release-assets.githubusercontent.com/file?sig=test"
        assertEquals(signed.toHttpUrl(), attachmentRedirect(origin, signed))
        assertNull(attachmentRedirect(origin, "https://other.example.org/file?sig=test"))
        assertNull(attachmentRedirect("https://example.org/other".toHttpUrl(), signed))
        assertNull(attachmentRedirect(origin, signed.replace("https:", "http:")))
    }
}
