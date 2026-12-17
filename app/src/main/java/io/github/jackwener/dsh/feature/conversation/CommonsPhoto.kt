package io.github.jackwener.dsh.feature.conversation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.Context
import android.net.ConnectivityManager
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.search.SearchRepository
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector

@HiltViewModel
internal class VisualReplyViewModel @Inject constructor(settings: SettingsRepository, search: SearchRepository) : ViewModel() {
    val prefs = combine(settings.settings, search.settings) { s, web ->
        s.visuals.copy(images = web.enabled && s.visuals.images && s.visuals.mode != VisualMode.Simple)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, VisualPreferences(images = false))
}

@Composable
internal fun currentVisuals() = hiltViewModel<VisualReplyViewModel>().prefs.collectAsStateWithLifecycle().value

private data class Thumbnail(val bitmap: Bitmap, val source: String, val title: String)
private val thumbs = object : LruCache<String, Thumbnail>(8 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Thumbnail) = value.bitmap.byteCount
}
private fun client(context: Context): OkHttpClient {
    val info = context.getSystemService(ConnectivityManager::class.java)?.defaultProxy
    val proxy = info?.takeIf { it.pacFileUrl == null && !it.host.isNullOrBlank() && it.port > 0 }
        ?.let { Proxy(Proxy.Type.HTTP, InetSocketAddress(it.host, it.port)) }
    val builder = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(true)
        .callTimeout(24, TimeUnit.SECONDS)
    if (proxy != null) builder.proxy(proxy)
    else ProxySelector.getDefault()?.let(builder::proxySelector)
    return builder.build()
}

private fun fetch(context: Context, url: okhttp3.HttpUrl, limit: Long): ByteArray {
    val request = Request.Builder().url(url).header("User-Agent", "SugarDot/4.0 (https://github.com/yan450863-ui/SugarDot)").build()
    return client(context).newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
        val source = requireNotNull(response.body).source()
        check(!source.request(limit + 1))
        source.readByteArray()
    }
}

private suspend fun thumbnail(context: Context, query: String, pageId: Long?): Thumbnail = withContext(Dispatchers.IO) {
    val cacheKey = "$pageId:$query"
    thumbs.get(cacheKey)?.let { return@withContext it }
    val base = "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&prop=imageinfo&iiprop=url&iiurlwidth=500"
    fun search(term: String) = "$base&generator=search&gsrnamespace=6&gsrlimit=4".toHttpUrl()
        .newBuilder().addQueryParameter("gsrsearch", "$term filetype:bitmap").build()
    val terms = query.split(' ').filter { it.isNotBlank() }
    val lookups = buildList {
        if (pageId != null) add("$base&pageids=$pageId".toHttpUrl())
        add(search(query))
        if (terms.size >= 4) add(search(terms.takeLast(2).joinToString(" ")))
        add("$base&generator=images&redirects=1&gimlimit=8".toHttpUrl().newBuilder().addQueryParameter("titles", query).build())
        if (query.all { it in 'A'..'Z' || it in 'a'..'z' || it == ' ' || it == '-' }) {
            val plural = if (query.endsWith("s")) query else query + "s"
            add("$base&generator=categorymembers&gcmtype=file&gcmlimit=8".toHttpUrl().newBuilder()
                .addQueryParameter("gcmtitle", "Category:${plural.replaceFirstChar { it.uppercase() }}").build())
        }
    }
    var failed = false
    for (endpoint in lookups) {
        ensureActive()
        val pages = try {
            val data = JSONObject(fetch(context, endpoint, 128000).decodeToString())
            if (data.has("error")) failed = true
            data.optJSONObject("query")?.optJSONArray("pages") ?: continue
        } catch (e: java.io.InterruptedIOException) {
            // Other search variants use the same host. Avoid serial timeouts.
            throw e
        } catch (e: java.io.IOException) {
            android.util.Log.w("CommonsPhoto", "lookup ${e.javaClass.simpleName}: ${e.message}")
            failed = true
            continue
        }
        val candidates = (0 until pages.length()).map { pages.getJSONObject(it) }.sortedBy { it.optInt("index") }
            .filter { page ->
                page.optString("title").substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp") &&
                    page.optJSONArray("imageinfo")?.optJSONObject(0)?.has("thumburl") == true
            }
        for (page in candidates.take(2)) {
            ensureActive()
            try {
                val item = decodeThumbnail(context, page)
                thumbs.put(cacheKey, item)
                return@withContext item
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                failed = true
                android.util.Log.w("CommonsPhoto", "thumbnail ${e.javaClass.simpleName}")
            }
        }
    }
    if (!failed) throw NoPhoto()
    error("Commons unavailable")
}

private class NoPhoto : Exception()

private fun decodeThumbnail(context: Context, page: JSONObject): Thumbnail {
    val url = page.getJSONArray("imageinfo").getJSONObject(0).getString("thumburl").toHttpUrl()
    require(url.isHttps && url.host in setOf("thumb.wikimedia.org", "upload.wikimedia.org") &&
        url.port == 443 && url.encodedPath.startsWith("/wikipedia/commons/"))
    val bytes = fetch(context, url, 2_000_000)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outWidth in 1..1600 && bounds.outHeight in 1..1600)
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    return Thumbnail(bitmap, "https://commons.wikimedia.org/?curid=${page.getLong("pageid")}", page.getString("title").removePrefix("File:"))
}

@Composable
internal fun CommonsPhoto(photo: ReplyPart.Photo) = key(photo.query, photo.pageId) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<Thumbnail?>(null) }
    var failure by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        failure = 0
        try { result = thumbnail(context.applicationContext, photo.query, photo.pageId) }
        catch (e: CancellationException) { throw e }
        catch (_: java.io.InterruptedIOException) { failure = R.string.vr_timeout }
        catch (_: NoPhoto) { failure = R.string.vr_missing }
        catch (_: Exception) { failure = R.string.vr_retry }
    }
    val item = result
    val colors = Dsh.colors
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(colors.bgModule).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (item != null) {
            Image(item.bitmap.asImageBitmap(), item.title, Modifier.fillMaxWidth().heightIn(max = 280.dp)
                .aspectRatio(item.bitmap.width.toFloat() / item.bitmap.height))
        } else if (failure != 0) {
            Text(stringResource(failure) + " · " + photo.query,
                Modifier.fillMaxWidth().clickable { attempt++ }.padding(horizontal = 14.dp, vertical = 8.dp), style = DshType.s14m, color = colors.info)
        } else LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(photo.caption, Modifier.padding(horizontal = 14.dp), style = DshType.s14, color = colors.labelPrimary)
        if (item != null) Text(stringResource(R.string.vr_source) + " · " + item.title,
            Modifier.fillMaxWidth().clickable { runCatching { uri.openUri(item.source) } }.padding(horizontal = 14.dp),
            style = DshType.xs13, color = colors.info, maxLines = 2)
    }
}
