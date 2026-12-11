package io.github.jackwener.dsh.feature.conversation

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject

private const val CHART_TOOL = "generate_data_chart"
private const val ORIGIN = "https://charts.sugardot.invalid"
private const val CHART_PAGE = "$ORIGIN/index.html"
private const val MAX_CHART_HEIGHT = 540
private val chartName = Regex("sugardot-chart-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.json")
private val json = Json { ignoreUnknownKeys = true }

@Serializable
private data class DataChart(val version: Int, val title: String, val unit: String, val template: String,
                             val columns: List<String>, val series: List<String>, val rows: List<List<JsonPrimitive?>>,
                             val matchedRows: Int, val skippedRows: Int, val shown: Int, val available: Int) {
    fun valid(): Boolean {
        if (version != 1 || title.isBlank() || title.length > 80 || unit.length > 32 || columns.size !in 1..8 ||
            series.size > 6 || rows.size !in 1..150 || rows.size != shown || shown > available ||
            rows.any { row -> row.size != columns.size || row.any { it != null && it.content.length > 1000 } }) return false
        fun JsonPrimitive?.number() = this != null && !isString && content.toDoubleOrNull()?.isFinite() == true
        return when (template) {
            "table" -> true
            "scatter" -> columns.size == 2 && rows.all { row -> row.all { it.number() } }
            "bar", "line", "pie" -> series.isNotEmpty() && columns.size == series.size + 1 &&
                (template != "pie" || series.size == 1) && rows.all { row -> row[0]?.isString == true && row.drop(1).all { it == null || it.number() } }
            else -> false
        }
    }
}

internal fun dataChartArtifacts(turn: Turn): List<String> = turn.blocks.asSequence().filterIsInstance<Block.Tool>()
    .filter { it.name == CHART_TOOL && it.state == ToolState.Done }
    .mapNotNull { tool ->
        val result = tool.result?.takeIf { it.length <= 12000 } ?: return@mapNotNull null
        runCatching { json.parseToJsonElement(result).jsonObject["artifact"]?.jsonPrimitive?.content }
            .getOrNull()?.takeIf(chartName::matches)
    }.distinct().take(4).toList()

@Composable
internal fun InlineDataCharts(turn: Turn, artifacts: WorkspaceArtifacts?) {
    if (artifacts == null) return
    val paths = remember(turn.blocks) { dataChartArtifacts(turn) }
    for (path in paths) key(artifacts.rootPath, path) {
        val loaded by produceState<Result<DataChart>?>(null) {
            value = withContext(Dispatchers.IO) { runCatching {
                val content = WorkspaceFiles.readText(artifacts.root, path)
                require(content.exists && !content.truncated)
                json.decodeFromString<DataChart>(content.text).also { require(it.valid()) }
            } }
        }
        val report = loaded?.getOrNull()
        if (report != null) DataChartCard(report)
        else if (loaded?.isFailure == true) Text(stringResource(R.string.data_chart_unavailable), style = DshType.xs13,
            color = Dsh.colors.labelSecondary, modifier = Modifier.padding(vertical = 8.dp))
    }
}

