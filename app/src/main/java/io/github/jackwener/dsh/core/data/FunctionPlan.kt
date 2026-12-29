package io.github.jackwener.dsh.core.data

import io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS
import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_MODEL
import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_PROVIDER
import io.github.jackwener.dsh.core.magpie.retiredMagpieRoute
import io.github.jackwener.dsh.core.session.SessionCompaction
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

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
internal data class FunctionPlan(val auto: Boolean, val vendors: List<FunctionVendor>, @Transient val enabled: Boolean = true,
                                 val preferChat: Boolean = false, val preferNative: Boolean = true,
                                 val strategy: String = "", val freeOnly: Boolean = false,
                                 val order: List<String> = emptyList(), val priority: List<String> = emptyList()) {
    val policy get() = if (!auto) "fixed" else strategy.ifBlank { "order" }
    fun rows(): List<FunctionRow> {
        val rank = order.withIndex().associate { it.value to it.index }
        return vendors.flatMap { v -> v.models.map { FunctionRow(v, it) } }
            .sortedBy { rank[it.key] ?: Int.MAX_VALUE }
    }
    fun arranged(rows: List<FunctionRow>, selected: Set<String>, stats: Map<String, RouteStat>): FunctionPlan {
        val chosen = rows.filter { it.key in selected && (!freeOnly || stats[it.model.id]?.free == true) }
        val ranked = sortedRows(chosen, stats).let { if (auto) it else it.take(1) }
        val sequence = ranked.map { it.key }.toSet()
        val grouped = (ranked + rows.filterNot { it.key in sequence }).groupBy { it.vendor.id }
        val next = grouped.values.map { group ->
            val models = group.map { it.model.copy(on = it.key in sequence) }
            group.first().vendor.copy(on = models.any { it.on }, models = models)
        }
        return copy(vendors = next, strategy = policy, order = rows.map { it.key },
            priority = ranked.map { it.key }, preferChat = preferChat && !freeOnly)
    }

    val preferred get() = vendors.firstOrNull { it.on && it.first != null }
    val first get() = if (enabled) preferred else null
    fun enabledTargets(): List<Pair<String, String>> = if (!enabled) emptyList() else vendors.filter { it.on }.flatMap { vendor ->
        vendor.models.filter { it.on }.map { vendor.id to it.id }
    }
    .let { pairs ->
        if (priority.isEmpty()) pairs else {
            val rank = priority.withIndex().associate { it.value to it.index }
            pairs.sortedBy { (owner, id) -> rank[rowKey(owner, id)] ?: Int.MAX_VALUE }
        }
    }
    fun targets() = enabledTargets().let { if (auto) it else it.take(1) }
    fun textTargets(): List<Pair<String, String>> {
        val fallback = targets()
        return if (preferChat && fallback.isNotEmpty()) (listOf(FOLLOW to FOLLOW) + fallback).distinct() else fallback
    }
    fun encode() = wire.encodeToString(serializer(), this)
    // Dropping an active group must not promote a different, potentially paid, fallback.
    fun withoutRetiredRoutes(): FunctionPlan {
        val blocked = preferred?.let { retiredMagpieRoute(it.id, it.first?.id) } == true ||
            targets().firstOrNull()?.let { retiredMagpieRoute(it.first, it.second) } == true
        val kept = vendors.mapNotNull { vendor ->
            if (retiredMagpieRoute(vendor.id)) return@mapNotNull null
            val models = vendor.models.filterNot { retiredMagpieRoute(vendor.id, it.id) }
            if (models.isEmpty() && vendor.models.isNotEmpty()) return@mapNotNull null
            vendor.copy(on = !blocked && vendor.on, models = models)
        }
        fun retiredKey(key: String) = key.startsWith("magpie-core-group/") || key.startsWith("group/")
        return copy(vendors = kept, order = order.filterNot(::retiredKey), priority = priority.filterNot(::retiredKey),
            preferChat = !blocked && preferChat)
    }
    fun encodeMedia() = buildJsonObject {
        put("auto", auto)
        put("disabled", !enabled)
        if (!preferNative) put("preferNative", false)
        if (strategy.isNotBlank()) {
            put("strategy", strategy)
            put("freeOnly", freeOnly)
            put("priority", wire.encodeToJsonElement(priority))
            put("order", wire.encodeToJsonElement(order))
        }
        put("vendors", wire.encodeToJsonElement(vendors))
    }.toString()

    // Catalog labels, credentials and icons never enter the saved priority list.
    fun merge(catalog: List<FunctionVendor>): FunctionPlan {
        val enableNew = strategy.isEmpty() && auto && preferred != null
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
        val locked = preferred?.let { it.id to it.first!!.id }
        return if (!auto && locked != null && rows.none { it.id == locked.first && it.models.any { m -> m.id == locked.second } })
            copy(vendors = rows.map { it.copy(on = false) }) else copy(vendors = rows)
    }
    companion object {
        private val wire = Json { encodeDefaults = true }
        const val FOLLOW = "@follow"
        fun decode(raw: String?) = raw?.let { runCatching { Json.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

private fun rowKey(owner: String, model: String) =
    if (model.startsWith("$owner/") || model == owner) model else "$owner/$model"

internal data class FunctionRow(val vendor: FunctionVendor, val model: FunctionChoice) {
    val key = rowKey(vendor.id, model.id)
    val checked = vendor.on && model.on
}
// Only exchange visible slots. Filtered models retain their absolute positions.
internal fun List<FunctionRow>.moveVisible(visible: List<FunctionRow>, from: Int, to: Int): List<FunctionRow> {
    if (from !in visible.indices || to !in visible.indices || from == to) return this
    val keys = visible.mapTo(mutableSetOf()) { it.key }
    val moved = visible.toMutableList().apply { add(to, removeAt(from)) }.iterator()
    return map { if (it.key in keys) moved.next() else it }
}

// A follow reference and its current concrete target must not both be selected.
internal fun FunctionPlan.toggleTarget(
    rows: List<FunctionRow>, chosen: Set<String>, item: FunctionRow, currentChat: Pair<String, String>?
): Set<String> {
    if (!auto) return setOf(item.key)
    if (item.key in chosen) return chosen - item.key
    fun resolve(row: FunctionRow) = if (row.vendor.id == FunctionPlan.FOLLOW) currentChat
        else row.vendor.id to row.model.id
    val target = resolve(item) ?: return chosen + item.key
    val aliases = rows.filter { resolve(it) == target }.map { it.key }.toSet()
    return (chosen - aliases) + item.key
}

internal fun FunctionPlan.sortedRows(rows: List<FunctionRow>, stats: Map<String, RouteStat>) = when (policy) {
    "free" -> rows.sortedBy { stats[it.model.id]?.free != true }
    "cheap" -> rows.sortedBy { stats[it.model.id]?.cost ?: Double.MAX_VALUE }
    "fast" -> rows.sortedBy { stats[it.model.id]?.latency ?: Double.MAX_VALUE }
    else -> rows
}

internal data class RouteStat(val free: Boolean, val cost: Double?, val latency: Double?)

internal const val MODEL_DECIDES = "@decide"

// Keep the last forced choice in the plan while the conversation model is deciding.
internal fun FunctionPlan.delegationTarget(): String? =
    if (strategy == MODEL_DECIDES) MODEL_DECIDES else first?.first?.id

internal fun FunctionPlan.withDelegation(target: String, owner: String? = null): FunctionPlan {
    if (target == MODEL_DECIDES) return copy(strategy = MODEL_DECIDES)
    val vendor = vendors.first { v -> (owner == null || v.id == owner) && v.models.any { it.id == target } }
    val selected = rows().first { it.vendor.id == vendor.id && it.model.id == target }.key
    return copy(enabled = true, auto = false, freeOnly = false, preferChat = false, strategy = "fixed",
        priority = listOf(selected), vendors = vendors.map { v ->
            v.copy(on = v.id == vendor.id, models = v.models.map { it.copy(on = it.id == target && v.id == vendor.id) })
        })
}

internal fun Settings.subagentPlan(follow: String = ""): FunctionPlan {
    val rows = buildList {
        add(FunctionVendor(FunctionPlan.FOLLOW, models = listOf(FunctionChoice(FunctionPlan.FOLLOW, name = follow)), name = follow))
        providers.filter { it.enabled && it.preset == io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET &&
            it.baseUrl == io.github.jackwener.dsh.core.magpie.MAGPIE_API }.forEach { provider ->
            val choices = provider.models.distinct().filter { it.isNotBlank() }.map { model ->
                FunctionChoice(model, name = provider.modelNames[model] ?: model.substringAfter('/'))
            }
            if (choices.isNotEmpty()) add(FunctionVendor(provider.id, models = choices, name = provider.name, icon = provider.displayIcon))
        }
    }
    return decodedPlans["subagent"]?.merge(rows) ?: FunctionPlan(false, rows, strategy = MODEL_DECIDES)
}

internal fun Settings.textPlan(kind: String, native: Boolean, follow: String = "", label: String = ""): FunctionPlan {
    val selected = when (kind) {
        "memory" -> null
        "title" -> titleProvider?.let { it to titleModel }
        "compress" -> compactionProvider?.let { it to compactionModel }
        else -> if (followLastConversationModel) null else provider to model
    }
    val rows = buildList {
        add(FunctionVendor(FunctionPlan.FOLLOW, models = listOf(FunctionChoice(FunctionPlan.FOLLOW, name = label)), name = follow))
        if (native && deepSeekProvider?.enabled != false) add(FunctionVendor("", models = DEEPSEEK_MODELS.map { FunctionChoice(it.first, name = it.second) }, name = "DeepSeek"))
        providers.filter { it.enabled }.forEach { p ->
            if (kind == "compress" && !SessionCompaction.supportsEndpoint(p.baseUrl)) return@forEach
            val ms = p.models.distinct().filter { kind != "compress" || it.isNotBlank() }
                .map { FunctionChoice(it, name = p.modelNames[it] ?: it.substringAfter('/')) }
            if (ms.isNotEmpty()) add(FunctionVendor(p.id, models = ms, name = p.name, icon = p.displayIcon))
        }
    }
    val enabled = kind != "title" || autoTitle
    decodedPlans[kind]?.let {
        val plan = (if (kind == "chat") it.copy(auto = false) else it).merge(rows).copy(enabled = enabled)
        return if (kind == "chat") plan.copy(auto = false, preferChat = false) else plan
    }
    // Older fixed defaults were saved outside functionPlans. A missing route must not
    // make the first visible row (follow last selection) look active.
    if (kind == "chat" && selected != null && rows.none { v ->
            v.id == selected.first && v.models.any { it.id == selected.second }
        }) return FunctionPlan(false, rows.map { it.enabled(false) })
    val original = rows.sortedByDescending { it.id == selected?.first }.map { v ->
        if (v.id != selected?.first) v else v.copy(models = v.models.sortedByDescending { it.id == selected.second })
    }
    return FunctionPlan(false, original, enabled)
}

internal fun Settings.applyFunctionPlans(): Settings {
    var result = this
    for (kind in listOf("chat", "title", "compress")) {
        val saved = decodedPlans[kind] ?: continue
        val pick = textPlan(kind, saved.vendors.any { it.id.isEmpty() }).preferred?.let { it.id to it.first!!.id }
        val follow = pick?.first == FunctionPlan.FOLLOW || (kind != "chat" && saved.preferChat && pick != null)
        val owner = if (follow) null else pick?.first ?: UNAVAILABLE_PROVIDER
        val id = if (follow) null else pick?.second ?: UNAVAILABLE_MODEL
        result = when (kind) {
            "chat" -> result.copy(provider = owner ?: provider, model = id ?: model, followLastConversationModel = follow)
            "title" -> result.copy(titleProvider = owner, titleModel = id, autoTitle = autoTitle && pick != null)
            else -> result.copy(compactionProvider = owner, compactionModel = id)
        }
    }
    return result
}
