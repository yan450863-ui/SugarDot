package io.github.jackwener.dsh.core.magpie

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.engine.EngineProxy
import io.github.jackwener.dsh.core.engine.EngineRuntimeEnv
import io.github.jackwener.dsh.core.image.ImageProviderRoute
import io.github.jackwener.dsh.core.image.ImageRoutingSettings
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.ModelLimits
import io.github.jackwener.dsh.core.provider.ReasoningControl
import io.github.jackwener.dsh.core.provider.ReasoningDecl
import io.github.jackwener.dsh.core.provider.ReasoningLevels
import io.github.jackwener.dsh.core.provider.appUserAgent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import dagger.hilt.components.SingletonComponent

const val MAGPIE_PRESET = "magpie-core"
const val MAGPIE_API = "http://dsh-magpie.internal/v1"
internal const val UNAVAILABLE_PROVIDER = "magpie-unavailable"
internal const val UNAVAILABLE_MODEL = "dsh-no-model-configured"

// A direct vendor may offer a model called group/foo. Only reserve Magpie's route namespace.
internal fun retiredMagpieRoute(provider: String?, model: String? = null): Boolean =
    provider == "magpie-core-group" || model?.startsWith("group/") == true &&
        (provider.isNullOrEmpty() || provider == "group" || provider.startsWith("$MAGPIE_PRESET-"))

private const val IMAGE_DISPATCH_ID = "magpie-core-images"

internal class MagpieStartupException(cause: Exception) : IOException("Model service startup failed", cause)
internal class MagpieHttpException(val status: Int, detail: String) : IOException("HTTP $status · " + io.github.jackwener.dsh.core.diagnostics.Redactor.redact(detail).take(500))

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface PrivacyMagpieEntryPoint {
    fun magpieGateway(): MagpieGateway
}

private fun JSONObject.objects(key: String): List<JSONObject> = optJSONArray(key)?.let { values ->
    List(values.length()) { values.getJSONObject(it) }
}.orEmpty()

private inline fun JSONObject.removeRows(key: String, removeRow: (Any) -> Boolean) {
    val rows = optJSONArray(key) ?: return
    for (index in rows.length() - 1 downTo 0) if (removeRow(rows.get(index))) rows.remove(index)
}

// A legacy images=false can mean an unknown model. Only a declaration or
// explicit saved limit can turn off a supported family by default.
internal fun JSONObject.catalogImageInput(stored: ModelLimits): Boolean? =
    (opt("imageInput") as? Boolean) ?: stored.detectedImages ?: (opt("images") as? Boolean)?.takeIf { it }

// Management calls return this same snapshot to the UI. Clean it before publishing any catalog.
private fun JSONObject.removeRetiredRoutes() {
    remove("groups")
    // Legacy presets used a generated provider id and saved the preset as the icon.
    // Preserve custom hosts, including private network gateways, and all on-disk data.
    val retired = objects("providers").filter {
        it.optString("icon") in setOf("ollama", "lmstudio") && !it.optBoolean("plugin") && !it.optBoolean("account")
    }.mapNotNull { it.optString("id").takeIf(String::isNotBlank) }.toSet()
    fun removedOwner(id: String) = id == "group" || retiredMagpieRoute(id) || id in retired
    fun removedModel(id: String?) = retiredMagpieRoute(null, id) || id?.substringBefore('/') in retired
    removeRows("providers") { it is JSONObject && removedOwner(it.optString("id")) }
    removeRows("entries") { it is JSONObject && (removedOwner(it.optString("owner")) || removedModel(it.optString("id"))) }
    for (key in listOf("models", "drawers")) removeRows(key) { it is String && removedModel(it) }
    if (removedModel(optString("imageGen"))) put("imageGen", "off")
    for (key in listOf("drawer", "videomaker")) if (removedModel(optString(key))) put(key, "")
    val features = optJSONObject("features") ?: return
    for (kind in features.keys()) {
        val plan = features.optJSONObject(kind) ?: continue
        val first = plan.objects("vendors").firstOrNull { it.optBoolean("on") && it.objects("models").any { m -> m.optBoolean("on") } }
        val selected = first?.objects("models")?.firstOrNull { it.optBoolean("on") }?.optString("id")
        if (removedOwner(first?.optString("id").orEmpty()) || removedModel(selected)) plan.put("disabled", true)
        plan.removeRows("vendors") { it is JSONObject && removedOwner(it.optString("id")) }
        for (vendor in plan.objects("vendors")) {
            vendor.removeRows("models") { it is JSONObject && removedModel(it.optString("id")) }
        }
        for (key in listOf("order", "priority")) plan.removeRows(key) { it is String && removedModel(it) }
    }
}

