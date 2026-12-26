package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import io.github.jackwener.dsh.core.browser.*
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

internal val LocalPhotoOwner=compositionLocalOf { "" }
private val slots=kotlinx.coroutines.sync.Semaphore(3)
private data class Thumbnail(val bitmap: Bitmap, val title: String, val page:String?=null)
internal fun photoNetwork(context:Context)=io.github.jackwener.dsh.core.engine.NetworkEnvironment.current(context).mode
private fun client(context: Context, exact:Boolean=false): OkHttpClient {
    val builder = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(true)
        .callTimeout(6, TimeUnit.SECONDS)
    // Only the fixed public providers may use a system proxy. For page URLs validate DNS locally.
    if(exact) builder.proxy(Proxy.NO_PROXY)
    else ProxySelector.getDefault()?.let(builder::proxySelector)
    builder.dns(object:okhttp3.Dns { override fun lookup(hostname:String):List<java.net.InetAddress> =
        java.net.InetAddress.getAllByName(hostname).toList().also { addresses ->
            if (!addresses.all { ip -> !ip.isSiteLocalAddress && !ip.isLinkLocalAddress && !ip.isLoopbackAddress && !ip.isAnyLocalAddress && !ip.isMulticastAddress &&
                (ip.address.size!=16 || (ip.address[0].toInt() and 224)==32) && !(ip.address[0].toInt()==100 && (ip.address[1].toInt() and 192)==64) }) throw java.net.UnknownHostException("Restricted address")
        }
    })
    return builder.build()
}

private val imageAgent = "SugarDot/4.0"

private fun fetch(context: Context, url: okhttp3.HttpUrl, limit: Long, exact:Boolean): Pair<ByteArray, Long> {
    val request = Request.Builder().url(url).header("User-Agent", imageAgent)
        .build()
    return client(context,exact).newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw java.io.IOException("Image HTTP ${response.code}")
        require(response.header("Content-Type").orEmpty().startsWith("image/", ignoreCase = true))
        val source = requireNotNull(response.body).source()
        check(!source.request(limit + 1))
        val policy = response.cacheControl
        val now = System.currentTimeMillis()
        val expiry = when {
            policy.noStore || policy.noCache || policy.isPrivate || response.header("Set-Cookie") != null || response.header("Vary") == "*" -> 0L
            policy.maxAgeSeconds >= 0 -> {
                val age = maxOf(response.header("Age")?.toLongOrNull() ?: 0L,
                    response.headers.getDate("Date")?.let { (now - it.time) / 1000 } ?: 0L)
                now + (policy.maxAgeSeconds.toLong() - age.coerceIn(0L, Int.MAX_VALUE.toLong())) * 1000
            }
            response.header("Expires") != null -> response.headers.getDate("Expires")?.time ?: 0L
            policy.isPublic || !exact -> Long.MAX_VALUE
            else -> 0L
        }
        source.readByteArray() to expiry
    }
}

