package io.github.jackwener.dsh.core.image

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.provider.ProviderConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ImageRoutingRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val secrets: SecretStore,
) {
    private val prefs = context.getSharedPreferences("image-routing", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val mutableSettings = MutableStateFlow(readSettings())
    val settings = mutableSettings.asStateFlow()
    private val mutableGatewayStatus = MutableStateFlow(if (settings.value.gatewayEnabled) ImageGatewayStatus.Starting else ImageGatewayStatus.Off)
    val gatewayStatus = mutableGatewayStatus.asStateFlow()
    private val mutableGatewayRevision = MutableStateFlow(0L)
    internal val gatewayRevision = mutableGatewayRevision.asStateFlow()

    suspend fun saveProvider(provider: ProviderConfig, baseUrl: String, models: List<String>) = change { previous ->
        val ids = models.map(String::trim).filter(String::isNotBlank).distinct()
        require(ids.size <= 32 && ids.all { it.length <= 256 && it.none { ch -> ch.isWhitespace() || ch.isISOControl() } })
        val base = if (ids.isEmpty() || baseUrl.isBlank()) "" else requireNotNull(normalizedImageBaseUrl(baseUrl))
        if (ids.isNotEmpty()) requireNotNull(normalizedImageBaseUrl(base.ifBlank { provider.baseUrl }))
        val providers = if (ids.isEmpty()) previous.providers - provider.id else previous.providers + (provider.id to ImageProviderRoute(base, ids))
        val defaultModel = previous.defaultModel?.takeUnless { it.substringBefore('/') == provider.id && it.substringAfter('/') !in ids }
        previous.copy(providers = providers, defaultModel = defaultModel)
    }

    suspend fun setDefault(routeId: String?) = change { previous ->
        require(routeId == null || previous.providers[routeId.substringBefore('/')]?.models?.contains(routeId.substringAfter('/')) == true)
        previous.copy(defaultModel = routeId)
    }

    suspend fun setGatewayEnabled(enabled: Boolean) = change { previous ->
        if (enabled && gatewayKey() == null) writeGatewayKey()
        previous.copy(gatewayEnabled = enabled)
    }

    fun gatewayKey(): String? = secrets.read(GATEWAY_SECRET)

    suspend fun rotateGatewayKey(): String = withContext(Dispatchers.IO) {
        mutex.withLock { writeGatewayKey().also { retryGateway() } }
    }

    fun retryGateway() {
        val enabled = settings.value.gatewayEnabled
        reportGateway(enabled, if (enabled) ImageGatewayStatus.Starting else ImageGatewayStatus.Stopping)
        mutableGatewayRevision.update { it + 1 }
    }

    internal fun reportGateway(expectedEnabled: Boolean, status: ImageGatewayStatus) {
        if (settings.value.gatewayEnabled == expectedEnabled) mutableGatewayStatus.value = status
    }

    private suspend fun change(transform: (ImageRoutingSettings) -> ImageRoutingSettings) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previous = settings.value
            val next = transform(previous)
            if (next == previous) return@withLock
            check(prefs.edit().putString("config", json.encodeToString(ImageRoutingSettings.serializer(), next)).commit())
            mutableSettings.value = next
            if (next.gatewayEnabled != previous.gatewayEnabled) {
                reportGateway(next.gatewayEnabled, if (next.gatewayEnabled) ImageGatewayStatus.Starting else ImageGatewayStatus.Stopping)
            }
        }
    }

    private fun readSettings() = prefs.getString("config", null)?.let { stored ->
        runCatching { json.decodeFromString(ImageRoutingSettings.serializer(), stored) }.getOrNull()
    } ?: ImageRoutingSettings()

    private fun writeGatewayKey(): String {
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
        val key = "dshimg_" + android.util.Base64.encodeToString(bytes, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
        secrets.write(GATEWAY_SECRET, key)
        check(secrets.read(GATEWAY_SECRET) == key)
        return key
    }

    private companion object { const val GATEWAY_SECRET = "image-gateway" }
}
