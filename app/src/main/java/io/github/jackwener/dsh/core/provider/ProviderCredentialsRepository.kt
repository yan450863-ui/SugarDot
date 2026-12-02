package io.github.jackwener.dsh.core.provider

import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.data.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProviderCredentialsRepository @Inject constructor(
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
) {
    private val mutex = Mutex()

    internal class ActiveProviderCredential(val provider: ProviderConfig, val key: String?)

    /** Reads the configured endpoint and selected key together, on the same lock as provider edits. */
    internal suspend fun activeProviderCredential(id: String): ActiveProviderCredential? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val state = settings.current()
            val current = if (id == NATIVE_DEEPSEEK) nativeDeepSeekProvider(state.deepSeekProvider, secrets.read() != null)
                else state.providers.firstOrNull { it.id == id }
            val provider = current?.takeIf { it.enabled } ?: return@withLock null
            ActiveProviderCredential(provider, secrets.readProviderKey(provider))
        }
    }

    /** Read routes and their credentials in the same snapshot as writes to the provider config. */
    internal suspend fun <T> withProviderSecrets(
        read: (List<ProviderConfig>, (ProviderConfig) -> String?, (String) -> String?) -> T,
    ): T = withContext(Dispatchers.IO) {
        mutex.withLock { read(settings.current().providers, secrets::readProviderKey, secrets::read) }
    }

    private suspend fun currentOrNull(provider: ProviderConfig): ProviderConfig? {
        val state = settings.current()
        return if (provider.isNativeDeepSeek) nativeDeepSeekProvider(state.deepSeekProvider, secrets.read() != null)
        else state.providers.firstOrNull { it.id == provider.id }
    }

    private suspend fun current(provider: ProviderConfig): ProviderConfig =
        currentOrNull(provider) ?: error("供应商已不存在")

    private suspend fun persist(provider: ProviderConfig) {
        if (provider.isNativeDeepSeek) settings.saveDeepSeekProvider(provider) else settings.saveProvider(provider)
    }

    private fun secretSlot(provider: ProviderConfig, id: String): String? =
        if (provider.isNativeDeepSeek && id == LEGACY_CREDENTIAL) null else provider.credentialSecretName(id)

    private fun readSlot(slot: String?): String? = if (slot == null) secrets.read() else secrets.read(slot)

    private fun writeSlot(slot: String?, value: String?) {
        if (slot == null) {
            if (value == null) secrets.clear() else secrets.write(value)
        } else {
            if (value == null) secrets.clear(slot) else secrets.write(slot, value)
        }
    }

    private suspend fun persistWithSecrets(provider: ProviderConfig, writes: Map<String?, String>) = withContext(NonCancellable + Dispatchers.IO) {
        val previous = writes.keys.associateWith(::readSlot)
        try {
            writes.forEach { (slot, value) -> writeSlot(slot, value) }
            persist(provider)
        } catch (error: Exception) {
            previous.forEach { (slot, value) -> runCatching { writeSlot(slot, value) }.exceptionOrNull()?.let(error::addSuppressed) }
            throw error
        }
    }

    private fun clear(provider: ProviderConfig, id: String) {
        if (provider.isNativeDeepSeek && id == LEGACY_CREDENTIAL) secrets.clear()
        else secrets.clear(provider.credentialSecretName(id))
    }

    suspend fun save(provider: ProviderConfig, key: String?, headerRows: List<HeaderRow>?): ProviderConfig = mutex.withLock {
        withContext(Dispatchers.IO) {
            val previous = currentOrNull(provider) ?: provider
            val value = key?.trim().orEmpty()
            val headers = headerRows?.let { planHeaders(provider.id, it, previous) }
            val writes = LinkedHashMap<String?, String>()
            var next = provider.copy(credentials = previous.credentialEntries, selectedCredentialId = previous.selectedCredentialId,
                hasKey = previous.activeCredential != null, headers = headers?.headers ?: provider.headers)
            val endpointChanged = previous.baseUrl != next.baseUrl || previous.api != next.api || previous.headers != next.headers ||
                previous.sessionHeader != next.sessionHeader || headers?.write?.isNotEmpty() == true
            if (endpointChanged) next = next.copy(verified = emptyList(),
                credentials = next.credentials.map { it.copy(models = emptyList(), verified = emptyList(), listed = false) })
            val credentialsChanged = provider.selectedCredentialId != previous.selectedCredentialId ||
                provider.activeCredential?.revision != previous.activeCredential?.revision
            require(value.isEmpty() || !credentialsChanged) { "当前密钥已改变，请重新输入后保存" }
            if (credentialsChanged && !endpointChanged) next = next.copy(verified = previous.verified.filter { it in provider.models })
            if (value.isNotEmpty()) {
                val active = next.activeCredential
                val id = active?.id ?: UUID.randomUUID().toString()
                val changed = secrets.readCredential(previous, id) != value
                writes[secretSlot(previous, id)] = value
                val credential = (active ?: ProviderCredential(id, "API Key")).let {
                    if (changed) it.copy(models = emptyList(), verified = next.verified, listed = false, revision = it.revision + 1)
                    else it.copy(verified = next.verified)
                }
                val entries = if (next.credentials.any { it.id == id }) next.credentials.map { if (it.id == id) credential else it }
                    else next.credentials + credential
                next = next.copy(credentials = entries, selectedCredentialId = id, hasKey = true)
            } else {
                val selected = next.activeCredential
                if (selected != null) next = next.copy(credentials = next.credentials.map {
                    if (it.id == selected.id) it.copy(verified = next.verified) else it
                })
            }
            headers?.write?.forEach { (name, secret) -> writes[name] = secret }
            persistWithSecrets(next, writes)
            headers?.clear?.forEach { secrets.clear(it) }
            next
        }
    }

    suspend fun add(provider: ProviderConfig, name: String, key: String): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            val value = key.trim()
            require(value.isNotEmpty()) { "请输入密钥" }
            val previous = current(provider)
            val entries = previous.credentialEntries
            require(entries.none { secrets.readCredential(previous, it.id) == value }) { "此密钥已存在" }
            val id = UUID.randomUUID().toString()
            var next = previous.copy(credentials = entries + ProviderCredential(id, name.trim().ifEmpty { "API Key ${entries.size + 1}" }))
            if (entries.isEmpty()) next = next.selectCredential(id)
            persistWithSecrets(next, mapOf(secretSlot(previous, id) to value))
            id
        }
    }

    suspend fun update(provider: ProviderConfig, id: String, name: String, key: String?) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val previous = current(provider)
            val entries = previous.credentialEntries
            require(entries.any { it.id == id }) { "密钥已不存在" }
            val value = key?.trim()?.takeIf { it.isNotEmpty() }
            val changed = value != null && secrets.readCredential(previous, id) != value
            if (changed) {
                require(entries.none { it.id != id && secrets.readCredential(previous, it.id) == value }) { "此密钥已存在" }
            }
            val next = previous.copy(credentials = entries.map {
                if (it.id != id) it else it.copy(name = name.trim().ifEmpty { it.name },
                    models = if (changed) emptyList() else it.models,
                    verified = if (changed) emptyList() else it.verified, listed = it.listed && !changed,
                    revision = if (changed) it.revision + 1 else it.revision)
            })
            persistWithSecrets(if (changed && previous.activeCredential?.id == id) next.copy(verified = emptyList()) else next,
                if (changed) mapOf(secretSlot(previous, id) to value!!) else emptyMap())
        }
    }

    suspend fun select(provider: ProviderConfig, id: String) = mutex.withLock {
        persist(current(provider).selectCredential(id))
    }

    suspend fun enableProvider(provider: ProviderConfig, enabled: Boolean) = mutex.withLock {
        persist(current(provider).copy(enabled = enabled))
    }

    suspend fun enable(provider: ProviderConfig, id: String, enabled: Boolean) = mutex.withLock {
        val previous = current(provider)
        require(previous.credentialEntries.any { it.id == id }) { "密钥已不存在" }
        val next = previous.copy(credentials = previous.credentialEntries.map { if (it.id == id) it.copy(enabled = enabled) else it })
        persist(if (!enabled && previous.activeCredential?.id == id) next.selectCredential(null) else next)
    }

    suspend fun delete(provider: ProviderConfig, id: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val previous = current(provider)
            val entries = previous.credentialEntries
            require(entries.any { it.id == id }) { "密钥已不存在" }
            var next = previous.copy(credentials = entries.filterNot { it.id == id })
            if (previous.activeCredential?.id == id) next = next.copy(selectedCredentialId = "", hasKey = false, verified = emptyList())
            persist(next)
            clear(previous, id)
        }
    }

    suspend fun deleteProvider(provider: ProviderConfig) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val previous = current(provider)
            if (previous.isNativeDeepSeek) settings.saveDeepSeekProvider(previous.copy(credentials = emptyList(), selectedCredentialId = "", hasKey = false, verified = emptyList()))
            else settings.deleteProvider(previous.id)
            previous.credentialEntries.forEach { clear(previous, it.id) }
            previous.headers.filter { it.secret }.forEach { secrets.clear(previous.headerSecretName(it.name)) }
        }
    }

    suspend fun recordModels(provider: ProviderConfig, id: String, key: String?, models: List<RemoteModel>) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val previous = currentOrNull(provider) ?: return@withContext
            if (previous.baseUrl != provider.baseUrl || previous.api != provider.api ||
                previous.headers != provider.headers || secrets.readCredential(previous, id) != key) return@withContext
            val ids = models.map { it.id }.distinct()
            val entries = previous.credentialEntries.map { if (it.id == id) it.copy(models = ids, listed = true) else it }
            val limits = if (previous.activeCredential?.id == id) previous.limits.toMutableMap().apply {
                models.forEach { model ->
                    val old = get(model.id) ?: ModelLimits()
                    put(model.id, old.copy(detectedContextWindow = model.contextWindow, detectedMaxTokens = model.maxTokens, detectedImages = model.images))
                }
            } else previous.limits
            persist(previous.copy(credentials = entries, limits = limits))
        }
    }

    suspend fun recordVerified(provider: ProviderConfig, id: String, key: String?, model: String, valid: Boolean) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val previous = currentOrNull(provider) ?: return@withContext
            if (previous.baseUrl != provider.baseUrl || previous.api != provider.api ||
                previous.headers != provider.headers || secrets.readCredential(previous, id) != key) return@withContext
            val entries = previous.credentialEntries.map {
                if (it.id == id) it.copy(verified = if (valid) (it.verified + model).distinct() else it.verified - model) else it
            }
            val next = previous.copy(credentials = entries)
            persist(if (previous.activeCredential?.id == id) next.copy(verified = next.activeCredential?.verified.orEmpty().filter { it in next.models }) else next)
        }
    }
}