@Singleton
class MagpieGateway @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secrets: SecretStore,
) {
    private data class ProcessState(
        val process: Process,
        val socket: String,
        val managementToken: String,
        val modelToken: String,
        val proxy: EngineProxy.Proxy?,
    )

    private val lock = Any()
    private val directory get() = File(context.noBackupFilesDir, "magpie")
    private var running: ProcessState? = null
    private val liveCatalog = MutableStateFlow<List<ProviderConfig>>(emptyList())
    val catalog = liveCatalog.asStateFlow()
    private val catalogLock = Mutex()
    @Volatile private var catalogLoaded = false
    @Volatile private var imageCatalog: JSONObject? = null
    private val imageSelection = MutableStateFlow(listOf<String>())
    internal val imageChanges = imageSelection.asStateFlow()
    @Volatile var hasProviders: Boolean = false
        private set

    suspend fun bootstrap() {
        if (BuildConfig.HAS_MAGPIE) {
            settings()
        }
    }

    suspend fun ensureRunning() = withContext(Dispatchers.IO) { synchronized(lock) { startLocked() }; Unit }

    internal suspend fun ensureCatalog() {
        ensureRunning()
        if (catalogLoaded) return
        catalogLock.withLock { if (!catalogLoaded) request("/settings", timeout = 30_000).also(::updateCatalog) }
    }

    fun environment(): Map<String, String> = synchronized(lock) {
        val active = running ?: return emptyMap()
        val compact = imageCatalog?.objects("entries").orEmpty().filter { it.optBoolean("nativeCompaction") }.map { it.getString("id") }
        val encoded = org.json.JSONArray(compact).toString()
        mapOf("DSH_MAGPIE_SOCKET" to active.socket, "DSH_MAGPIE_LOCAL_TOKEN" to active.modelToken,
            "DSH_MAGPIE_VISION" to if (liveCatalog.value.any { it.visionReady }) "1" else "0",
            "DSH_MAGPIE_COMPACT" to if (encoded.toByteArray().size < 32768) encoded else "[]")
    }

    // Publish management snapshots in request order, including background reads of the catalog.
    private suspend fun catalogRequest(path: String, body: JSONObject? = null, timeout: Int = 10_000): JSONObject =
        catalogLock.withLock { request(path, body, timeout).also(::updateCatalog) }

    suspend fun settings(): JSONObject = catalogRequest("/settings", timeout = 30_000)
    internal suspend fun refreshAccountModels(agent: String): JSONObject =
        catalogRequest("/accounts/models", JSONObject().put("agent", agent), timeout = 30_000)
    internal suspend fun checkSelectedModel(model: String): io.github.jackwener.dsh.core.provider.VerifyFailure? {
        if (retiredMagpieRoute(null, model)) return io.github.jackwener.dsh.core.provider.VerifyFailure.Server(0, "原模型已下线，请重新选择。")
        val body = JSONObject(io.github.jackwener.dsh.core.provider.probeBody(model, forceTool = true))
            .put("stream", false).apply { remove("stream_options") }
        return try {
            val reply = request("/v1/chat/completions", body, timeout = 90_000, model = true)
            magpieModelCheck(reply)
        } catch (failure: MagpieHttpException) {
            io.github.jackwener.dsh.core.provider.VerifyErrors.classify(failure.status, failure.message.orEmpty())
        }
    }
    internal suspend fun saveFunction(kind: String, plan: JSONObject) =
        catalogRequest("/function", JSONObject().put("kind", kind).put("plan", plan))
    suspend fun saveSettings(body: JSONObject): JSONObject = catalogRequest("/settings", body)
    suspend fun saveProvider(body: JSONObject): JSONObject = catalogRequest("/provider", body)
    suspend fun setProviderEnabled(id: String, enabled: Boolean): JSONObject =
        catalogRequest("/provider/enabled", JSONObject().put("id", id).put("enabled", enabled))
    suspend fun removeProvider(id: String): JSONObject =
        catalogRequest("/provider/remove", JSONObject().put("id", id))
    suspend fun probe(body: JSONObject): JSONObject = request("/probe", body, 125_000)
    suspend fun keyRate(id: String): Double? =
        (request("/key-rate", JSONObject().put("id", id)).opt("rate") as? Number)?.toDouble()

    suspend fun modelFacts(ids: List<String>): JSONObject =
        request("/model-facts", JSONObject().put("models", org.json.JSONArray(ids)))

    suspend fun listModels(body: JSONObject): JSONObject = request("/models", body, 30_000)
    internal suspend fun sessionMeter(id: String, routes: List<String>, start: Long, end: Long, balance: Boolean,
                                      source: String?, model: String?, usage: io.github.jackwener.dsh.core.session.Usage?): JSONObject {
        val sessions = routes.distinct().map { route ->
            val raw = "dsh-android/session-header/v1" + 0.toChar() + route + 0.toChar() + id
            java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).take(16)
                .joinToString("") { "%02x".format(it) }
        }
        return request("/session-meter", JSONObject().put("sessions", org.json.JSONArray(sessions))
            .put("provider", source?.removePrefix("$MAGPIE_PRESET-")).put("model", model)
            .put("input", usage?.input).put("output", usage?.output)
            .put("start", start).put("end", end).put("balance", balance), 16_000)
    }

    suspend fun balance(body: JSONObject): JSONObject = request("/balance", body, 20_000)
    suspend fun providerIcon(body: JSONObject): JSONObject = request("/icons", body, 35_000)
    internal suspend fun usage(since: Long?, until: Long, bucket: String, zone: String): JSONObject =
        request("/usage?bucket=$bucket&until=$until&zone=${android.net.Uri.encode(zone)}" +
            (since?.let { "&since=$it" } ?: ""), timeout = 30_000)
    internal suspend fun searchReady(): Boolean =
        request("/android/search", timeout = 1_500, model = true).getBoolean("ready")

    internal suspend fun peerPrivacy(scope: String, text: String, reply: Boolean): String =
        request("/privacy/peer", JSONObject().put("scope", scope).put("text", text).put("reply", reply),
            timeout = 30_000).getString("text")

    internal suspend fun scanPrivateImageText(model: String, texts: List<String>): List<List<IntRange>> {
        val result = request("/android/privacy/scan", JSONObject().put("model", model).put("texts", org.json.JSONArray(texts)), timeout = 120_000, model = true)
        val spans = result.getJSONArray("spans")
        if (spans.length() != texts.size) throw IOException("Local privacy scan returned an incomplete result")
        return List(spans.length()) { index ->
            val rows = spans.getJSONArray(index)
            val bytes = texts[index].encodeToByteArray()
            List(rows.length()) { item ->
                val pair = rows.getJSONArray(item)
                if (pair.length() != 2) throw IOException("Invalid local privacy span")
                val start = pair.getInt(0)
                val end = pair.getInt(1)
                if (start < 0 || end <= start || end > bytes.size) {
                    throw IOException("Invalid local privacy span")
                }
                // Go returns byte offsets. Reject broken boundaries before indexing the JVM string.
                val offset = bytes.decodeToString(0, start, throwOnInvalidSequence = true).length
                val length = bytes.decodeToString(start, end, throwOnInvalidSequence = true).length
                offset until offset + length
            }
        }
    }

    companion object {
        internal fun from(context: Context): MagpieGateway = EntryPointAccessors.fromApplication(
            context.applicationContext,
            PrivacyMagpieEntryPoint::class.java,
        ).magpieGateway()
    }

    internal suspend fun localPlugins(): JSONObject = request("/plugins/local")
    internal suspend fun inspectLocalPlugin(zip: ByteArray) = request("/plugins/local/inspect", archive = zip)
    internal suspend fun installLocalPlugin(zip: ByteArray) = request("/plugins/local/install", archive = zip, timeout = 35_000)
    internal suspend fun manageLocalPlugin(name: String, action: String, options: JSONObject?) =
        request("/plugins/local/manage", JSONObject().put("name", name).put("action", action).put("options", options), 35_000)

    internal suspend fun plugins(): JSONObject = request("/plugins")
    internal suspend fun accounts(): JSONObject = request("/accounts", timeout = 30_000)
    internal suspend fun startAccountSignIn(agent: String, site: String, user: String = ""): JSONObject =
        request("/accounts/signin", JSONObject().put("agent", agent).put("site", site).put("user", user), 40_000)
    internal suspend fun accountSignInStatus(id: String): JSONObject =
        request("/accounts/signin?id=${android.net.Uri.encode(id)}", timeout = 30_000)
    internal suspend fun cancelAccountSignIn(id: String): JSONObject =
        request("/accounts/signin/cancel", JSONObject().put("id", id))
    internal suspend fun changeAccount(agent: String, user: String, action: String): JSONObject =
        request("/accounts", JSONObject().put("agent", agent).put("user", user).put("action", action), 40_000)
    internal suspend fun pluginMarket(): JSONObject = request("/plugins/market", timeout = 15_000)
    internal suspend fun pluginReadme(name: String, language: String): JSONObject = request(
        "/plugins/readme?name=${android.net.Uri.encode(name)}&lang=${android.net.Uri.encode(language)}", timeout = 15_000,
    )
    internal suspend fun installPlugin(packageName: String): JSONObject =
        request("/plugins/install", JSONObject().put("package", packageName), 245_000)
    internal suspend fun removePlugin(packageName: String): JSONObject =
        request("/plugins/remove", JSONObject().put("package", packageName), 35_000)
    internal suspend fun startPluginSignIn(provider: String, method: Int, key: String): JSONObject =
        request("/plugins/signin", JSONObject().put("provider", provider).put("method", method).put("key", key), 70_000)
    internal suspend fun pluginSignInStatus(id: String): JSONObject =
        request("/plugins/signin?id=${android.net.Uri.encode(id)}")
    internal suspend fun cancelPluginSignIn(id: String): JSONObject =
        request("/plugins/signin/cancel", JSONObject().put("id", id))

    internal suspend fun imageRouting(previous: ImageRoutingSettings): ImageRoutingSettings {
        // Engine startup already loaded the catalog. Do not hold the engine mutex for a
        // second management round-trip on every chat turn.
        val snapshot = imageCatalog ?: settings()
        val selection = snapshot.optString("imageGen")
        val drawer = if (snapshot.optBoolean("imageManaged")) snapshot.optString("drawer").takeIf(String::isNotBlank) else when (selection) {
            "" -> snapshot.optString("drawer").takeIf(String::isNotBlank)
            "off" -> null
            else -> selection.takeIf { ref -> snapshot.optJSONArray("drawers")?.let { a ->
                (0 until a.length()).any { a.optString(it) == ref }
            } == true }
        }
        val entries = snapshot.getJSONArray("drawers")
        val models = (List(entries.length()) { entries.getString(it) } + listOfNotNull(drawer)).distinct()
        val routes = if (models.isEmpty() || drawer == null && selection.isNotEmpty()) emptyMap() else
            mapOf(IMAGE_DISPATCH_ID to ImageProviderRoute(MAGPIE_API, if (snapshot.optBoolean("imageManaged")) listOfNotNull(drawer) else models))
        val magpieDefault = drawer?.takeIf { routes.isNotEmpty() }?.let { "$IMAGE_DISPATCH_ID/$it" }
        return previous.copy(
            providers = routes,
            defaultModel = magpieDefault,
        )
    }

    internal fun providerEndpoints(providerId: String, protocols: List<String>): Map<String, String> {
        val owner = providerId.removePrefix("$MAGPIE_PRESET-")
        val vendor = imageCatalog?.objects("providers")?.find { it.optString("id") == owner } ?: return emptyMap()
        return protocols.associateWith { vendor.optString(it) }.filterValues { it.isNotBlank() }
    }

    internal val catalogPending get() = imageCatalog?.optBoolean("accountModelsPending") == true
    internal val videoEnabled get() = imageCatalog?.optString("videomaker")?.isNotBlank() == true
    internal val searchPlan get() = io.github.jackwener.dsh.core.data.FunctionPlan.decode(
        imageCatalog?.optJSONObject("features")?.optJSONObject("search")?.toString())
    internal fun imageProvider() = ProviderConfig(IMAGE_DISPATCH_ID, MAGPIE_PRESET, "Magpie", MAGPIE_API, emptyList())

    internal fun updateCatalog(snapshot: JSONObject) {
        snapshot.removeRetiredRoutes()
        imageCatalog = snapshot
        val drawers = snapshot.optJSONArray("drawers")
        imageSelection.value = listOf(snapshot.optString("imageGen"), snapshot.optString("drawer"), snapshot.optString("videomaker"), snapshot.optBoolean("imageManaged").toString()) +
            List(drawers?.length() ?: 0) { drawers!!.optString(it) }
        val providers = snapshot.objects("providers")
        hasProviders = providers.any { !it.optBoolean("off") }
        val vendors = providers.associate { it.optString("id") to it.optString("name") }
        val entries = snapshot.objects("entries").filter { it.optString("owner") in vendors }
        // Gateway resolution includes disabled targets, free-only filters and automatic selection.
        val visionReady = snapshot.optBoolean("visionReady") &&
            snapshot.optJSONObject("features")?.optJSONObject("vision")?.optBoolean("disabled") != true
        liveCatalog.value = entries
            .groupBy { it.getString("owner") }.map { (owner, entries) ->
                ProviderConfig("magpie-core-$owner", MAGPIE_PRESET, vendors.getValue(owner), MAGPIE_API,
                    entries.map { it.getString("id") }, sessionHeader = "X-Magpie-Session",
                    visionReady = visionReady,
                    displayIcon = providers.firstOrNull { it.optString("id") == owner }?.let {
                        it.optString("iconData").ifBlank { "builtin:${it.optString("icon")}" }
                    }.orEmpty(),
                    limits = entries.associate { entry ->
                        val stored = entry.optJSONObject("limits")?.magpieModelLimit() ?: ModelLimits()
                        val context = entry.optLong("context").takeIf { it > 0 }
                        val output = entry.optInt("output").takeIf { it > 0 }
                        val offered = entry.optJSONArray("efforts")
                        val efforts = if (offered == null) emptyList() else
                            List(offered.length()) { offered.optString(it) }.filter { it in ReasoningLevels.EFFORT }.distinct()
                        entry.getString("id") to stored.copy(
                            detectedContextWindow = context ?: stored.detectedContextWindow,
                            detectedMaxTokens = output ?: stored.detectedMaxTokens,
                            detectedImages = entry.catalogImageInput(stored),
                            reasoning = efforts.takeIf { it.isNotEmpty() }?.let { ReasoningDecl(ReasoningControl.Effort, it) },
                        )
                    }, modelNames = entries.associate { entry ->
                        val id = entry.getString("id")
                        id to entry.optString("model").ifBlank { id }
                    })
            }
        catalogLoaded = !snapshot.optBoolean("accountModelsPending")
    }

    suspend fun previewImage(prompt: String, model: String? = null): android.graphics.Bitmap = withContext(Dispatchers.IO) {
        val input = JSONObject().put("prompt", prompt.trim()).put("n", 1)
            .put("response_format", "b64_" + "json")
        model?.let { input.put("model", it) }
        val result = request("/v1/images/generations", input, 180_000, model = true)
        val encoded = result.getJSONArray("data").getJSONObject(0).getString("b64_" + "json")
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) throw IOException("Invalid image dimensions")
        val options = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = if (maxOf(bounds.outWidth, bounds.outHeight) > 2048) 2 else 1
        }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?: throw IOException("Could not decode image")
    }

    private suspend fun request(path: String, body: JSONObject? = null, timeout: Int = 10_000, model: Boolean = false, archive: ByteArray? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val active = synchronized(lock) { startLocked() }
            LocalSocket().use { socket ->
                socket.connect(LocalSocketAddress(active.socket, LocalSocketAddress.Namespace.ABSTRACT))
                socket.soTimeout = timeout
                val bytes = archive ?: body?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
                val contentType = if (archive == null) "application/json; charset=utf-8" else "application/zip"
                val method = if (body == null && archive == null) "GET" else "POST"
                val requestPath = if (model) path else "/android$path"
                val token = if (model) active.modelToken else active.managementToken
                val agent = if (requestPath.startsWith("/v1/")) "User-Agent: ${appUserAgent(BuildConfig.VERSION_NAME)}\r\n" else ""
                val header = "$method $requestPath HTTP/1.1\r\nHost: dsh-magpie.internal\r\n" +
                    agent +
                    "Authorization: Bearer $token\r\nConnection: close\r\n" +
                    "Content-Type: $contentType\r\nContent-Length: ${bytes.size}\r\n\r\n"
                socket.outputStream.apply { write(header.toByteArray()); write(bytes); flush() }
                val input = socket.inputStream.buffered()
                val status = input.readHeader().split(' ').getOrNull(1)?.toIntOrNull()
                if (status == null) throw IOException("Magpie response has no HTTP status")
                var size: Int? = null
                var chunked = false
                while (true) {
                    val line = input.readHeader()
                    if (line.isEmpty()) break
                    if (line.startsWith("Content-Length:", ignoreCase = true)) size = line.substringAfter(':').trim().toIntOrNull()
                    if (line.startsWith("Transfer-Encoding:", ignoreCase = true)) chunked = line.substringAfter(':').trim().equals("chunked", true)
                }
                val max = if (status !in 200..299) 16_384 else if (model) 24_000_000 else 8_388_608
                val reply = if (chunked) input.readChunks(max) else {
                    val expected = size?.takeIf { it in 0..max } ?: throw IOException("Invalid Magpie response length (HTTP $status)")
                    input.exactly(expected)
                }
                if (status !in 200..299) {
                    val error = runCatching { JSONObject(reply.toString(Charsets.UTF_8)) }.getOrNull()
                    val detail = error?.optJSONObject("error")?.optString("message")?.takeIf(String::isNotBlank)
                        ?: error?.optString("message")?.takeIf(String::isNotBlank) ?: "上游服务未完成请求，请检查供应商地址、密钥和协议。"
                    throw MagpieHttpException(status, detail)
                }
                JSONObject(reply.toString(Charsets.UTF_8))
            }
        }

    private fun BufferedInputStream.exactly(size: Int): ByteArray {
        val reply = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val count = read(reply, offset, size - offset)
            if (count <= 0) throw IOException("Magpie response interrupted")
            offset += count
        }
        return reply
    }

    private fun BufferedInputStream.readChunks(max: Int): ByteArray {
        val body = ByteArrayOutputStream()
        while (true) {
            val length = readHeader().substringBefore(';').trim().toIntOrNull(16)
                ?: throw IOException("Invalid Magpie chunk length")
            if (length == 0) return body.toByteArray()
            if (length < 0 || length > max - body.size()) throw IOException("Magpie response too large")
            body.write(exactly(length))
            if (readHeader().isNotEmpty()) throw IOException("Invalid Magpie chunk terminator")
        }
    }

    private fun BufferedInputStream.readHeader(): String {
        val bytes = ByteArrayOutputStream()
        while (bytes.size() < 8192) {
            val byte = read()
            if (byte < 0) throw IOException("Magpie response interrupted")
            if (byte == '\n'.code) return bytes.toString("UTF-8").trimEnd('\r')
            bytes.write(byte)
        }
        throw IOException("Invalid Magpie response header")
    }

    private fun startLocked(): ProcessState {
        val proxy = EngineRuntimeEnv.systemProxy(context)
        running?.let { active ->
            if (active.process.isAlive && active.proxy == proxy) return active
            active.process.destroy()
            if (active.process.isAlive) active.process.destroyForcibly()
            running = null
        }
        catalogLoaded = false
        imageCatalog = null
        return try { launchLocked(proxy) }
        catch (error: Exception) { throw MagpieStartupException(error) }
    }

    private fun installGuard(home: File) {
        val target = File(home, ".cache/magpie/astrlink-guard/7216b6a3b897")
        check(target.isDirectory || target.mkdirs())
        for ((name, size) in mapOf("model_int8.onnx" to 330781L, "model_int8.onnx_data" to 37124608L, "tokenizer.json" to 1502881L)) {
            val file = File(target, name)
            if (file.length() == size) continue
            val pending = File.createTempFile(name, ".part", target)
            try {
                context.assets.open("magpie/astrlink-guard/$name").use { input ->
                    pending.outputStream().use { output -> check(input.copyTo(output) == size) }
                }
                android.system.Os.rename(pending.path, file.path)
            } finally { pending.delete() }
        }
    }

    private fun launchLocked(proxy: EngineProxy.Proxy?): ProcessState {
        val home = directory.apply { mkdirs() }
        // Same revision and cache layout as pii.guardDir. Do not block ordinary chat
        // on a disk error. The image scanner rejects requests without the model.
        runCatching { installGuard(home) }.onFailure { android.util.Log.w("Magpie", "Offline classifier unavailable") }
        val executable = File(context.applicationInfo.nativeLibraryDir, "libmagpie.so")
        val admin = randomToken()
        val model = randomToken()
        val socketName = "dsh-magpie-" + java.util.UUID.randomUUID().toString()
        val privacyFile = io.github.jackwener.dsh.core.privacy.PrivacyRepository.prepareConfig(context)
        val credentials = JSONObject()
            .put("Management", admin)
            .put("Model", model)
            .put("Storage", storageKey())
            .put("Socket", "@$socketName")
            .put("PrivacyConfig", privacyFile.path)
        // Private data stays in the same HOME as 3.x. Only the signed Android executable changes.
        val started = ProcessBuilder(executable.path).apply {
            directory(home)
            environment().apply {
                // Magpie's model listing is issued by this Go process. Keep it on the
                // same Android proxy route as the Node engine and remove inherited
                // values when the device is direct or uses a PAC proxy.
                EngineProxy.ENV_NAMES.forEach(::remove)
                EngineProxy.env(proxy).forEach { (name, value) ->
                    put(name, value)
                }
                put("MAGPIE_BUN", File(executable.parentFile, "libbun.so").absolutePath)
                put("HOME", home.path)
                put("XDG_CACHE_HOME", File(home, ".cache").path)
                put("TMPDIR", File(home, "tmp").apply { mkdirs() }.path)
                put("TZ", java.util.TimeZone.getDefault().id)
            }
            redirectError(File("/dev/null"))
        }.start()
        try {
            started.outputStream.bufferedWriter().use { it.write(credentials.toString()) }
            val line = CompletableFuture.supplyAsync {
                started.inputStream.bufferedReader().use { it.readLine() }
            }.get(10, TimeUnit.SECONDS)
            if (line != "tangdian-magpie private") throw IOException("Magpie did not become ready")
            return ProcessState(started, socketName, admin, model, proxy).also { running = it }
        } catch (error: Exception) {
            started.destroyForcibly()
            throw error
        }
    }

    private fun storageKey(): String {
        val name = "magpie-storage"
        secrets.read(name)?.let { return it }
        if (File(context.noBackupFilesDir, "secret-$name.key").exists() ||
            File(directory, ".config/magpie/providers.json").exists()) throw IOException("Magpie key is unavailable")
        return randomToken().also { secrets.write(name, it) }
    }

    private fun randomToken(): String = Base64.encodeToString(ByteArray(32).also(SecureRandom()::nextBytes), Base64.NO_WRAP)
}

internal fun magpieModelCheck(reply: JSONObject): io.github.jackwener.dsh.core.provider.VerifyFailure? {
    val message = reply.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
        ?: return io.github.jackwener.dsh.core.provider.VerifyFailure.Server(0, "网关未返回可识别的模型结果，请核对上游协议。")
    val calls = message.optJSONArray("tool_calls")
    if (calls != null && (0 until calls.length()).any {
        calls.optJSONObject(it)?.optJSONObject("function")?.optString("name") == io.github.jackwener.dsh.core.provider.PROBE_TOOL
    }) return null
    return io.github.jackwener.dsh.core.provider.VerifyFailure.NoToolCall(
        io.github.jackwener.dsh.core.diagnostics.Redactor.redact(message.optString("content")).take(160))
}
