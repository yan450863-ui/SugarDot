package io.github.jackwener.dsh.core.browser

import java.io.InputStream
import java.io.OutputStream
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
        var written = 0L
        val sink = object : OutputStream() {
            override fun write(b: Int) { written++ }
            override fun write(b: ByteArray, off: Int, len: Int) { written += len }
        }
        assertEquals(size, client.downloadAttachment("https://example.org/test.zip".toHttpUrl(), sink))
        assertEquals(size, written)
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
