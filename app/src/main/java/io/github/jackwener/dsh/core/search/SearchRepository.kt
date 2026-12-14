package io.github.jackwener.dsh.core.search

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.data.FunctionPlan
import io.github.jackwener.dsh.core.provider.ProviderCredentialsRepository
import io.github.jackwener.dsh.core.provider.ProviderBalanceException
import io.github.jackwener.dsh.core.provider.ProviderBalanceProblem
import io.github.jackwener.dsh.core.provider.fetchDeepSeekBalance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SearchRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val secrets: SecretStore,
    private val providers: ProviderCredentialsRepository,
) {
    private val preferences = context.getSharedPreferences("web-search", Context.MODE_PRIVATE)
    private val mutableSettings = MutableStateFlow(readSettings())
    private val mutex = Mutex()
    val settings = mutableSettings.asStateFlow()
    private val officialKeyState = MutableStateFlow(key(SearchSource.DeepSeek) != null)
    val officialKeySaved = officialKeyState.asStateFlow()
    private val officialRevision = MutableStateFlow(0)
    val officialKeyRevision = officialRevision.asStateFlow()

    suspend fun selectOfficialSearch() = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(!key(SearchSource.DeepSeek).isNullOrBlank())
            val previous = current()
            val updated = previous.withOfficialSearch().validated()
            if (updated != previous) {
                if (!writeSettings(updated).commit()) {
                    writeSettings(previous).commit()
                    throw IOException("搜索来源保存失败")
                }
                mutableSettings.value = updated
            }
        }
    }

    suspend fun officialSearchBalance() = withContext(Dispatchers.IO) {
        val (revision, secret) = mutex.withLock {
            officialRevision.value to (key(SearchSource.DeepSeek)?.takeIf { it.isNotBlank() }
                ?: throw ProviderBalanceException(ProviderBalanceProblem.MissingKey))
        }
        val balance = fetchDeepSeekBalance(secret)
        mutex.withLock {
            if (officialRevision.value != revision || key(SearchSource.DeepSeek) != secret)
                throw ProviderBalanceException(ProviderBalanceProblem.Unavailable)
        }
        balance
    }

    /** Store only the search credential. Never change the selected search mode or enable search. */
    suspend fun saveOfficialSearchKey(newKey: String?) = withContext(Dispatchers.IO) {
        require(newKey == null || (newKey.isNotBlank() && !newKey.contains('\r') && !newKey.contains('\n'))) {
            "搜索密钥不能为空或包含换行"
        }
        val value = newKey?.trim()
        val name = checkNotNull(SearchSource.DeepSeek.secretName)
        mutex.withLock {
            val before = secrets.read(name)
            if (value == null) secrets.clear(name) else secrets.write(name, value)
            val actual = secrets.read(name)
            officialKeyState.value = actual != null
            if (actual != before) officialRevision.value++
            check(actual == value) { "搜索密钥保存失败" }
        }
    }

    fun current(): SearchSettings = mutableSettings.value

    fun key(source: SearchSource): String? = source.secretName?.let(secrets::read)

    internal suspend fun keyForAddress(source: SearchSource, address: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (sameSearchAddress(current().addressFor(source), address)) key(source) else null
        }
    }

    internal class EngineInputs(val settings: SearchSettings, val environment: Map<String, String>)

    internal suspend fun engineInputs(): EngineInputs = withContext(Dispatchers.IO) {
        mutex.withLock {
            val config = current()
            val gateway = if (config.enabled && config.mode == SearchMode.Gateway && !config.builtinGateway) {
                config.gatewayProviderId?.let { providers.activeProviderCredential(it) }
            } else null
            val env = SearchEngineInputs.env(config, listOfNotNull(gateway?.provider), { gateway?.key }, secrets::read)
            EngineInputs(config, env)
        }
    }

    internal suspend fun saveRoute(plan: FunctionPlan) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previous = current()
            // Turning search off must not erase the selection restored by the master switch.
            val updated = previous.copy(enabled = plan.first != null,
                routePlan = if (plan.first == null) previous.routePlan else plan.encode())
            if (updated.enabled) updated.validated()
            fun persist(value: SearchSettings) = preferences.edit().putBoolean("enabled", value.enabled)
                .putString("route_plan", value.routePlan).commit()
            if (!persist(updated)) {
                persist(previous)
                throw IOException("搜索方案保存失败，请重试")
            }
            mutableSettings.value = updated
        }
    }

    suspend fun setEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previous = current()
            if (previous.enabled == enabled) return@withLock
            val updated = previous.copy(enabled = enabled)
            if (enabled) updated.validated()
            if (!preferences.edit().putBoolean("enabled", enabled).commit()) {
                preferences.edit().putBoolean("enabled", previous.enabled).commit()
                throw IOException("搜索开关保存失败，请重试")
            }
            mutableSettings.value = updated
        }
    }

    suspend fun save(settings: SearchSettings, newKey: String?, clearKey: Boolean = false) = withContext(Dispatchers.IO) {
        require(newKey == null || (!newKey.contains('\r') && !newKey.contains('\n'))) { "搜索密钥不能包含换行" }
        val suppliedKey = newKey?.trim()?.takeIf { it.isNotEmpty() }
        mutex.withLock {
            val previous = current()
            val validated = settings.copy(enabled = previous.enabled, routePlan = previous.routePlan).validated()
            val source = validated.manualSource
            val secretName = source.secretName
            val changesKey = secretName != null && (clearKey || suppliedKey != null)
            val previousKey = key(source)
            require(changesKey || previousKey == null || sameSearchAddress(previous.addressFor(source), validated.addressFor(source))) {
                "搜索地址已变更，请重新填写密钥或清除旧密钥"
            }
            try {
                if (secretName != null && changesKey) {
                    if (clearKey) secrets.clear(secretName) else secrets.write(secretName, suppliedKey!!)
                    check(secrets.read(secretName) == if (clearKey) null else suppliedKey) { "搜索密钥保存失败" }
                }
                if (!writeSettings(validated).commit()) throw IOException("搜索设置保存失败，请重试")
                mutableSettings.value = validated
                officialKeyState.value = key(SearchSource.DeepSeek) != null
                if (source == SearchSource.DeepSeek && changesKey) officialRevision.value++
            } catch (error: Exception) {
                if (changesKey) {
                    runCatching {
                        if (previousKey == null) secrets.clear(secretName) else secrets.write(secretName, previousKey)
                    }.onFailure(error::addSuppressed)
                }
                runCatching {
                    if (!writeSettings(previous).commit()) throw IOException("恢复搜索设置失败")
                }.onFailure(error::addSuppressed)
                throw error
            }
        }
    }

    private fun readSettings() = SearchSettings.fromStored(
        sourceId = preferences.getString("source", null),
        enabled = if (preferences.contains("enabled")) preferences.getBoolean("enabled", true) else null,
        magpieBaseUrl = preferences.getString("magpie_base_url", "").orEmpty(),
        tavilyBaseUrl = preferences.getString("tavily_base_url", "https://api.tavily.com").orEmpty(),
        maxResults = preferences.getInt("max_results", 6).coerceIn(1, 10),
        modeId = preferences.getString("mode", null),
        gatewayProviderId = preferences.getString("gateway_provider_id", null),
        autoFallbackId = preferences.getString("auto_fallback", null),
        independentSourceId = preferences.getString("independent_source", null),
        autoPreferConfigured = preferences.getBoolean("auto_prefer_configured", false),
    ).copy(routePlan = preferences.getString("route_plan", null))

    private fun writeSettings(settings: SearchSettings): SharedPreferences.Editor = preferences.edit()
        .putBoolean("enabled", settings.enabled)
        .putString("source", settings.source.id)
        .putString("mode", settings.mode.id)
        .putString("gateway_provider_id", settings.gatewayProviderId)
        .putString("auto_fallback", settings.autoFallback.id)
        .putString("independent_source", settings.independentSource.id)
        .putBoolean("auto_prefer_configured", settings.autoPreferConfigured)
        .putString("magpie_base_url", settings.magpieBaseUrl)
        .putString("tavily_base_url", settings.tavilyBaseUrl)
        .putInt("max_results", settings.maxResults)
}
