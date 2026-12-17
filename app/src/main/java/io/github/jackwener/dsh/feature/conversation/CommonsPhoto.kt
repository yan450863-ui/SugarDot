package io.github.jackwener.dsh.feature.conversation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
private val client by lazy {
    OkHttpClient.Builder().followRedirects(false).callTimeout(12, TimeUnit.SECONDS).build()
}

private fun fetch(url: okhttp3.HttpUrl, limit: Long): ByteArray {
    val request = Request.Builder().url(url).header("User-Agent", "SugarDot/4.0 (https://github.com/yan450863-ui/SugarDot)").build()
    return client.newCall(request).execute().use { response ->
        check(response.isSuccessful)
        val source = requireNotNull(response.body).source()
        check(!source.request(limit + 1))
        source.readByteArray()
    }
}

private suspend fun thumbnail(query: String, pageId: Long?): Thumbnail = withContext(Dispatchers.IO) {
    val cacheKey = "$pageId:$query"
    thumbs.get(cacheKey)?.let { return@withContext it }
    val api = "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&generator=search&gsrnamespace=6&gsrlimit=4&prop=imageinfo&iiprop=url&iiurlwidth=500".toHttpUrl()
        .newBuilder().addQueryParameter("gsrsearch", "$query filetype:bitmap").build()
    fun findPage(endpoint: okhttp3.HttpUrl): JSONObject? {
        val pages = JSONObject(fetch(endpoint, 128000).decodeToString()).optJSONObject("query")?.optJSONArray("pages") ?: return null
        return (0 until pages.length()).map { pages.getJSONObject(it) }.sortedBy { it.optInt("index") }
            .firstOrNull { page ->
                page.optString("title").substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp") &&
                    page.optJSONArray("imageinfo")?.optJSONObject(0)?.has("thumburl") == true
            }
    }
    // Commons may return HTTP 200 with a busy search error. Gallery pages use a separate index.
    val page = if (pageId != null) {
        requireNotNull(findPage("https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&prop=imageinfo&iiprop=url&iiurlwidth=500&pageids=$pageId".toHttpUrl()))
    } else findPage(api) ?: run {
        ensureActive()
        val gallery = "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&generator=images&redirects=1&gimlimit=8&prop=imageinfo&iiprop=url&iiurlwidth=500".toHttpUrl()
            .newBuilder().addQueryParameter("titles", query).build()
        requireNotNull(findPage(gallery))
    }
    val url = page.getJSONArray("imageinfo").getJSONObject(0).getString("thumburl").toHttpUrl()
    require(url.isHttps && url.host == "upload.wikimedia.org" && url.port == 443 && url.encodedPath.startsWith("/wikipedia/commons/"))
    ensureActive()
    val bytes = fetch(url, 2_000_000)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outWidth in 1..1600 && bounds.outHeight in 1..1600)
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    Thumbnail(bitmap, "https://commons.wikimedia.org/?curid=${page.getLong("pageid")}", page.getString("title").removePrefix("File:"))
        .also { thumbs.put(cacheKey, it) }
}

@Composable
internal fun CommonsPhoto(photo: ReplyPart.Photo) = key(photo.query, photo.pageId) {
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<Thumbnail?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        failed = false
        try { result = thumbnail(photo.query, photo.pageId) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val item = result
    val colors = Dsh.colors
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(colors.bgModule).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (item != null) {
            Image(item.bitmap.asImageBitmap(), item.title, Modifier.fillMaxWidth().heightIn(max = 280.dp)
                .aspectRatio(item.bitmap.width.toFloat() / item.bitmap.height))
        } else if (failed) {
            Text(stringResource(R.string.vr_retry) + " · " + photo.query,
                Modifier.fillMaxWidth().clickable { attempt++ }.padding(horizontal = 14.dp, vertical = 8.dp), style = DshType.s14m, color = colors.info)
        } else LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(photo.caption, Modifier.padding(horizontal = 14.dp), style = DshType.s14, color = colors.labelPrimary)
        if (item != null) Text(stringResource(R.string.vr_source) + " · " + item.title,
            Modifier.fillMaxWidth().clickable { runCatching { uri.openUri(item.source) } }.padding(horizontal = 14.dp),
            style = DshType.xs13, color = colors.info, maxLines = 2)
    }
}
