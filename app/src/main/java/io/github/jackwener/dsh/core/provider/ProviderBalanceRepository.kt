package io.github.jackwener.dsh.core.provider

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProviderBalanceRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val secrets: SecretStore,
    private val credentials: ProviderCredentialsRepository,
) {
    private val preferences = context.getSharedPreferences("provider_balance", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val router = ProviderBalanceRouter()
    private val cache = linkedMapOf<QueryIdentity, BalanceSnapshot>()
    private val json = Json { ignoreUnknownKeys = true }

    private data class QueryIdentity(
        val provider: String,
        val base: String,
        val credential: String?,
        val revision: Int?,
        val keyDigest: String,
        val rule: BalanceRule,
    )

    private fun readRule(provider: ProviderConfig): BalanceRule = runCatching {
        preferences.getString(provider.id, null)?.let { json.decodeFromString<BalanceRule>(it) }
    }.getOrNull() ?: BalanceRule()

    private fun slot(provider: ProviderConfig) = "balance-" + sha256(provider.id)

    private suspend fun currentCredential(provider: ProviderConfig): ProviderCredentialsRepository.ActiveProviderCredential? =
        credentials.activeProviderCredential(provider.id)?.takeIf { sameBalanceSelection(provider, it.provider) }

    private fun lookupKey(active: ProviderCredentialsRepository.ActiveProviderCredential, rule: BalanceRule): String? =
        if (rule.method == BalanceMethod.Manual && rule.separateKey) secrets.read(slot(active.provider))
        else active.key

    private fun identity(provider: ProviderConfig, rule: BalanceRule, key: String): QueryIdentity {
        val active = provider.activeCredential.takeUnless { rule.method == BalanceMethod.Manual && rule.separateKey }
        return QueryIdentity(provider.id, provider.baseUrl, active?.id, active?.revision, sha256(key), rule)
    }

    suspend fun state(provider: ProviderConfig): Pair<BalanceRule, BalanceSnapshot?> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val rule = readRule(provider)
            val active = currentCredential(provider)
            val key = active?.let { lookupKey(it, rule) }
            rule to if (active != null && key != null) cache[identity(active.provider, rule, key)] else null
        }
    }

    suspend fun save(provider: ProviderConfig, rule: BalanceRule, newKey: String?) = withContext(Dispatchers.IO) {
        val supplied = newKey?.trim()?.takeIf(String::isNotEmpty)
        if (supplied != null && (supplied.length > 4096 || supplied.any(Char::isISOControl))) {
            throw BalanceQueryException(BalanceFailure.InvalidRule)
        }
        mutex.withLock {
            val active = currentCredential(provider) ?: throw BalanceQueryException(BalanceFailure.Unavailable)
            val validated = rule.validated(active.provider.baseUrl)
            val previous = readRule(provider)
            val slot = slot(provider)
            val previousKey = secrets.read(slot)
            val usesSeparate = validated.method == BalanceMethod.Manual && validated.separateKey
            val nextKey = when {
                usesSeparate && supplied != null -> supplied
                usesSeparate && previous.url == validated.url && !previousKey.isNullOrBlank() -> previousKey
                usesSeparate -> throw BalanceQueryException(BalanceFailure.SeparateKeyRequired)
                validated.method != BalanceMethod.Manual && validated.separateKey && previous.url == validated.url -> previousKey
                else -> null
            }
            val encoded = json.encodeToString(BalanceRule.serializer(), validated)
            withContext(NonCancellable) {
                fun write(value: String?) {
                    if (value == null) secrets.clear(slot) else secrets.write(slot, value)
                }
                try {
                    if (nextKey != previousKey) write(nextKey)
                    if (!preferences.edit().putString(provider.id, encoded).commit()) {
                        throw BalanceQueryException(BalanceFailure.Unavailable)
                    }
                } catch (error: Exception) {
                    if (nextKey != previousKey) runCatching { write(previousKey) }
                    val prior = json.encodeToString(BalanceRule.serializer(), previous)
                    preferences.edit().putString(provider.id, prior).commit()
                    throw error
                }
                if (validated != previous || nextKey != previousKey) cache.keys.removeAll { it.provider == provider.id }
            }
        }
    }

    suspend fun refresh(provider: ProviderConfig): BalanceSnapshot = withContext(Dispatchers.IO) {
        val (identity, key, hint) = mutex.withLock {
            val active = currentCredential(provider) ?: throw BalanceQueryException(BalanceFailure.Unavailable)
            val rule = readRule(provider)
            val key = lookupKey(active, rule) ?: throw BalanceQueryException(BalanceFailure.MissingKey)
            val identity = identity(active.provider, rule, key)
            val hint = cache[identity]?.takeIf { System.currentTimeMillis() - it.checkedAt in 0..DETECTION_TTL }
                ?.result?.source
            Triple(identity, key, hint)
        }
        val result = router.query(identity.base, identity.rule, key, hint)
        val snapshot = BalanceSnapshot(result, System.currentTimeMillis())
        mutex.withLock {
            val active = currentCredential(provider) ?: throw BalanceQueryException(BalanceFailure.Unavailable)
            val rule = readRule(provider)
            val currentKey = lookupKey(active, rule)
            if (currentKey == null || identity(active.provider, rule, currentKey) != identity) {
                throw BalanceQueryException(BalanceFailure.Unavailable)
            }
            cache.remove(identity)
            cache[identity] = snapshot
            while (cache.size > 100) cache.remove(cache.keys.first())
        }
        snapshot
    }

    private companion object {
        const val DETECTION_TTL = 86_400_000L

        fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

internal fun sameBalanceSelection(requested: ProviderConfig, current: ProviderConfig): Boolean =
    requested.id == current.id && requested.baseUrl == current.baseUrl && requested.enabled == current.enabled &&
        requested.activeCredential?.id == current.activeCredential?.id &&
        requested.activeCredential?.revision == current.activeCredential?.revision
