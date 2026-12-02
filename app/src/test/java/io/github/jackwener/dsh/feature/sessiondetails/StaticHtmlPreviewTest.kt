package io.github.jackwener.dsh.feature.sessiondetails

import android.app.Application
import android.net.Uri
import android.webkit.WebResourceRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class StaticHtmlPreviewTest {
    @Test fun previewDisablesActiveContentAndRejectsResourcesAndNavigation() {
        val webView = createStaticHtmlWebView(RuntimeEnvironment.getApplication(), "<p>Preview</p>") { }
        try {
            val settings = webView.settings
            assertFalse(settings.javaScriptEnabled)
            assertFalse(settings.javaScriptCanOpenWindowsAutomatically)
            assertFalse(settings.supportMultipleWindows())
            assertFalse(settings.domStorageEnabled)
            assertFalse(settings.allowFileAccess)
            assertFalse(settings.allowContentAccess)
            assertTrue(settings.blockNetworkLoads)

            val client = webView.webViewClient
            listOf("https://local.test/photo.png", "file:///android_asset/photo.png", "content://local.test/photo.png").forEach { url ->
                val request = request(url)
                assertTrue(url, client.shouldOverrideUrlLoading(webView, request))
                client.shouldInterceptRequest(webView, request)!!.data.use { assertTrue(url, it.read() == -1) }
            }
        } finally {
            webView.destroy()
        }
    }

    private fun request(url: String) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame(): Boolean = true
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = true
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }
}
