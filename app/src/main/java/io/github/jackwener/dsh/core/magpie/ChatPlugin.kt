package io.github.jackwener.dsh.core.magpie

import io.github.jackwener.dsh.BuildConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.json.JSONObject

// Keep management credentials and plugin settings on the app side of the bridge.
internal suspend fun MagpieGateway.chatPlugin(params: JsonObject): JsonObject = withContext(Dispatchers.IO) {
    fun field(key: String) = (params[key] as? JsonPrimitive)?.content.orEmpty()
    fun failure(code: String) = buildJsonObject { put("error", code) }
    if (!BuildConfig.HAS_MAGPIE) return@withContext failure("magpie_unavailable")
    val action = field("action")
    val name = field("name")
    val version = field("version")
    fun plugins(reply: JSONObject): List<JSONObject> {
        val array = reply.getJSONArray("plugins")
        return List(array.length()) { array.getJSONObject(it).apply { remove("options") } }
    }
    fun result(reply: JSONObject) = Json.parseToJsonElement(reply.toString()).jsonObject
    val reply = when (action) {
        "list" -> localPlugins()
        "inspect", "install", "update" -> {
            val file = File(field("input"))
            if (!file.isAbsolute || !file.isFile || file.length() !in 1L..(8L shl 20)) return@withContext failure("invalid_zip_or_size")
            val bytes = file.readBytes()
            val checked = inspectLocalPlugin(bytes)
            val item = checked.optJSONObject("plugin") ?: return@withContext failure(checked.optString("error", "invalid_zip"))
            item.remove("options")
            if (action == "inspect") return@withContext result(item)
            if (item.getString("name") != name || item.getString("version") != version) return@withContext failure("package_mismatch")
            val list = localPlugins()
            if (list.has("error")) return@withContext failure(list.getString("error"))
            val old = plugins(list).find { it.getString("name") == name }
            if (action == "install" && old != null) return@withContext failure("already_installed")
            if (action == "update" && old?.getString("version") != field("previousVersion")) return@withContext failure("previous_version_mismatch")
            val installed = installLocalPlugin(bytes)
            if (installed.has("error")) return@withContext failure(installed.getString("error"))
            if (plugins(installed).none { it.getString("name") == name && it.getString("version") == version })
                return@withContext failure("install_not_confirmed")
            manageLocalPlugin(name, "enable", null)
        }
        "enable", "disable", "remove" -> manageLocalPlugin(name, action, null)
        else -> return@withContext failure("invalid_action")
    }
    if (reply.has("error")) return@withContext failure(reply.getString("error"))
    val entries = plugins(reply)
    if (action == "list") return@withContext result(reply)
    val current = entries.find { it.getString("name") == name }
    if (action == "remove" && current == null) return@withContext buildJsonObject { put("removed", name) }
    if (current == null || action == "remove" || current.getBoolean("enabled") != (action != "disable"))
        return@withContext failure("change_not_confirmed")
    result(current)
}
