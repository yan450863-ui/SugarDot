package io.github.jackwener.dsh.core.provider

import io.github.jackwener.dsh.core.data.SecretStore
import kotlinx.serialization.Serializable

const val NATIVE_DEEPSEEK = "deepseek-native"
const val LEGACY_CREDENTIAL = "legacy"

@Serializable
data class ProviderCredential(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val models: List<String> = emptyList(),
    val verified: List<String> = emptyList(),
    val listed: Boolean = false,
    val revision: Int = 0,
)

val ProviderConfig.isNativeDeepSeek: Boolean get() = id == NATIVE_DEEPSEEK

val ProviderConfig.credentialEntries: List<ProviderCredential>
    get() = if (credentials.isNotEmpty()) credentials else if (hasKey && selectedCredentialId == null) {
        listOf(ProviderCredential(LEGACY_CREDENTIAL, "API Key", models = models, verified = verified))
    } else emptyList()

val ProviderConfig.activeCredential: ProviderCredential?
    get() = credentialEntries.firstOrNull { it.id == (selectedCredentialId ?: LEGACY_CREDENTIAL) && it.enabled }

fun ProviderConfig.credentialSecretName(id: String): String =
    if (id == LEGACY_CREDENTIAL) secretName else "$secretName-key-$id"

fun ProviderConfig.selectCredential(id: String?): ProviderConfig {
    val entries = credentialEntries
    val selected = entries.firstOrNull { it.id == id && it.enabled }
    require(id.isNullOrEmpty() || selected != null) { "请选择已启用的密钥" }
    return copy(credentials = entries, selectedCredentialId = selected?.id.orEmpty(),
        hasKey = selected != null, verified = selected?.verified.orEmpty().filter { it in models })
}

fun nativeDeepSeekProvider(stored: ProviderConfig?, legacyHasKey: Boolean): ProviderConfig = stored ?: ProviderConfig(
    id = NATIVE_DEEPSEEK,
    preset = "deepseek",
    name = "DeepSeek",
    baseUrl = "https://api.deepseek.com/v1",
    models = DEEPSEEK_MODELS.map { it.first },
    hasKey = legacyHasKey,
)

/** Only list native models when the active authentication method can be used. */
internal fun hasNativeDeepSeekAccess(stored: ProviderConfig?, auth: String, hasKey: Boolean, signedIn: Boolean): Boolean =
    stored?.enabled != false && when (auth) {
        "key" -> hasKey
        "account" -> signedIn
        else -> hasKey || signedIn
    }

fun SecretStore.readCredential(provider: ProviderConfig, id: String): String? =
    if (provider.isNativeDeepSeek && id == LEGACY_CREDENTIAL) read()
    else read(provider.credentialSecretName(id))

fun SecretStore.readProviderKey(provider: ProviderConfig): String? =
    selectedProviderKey(provider, { read() }, { read(it) })

internal fun selectedProviderKey(provider: ProviderConfig, legacyRead: () -> String?, namedRead: (String) -> String?): String? {
    val credential = provider.activeCredential ?: return null
    return if (provider.isNativeDeepSeek && credential.id == LEGACY_CREDENTIAL) legacyRead()
    else namedRead(provider.credentialSecretName(credential.id))
}
