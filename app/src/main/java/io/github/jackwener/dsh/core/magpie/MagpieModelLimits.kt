package io.github.jackwener.dsh.core.magpie

import io.github.jackwener.dsh.core.provider.ModelLimits
import io.github.jackwener.dsh.core.provider.ModelRequestProtocol
import org.json.JSONObject

internal fun JSONObject.magpieModelLimit(): ModelLimits = ModelLimits(
    contextWindow = optLong("contextWindow").takeIf { it > 0 },
    maxTokens = optInt("maxTokens").takeIf { it > 0 },
    detectedContextWindow = optLong("detectedContextWindow").takeIf { it > 0 },
    detectedMaxTokens = optInt("detectedMaxTokens").takeIf { it > 0 },
    images = opt("images") as? Boolean,
    detectedImages = opt("detectedImages") as? Boolean,
    compactionPercent = optInt("compactionPercent").takeIf { it > 0 },
    requestProtocol = ModelRequestProtocol.entries.firstOrNull { it.wireName == optString("requestProtocol") },
)

internal fun JSONObject.magpieModelLimits(): Map<String, ModelLimits> {
    val all = optJSONObject("modelLimits") ?: return emptyMap()
    return all.keys().asSequence().mapNotNull { id -> all.optJSONObject(id)?.let { id to it.magpieModelLimit() } }.toMap()
}

internal fun ModelLimits.magpieJson(): JSONObject = JSONObject()
    .put("contextWindow", contextWindow)
    .put("maxTokens", maxTokens)
    .put("detectedContextWindow", detectedContextWindow)
    .put("detectedMaxTokens", detectedMaxTokens)
    .put("images", images)
    .put("detectedImages", detectedImages)
    .put("compactionPercent", compactionPercent)
    .put("requestProtocol", requestProtocol?.wireName)

internal fun ModelLimits.withMagpieListing(listed: ModelLimits): ModelLimits = copy(
    detectedContextWindow = listed.detectedContextWindow ?: detectedContextWindow,
    detectedMaxTokens = listed.detectedMaxTokens ?: detectedMaxTokens,
    detectedImages = listed.detectedImages ?: detectedImages,
)
