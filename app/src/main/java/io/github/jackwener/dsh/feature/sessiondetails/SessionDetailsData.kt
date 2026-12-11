package io.github.jackwener.dsh.feature.sessiondetails

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

internal data class PromptSection(val name: String, val text: String)

internal data class InstructionSource(
    val path: String,
    val text: String,
    val revision: String?,
    val status: String?,
)

internal data class PromptSnapshotRef(val stepId: String, val capturedAt: Long?)

internal data class SessionDetailsData(
    val capturedAt: Long?,
    val stepId: String?,
    val promptSections: List<PromptSection>,
    val instructions: List<InstructionSource>,
    val history: List<PromptSnapshotRef>,
    val historyLimited: Boolean,
    val snapshotState: String?,
    val error: String?,
) {
    companion object {
        fun from(value: JsonObject?): SessionDetailsData {
            val snapshot = value?.objectValue("snapshot") ?: value
            val sections = snapshot?.objects("promptSections").orEmpty().map { section ->
                PromptSection(section.textValue("name") ?: "system", section.textValue("text").orEmpty())
            }
            val sources = snapshot?.objects("instructionSources").orEmpty().map { source ->
                InstructionSource(
                    source.textValue("path") ?: source.textValue("displayPath").orEmpty(),
                    source.textValue("text").orEmpty(),
                    source.textValue("revision") ?: source.textValue("digest"),
                    source.textValue("status") ?: if (source.booleanValue("truncated") == true) "truncated" else null,
                )
            }
            val history = value?.objects("history").orEmpty().mapNotNull { entry ->
                entry.textValue("stepId")?.let { PromptSnapshotRef(it, entry.numberValue("capturedAt")) }
            }
            return SessionDetailsData(snapshot?.numberValue("capturedAt"), snapshot?.textValue("stepId"),
                sections, sources, history, value?.booleanValue("historyLimited") == true,
                snapshot?.textValue("state"), value?.textValue("error"))
        }
    }
}

internal fun JsonObject.textValue(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.numberValue(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.booleanValue(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
internal fun JsonObject.objectValue(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
