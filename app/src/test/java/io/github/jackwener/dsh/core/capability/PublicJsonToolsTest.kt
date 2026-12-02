package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.browser.BrowserFailure
import io.github.jackwener.dsh.core.capability.tools.readPublicJson
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicJsonToolsTest {
    @Test fun readsVendorJsonAsData() {
        val text = """{"name":"example","files":["report.txt"]}"""
        response(text, "application/vnd.github+json").use { assertEquals(text, readPublicJson(it)) }
    }

    @Test fun rejectsInvalidOversizedAndNonJsonResponses() {
        for ((text, mime, code) in listOf(
            Triple("<h1>Sign in</h1>", "text/html", "json_wrong_type"),
            Triple("{not JSON}", "application/json", "json_invalid"),
            Triple("\"${"x".repeat(65_536)}\"", "application/json", "json_too_large"),
        )) response(text, mime).use {
            assertEquals(code, assertThrows(BrowserFailure::class.java) { readPublicJson(it) }.code)
        }
    }

    private fun response(body: String, mime: String) = Response.Builder()
        .request(Request.Builder().url("https://example.test/data").build())
        .protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .body(body.toResponseBody(mime.toMediaType())).build()
}