private data class Candidate(val url:String,val label:String,val page:String?,val exact:Boolean=false)
private fun candidates(ctx:Context,source:String,query:String):List<Candidate> {
    val endpoint=when(source) {
        "openverse" -> "https://api.openverse.org/v1/images/?page_size=3"
        "inat" -> "https://api.inaturalist.org/v1/taxa?per_page=3"
        else -> "https://image.so.com/j?sn=0&pn=5"
    }.toHttpUrl().newBuilder().addQueryParameter("q",query).build()
    val prefs=ctx.getSharedPreferences("visual-web",0)
    val network=photoNetwork(ctx)
    fun status(text:String) { prefs.edit().putString("health:$network:$source",text).apply() }
    val data=client(ctx).newCall(Request.Builder().url(endpoint).header("User-Agent",imageAgent).build()).execute().use { r ->
        if(!r.isSuccessful) {
            status(when(r.code) { 429->"限流"; 401,403->"未授权"; else->"不可用" });return emptyList()
        }
        val input=requireNotNull(r.body).source();check(!input.request(512001));JSONObject(input.readByteArray().decodeToString())
    }
    if(data.optInt("sens",0)!=0) { status("受限");return emptyList() }
    val rows=data.getJSONArray(if(source=="360") "list" else "results")
    val found=(0 until minOf(rows.length(),3)).mapNotNull { i ->
        val row=rows.optJSONObject(i) ?: return@mapNotNull null
        when(source) {
            "openverse" -> {
                val thumb=row.optString("thumbnail").toHttpUrlOrNull() ?: return@mapNotNull null
                if(thumb.host!="api.openverse.org") return@mapNotNull null
                Candidate(thumb.toString(),"Openverse · ${row.optString("creator")} · ${row.optString("license")} ${row.optString("license_version")}",publicLink(row.optString("foreign_landing_url")))
            }
            "inat" -> {
                val photo=row.optJSONObject("default_photo") ?: return@mapNotNull null
                val url=photo.optString("medium_url").toHttpUrlOrNull() ?: return@mapNotNull null
                if(url.host !in setOf("inaturalist-open-data.s3.amazonaws.com","static.inaturalist.org")) return@mapNotNull null
                Candidate(url.toString(),"iNaturalist · ${row.optString("name")} · ${photo.optString("attribution")}","https://www.inaturalist.org/taxa/${row.optLong("id")}")
            }
            else -> {
                val url=row.optString("thumb").toHttpUrlOrNull() ?: return@mapNotNull null
                if(!Regex("""p[0-9]+\.ssl\.qhimgs[0-9]*\.com""").matches(url.host)) return@mapNotNull null
                Candidate(url.toString(),"360 · 缩略图 · 许可未知",publicLink(row.optString("link")))
            }
        }
    }
    status(if(rows.length()==0) "上游无结果" else if(found.isEmpty()) "过滤后为空" else "就绪")
    return found
}
private fun decode(ctx:Context,c:Candidate,cacheKey:String?):Thumbnail {
    val url=c.url.toHttpUrl()
    require(url.isHttps && url.port==443 && url.username.isEmpty() && url.password.isEmpty())
    val (bytes, expiry) = fetch(ctx,url,6_000_000,c.exact)
    val result = decodePreview(bytes, c.label, c.page)
    if (cacheKey != null && expiry > System.currentTimeMillis() && (!c.exact || publicLink(c.url) != null)) {
        runCatching {
            val preview = java.io.ByteArrayOutputStream().use { out ->
                check(result.bitmap.compress(if (result.bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, out))
                out.toByteArray()
            }
            if (preview.size <= 6_000_000) PhotoStore.put(ctx, cacheKey,
                PhotoStore.Preview(c.label, c.page?.let(::publicLink), preview), result.bitmap.width, result.bitmap.height, expiry)
        }
    }
    return result
}

private fun decodePreview(bytes:ByteArray, title:String, page:String?, limit:Int=960): Thumbnail {
    val opt=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,opt)
    require(opt.outWidth in 1..16000 && opt.outHeight in 1..16000)
    while(maxOf(opt.outWidth,opt.outHeight)/opt.inSampleSize.coerceAtLeast(1)>limit) opt.inSampleSize=opt.inSampleSize.coerceAtLeast(1)*2
    opt.inJustDecodeBounds=false
    return Thumbnail(requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,opt)),title,page)
}
private suspend fun thumbnail(context:Context, photo:ReplyPart.Photo, owner:String, mode:String):Thumbnail=withContext(Dispatchers.IO) {
    slots.withPermit {
        val prefs=context.getSharedPreferences("visual-web",0)
        if (photo.imageRef != null && !prefs.getBoolean("refs", true)) throw ExpiredPhoto()
        val cacheKey = PhotoStore.key(owner,photo)
        cacheKey?.let { PhotoStore.get(context,it) }?.let { saved ->
            runCatching { decodePreview(saved.bytes, saved.title, saved.page) }.getOrNull()?.let { return@withContext it }
        }
        photo.imageRef?.let { id ->
            val ref=PageImages.resolve(id,owner)?.takeIf { prefs.getBoolean("refs",true) } ?: throw ExpiredPhoto()
            val exact=decode(context,Candidate(ref.url,"网页图 · ${ref.page.toHttpUrl().host} · 仅展示，许可未知",ref.page,true),cacheKey)
            if(PageImages.resolve(id,owner)!=ref) throw ExpiredPhoto()
            return@withContext exact
        }
        val network=photoNetwork(context)
        val now=System.currentTimeMillis()
        val sources=when(photo.source ?: mode) {
            "smart" -> listOf("360","openverse")
            "deep" -> listOf("360","openverse","inat")
            else -> listOf(photo.source ?: mode)
        }.sortedByDescending { source ->
            val key="rank:$network:$source"
            val age=now-prefs.getLong("$key:time",0L)
            val score=prefs.getInt(key,0)
            val prior=when(source) { "360" -> if(network=="direct") 8 else 3; "openverse" -> 6; else -> 1 }
            prior + if(age in 0L..(if(score<0) 90000L else 300000L)) score else 0
        }
        val visited=mutableSetOf<String>()
        for(source in sources) {
            ensureActive()
            val started=android.os.SystemClock.elapsedRealtime()
            fun rank(score:Int) {
                val k="rank:$network:$source"
                prefs.edit().putInt(k,score).putLong("$k:time",System.currentTimeMillis()).apply()
            }
            val rows=try { candidates(context,source,photo.query) } catch(e:CancellationException){throw e} catch(e:Exception){
                prefs.edit().putString("health:$network:$source",if(e is java.io.InterruptedIOException) "超时" else "不可用").apply();rank(-35);continue
            }
            if(rows.isEmpty()) rank(if(prefs.getString("health:$network:$source","")?.contains("空")==true) -3 else -30)
            for(c in rows.distinctBy { it.url }.take(if(sources.size==1) 3 else 2)) {
                ensureActive();if(!visited.add(c.url)) continue
                try { val item=decode(context,c,cacheKey); ensureActive()
                    rank(10+(if(c.page!=null) 3 else 0)+minOf(4,item.bitmap.width/200)-minOf(12,((android.os.SystemClock.elapsedRealtime()-started)/400).toInt()))
                    prefs.edit().putString("health:$network:$source","就绪").apply(); return@withContext item }
                catch(e:CancellationException){throw e} catch(_:Exception) { prefs.edit().putString("health:$network:$source","图片加载失败").apply();rank(-20) }
            }
        }
        throw NoPhoto()
    }
}
private class ExpiredPhoto:Exception()
private class NoPhoto : Exception()

