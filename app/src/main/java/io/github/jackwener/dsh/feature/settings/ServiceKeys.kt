package io.github.jackwener.dsh.feature.settings

import org.json.JSONArray
import org.json.JSONObject

internal data class ServiceKey(val ref: String, val name: String, val masked: String, val protocol: String,
                               val on: Boolean, val secret: String = "") {
    override fun toString() = "ServiceKey(masked)"
    fun json() = JSONObject().put("ref", ref).put("name", name).put("protocol", protocol).put("on", on)
        .apply { if (ref.isEmpty()) put("secret", secret) }
}

internal fun keyDraft(original: List<ServiceKey>, keys: List<ServiceKey>) = JSONObject()
    .put("original", JSONArray(original.map { it.ref })).put("rows", JSONArray(keys.map { it.json() }))

internal fun primaryKeyDraft(original: List<ServiceKey>, input: String): List<ServiceKey> {
    val value = input.trim().ifEmpty { return original }
    // Existing secondary entries must survive an unrelated edit or a primary key replacement.
    val index = original.indexOfFirst { it.on }
    if (index < 0) return listOf(ServiceKey("", "", "", "", true, value)) + original
    return original.toMutableList().apply { this[index] = this[index].copy(ref = "", masked = "", secret = value) }
}
