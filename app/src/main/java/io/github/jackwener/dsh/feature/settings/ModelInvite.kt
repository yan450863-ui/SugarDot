package io.github.jackwener.dsh.feature.settings

internal class ModelInvite(val endpoint: String, val key: String)
internal fun parseModelInvite(code: String): ModelInvite? {
    if (code.length !in 60..180) return null
    val prefix = "sk-" + "magpie-key-"
    val match = Regex("SugarDotModels/1 (http://([0-9.]+):([0-9]{1,5})/v1) ($prefix[a-f0-9]{48})").matchEntire(code) ?: return null
    val (_, url, ip, port, key) = match.groupValues
    val parts = ip.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 && n.toString() == it } ?: return null }
    if (parts.size != 4 || port.toInt() !in 1..65535) return null
    if (parts[0] != 10 && !(parts[0] == 192 && parts[1] == 168) && !(parts[0] == 172 && parts[1] in 16..31)) return null
    return ModelInvite(url, key)
}
