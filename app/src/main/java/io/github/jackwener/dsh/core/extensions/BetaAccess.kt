package io.github.jackwener.dsh.core.extensions

import android.content.Context
import android.os.FileObserver
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.provider.ProviderConfig
import java.io.File
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal const val BETA_PROVIDER = "sugardot-beta"
internal const val BETA_API = "http://dsh-beta.internal/api/beta/v1"

@Singleton
class BetaAccess @Inject constructor(@ApplicationContext context: Context, private val secrets: SecretStore) {
    private val directory = File(context.filesDir, "dsh-home/android").apply { mkdirs() }
    private val marker = File(directory, "beta-retired-v1")
    private val noticeFile = File(directory, "beta-warning-v1.json")
    private val noticePreferences = context.getSharedPreferences("beta-notice", Context.MODE_PRIVATE)
    private val slot = "beta-install"
    val included = BuildConfig.BETA_RELAY_URL.isNotEmpty()
    private val retired = MutableStateFlow(marker.exists())
    val inactive = retired.asStateFlow()
    internal data class Warning(val id: String, val revoked: Boolean)
    private val currentWarning = MutableStateFlow<Warning?>(null)
    internal val warning = currentWarning.asStateFlow()
    private val seenVersion = MutableStateFlow(noticePreferences.getInt("seen-version", 0))
    internal val welcomeVersion = seenVersion.asStateFlow()
    private val watcher = if (included) object : FileObserver(directory, CLOSE_WRITE or MOVED_TO or CREATE) {
        override fun onEvent(event: Int, path: String?) {
            if (path == marker.name || path == noticeFile.name) synchronize()
        }
    }.apply { startWatching() } else null

    init { synchronize() }

    @Synchronized private fun synchronize() {
        if (marker.exists()) {
            secrets.clear(slot)
            retired.value = true
        }
        if (included && noticeFile.isFile && noticeFile.length() in 1..512) {
            val received = runCatching {
                val data = JSONObject(noticeFile.readText())
                val id = data.getString("id")
                val code = data.getString("code")
                require(id.matches(Regex("[a-f0-9-]{36}")) && code in setOf("beta_blocked", "beta_revoked"))
                Warning("$code:$id", code == "beta_revoked")
            }.getOrNull()
            currentWarning.value = received?.takeUnless { noticePreferences.getBoolean(it.id, false) }
        }
    }

    internal fun acknowledgeWelcome() {
        noticePreferences.edit().putInt("seen-version", BuildConfig.VERSION_CODE).apply()
        seenVersion.value = BuildConfig.VERSION_CODE
    }

    @Synchronized internal fun acknowledgeWarning(item: Warning) {
        noticePreferences.edit().putBoolean(item.id, true).apply()
        if (currentWarning.value == item) currentWarning.value = null
    }

    @Synchronized fun retire() {
        check(marker.createNewFile() || marker.isFile)
        synchronize()
    }

    internal fun provider(inactive: Boolean): ProviderConfig? = if (!included || inactive) null else ProviderConfig(
        id = BETA_PROVIDER, preset = BETA_PROVIDER, name = "内测", baseUrl = BETA_API,
        models = listOf(BuildConfig.BETA_MODEL_ID), contextWindow = 272_000, maxTokens = 4096,
        modelNames = mapOf(BuildConfig.BETA_MODEL_ID to BuildConfig.BETA_MODEL_NAME),
    )

    @Synchronized internal fun environment(): Map<String, String> {
        synchronize()
        if (!included || retired.value) return emptyMap()
        val token = secrets.read(slot) ?: run {
            val entropy = ByteArray(32).also(SecureRandom()::nextBytes)
            ("sdb_" + Base64.encodeToString(entropy, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)).also {
                secrets.write(slot, it)
            }
        }
        return mapOf("DSH_BETA_URL" to BuildConfig.BETA_RELAY_URL, "DSH_BETA_INSTALL" to token,
            "DSH_BETA_RETIRED" to marker.path, "DSH_BETA_WARNING" to noticeFile.path)
    }
}
