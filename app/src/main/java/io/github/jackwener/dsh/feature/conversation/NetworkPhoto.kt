package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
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
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.util.concurrent.TimeUnit

@HiltViewModel
internal class VisualReplyViewModel @Inject constructor(settings: SettingsRepository, search: SearchRepository) : ViewModel() {
    val prefs = combine(settings.settings, search.settings) { s, web ->
        s.visuals.copy(images = web.enabled && s.visuals.images && s.visuals.mode != VisualMode.Simple)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, VisualPreferences(images = false))
}

@Composable
internal fun currentVisuals() = hiltViewModel<VisualReplyViewModel>().prefs.collectAsStateWithLifecycle().value

private data class Thumbnail(val bitmap: Bitmap, val title: String)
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

private val imageAgent = "SugarDot/4.0"

private fun fetch(context: Context, url: okhttp3.HttpUrl, limit: Long): ByteArray {
    val request = Request.Builder().url(url).header("User-Agent", imageAgent)
        .build()
    return client(context).newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw java.io.IOException("Image HTTP ${response.code}")
        require(response.header("Content-Type").orEmpty().startsWith("image/", ignoreCase = true))
        val source = requireNotNull(response.body).source()
        check(!source.request(limit + 1))
        source.readByteArray()
    }
}

private suspend fun thumbnail(context: Context, query: String): Thumbnail = withContext(Dispatchers.IO) {
    thumbs.get(query)?.let { return@withContext it }
    val endpoint = "https://image.so.com/j?sn=0&pn=5"
        .toHttpUrl().newBuilder().addQueryParameter("q", query).build()
    val data = client(context).newCall(Request.Builder().url(endpoint).header("User-Agent", imageAgent)
        .build()).execute().use { response ->
        if (!response.isSuccessful) throw java.io.IOException("360 image search HTTP ${response.code}")
        val source = requireNotNull(response.body).source()
        check(!source.request(128_001))
        JSONObject(source.readByteArray().decodeToString())
    }
    val results = data.getJSONArray("list")
    check(data.optInt("sens", 0) == 0)
    var failed = false
    for (index in 0 until minOf(3, results.length())) {
        ensureActive()
        val result = results.optJSONObject(index) ?: continue
        val raw = result.optString("thumb").takeIf(String::isNotBlank) ?: continue
        try {
            val url = raw.toHttpUrl()
            require(url.isHttps && Regex("""p[0-9]+\.ssl\.qhimgs[0-9]*\.com""").matches(url.host) && url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty() && url.port == 443)
            val bytes = fetch(context, url, 2_000_000)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth in 1..1600 && bounds.outHeight in 1..1600)
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            val title = result.optString("title").replace(Regex("<[^>]*>"), "").take(140).ifBlank { query }
            val item = Thumbnail(bitmap, title)
            thumbs.put(query, item)
            return@withContext item
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            failed = true
            android.util.Log.w("ReplyPhoto", "candidate ${e.javaClass.simpleName}")
        }
    }
    if (failed) throw java.io.IOException("360 image thumbnails could not be loaded")
    throw NoPhoto()
}

private class NoPhoto : Exception()

@Composable
internal fun NetworkPhoto(photo: ReplyPart.Photo) = PhotoTile(photo, Modifier.fillMaxWidth(), compact = false)

@Composable
internal fun NetworkPhotoGallery(gallery: ReplyPart.PhotoGallery) {
    if (gallery.carousel) BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tileWidth = (maxWidth * .58f).coerceAtMost(220.dp)
        LazyRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp),
        ) {
            items(gallery.photos) { photo ->
                PhotoTile(photo, Modifier.width(tileWidth), compact = true)
            }
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            gallery.photos.forEach { photo ->
                PhotoTile(photo, Modifier.weight(1f), compact = true)
            }
        }
    }
}

@Composable
private fun PhotoTile(photo: ReplyPart.Photo, modifier: Modifier, compact: Boolean) = key(photo.query) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<Thumbnail?>(null) }
    var failure by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        failure = 0
        try { result = thumbnail(context.applicationContext, photo.query) }
        catch (e: CancellationException) { throw e }
        catch (_: NoPhoto) { failure = R.string.vr_missing }
        catch (_: java.io.InterruptedIOException) { failure = R.string.vr_timeout }
        catch (e: Exception) { failure = R.string.vr_retry; android.util.Log.w("ReplyPhoto", "load ${e.javaClass.simpleName}") }
    }
    val item = result
    val colors = Dsh.colors
    Column(modifier.clip(Radius.md).background(colors.bgModule)) {
        if (item != null) {
            var open by remember { mutableStateOf(false) }
            if (open) io.github.jackwener.dsh.feature.sessiondetails.PreviewBitmapLightbox(item.bitmap.asImageBitmap()) { open = false }
            val ratio = item.bitmap.width.toFloat() / item.bitmap.height
            BoxWithConstraints(Modifier.fillMaxWidth().then(if (compact) Modifier.height(112.dp) else Modifier)) {
                val imageHeight = if (compact) 112.dp else (maxWidth / ratio).coerceAtMost(160.dp)
                Image(item.bitmap.asImageBitmap(), item.title,
                    Modifier.width(maxWidth).height(imageHeight).clickable { open = true },
                    contentScale = if (compact) ContentScale.Crop else ContentScale.Fit)
            }
        } else if (failure != 0) {
            Text(stringResource(failure) + " · " + photo.query,
                Modifier.fillMaxWidth().clickable { attempt++ }.padding(horizontal = 14.dp, vertical = 8.dp), style = DshType.s14m, color = colors.info)
        } else Box(Modifier.fillMaxWidth().height(if (compact) 112.dp else 144.dp), contentAlignment = androidx.compose.ui.Alignment.Center) { LinearProgressIndicator(Modifier.fillMaxWidth(.55f)) }
        Text(cleanPhotoCaption(photo.caption), Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            style = if (compact) DshType.xs13 else DshType.s14, color = colors.labelPrimary,
            maxLines = if (compact) 2 else Int.MAX_VALUE, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
