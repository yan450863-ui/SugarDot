package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.provider.ModelLimits
import io.github.jackwener.dsh.core.provider.ModelVision
import io.github.jackwener.dsh.core.provider.defaultContextWindow
import org.json.JSONObject

internal enum class ServiceAbility(val wire: String, val label: Int, val icon: Int) {
    Chat("chat", R.string.ms_chat, R.drawable.dsw_data_outline),
    Vision("vision", R.string.ms_vision, R.drawable.dsw_browse_outline),
    Image("image", R.string.ms_image, R.drawable.dsw_apps_add_outline),
    Video("video", R.string.ms_video, R.drawable.dsw_play_outline),
    Search("search", R.string.ms_search, R.drawable.dsw_search_outline),
    Tools("tools", R.string.ms_tools, R.drawable.dsw_sliders_two_outline),
}

internal fun listedAbilities(reply: JSONObject): Map<String, Set<String>> {
    val data = reply.optJSONObject("abilities") ?: return emptyMap()
    return data.keys().asSequence().associateWith { data.strings(it).toSet() }
}

internal fun serviceAbilities(initial: JSONObject, snapshot: JSONObject): Map<String, Set<String>> {
    val result = mutableMapOf<String, MutableSet<String>>()
    val id = initial.optString("id")
    if (id.isBlank()) return emptyMap()
    for (entry in snapshot.rows("entries")) {
        if (entry.optString("owner") != id) continue
        val model = entry.optString("model").ifBlank { entry.optString("id").removePrefix("$id/") }
        val fact = entry.opt("imageInput") as? Boolean
        val tag = when {
            fact == true -> "inputImage"
            fact == false -> "textOnly"
            entry.optBoolean("images") -> "vision"
            else -> continue
        }
        result.getOrPut(model) { mutableSetOf() }.add(tag)
    }
    val features = snapshot.optJSONObject("features") ?: return result
    for (kind in listOf("vision", "image", "video", "search")) {
        val vendor = features.optJSONObject(kind)?.rows("vendors")?.find { it.optString("id") == id } ?: continue
        for (m in vendor.rows("models")) result.getOrPut(m.getString("id").removePrefix("$id/")) { mutableSetOf() }.add(kind)
    }
    return result
}

internal fun serviceKinds(id: String, abilities: Map<String, Set<String>>, images: Set<String>, limit: ModelLimits?): List<ServiceAbility> {
    val tags = abilities[id].orEmpty().toMutableSet()
    val denied = tags.remove("textOnly")
    val declared = tags.remove("inputImage")
    if (id in images) tags.add("image")
    if (tags.isEmpty() || tags.all { it == "vision" || it == "search" || it == "tools" }) tags.add("chat")
    if ("image" in tags || "video" in tags) tags.remove("chat")
    val detected = when {
        denied -> false
        declared -> true
        limit?.detectedImages != null -> limit.detectedImages
        "vision" in tags -> true
        else -> null
    }
    val vision = ModelVision.resolve(id, limit, detected, allowGuess = "chat" in tags).first
    if (vision) tags.add("vision") else tags.remove("vision")
    return ServiceAbility.entries.filter { it.wire in tags }
}

internal fun modelCompany(id: String): String {
    val name = id.lowercase().substringAfterLast('/')
    return when {
        name.startsWith("gpt") || name.startsWith("chatgpt") || name.startsWith("o1") || name.startsWith("o3") || name.startsWith("o4") || name.startsWith("codex") -> "OpenAI"
        "claude" in name -> "Anthropic"
        "gemini" in name || "gemma" in name -> "Google"
        "deepseek" in name -> "DeepSeek"
        "qwen" in name || "qwq" in name -> "Alibaba"
        "kimi" in name || "moonshot" in name -> "Moonshot"
        "glm" in name -> "Z.ai"
        "llama" in name -> "Meta"
        "grok" in name -> "xAI"
        "mistral" in name -> "Mistral"
        "minimax" in name -> "MiniMax"
        "doubao" in name -> "ByteDance"
        else -> ""
    }
}

