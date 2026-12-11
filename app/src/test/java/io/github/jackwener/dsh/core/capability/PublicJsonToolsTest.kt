package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.browser.BrowserFailure
import io.github.jackwener.dsh.core.capability.tools.readPublicJson
import io.github.jackwener.dsh.core.capability.tools.publicJsonUrl
import io.github.jackwener.dsh.core.privacy.isVerificationNotification
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicJsonToolsTest {
    @Test fun onlyAllowsKnownPublicApiQueryParameters() {
        val github = publicJsonUrl("https://api.github.com/search/repositories?q=language%3Akotlin+compose")!!
        assertEquals("language:kotlin compose", github.queryParameter("q"))
        assertEquals("5", github.queryParameter("per_page"))
        val bank = publicJsonUrl("https://api.worldbank.org/v2/country/CHN/indicator/SP.POP.TOTL?date=2020%3A2023")!!
        assertEquals("2020:2023", bank.queryParameter("date"))
        assertEquals("json", bank.queryParameter("format"))
        for (url in listOf(
            "https://api.github.com/search/repositories?q=compose&%74oken=hidden",
            "https://api.github.com/search/repositories?q=one&q=two",
            "https://api.github.com/search/repositories?q=one%0Atwo",
            "https://api.github.com/search/repositories?q=compose#token",
            "https://user@api.github.com/search/repositories?q=compose",
            "https://api.github.com/repos/owner/name?q=compose",
            "https://api.github.com.example.org/search/repositories?q=compose",
            "https://api.worldbank.org/v2/country/CHN?redirect=https%3A%2F%2Felsewhere.org",
        )) assertNull(url, publicJsonUrl(url))
    }

    @Test fun verificationNotificationsAreRecognizedWithoutHidingNormalNumbers() {
        assertTrue(isVerificationNotification(sequenceOf("哔哩哔哩", "您的登录验\u200B证码为 １２３４５６")))
        assertTrue(isVerificationNotification(sequenceOf("Your verification code", "ABC123")))
        assertTrue(isVerificationNotification(sequenceOf("Код подтверждения: 123456")))
        assertFalse(isVerificationNotification(sequenceOf("快递已送达", "订单 123456")))
    }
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
