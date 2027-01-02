package io.github.jackwener.dsh.feature.sessiondetails

import android.annotation.SuppressLint
import android.content.Context
import android.util.Base64
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType

@Composable
internal fun StaticHtmlPreview(html: String, modifier: Modifier = Modifier, offset: IntOffset = IntOffset.Zero,
                               interactive: Boolean = false, onScroll: (IntOffset) -> Unit = {}) {
    key(html, interactive) {
        var failed by remember { mutableStateOf(false) }
        if (failed) {
            Box(modifier, contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.sd_html_preview_unavailable), style = DshType.xs13,
                    color = Dsh.colors.labelSecondary)
            }
        } else {
            AndroidView(
                factory = { context ->
                    try {
                        createStaticHtmlWebView(context, html, interactive = interactive, onReady = { view ->
                            view.scrollTo(offset.x, offset.y)
                            view.setOnScrollChangeListener { _, x, y, _, _ -> onScroll(IntOffset(x, y)) }
                        }, onRenderFailure = { failed = true })
                    } catch (_: RuntimeException) {
                        failed = true
                        View(context)
                    }
                },
                modifier = modifier,
                onRelease = { view -> if (view is WebView) view.destroy() },
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
internal fun createStaticHtmlWebView(context: Context, html: String, interactive: Boolean = false, onReady: (WebView) -> Unit = {}, onRenderFailure: () -> Unit): WebView {
    val webView = WebView(context)
    try {
        webView.settings.apply {
            javaScriptEnabled = interactive
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            blockNetworkImage = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = false
        }
        webView.webViewClient = object : WebViewClient() {
            private var restored = false

            override fun onPageFinished(view: WebView, url: String?) {
                if (restored) return
                restored = true
                view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) { onReady(view) }
                })
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val uri = request.url
                // Chromium serves data URLs itself. The document policy limits them to images.
                if (uri.scheme == "data") return null
                return WebResourceResponse("text/plain", "UTF-8", ByteArray(0).inputStream())
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                onRenderFailure()
                return true
            }
        }
        webView.setOnLongClickListener { true }
        val data = Base64.encodeToString(staticHtmlDocument(html, interactive).toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        webView.loadData(data, "text/html; charset=utf-8", "base64")
        return webView
    } catch (failure: RuntimeException) {
        webView.destroy()
        throw failure
    }
}

internal fun staticHtmlDocument(html: String, interactive: Boolean = false): String =
    """<!doctype html><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; ${if (interactive) "script-src 'unsafe-inline';" else ""} style-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'">
        $html"""