@Composable
private fun DataChartCard(report: DataChart) {
    val colors = Dsh.colors
    val language = LocalConfiguration.current.locales[0]?.language ?: "en"
    val labels = mapOf("chart" to stringResource(R.string.data_chart_view), "table" to stringResource(R.string.data_chart_table),
        "sort" to stringResource(R.string.data_chart_sort), "ascending" to stringResource(R.string.data_chart_ascending),
        "descending" to stringResource(R.string.data_chart_descending), "previous" to stringResource(R.string.data_chart_previous),
        "next" to stringResource(R.string.data_chart_next), "partial" to stringResource(R.string.data_chart_partial, "%1", "%2"),
        "skipped" to stringResource(R.string.data_chart_skipped, "%1"), "language" to language)
    val theme = remember(colors) {
        val surface = colors.bgLayer1
        JSONObject(mapOf(
            "dark" to colors.isDark, "surface" to surface.cssRgb(), "ink" to colors.labelPrimary.cssRgb(),
            "muted" to colors.labelSecondary.cssRgb(), "edge" to colors.borderL2.compositeOver(surface).cssRgb(),
            "soft" to colors.bgModule.compositeOver(surface).cssRgb(), "track" to colors.bgModule.compositeOver(surface).cssRgb(),
            "accent" to colors.info.cssRgb(), "tint" to colors.info.copy(alpha = .11f).compositeOver(surface).cssRgb(),
        )).toString()
    }
    val script = remember(report, labels, theme) {
        val safeJson = JSONObject.quote(json.encodeToString(report)).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        "window.showDataChart(JSON.parse($safeJson), ${JSONObject(labels)}, $theme)"
    }
    val autoHeight = remember { WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) }
    Column(Modifier.padding(top = 9.dp, bottom = 6.dp).fillMaxWidth()) {
        HorizontalDivider(color = colors.borderL2)
        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(report.title, Modifier.weight(1f), style = DshType.base16m, color = colors.labelPrimary)
            if (report.unit.isNotBlank()) Text(report.unit, Modifier.weight(0.28f, fill = false), style = DshType.xxs12,
                color = colors.labelSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
        key(script) {
            var failed by remember { mutableStateOf(false) }
            var height by remember { mutableStateOf(if (autoHeight) report.initialHeight() else 370) }
            if (failed) Text(stringResource(R.string.data_chart_unavailable), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            else AndroidView(
                factory = { context ->
                    try { chartWebView(context, script, autoHeight, { measured -> height = measured.coerceIn(50, MAX_CHART_HEIGHT) }) { failed = true } }
                    catch (_: RuntimeException) { failed = true; View(context) }
                },
                modifier = Modifier.fillMaxWidth().height(height.dp),
                onRelease = { if (it is WebView) it.destroy() },
            )
        }
    }
}

private fun Color.cssRgb(): String = "#" + (toArgb() and 0xFFFFFF).toString(16).padStart(6, '0')

private fun DataChart.initialHeight() = when {
    template == "table" -> 45 + rows.size.coerceAtMost(5) * 40 + if (rows.size > 5) 44 else 0
    template == "bar" && series.size == 1 && rows.all { (it[1]?.content?.toDoubleOrNull() ?: -1.0) >= 0 } ->
        63 + rows.size.coerceAtMost(5) * 48 + if (rows.size > 5) 44 else 0
    template == "pie" -> 221 + ((rows.size + 1) / 2) * 44
    else -> if (series.size > 1) 320 else 277
}

@SuppressLint("SetJavaScriptEnabled")
private fun chartWebView(context: Context, script: String, autoHeight: Boolean, onHeight: (Int) -> Unit, failed: () -> Unit): WebView = WebView(context).apply {
    // Only the packaged page and its three assets can load. The workspace artifact is passed as data.
    setBackgroundColor(android.graphics.Color.TRANSPARENT)
    if (autoHeight) WebViewCompat.addWebMessageListener(this, "chartSize", setOf(ORIGIN)) { _, message, _, isMainFrame, _ ->
        if (isMainFrame) message.data?.toIntOrNull()?.takeIf { it > 0 }?.let(onHeight)
    }
    settings.apply {
        javaScriptEnabled = true
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        allowFileAccess = false
        allowContentAccess = false
        domStorageEnabled = false
        cacheMode = WebSettings.LOAD_NO_CACHE
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    }
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val file = request.url.toString().takeIf { it.startsWith("$ORIGIN/") }?.removePrefix("$ORIGIN/")
            val mime = when (file) {
                "index.html" -> "text/html"
                "chart.js", "echarts.common.min.js" -> "text/javascript"
                "chart.css" -> "text/css"
                else -> null
            }
            if (mime != null && request.method == "GET") {
                return WebResourceResponse(mime, "UTF-8", context.assets.open("data-chart/$file"))
            }
            return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArray(0).inputStream())
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (url == CHART_PAGE) view.evaluateJavascript(script) { value ->
                val height = value?.toIntOrNull()
                if (height == null || height <= 0) failed() else if (autoHeight) onHeight(height)
            }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            failed()
            return true
        }
    }
    loadUrl(CHART_PAGE)
}
