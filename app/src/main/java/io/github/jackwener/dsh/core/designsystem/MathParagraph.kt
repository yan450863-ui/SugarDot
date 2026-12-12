package io.github.jackwener.dsh.core.designsystem

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

private const val formulaOrigin = "https://math.sugardot.invalid"
private const val formulaPage = "$formulaOrigin/index.html"
private val fontPath = Regex("fonts/KaTeX_[A-Za-z-]+\\.woff2")
internal data class FormulaRange(val start: Int, val end: Int, val tex: String, val display: Boolean)

// Work on the Markdown source so \(, \[ and TeX escapes survive GFM unescaping.
internal fun formulaRanges(input: String): List<FormulaRange> {
    if (input.length > 12_288 || ('$' !in input && "\\(" !in input && "\\[" !in input)) return emptyList()
    val result = mutableListOf<FormulaRange>()
    var i = 0
    while (i < input.length && result.size < 24) {
        val start = i
        if (input[i] == '`') {
            while (i < input.length && input[i] == '`') i++
            val close = input.indexOf(input.substring(start, i), i)
            if (close == -1) break
            i = close + i - start
            continue
        }
        val closer = when {
            input.startsWith("\\(", i) -> "\\)"
            input.startsWith("\\[", i) -> "\\]"
            input[i] == '\\' -> { i += 2; continue }
            input.startsWith("$$", i) -> "$$"
            input[i] == '$' && input.getOrNull(i + 1)?.isWhitespace() == false -> "$"
            else -> { i++; continue }
        }
        val display = closer == "$$" || closer == "\\]"
        val begin = start + closer.length
        var end = begin
        while (end < input.length && end - begin <= 2048 && !input.startsWith(closer, end)) {
            if (input[end] == '`' || (!display && input[end] == '\n')) break
            end += if (input[end] == '\\') 2 else 1
        }
        if (!input.startsWith(closer, end) || end - begin !in 1..2048) { i = begin; continue }
        val tex = input.substring(begin, end).trim()
        if (tex.isEmpty() || (closer == "$" && (input[end - 1].isWhitespace() || input.getOrNull(end + 1)?.isDigit() == true ||
                (tex.first().isDigit() && tex.any { it.isLetter() } && tex.none { it in "+-*/^=\\_{}" })))) {
            i = begin
            continue
        }
        i = end + closer.length
        result += FormulaRange(start, i, tex, display)
    }
    return result
}

/** One local typesetter for a paragraph, independent of the number of inline expressions. */
@Composable
internal fun FormulaParagraph(source: String, ranges: List<FormulaRange>, style: TextStyle, fallback: @Composable () -> Unit) {
    val c = Dsh.colors
    val color = if (style.color != androidx.compose.ui.graphics.Color.Unspecified) style.color else c.labelPrimary
    val font = with(LocalDensity.current) { if (style.fontSize.isSpecified) style.fontSize.toPx() / density else 16f }
    val script = remember(source, ranges, font, color) {
        val parts = JSONArray()
        fun prose(value: String) {
            var offset = 0
            for (match in Regex("`[^`\\n]+`|\\*\\*[^*\\n]+\\*\\*").findAll(value)) {
                if (offset < match.range.first) parts.put(JSONObject().put("value", value.substring(offset, match.range.first)))
                val code = match.value[0] == '`'
                parts.put(JSONObject().put(if (code) "code" else "bold", true)
                    .put("value", match.value.removeSurrounding(if (code) "`" else "**")))
                offset = match.range.last + 1
            }
            if (offset < value.length) parts.put(JSONObject().put("value", value.substring(offset)))
        }
        var at = 0
        for (range in ranges) {
            prose(source.substring(at, range.start))
            parts.put(JSONObject().put("math", true).put("display", range.display).put("value", range.tex)
                .put("raw", source.substring(range.start, range.end)))
            at = range.end
        }
        prose(source.substring(at))
        val rgb = (color.toArgb() and 0xffffff).toString(16).padStart(6, '0')
        "showMath($parts,$font,'#$rgb')".replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
    }
    key(script) {
        // A single list item can hold an entire book. Only visible paragraphs need a browser.
        // Retain the typeset height on release so scrolling back does not move the next paragraph.
        var visible by remember { mutableStateOf(false) }
        var height by remember { mutableIntStateOf(0) }
        var failed by remember { mutableStateOf(false) }
        val size = if (height > 0 && !failed) Modifier.height((height + 2).dp) else Modifier
        Box(Modifier.fillMaxWidth().onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
            .then(size).clipToBounds()) {
            if (visible && !failed) {
                var mount by remember { mutableStateOf(false) }
                var loaded by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay(150)
                    mount = true
                    delay(4500)
                    if (!loaded) failed = true
                }
                if (mount) AndroidView(factory = { context ->
                    try {
                        mathView(context, script, { measured ->
                            if (measured in 1..2048) { height = measured; loaded = true } else failed = true
                        }, { failed = true })
                    } catch (_: RuntimeException) { failed = true; View(context) }
                }, modifier = Modifier.fillMaxWidth().height((if (height == 0) 1 else height + 2).dp),
                    onRelease = { if (it is WebView) it.destroy() })
                if (!loaded) fallback()
            } else fallback()
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun mathView(context: Context, script: String, resize: (Int) -> Unit, fail: () -> Unit) = WebView(context).apply {
    // Static math does not need a GL functor. A clipped WebView can otherwise crash HWUI
    // when a long, scrolling Compose layer drops its last visible pixels on Android 15.
    setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    setBackgroundColor(android.graphics.Color.TRANSPARENT)
    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
        WebViewCompat.addWebMessageListener(this, "formulaSize", setOf(formulaOrigin)) { _, message, _, main, _ ->
            if (main) message.data?.toIntOrNull()?.let(resize)
        }
    }
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = false
        allowContentAccess = false
        allowFileAccess = false
        blockNetworkLoads = true
        setSupportMultipleWindows(false)
        textZoom = 100
    }
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val path = request.url.toString().takeIf { it.startsWith("$formulaOrigin/") }?.removePrefix("$formulaOrigin/")
            val mime = when (path) {
                "index.html" -> "text/html"
                "render.js", "katex.min.js" -> "application/javascript"
                "katex.min.css" -> "text/css"
                else -> if (path != null && fontPath.matches(path)) "font/woff2" else null
            }
            if (mime != null && request.method == "GET") {
                val stream = runCatching { context.assets.open("formula/$path") }.getOrNull()
                if (stream != null) return WebResourceResponse(mime, if (mime.startsWith("font")) null else "UTF-8", stream)
            }
            return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArray(0).inputStream())
        }
        override fun onPageFinished(view: WebView, url: String?) {
            if (url == formulaPage) view.evaluateJavascript(script) { it?.toIntOrNull()?.let(resize) ?: fail() }
        }
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { fail(); return true }
    }
    loadUrl(formulaPage)
}
