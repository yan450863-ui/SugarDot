package io.github.jackwener.dsh.core.remote

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.provider.nativeDeepSeekProvider
import io.github.jackwener.dsh.core.provider.readProviderKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private val Context.remoteStore by preferencesDataStore("remote_hosts")
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private val hostList = ListSerializer(RemoteHost.serializer())

internal fun List<RemoteHost>.withCoopTrust(id: String, enabled: Boolean): List<RemoteHost> {
    val key = firstOrNull { it.id == id }?.computerKey ?: return this
    return map { if (it.computerKey == key) it.copy(coopTrusted = enabled) else it }
}

/** The secrets of one host entry, as edited (null = unchanged when saving). */
data class RemoteSecrets(val password: String? = null, val privateKey: String? = null, val passphrase: String? = null, val env: String? = null, val relay: String? = null)

/**
 * Remote hosts (#51) and the workspace the home screen shows: null = this phone (本机), else a host id.
 * Host entries live in their own DataStore; passwords, keys, passphrases and the extra environment in
 * SecretStore (Keystore-encrypted), never in settings, logs or diagnostics.
 */
@Singleton
class RemoteHostStore @Inject constructor(@ApplicationContext private val context: Context, private val secrets: SecretStore,
    private val settings: SettingsRepository) {
    private object K {
        val hosts = stringPreferencesKey("hosts_json")
        val workspace = stringPreferencesKey("workspace")
        val desktopSession = stringPreferencesKey("desktop_session_id")
        val lastConnected = stringPreferencesKey("last_connected_dsh")
    }

    val hosts: Flow<List<RemoteHost>> = context.remoteStore.data.map { decode(it[K.hosts]).filter { host -> host.available } }
    /** The active workspace's host id (null = this phone); a deleted host reads as the phone. */
    val workspace: Flow<String?> = context.remoteStore.data.map { p -> p[K.workspace]?.takeIf { id -> decode(p[K.hosts]).any { it.id == id && it.workspaceHost } } }

    suspend fun all(): List<RemoteHost> = hosts.first()
    suspend fun get(id: String): RemoteHost? = all().firstOrNull { it.id == id }

    internal suspend fun restoreId(): String? {
        val prefs = context.remoteStore.data.first()
        val id = prefs[K.lastConnected] ?: return null
        return restoreTarget(id, prefs[K.workspace], decode(prefs[K.hosts]))
    }

    // Only a pointer to the current paired workspace. Contents and titles stay on the PC.
    internal suspend fun desktopSession(host: RemoteHost): String? {
        val prefs = context.remoteStore.data.first()
        return prefs[K.desktopSession]?.takeIf {
            prefs[K.lastConnected] == host.id && host.matchesSelection(prefs[K.workspace], decode(prefs[K.hosts]))
        }
    }

    internal suspend fun selectDesktop(host: RemoteHost, id: String?) {
        context.remoteStore.edit { prefs ->
            if (!host.matchesSelection(prefs[K.workspace], decode(prefs[K.hosts]))) return@edit
            if (id.isNullOrBlank() || id == "codex:new") prefs.remove(K.desktopSession)
            else prefs[K.desktopSession] = id
        }
    }

    internal suspend fun rememberConnection(host: RemoteHost) {
        if (!host.canRestoreDsh()) return
        context.remoteStore.edit { prefs ->
            if (host.matchesSelection(prefs[K.workspace], decode(prefs[K.hosts]))) prefs[K.lastConnected] = host.id
        }
    }

    internal suspend fun forgetConnection(id: String) {
        context.remoteStore.edit {
            if (it[K.lastConnected] == id) it.remove(K.lastConnected)
            if (it[K.workspace] == id) it.remove(K.desktopSession)
        }
    }

    suspend fun rememberProject(host: RemoteHost, cwd: String) {
        val project = cwd.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').take(80)
        if (project.isBlank() || project == host.lastProject) return
        context.remoteStore.edit { prefs ->
            val updated = decode(prefs[K.hosts]).map { if (it.copy(coopTrusted = host.coopTrusted) == host) it.copy(lastProject = project) else it }
            prefs[K.hosts] = json.encodeToString(hostList, updated)
        }
    }

    internal suspend fun setCoopTrusted(id: String, enabled: Boolean) {
        context.remoteStore.edit { prefs ->
            prefs[K.hosts] = json.encodeToString(hostList, decode(prefs[K.hosts]).withCoopTrust(id, enabled))
        }
    }

    internal suspend fun setKeepAlive(id: String, enabled: Boolean) {
        context.remoteStore.edit { prefs ->
            val updated = decode(prefs[K.hosts]).map { if (it.id == id) it.copy(keepAlive = enabled) else it }
            prefs[K.hosts] = json.encodeToString(hostList, updated)
        }
    }

    internal suspend fun setRelayEnabled(ids: Set<String>, enabled: Boolean) {
        context.remoteStore.edit { prefs ->
            val updated = decode(prefs[K.hosts]).map { if (it.id in ids) it.copy(relayEnabled = enabled) else it }
            prefs[K.hosts] = json.encodeToString(hostList, updated)
        }
    }

    fun newId(): String = UUID.randomUUID().toString().take(8)

    internal suspend fun saveWeb(host: RemoteHost, web: DshWeb) {
        require(host.webHost && host.webRoot == web.root.toString())
        secrets.write(host.secretName(RemoteHost.Secret.Web), web.storedLogin())
        save(host, RemoteSecrets())
    }

    /** Adds or replaces [host]; non-null [s] fields replace the stored secrets ("" clears one). */
    suspend fun save(host: RemoteHost, s: RemoteSecrets) {
        fun put(kind: RemoteHost.Secret, v: String?) {
            if (v == null) return
            if (v.isEmpty()) secrets.clear(host.secretName(kind)) else secrets.write(host.secretName(kind), v)
        }
        if (s.relay == null && (!s.password.isNullOrEmpty() || !s.privateKey.isNullOrEmpty())) secrets.clear(host.secretName(RemoteHost.Secret.Relay))
        put(RemoteHost.Secret.Password, s.password)
        put(RemoteHost.Secret.Relay, s.relay)
        put(RemoteHost.Secret.Key, s.privateKey)
        put(RemoteHost.Secret.Passphrase, s.passphrase)
        put(RemoteHost.Secret.Env, s.env)
        context.remoteStore.edit {
            if (it[K.workspace] == host.id) it.remove(K.desktopSession)
            if (it[K.lastConnected] == host.id) it.remove(K.lastConnected)
            val cur = decode(it[K.hosts])
            it[K.hosts] = json.encodeToString(hostList, if (cur.any { c -> c.id == host.id }) cur.map { c -> if (c.id == host.id) host else c } else cur + host)
        }
    }

    /** The user confirmed the host key the server presented (first connection, or a change they accepted). */
    suspend fun trustHostKey(id: String, keyLine: String, fingerprint: String) = context.remoteStore.edit {
        it[K.hosts] = json.encodeToString(hostList, decode(it[K.hosts]).map { c -> if (c.id == id) c.copy(hostKey = keyLine, hostKeyFingerprint = fingerprint) else c })
    }

    suspend fun delete(id: String) {
        RemoteHost.Secret.entries.forEach { secrets.clear("remote-$id-${it.slot}") }
        context.remoteStore.edit {
            it[K.hosts] = json.encodeToString(hostList, decode(it[K.hosts]).filter { c -> c.id != id })
            if (it[K.lastConnected] == id) it.remove(K.lastConnected)
            if (it[K.workspace] == id) {
                it.remove(K.desktopSession)
                it.remove(K.workspace)
            }
        }
    }

    suspend fun setWorkspace(id: String?) = context.remoteStore.edit {
        if (id != null && decode(it[K.hosts]).none { h -> h.id == id && h.workspaceHost }) return@edit
        if (it[K.workspace] != id) {
            it.remove(K.lastConnected)
            it.remove(K.desktopSession)
        }
        if (id == null) it.remove(K.workspace) else it[K.workspace] = id
    }

    fun secret(host: RemoteHost, kind: RemoteHost.Secret): String? = secrets.read(host.secretName(kind))

    /** The SSH target of [host] with its stored credential. */
    fun target(host: RemoteHost): SshTarget {
        val paired = (host.canRestoreDsh() || host.filesOnly) && !host.shareApiKey && host.hostKey != null
        val key = host.secretName(RemoteHost.Secret.Relay)
        val grant = if (paired) secrets.read(key) else null
        return SshTarget(
        host = host.host, port = host.port, user = host.user,
        relayGrant = grant.takeIf { host.relayEnabled },
        onGrant = if (!paired) null else { value ->
            if (value.isEmpty() && grant != null) secrets.clear(key)
            else if (value != grant && value.matches(Regex("[A-Za-z0-9_-]{43}"))) secrets.write(key, value)
        },
        password = if (host.auth == RemoteAuth.Password) secret(host, RemoteHost.Secret.Password) else null,
        privateKey = if (host.auth == RemoteAuth.Key) secret(host, RemoteHost.Secret.Key) else null,
        passphrase = if (host.auth == RemoteAuth.Key) secret(host, RemoteHost.Secret.Passphrase) else null,
        trustedHostKey = host.hostKey,
        phoneName = if (host.displayKind == RemoteKind.CodexBridge || host.displayKind == RemoteKind.DshNext) RemotePairing.phoneName() else null,
        )
    }

    /** The remote dsh's environment: this phone's DeepSeek API key (when shared), then the user's variables. */
    suspend fun launch(host: RemoteHost, draftEnv: String? = null): RemoteRuntime.Launch {
        require(!host.filesOnly && !host.webHost)
        val apiKey = if (host.shareApiKey) secrets.readProviderKey(nativeDeepSeekProvider(settings.current().deepSeekProvider, secrets.read() != null)) else null
        val user = RemoteEnv.parse(draftEnv ?: secret(host, RemoteHost.Secret.Env).orEmpty()).getOrDefault(emptyList())
        val env = listOfNotNull(apiKey?.let { "DEEPSEEK_API_KEY" to it }) + user
        return RemoteRuntime.Launch(host.id, host.workdir, host.dshCommand.ifBlank { RemoteHost.DEFAULT_COMMAND },
            host.provider.ifBlank { RemoteHost.DEFAULT_PROVIDER }, host.model.ifBlank { io.github.jackwener.dsh.core.provider.DEFAULT_DEEPSEEK_MODEL }, env)
    }

    private fun decode(raw: String?): List<RemoteHost> = raw?.let { runCatching { json.decodeFromString(hostList, it) }.getOrNull() } ?: emptyList()
}