@Composable
internal fun ServiceModels(models: List<String>, selected: Set<String>, limits: Map<String, ModelLimits>,
    abilities: Map<String, Set<String>>, images: Set<String>, missing: Set<String>, manual: Set<String>,
    message: String?, failure: String?, enabled: Boolean, applyChanges: (List<String>, ModelChanges) -> Unit,
    back: () -> Unit, select: (Set<String>) -> Unit, edit: (String) -> Unit, addModel: (String) -> Unit, remove: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var company by remember { mutableStateOf<String?>(null) }
    var batch by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    val companies = remember(models) { models.associateWith(::modelCompany) }
    val filters = remember(companies) { companies.values.distinct().sortedBy { it.isEmpty() } }
    val shown = remember(companies, query, company) {
        models.filter { it.contains(query.trim(), true) && (company == null || companies[it] == company) }
    }
    val kinds = remember(models, abilities, images, limits) { models.associateWith { serviceKinds(it, abilities, images, limits[it]) } }
    val chats = remember(shown, kinds) { shown.filter { ServiceAbility.Chat in kinds.getValue(it) } }
    val groups = remember(shown, selected) { shown.partition { it in selected }.toList() }
    SettingsPage(stringResource(R.string.ms_manage), back, serviceStyle = true, scrollContent = false, actions = {
        if (chats.isNotEmpty()) DButton(stringResource(R.string.svc_quick), { batch = true },
            variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = enabled)
        if (models.isNotEmpty() || failure != null) ServiceTool(R.drawable.dsw_plus_outline,
            stringResource(R.string.magpie_add_model), primary = true, enabled = enabled) { adding = true }
    }) {
        if (models.isNotEmpty()) SettingsSearch(query, hintId = R.string.search_models) { query = it }
        if (filters.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .selectableGroup().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (item in listOf(null) + filters) {
                val active = item == company
                Box(Modifier.heightIn(min = 48.dp)
                    .choiceTile(active, RoundedCornerShape(22.dp), idle = Dsh.colors.bgLayer1) { company = item }
                    .padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                    Text(when (item) { null -> stringResource(R.string.ms_all); "" -> stringResource(R.string.svc_other); else -> item },
                        style = DshType.xs13m, color = if (active) Dsh.colors.selectedInk else serviceMuted)
                }
            }
        }
        message?.let { Text(it, style = DshType.xs13) }
        failure?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
        if (shown.isEmpty() && enabled && failure == null) {
            if (models.isEmpty()) DButton(stringResource(R.string.magpie_add_model), { adding = true },
                Modifier.fillMaxWidth().padding(top = 12.dp), variant = BtnVariant.Outline, enabled = enabled)
            else Text(stringResource(R.string.ms_empty), Modifier.padding(16.dp), color = serviceMuted)
        }
        key(company, query) {
            LazyColumn(Modifier.fillMaxWidth()) {
                groups.forEachIndexed { group, ids ->
                    if (ids.isNotEmpty()) item { ServiceSection(stringResource(if (group == 0) R.string.ms_enabled else R.string.ms_disabled), ids.size.toString()) }
                    items(ids, key = { it }) { id ->
                        val tags = kinds.getValue(id)
                        val chat = ServiceAbility.Chat in tags
                        val limit = limits[id]
                        val shape = RoundedCornerShape(if (id == ids.first()) 18.dp else 0.dp, if (id == ids.first()) 18.dp else 0.dp,
                            if (id == ids.last()) 18.dp else 0.dp, if (id == ids.last()) 18.dp else 0.dp)
                        Column(Modifier.background(Dsh.colors.bgLayer1, shape)) {
                            if (id != ids.first()) HDivider(Modifier.padding(horizontal = 14.dp))
                            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                val editLabel = stringResource(R.string.tool_edit)
                                Row(Modifier.weight(1f).then(if (chat) Modifier.pressable({ edit(id) },
                                    enabled = enabled, onClickLabel = editLabel) else Modifier).padding(vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                  Column(Modifier.weight(1f)) {
                                    Text(id, style = DshType.s14m, color = serviceInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    val window = limit?.contextWindow ?: limit?.detectedContextWindow
                                    val detail = buildList<String> {
                                        if (chat) this.add(Fmt.tokens(window ?: defaultContextWindow(id)))
                                        tags.filter { it != ServiceAbility.Chat && it != ServiceAbility.Tools }.forEach { this.add(stringResource(it.label)) }
                                        if (id in manual) this.add(stringResource(R.string.ms_manual))
                                        if (id in missing) this.add(stringResource(R.string.ms_missing))
                                    }
                                    if (detail.isNotEmpty()) Text(detail.joinToString(" · "), style = DshType.xxs12, color = serviceMuted)
                                  }
                                  if (chat) DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
                                }
                                if (id in manual || id in missing) IconBtn(R.drawable.dsw_trash_outline, { deleting = id }, enabled = enabled,
                                    contentDescription = stringResource(R.string.delete) + " · " + id, size = 48.dp, iconSize = 17.dp)
                                ServiceToggle(id, id in selected, enabled) { select(if (it) selected + id else selected - id) }
                            }
                        }
                    }
                }
            }
        }
    }
    if (batch) WindowBatch(chats, query.isNotBlank() || company != null, { batch = false }) { applyChanges(chats, it); batch = false }
    deleting?.let { id -> DDialog({ deleting = null }, stringResource(R.string.delete), buttons = {
        DButton(stringResource(R.string.cancel), { deleting = null }, variant = BtnVariant.Ghost)
        DButton(stringResource(R.string.delete), { remove(id); deleting = null; company = null; if (models.size == 1) query = "" }, variant = BtnVariant.Danger)
    }) { Text(id) } }
    if (adding) {
        var id by remember { mutableStateOf("") }
        val duplicate = id.isNotBlank() && id.trim() in models
        DDialog({ adding = false }, stringResource(R.string.magpie_add_model), buttons = {
            DButton(stringResource(R.string.cancel), { adding = false }, variant = BtnVariant.Ghost)
            DButton(stringResource(R.string.ms_add_enable), { addModel(id.trim()); adding = false; query = ""; company = null },
                enabled = id.isNotBlank() && !duplicate)
        }) {
            SettingsField(id, { id = it }, stringResource(R.string.magpie_manual_model), isError = duplicate)
            if (duplicate) Text(stringResource(R.string.chat_duplicate), color = Dsh.colors.error, style = DshType.xs13)
        }
    }
}