@Composable
internal fun NetworkPhoto(photo: ReplyPart.Photo) = PhotoTile(photo, Modifier.fillMaxWidth(), compact = false)

@Composable
internal fun NetworkPhotoGallery(gallery: ReplyPart.PhotoGallery) {
    val owner = LocalPhotoOwner.current
    val expired = remember(gallery, owner) { mutableStateMapOf<String, Boolean>() }
    val report: (String, Boolean) -> Unit = { id, missing ->
        if (missing) expired[id] = true else expired.remove(id)
    }
    if (gallery.carousel || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tileWidth = (maxWidth * .58f).coerceAtMost(220.dp)
        LazyRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp),
        ) {
            items(gallery.photos) { photo ->
                PhotoTile(photo, Modifier.width(tileWidth), compact = true, report = report)
            }
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            gallery.photos.forEach { photo ->
                PhotoTile(photo, Modifier.weight(1f), compact = true, report = report)
            }
        }
    }
    if (expired.isNotEmpty()) {
        val names = gallery.photos.filter { it.imageRef?.let(expired::containsKey) == true }.joinToString("、") { cleanPhotoCaption(it.caption) }
        Text("图片引用已失效 · $names。请重新打开原网页。", Modifier.padding(vertical = 6.dp),
            style = DshType.xs13.copy(lineHeight = 19.sp), color = Dsh.colors.labelSecondary)
    }
}

