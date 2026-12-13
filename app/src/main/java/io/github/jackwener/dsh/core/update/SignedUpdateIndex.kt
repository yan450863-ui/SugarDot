package io.github.jackwener.dsh.core.update

import kotlinx.serialization.json.*
import java.security.PublicKey
import java.security.Signature
import java.util.Base64

internal fun verifiedUpdatePayload(raw: String, keys: List<PublicKey>): JsonObject {
    require(raw.toByteArray().size <= HttpUpdateNet.MAX_MANIFEST) { "manifest too large" }
    val envelope = Json.parseToJsonElement(raw).jsonObject
    fun bytes(name: String): ByteArray {
        val field = envelope[name] as? JsonPrimitive
        require(field != null && field.isString)
        return Base64.getDecoder().decode(field.content)
    }
    val payload = bytes("payload")
    val signature = bytes("signature")
    require(keys.any { key -> runCatching {
        Signature.getInstance("SHA256withRSA").run { initVerify(key); update(payload); verify(signature) }
    }.getOrDefault(false) }) { "invalid update signature" }
    return Json.parseToJsonElement(payload.toString(Charsets.UTF_8)).jsonObject
}

/** The optional static index may advertise only the same official assets as GitHub. */
internal data class SignedUpdateIndex(val app: UpdateManifest, val engine: String?)

internal fun verifyUpdateIndex(raw: String, keys: List<PublicKey>, now: Long = System.currentTimeMillis() / 1000): SignedUpdateIndex {
    val index = verifiedUpdatePayload(raw, keys)
    require(index["kind"] == JsonPrimitive("sugardot-release-v1"))
    val issued = index.getValue("issuedAt").jsonPrimitive.long
    val expires = index.getValue("expiresAt").jsonPrimitive.long
    require(issued > 0 && issued <= now + 300 && expires > now && expires - issued in 1L..(7 * 86_400L))
    val app = UpdateManifest.parseGitHub(index.getValue("app").jsonObject.toString())
    // An absent field or an HTTP 404 cannot mean that no engine was released.
    val engine = when (val value = index.getValue("engine")) {
        JsonNull -> null
        else -> value.jsonPrimitive.also { require(it.isString && it.content.isNotBlank()) }.content
    }
    return SignedUpdateIndex(app, engine)
}
