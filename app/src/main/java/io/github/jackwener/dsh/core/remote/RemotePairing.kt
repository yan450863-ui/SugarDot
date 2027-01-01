package io.github.jackwener.dsh.core.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import java.util.Timer
import kotlin.concurrent.schedule

@Serializable
internal class RemotePairing(
    val host: String, val port: Int, val user: String, val fingerprint: String, val token: String,
) {
    init { require(!user.equals("codex", ignoreCase = true)) }
    @Transient private var scan = java.util.UUID.randomUUID().toString().replace("-", "")
    val workspaceTools get() = user == "sugardot-work"
    val filesOnly get() = user == "sugardot-files" || workspaceTools
    val coopOnly get() = user == "sugardot-coop"
    val kind: RemoteKind get() = if (filesOnly || coopOnly || user == "sugardot-codex") RemoteKind.CodexBridge else RemoteKind.DshNext
    val label: String get() = if (workspaceTools) "电脑工具" else if (filesOnly) "局域网文件" else if (coopOnly) "MCP" else if (kind == RemoteKind.CodexBridge) "Codex" else "DSH NEXT"

    fun pairedHost(id: String, username: String, key: String, previous: RemoteHost?): RemoteHost {
        val saved = previous?.takeIf { it.displayKind == kind && it.filesOnly == filesOnly && it.workspaceTools == workspaceTools && it.coopOnly == coopOnly && it.id == id && it.hostKeyFingerprint == fingerprint }
        val customName = saved?.name?.takeUnless { it == "$label · ${saved.host}" }
        return RemoteHost(id, customName ?: "$label · $host", host, port, username, shareApiKey = false,
            hostKey = key, hostKeyFingerprint = fingerprint, kind = kind, keepAlive = saved?.keepAlive == true, coopOnly = coopOnly, filesOnly = filesOnly, workspaceTools = workspaceTools, lastProject = saved?.lastProject.orEmpty())
    }

    companion object {
        fun phoneName(brand: String? = android.os.Build.BRAND, model: String? = android.os.Build.MODEL): String {
            val make = brand.orEmpty().trim()
            val device = model.orEmpty().trim()
            return (if (device.startsWith(make, ignoreCase = true)) device else "$make $device").trim().take(48).ifEmpty { "Android" }
        }

        private const val PREFIX = "SugarDot/1 "

        fun parseScan(text: String): List<RemotePairing> {
            val prefix = "SugarDotPair/1 "
            if (!text.startsWith(prefix)) return listOf(parse(text))
            require(text.length <= 768)
            val entries = Json.decodeFromString<List<String>>(text.removePrefix(prefix))
            require(entries.size in 2..3)
            val codes = entries.map { parse(it) }
            val agents = if (codes.last().workspaceTools) {
                require(codes.last().port == 2224)
                codes.dropLast(1)
            } else codes
            require(agents.size in 1..2)
            if (agents.size == 2) require(agents.first().kind == RemoteKind.CodexBridge && agents.last().kind == RemoteKind.DshNext)
            for (agent in agents) require(agent.user == "sugardot-codex" && agent.port == 2223 ||
                agent.kind == RemoteKind.DshNext && agent.port == 2222)
            require(codes.all { it.host == codes.first().host })
            require(codes.distinctBy { it.fingerprint }.size == codes.size && codes.distinctBy { it.token }.size == codes.size)
            codes.forEach { it.scan = codes.first().scan }
            return codes
        }

        fun parse(text: String): RemotePairing {
            require(text.length <= 768 && text.startsWith(PREFIX))
            val code = Json.decodeFromString<RemotePairing>(text.removePrefix(PREFIX))
            val octets = code.host.split('.').map { part ->
                part.toInt().also { require(it in 0..255 && it.toString() == part) }
            }
            require(octets.size == 4 && (octets[0] == 10 || octets[0] == 172 && octets[1] in 16..31 ||
                octets[0] == 192 && octets[1] == 168))
            require(code.port in 1024..65535 && code.user.matches(Regex("[A-Za-z0-9._-]{1,32}")))
            require(code.fingerprint.matches(Regex("SHA256:[A-Za-z0-9+/]{43}")))
            require(code.token.matches(Regex("[A-Za-z0-9_-]{32}")))
            return code
        }
    }

    @Serializable
    private class Reply(val key: String = "", val password: String = "", val username: String = "",
        val group: String = "", val relay: String? = null) {
        init {
            require(group.isEmpty() && relay == null || group.matches(Regex("[a-f0-9]{32}")) &&
                relay != null && relay.matches(Regex("[A-Za-z0-9_-]{43}")))
        }
    }

    private fun readReply(connection: SshConnection, resume: Boolean = false): Reply {
        val bytes = ByteArray(2048)
        var size = 0
        while (true) {
            val next = connection.stdout.read()
            if (next == 10) break
            require(next >= 0 && size < bytes.size)
            bytes[size++] = next.toByte()
        }
        val line = bytes.decodeToString(0, size)
        if (resume && line == "OK") return Reply()
        if (resume && line == "EXPIRED") throw RemoteException(RemoteException.Kind.Auth, "Pairing code expired")
        return Json.decodeFromString<Reply>(line)
    }

    internal fun matches(saved: RemoteHost) = (saved.hostKeyFingerprint == fingerprint ||
        (saved.hostKeyFingerprint == null && saved.hostKey?.let(HostKeys::parse)?.let(HostKeys::fingerprint) == fingerprint)) && saved.displayKind == kind &&
        saved.filesOnly == filesOnly && saved.workspaceTools == workspaceTools && saved.coopOnly == coopOnly

    suspend fun exchange(id: String, previous: RemoteHost? = null, savedPassword: String? = null): Pair<RemoteHost, RemoteSecrets> = runInterruptible(Dispatchers.IO) {
        if (previous != null && previous.id == id && matches(previous) && previous.hostKey != null &&
            previous.user.matches(Regex("sd-[a-f0-9]{16}")) && !savedPassword.isNullOrBlank()) {
            require(HostKeys.parse(previous.hostKey)?.let(HostKeys::fingerprint) == fingerprint)
            val saved = SshTarget(host, port, previous.user, password = savedPassword, trustedHostKey = previous.hostKey, phoneName = phoneName(), pairingScan = scan)
            val receipt = java.security.MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
            // Never issue a replacement device on a transport failure or use an expired invitation.
            val reply = SshConnection.open(saved, "sugardot-resume-v1 $receipt").use { connection ->
                val timeout = Timer("resume-pairing", true)
                timeout.schedule(10_000L) { connection.close() }
                try {
                    readReply(connection, resume = true)
                } finally { timeout.cancel() }
            }
            val name = if (previous.name == "$label · ${previous.host}") "$label · $host" else previous.name
            return@runInterruptible previous.copy(host = host, port = port, name = name,
                deviceGroup = reply.group.ifEmpty { previous.deviceGroup }) to RemoteSecrets(relay = reply.relay)
        }
        val target = SshTarget(host, port, user, password = token, pairingFingerprint = fingerprint, phoneName = phoneName(), pairingScan = scan)
        SshConnection.open(target, "sugardot-pair-v1").use { connection ->
            val timer = Timer("pairing-timeout", true)
            timer.schedule(15_000L) { connection.close() }
            try {
                val reply = readReply(connection)
                require(reply.username.matches(Regex("sd-[a-f0-9]{16}")))
                require(reply.password.matches(Regex("[A-Za-z0-9_-]{32}")))
                require(HostKeys.parse(reply.key)?.let(HostKeys::fingerprint) == fingerprint)
                pairedHost(id, reply.username, reply.key, previous).copy(deviceGroup = reply.group,
                    relayEnabled = previous?.relayEnabled ?: true) to RemoteSecrets(password = reply.password, relay = reply.relay)
            } finally {
                timer.cancel()
            }
        }
    }
}
