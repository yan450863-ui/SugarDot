package io.github.jackwener.dsh.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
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
    Vision("vision", R.string.ms_vision, R.drawable.sugar_gallery),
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
    val result = listedAbilities(initial).mapValuesTo(mutableMapOf()) { it.value.toMutableSet() }
    val id = initial.optString("id")
    if (id.isBlank()) return emptyMap()
    for (entry in snapshot.rows("entries")) {
        if (entry.optString("owner") != id) continue
        val model = entry.optString("model").ifBlank { entry.optString("id").removePrefix("$id/") }
        val tags = result.getOrPut(model) { mutableSetOf() }
        if (entry.optBoolean("free")) tags.add("free")
        if (entry.optJSONArray("efforts")?.length()?.let { it > 0 } == true) tags.add("thinking")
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

// Keep catalog defaults outside the editable draft so a lookup never changes a saved override.
internal fun modelDefaults(tags: Set<String>, facts: JSONObject?): Set<String> = buildSet {
    addAll(tags)
    if (remove("noTools")) remove("tools") else if (facts?.optBoolean("tools") == true) add("tools")
    if (remove("noThinking")) remove("thinking") else if (facts?.optBoolean("thinking") == true) add("thinking")
    if (none { it in listOf("vision", "inputImage", "textOnly") }) {
        when (facts?.opt("vision")) {
            true -> add("vision")
            false -> add("catalogTextOnly")
        }
    }
}

internal fun serviceKinds(id: String, abilities: Map<String, Set<String>>, images: Set<String>, limit: ModelLimits?): List<ServiceAbility> {
    val tags = abilities[id].orEmpty().toMutableSet()
    tags.removeAll(setOf("free", "thinking"))
    val catalogTextOnly = tags.remove("catalogTextOnly")
    val denied = tags.remove("textOnly")
    val declared = tags.remove("inputImage")
    if (id in images) tags.add("image")
    if (tags.isEmpty() || tags.all { it == "vision" || it == "search" || it == "tools" }) tags.add("chat")
    if ("image" in tags || "video" in tags) tags.remove("chat")
    val detected = when {
        denied -> false
        declared -> true
        limit?.detectedImages != null -> limit.detectedImages
        catalogTextOnly -> false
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

private val freeName = Regex("(?i)(?:[:-]free$|^openrouter/free$)")

@Composable
private fun ModelCapabilities(vision: Boolean, tools: Boolean, thinking: Boolean) {
    val muted = serviceMuted.copy(alpha = .65f)
    @Composable fun capability(icon: Int, label: Int, supported: Boolean, color: Color) {
        val description = stringResource(if (supported) R.string.svc_supported else R.string.svc_unsupported, stringResource(label))
        DIcon(icon, Modifier.drawWithContent {
            drawContent()
            if (!supported) drawLine(muted, Offset.Zero, Offset(size.width, size.height), 1.8.dp.toPx(), StrokeCap.Round)
        }, size = 16.dp, tint = if (supported) color else muted, contentDescription = description)
    }
    Row(Modifier.padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        capability(ServiceAbility.Vision.icon, R.string.ms_vision, vision, serviceGreen)
        capability(ServiceAbility.Tools.icon, R.string.ms_tools, tools, serviceBlue)
        capability(R.drawable.dsw_think_outline, R.string.svc_thinking, thinking, Dsh.colors.amber)
    }
}

@Composable
internal fun ServiceModels(models: List<String>, selected: Set<String>, limits: Map<String, ModelLimits>,
    abilities: Map<String, Set<String>>, images: Set<String>, missing: Set<String>, manual: Set<String>,
    message: String?, failure: String?, enabled: Boolean, checks: Map<String, Boolean>, testing: Set<String>,
    canQuery: Boolean, refresh: () -> Unit, test: (List<String>) -> Unit,
    applyChanges: (List<String>, List<String>, ModelChanges) -> Unit,
    back: () -> Unit, select: (Set<String>) -> Unit, edit: (String) -> Unit, addModel: (String) -> Unit, remove: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var company by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf<Set<String>?>(null) }
    val selecting = picked != null
    val selection = picked.orEmpty()
    val feedback = rememberFeedback()
    val context = androidx.compose.ui.platform.LocalContext.current
    var batch by remember { mutableStateOf(false) }
    var filter by remember { mutableIntStateOf(0) }
    var filterOpen by remember { mutableStateOf(false) }
    val filterLabels = listOf(R.string.svc_filter, R.string.ms_enabled, R.string.ms_disabled, R.string.ms_issues,
        R.string.ms_vision, R.string.ms_tools, R.string.ms_image, R.string.ms_video, R.string.ms_search)
    val filterKinds = listOf(ServiceAbility.Vision, ServiceAbility.Tools, ServiceAbility.Image, ServiceAbility.Video, ServiceAbility.Search)
    fun leave() { if (selecting) picked = null else back() }
    BackHandler(enabled = selecting) { picked = null }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    val companies = remember(models) { models.associateWith(::modelCompany) }
    val filters = remember(companies) { companies.values.distinct().sortedBy { it.isEmpty() } }
    val kinds = remember(models, abilities, images, limits) { models.associateWith { serviceKinds(it, abilities, images, limits[it]) } }
    val shown = remember(companies, query, company, filter, selected, checks, missing, kinds) {
        models.filter { id ->
            id.contains(query.trim(), true) && (company == null || companies[id] == company) && when (filter) {
                0 -> true
                1 -> id in selected
                2 -> id !in selected
                3 -> id in missing || checks[id] == false
                else -> filterKinds[filter - 4] in kinds.getValue(id)
            }
        }
    }
    val groups = remember(shown, selected) { shown.partition { it in selected }.toList() }
    val title = if (selecting) stringResource(R.string.svc_picked, selection.size) else stringResource(R.string.ms_manage)
    SettingsPage(title, ::leave, serviceStyle = true, scrollContent = false, actions = {
        if (selecting) {
            ServiceChip(stringResource(R.string.svc_quick), enabled = enabled && selection.isNotEmpty()) { batch = true }
            Spacer(Modifier.width(6.dp))
            ServiceChip(stringResource(R.string.svc_test), enabled = canQuery && selection.isNotEmpty()) { test(selection.toList()) }
        } else {
            if (models.isNotEmpty()) ServiceChip(stringResource(R.string.svc_multi), enabled = enabled) { picked = emptySet() }
            ServiceTool(R.drawable.dsw_refresh_outline, stringResource(R.string.magpie_fetch_models), enabled = canQuery, click = refresh)
            ServiceTool(R.drawable.dsw_plus_outline, stringResource(R.string.magpie_add_model), primary = true, enabled = enabled) { adding = true }
        }
    }) {
        if (models.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsSearch(query, Modifier.weight(1f), hintId = R.string.svc_search_models) { query = it }
            Box {
                ServiceChip(stringResource(filterLabels[filter]), R.drawable.dsw_sliders_two_outline) { filterOpen = true }
                DMenu(filterOpen, { filterOpen = false }) {
                    filterLabels.forEachIndexed { index, label ->
                        MenuItem(stringResource(if (index == 0) R.string.ms_all else label),
                            { filter = index; filterOpen = false }, selected = filter == index)
                    }
                }
            }
        }
        if (filters.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .selectableGroup().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (item in listOf(null) + filters) {
                val active = item == company
                val tint = if (active) Dsh.colors.selectedInk else serviceMuted
                Row(Modifier.heightIn(min = 44.dp)
                    .choiceTile(active, RoundedCornerShape(22.dp), idle = Dsh.colors.bgLayer1) { company = item }
                    .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (item.isNullOrEmpty()) DIcon(if (item == null) R.drawable.phone_apps else R.drawable.dsw_ellipsis_outline,
                        size = 15.dp, tint = tint)
                    Text(when (item) { null -> stringResource(R.string.ms_all); "" -> stringResource(R.string.svc_other); else -> item },
                        style = DshType.xs13m, color = tint)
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
        key(company, query, filter) {
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 20.dp)) {
                groups.forEachIndexed { group, ids ->
                    if (ids.isNotEmpty()) item { ServiceSection(stringResource(if (group == 0) R.string.ms_enabled else R.string.ms_disabled), ids.size.toString()) }
                    items(ids, key = { it }) { id ->
                        val tags = kinds.getValue(id)
                        val chat = ServiceAbility.Chat in tags
                        val limit = limits[id]
                        val shape = RoundedCornerShape(if (id == ids.first()) 18.dp else 0.dp, if (id == ids.first()) 18.dp else 0.dp,
                            if (id == ids.last()) 18.dp else 0.dp, if (id == ids.last()) 18.dp else 0.dp)
                        val checked = id in selection
                        val result = checks[id]
                        val status = stringResource(when {
                            id in testing -> R.string.magpie_probe_running
                            result == true -> R.string.conn_connected
                            result == false -> R.string.ms_issues
                            else -> R.string.svc_untested
                        })
                        val free = "free" in abilities[id].orEmpty() || freeName.containsMatchIn(id)
                        val action = Modifier.pressable({
                            if (selecting) picked = if (checked) selection - id else selection + id
                            else if (chat) edit(id)
                        }, shape, enabled, onLongClick = if (selecting) null else ({ picked = setOf(id) }),
                            onClickLabel = if (chat && !selecting) stringResource(R.string.tool_edit) else null)
                        Column(Modifier.background(if (checked) Dsh.colors.selectionAccent.copy(.10f) else Dsh.colors.bgLayer1, shape)
                            .then(action).semantics {
                                if (selecting) {
                                    role = Role.Checkbox
                                    toggleableState = ToggleableState(checked)
                                }
                            }) {
                            if (id != ids.first()) HDivider(Modifier.padding(horizontal = 14.dp))
                            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(Modifier.semantics { stateDescription = status }, verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Text(id, Modifier.weight(1f, fill = false), style = DshType.s14m, color = serviceInk,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        if (id in testing) ServiceDot(serviceBlue, testing = true) else ServiceDot(when (result) {
                                            true -> Dsh.colors.success
                                            false -> Dsh.colors.error
                                            null -> serviceMuted.copy(.5f)
                                        })
                                        if (free) Text(stringResource(R.string.svc_free), Modifier.border(1.dp, serviceGreen.copy(.6f),
                                            RoundedCornerShape(5.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
                                            style = DshType.xxs12m, color = serviceGreen, maxLines = 1)
                                    }
                                    val detail = buildList<String> {
                                        if (chat) add(Fmt.tokens(limit?.contextWindow ?: limit?.detectedContextWindow ?: defaultContextWindow(id)))
                                        tags.filter { it == ServiceAbility.Image || it == ServiceAbility.Video || it == ServiceAbility.Search }
                                            .forEach { add(stringResource(it.label)) }
                                        if (id in manual) add(stringResource(R.string.ms_manual))
                                        if (id in missing) add(stringResource(R.string.ms_missing))
                                    }
                                    if (detail.isNotEmpty()) Text(detail.joinToString(" · "), style = DshType.xxs12, color = serviceMuted)
                                    ModelCapabilities(ServiceAbility.Vision in tags, ServiceAbility.Tools in tags, "thinking" in abilities[id].orEmpty())
                                }
                                if (!selecting) {
                                    if (id in manual || id in missing) IconBtn(R.drawable.dsw_trash_outline, { deleting = id }, enabled = enabled,
                                        contentDescription = stringResource(R.string.delete) + " · " + id, size = 40.dp, iconSize = 17.dp)
                                    ServiceToggle(id, id in selected, enabled) { select(if (it) selected + id else selected - id) }
                                } else Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                    DCheckbox(checked, null)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (batch) {
        val chats = selection.filter { ServiceAbility.Chat in kinds.getValue(it) }
        WindowBatch(selection.size, chats.size, { batch = false }) {
            applyChanges(selection.toList(), chats, it)
            feedback.show(context.getString(R.string.svc_updated, selection.size))
            batch = false
            picked = null
        }
    }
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