@Composable
private fun PhotoTile(photo: ReplyPart.Photo, modifier: Modifier, compact: Boolean, report: ((String, Boolean) -> Unit)? = null) = key(photo,LocalPhotoOwner.current) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val owner=LocalPhotoOwner.current
    val settings=context.getSharedPreferences("visual-web",0)
    val mode=settings.getString("mode","smart") ?: "360"
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<Thumbnail?>(null) }
    var failure by remember { mutableIntStateOf(0) }
    val key = remember(owner, photo) { PhotoStore.key(owner, photo) }
    DisposableEffect(key) {
        key?.let { PhotoStore.pin(it, 1) }
        onDispose { key?.let { PhotoStore.pin(it, -1) } }
    }
    LaunchedEffect(attempt,mode) {
        result=null
        failure = 0
        try {
            result = thumbnail(context.applicationContext,photo,owner,mode)
            photo.imageRef?.let { report?.invoke(it, false) }

        } catch (_:ExpiredPhoto) { failure=-1; photo.imageRef?.let { report?.invoke(it, true) } }
        catch (e: CancellationException) { throw e }
        catch (_: NoPhoto) { failure = R.string.vr_missing }
        catch (_: java.io.InterruptedIOException) { failure = R.string.vr_timeout }
        catch (e: Exception) { failure = R.string.vr_retry; android.util.Log.w("ReplyPhoto", "load ${e.javaClass.simpleName}") }
    }
    val item = result
    val colors = Dsh.colors
    val caption = cleanPhotoCaption(photo.caption)
    val link = item?.page ?: photo.imageRef?.let { PageImages.resolve(it, owner)?.page }
    val hasSource = item != null || link != null
    val handler = androidx.compose.ui.platform.LocalUriHandler.current
    var info by remember { mutableStateOf(false) }
    val sourceAction = if (hasSource) Modifier.pressable({ info = true }, Radius.md, onClickLabel = "查看图片来源")
        else Modifier
    Column(modifier.clip(Radius.md).background(colors.bgModule)) {
        Box(Modifier.fillMaxWidth().height(if (compact) 112.dp else 160.dp), contentAlignment = Alignment.Center) {
            if (item != null) {
                var open by remember { mutableStateOf(false) }
                if (open) io.github.jackwener.dsh.feature.sessiondetails.PreviewBitmapLightbox(item.bitmap.asImageBitmap()) { open = false }
                Image(item.bitmap.asImageBitmap(), item.title,
                    Modifier.fillMaxSize().pressable({ open = true }, Radius.md,
                        onClickLabel = stringResource(R.string.images_n, 1)),
                    contentScale = if (compact) ContentScale.Crop else ContentScale.Fit)
            } else if (failure != 0) {
                Text(if(failure==-1 && compact) "失效" else if(failure==-1) "引用已失效，请重新打开原网页" else if(photo.imageRef!=null) "原图加载失败 · 重试此图" else stringResource(failure) + " · " + (photo.source ?: mode) + " · " + photo.query,
                    Modifier.fillMaxWidth().pressable({ attempt++ }, Radius.md, enabled = failure != -1)
                        .padding(horizontal = 14.dp, vertical = 8.dp), style = DshType.s14m, color = colors.info)
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth(.55f))
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).then(sourceAction).padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(caption, Modifier.weight(1f, fill = false),
                style = DshType.s14m.copy(lineHeight = 21.sp), color = colors.labelPrimary,
                maxLines = if (compact) 2 else Int.MAX_VALUE,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (hasSource) {
                Spacer(Modifier.width(4.dp))
                DIcon(R.drawable.dsw_info_outline, size = 16.dp, tint = colors.info, contentDescription = "图片来源")
            }
        }
        if (hasSource) {
            val credit = item?.title.orEmpty()
            if (info) DDialog({ info = false }, "图片来源", buttons = {
                DButton("关闭", { info = false }, variant = BtnVariant.Outline)
            }) {
                Text(credit.ifBlank { "许可未知" }, style = DshType.s14, color = colors.labelPrimary)
                if (link != null) Text("打开原页 ↗", Modifier.clickable { handler.openUri(link) }.padding(vertical = 12.dp), style = DshType.s14m, color = colors.info)
            }
        }
    }
}
