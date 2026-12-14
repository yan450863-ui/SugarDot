package io.github.jackwener.dsh.core.data

import io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS
import io.github.jackwener.dsh.core.session.SessionCompaction
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

@Serializable
internal data class FunctionChoice(val id: String, val on: Boolean = true, @Transient val name: String = id.substringAfter('/'))

@Serializable
internal data class FunctionVendor(
    val id: String, val on: Boolean = true, val models: List<FunctionChoice>,
    @Transient val name: String = id, @Transient val icon: String = "",
) {
    val first get() = models.firstOrNull { it.on }
    fun enabled(value: Boolean) = copy(on = value, models = if (value && first == null)
        models.mapIndexed { i, m -> m.copy(on = i == 0) } else models)
}

@Serializable
internal data class FunctionPlan(val auto: Boolean, val vendors: List<FunctionVendor>) {
    val first get() = vendors.firstOrNull { it.on && it.first != null }
    fun targets(): List<Pair<String, String>> = vendors.filter { it.on }.flatMap { v ->
        v.models.filter { it.on }.map { v.id to it.id }
    }.let { if (auto) it else it.take(1) }
    fun encode() = wire.encodeToString(serializer(), this)

    // Catalog labels, credentials and icons never enter the saved priority list.
    fun merge(catalog: List<FunctionVendor>): FunctionPlan {
        val enableNew = auto && first != null
        val saved = vendors.associateBy { it.id }
        val order = vendors.mapIndexed { i, v -> v.id to i }.toMap()
        val rows = catalog.sortedBy { order[it.id] ?: Int.MAX_VALUE }.map { v ->
            val prev = saved[v.id]
            val models = prev?.models.orEmpty().associateBy { it.id }
            val rank = prev?.models.orEmpty().mapIndexed { i, m -> m.id to i }.toMap()
            v.copy(on = prev?.on ?: (enableNew && v.on), models = v.models.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
                .map { it.copy(on = models[it.id]?.on ?: (enableNew && it.on)) })
        }
        // A missing locked target must not silently promote the runner-up.
        val locked = targets().firstOrNull()
        return if (!auto && locked != null && rows.none { it.id == locked.first && it.models.any { m -> m.id == locked.second } })
            copy(vendors = rows.map { it.copy(on = false) }) else copy(vendors = rows)
    }
    companion object {
        private val wire = Json { encodeDefaults = true }
        const val FOLLOW = "@follow"
        fun decode(raw: String?) = raw?.let { runCatching { Json.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

internal fun Settings.textPlan(kind: String, native: Boolean, follow: String = "", label: String = ""): FunctionPlan {
    val selected = when (kind) {
        "title" -> titleProvider?.let { it to titleModel }
        "compress" -> compactionProvider?.let { it to compactionModel }
        else -> if (followLastConversationModel) null else provider to model
    }
    val rows = buildList {
        add(FunctionVendor(FunctionPlan.FOLLOW, models = listOf(FunctionChoice(FunctionPlan.FOLLOW, name = label)), name = follow))
        if (native) add(FunctionVendor("", models = DEEPSEEK_MODELS.map { FunctionChoice(it.first, name = it.second) }, name = "DeepSeek"))
        providers.filter { it.enabled }.forEach { p ->
            val ms = p.models.distinct().filter { id -> kind != "compress" ||
                SessionCompaction.pinned(copy(compactionProvider = p.id, compactionModel = id)) != null
            }.map { FunctionChoice(it, name = p.modelNames[it] ?: it.substringAfter('/')) }
            if (ms.isNotEmpty()) add(FunctionVendor(p.id, models = ms, name = p.name, icon = p.displayIcon))
        }
    }
    FunctionPlan.decode(functionPlans[kind])?.let { return it.merge(rows) }
    val original = rows.sortedByDescending { it.id == selected?.first }.map { v ->
        if (v.id != selected?.first) v else v.copy(models = v.models.sortedByDescending { it.id == selected.second })
    }
    return FunctionPlan(false, if (kind == "title" && !autoTitle) original.map { it.copy(on = false) } else original)
}

internal fun Settings.applyFunctionPlans(): Settings {
    var result = this
    for (kind in listOf("chat", "title", "compress")) {
        if (kind !in functionPlans) continue
        val pick = textPlan(kind, deepSeekProvider?.enabled != false && FunctionPlan.decode(functionPlans[kind])?.vendors?.any { it.id.isEmpty() } == true).targets().firstOrNull()
        val follow = pick?.first == FunctionPlan.FOLLOW
        val owner = if (follow) null else pick?.first ?: "magpie-unavailable"
        val id = if (follow) null else pick?.second ?: "dsh-no-model-configured"
        result = when (kind) {
            "chat" -> result.copy(provider = owner ?: provider, model = id ?: model, followLastConversationModel = follow)
            "title" -> result.copy(titleProvider = owner, titleModel = id, autoTitle = pick != null)
            else -> result.copy(compactionProvider = owner, compactionModel = id)
        }
    }
    return result
}
