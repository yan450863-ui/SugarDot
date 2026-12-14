package io.github.jackwener.dsh.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.provider.ModelLimits
import io.github.jackwener.dsh.core.provider.ThirdParty
import org.json.JSONObject

@Composable
internal fun ServiceAction(label: Int, action: Int, icon: Int, enabled: Boolean, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f), style = DshType.xs13m, color = Dsh.colors.labelSecondary)
        DButton(stringResource(action), click, variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = enabled,
            icon = icon, iconTint = Dsh.colors.selectionAccent)
    }
}

private enum class ServiceAbility(val wire: String, val label: Int, val icon: Int) {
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
    val features = snapshot.optJSONObject("features") ?: return emptyMap()
    for (kind in listOf("vision", "image", "video", "search")) {
        val vendor = features.optJSONObject(kind)?.rows("vendors")?.find { it.optString("id") == id } ?: continue
        for (m in vendor.rows("models")) result.getOrPut(m.getString("id").removePrefix("$id/")) { mutableSetOf() }.add(kind)
    }
    return result
}

@Composable
internal fun ServiceModels(models: List<String>, selected: Set<String>, limits: Map<String, ModelLimits>,
    abilities: Map<String, Set<String>>, images: Set<String>, added: Set<String>, missing: Set<String>, manual: Set<String>,
    results: List<JSONObject>, message: String?, failure: String?, enabled: Boolean, canQuery: Boolean,
    back: () -> Unit, fetch: () -> Unit, select: (Set<String>) -> Unit, edit: (String) -> Unit,
    probe: (List<String>) -> Unit, add: (String) -> Unit, remove: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableIntStateOf(0) }
    var capability by remember { mutableStateOf<ServiceAbility?>(null) }
    var batch by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var menu by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var inspecting by remember { mutableStateOf<String?>(null) }
    val checks = remember(results) { results.associate { it.getString("model") to it.rows("results") } }
    val kinds = remember(models, abilities, images, limits) {
        models.associateWith { id ->
            val tags = abilities[id].orEmpty().toMutableSet()
            if (id in images) tags.add("image")
            if (tags.isEmpty() || tags.all { it == "vision" || it == "search" || it == "tools" }) tags.add("chat")
            if ("image" in tags || "video" in tags) tags.remove("chat")
            when (limits[id]?.images ?: limits[id]?.detectedImages) {
                true -> tags.add("vision")
                false -> tags.remove("vision")
                null -> Unit
            }
            ServiceAbility.entries.filter { it.wire in tags }
        }
    }
    val shown = remember(models, selected, query, filter, capability, kinds, missing, checks) {
        val term = query.trim()
        models.filter { id -> id.contains(term, true) && (capability == null || kinds.getValue(id).any { it == capability }) && when (filter) {
            1 -> id in selected
            2 -> id !in selected
            3 -> id in missing || checks[id]?.none { it.optBoolean("ok") } == true
            else -> true
        } }
    }
    fun toggle(id: String) { picked = if (id in picked) picked - id else picked + id }
    fun finishBatch() { batch = false; menu = false; picked = emptySet() }
    fun leave() { if (batch) finishBatch() else back() }
    BackHandler(batch) { finishBatch() }
    SettingsPage(stringResource(R.string.ms_manage), ::leave, scrollContent = false, actions = {
        if (batch) DButton(stringResource(R.string.cancel), ::finishBatch, variant = BtnVariant.Ghost)
        else {
            IconBtn(R.drawable.dsw_refresh_outline, fetch, contentDescription = stringResource(R.string.magpie_fetch_models), enabled = canQuery, size = 44.dp, iconSize = 20.dp)
            IconBtn(R.drawable.dsw_plus_outline, { adding = true }, contentDescription = stringResource(R.string.magpie_add_model), enabled = enabled, size = 44.dp, iconSize = 24.dp)
        }
    }, footer = {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (batch) stringResource(R.string.ms_count, picked.size) else stringResource(R.string.magpie_models_selected, selected.size, models.size),
                Modifier.weight(1f), color = Dsh.colors.labelSecondary, style = DshType.xs13)
            if (batch) {
                val all = shown.isNotEmpty() && picked.containsAll(shown)
                DButton(stringResource(if (all) R.string.ms_clear else R.string.ms_all_select), {
                    picked = if (all) picked - shown.toSet() else picked + shown
                }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                DButton(stringResource(R.string.ms_actions), { menu = true }, enabled = picked.isNotEmpty() && enabled, size = BtnSize.Sm)
            } else {
                DButton(stringResource(R.string.ms_batch), { batch = true }, variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = enabled && models.isNotEmpty())
                DButton(stringResource(R.string.fr_finish), back, size = BtnSize.Sm)
            }
        }
    }) {
        SettingsSearch(query) { query = it }
        Segmented(listOf(R.string.ms_all, R.string.ms_enabled, R.string.ms_disabled, R.string.ms_issues).map { stringResource(it) }, filter, { filter = it }, compact = true, modifier = Modifier.fillMaxWidth())
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            for (item in listOf(null) + ServiceAbility.entries) {
                val active = item == capability
                val color = if (active) Dsh.colors.selectionAccent else Dsh.colors.labelSecondary
                Row(Modifier.heightIn(min = 44.dp).pressable({ capability = item }).padding(horizontal = 7.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (item != null) DIcon(item.icon, size = 15.dp, tint = color)
                    Text(stringResource(item?.label ?: R.string.ms_any), style = DshType.xs13m, color = color)
                }
            }
        }
        message?.let { Text(it, style = DshType.xs13) }
        failure?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
        if (shown.isEmpty()) Text(stringResource(R.string.ms_empty), Modifier.padding(16.dp), color = Dsh.colors.labelSecondary)
        LazyColumn(Modifier.fillMaxWidth().background(Dsh.colors.bgLayer1, Radius.lg)) {
            items(shown, key = { it }) { id ->
                val tags = kinds.getValue(id)
                val result = checks[id]
                val success = result?.firstOrNull { it.optBoolean("ok") }
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f).pressable({ if (batch) toggle(id) else inspecting = id }, enabled = enabled).padding(vertical = 11.dp)) {
                        Text(id, style = DshType.base16, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            tags.forEach { tag -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                DIcon(tag.icon, size = 13.dp, tint = Dsh.colors.labelSecondary)
                                Text(stringResource(tag.label), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
                            } }
                            val state = when {
                                id in missing -> stringResource(R.string.ms_missing)
                                success != null -> "${success.optLong("ms")} ms"
                                result != null -> stringResource(R.string.ms_issues)
                                id in manual -> stringResource(R.string.ms_manual)
                                id in added -> stringResource(R.string.ms_new)
                                else -> null
                            }
                            if (state != null) Text(state, style = DshType.xxs12, color = if (id in missing || result != null && success == null) Dsh.colors.warn else Dsh.colors.selectionAccent)
                        }
                    }
                    if (ServiceAbility.Chat in tags) Text(Fmt.tokens(ThirdParty.resolve(limits[id], null, null).contextWindow), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
                    Box(Modifier.semantics { contentDescription = id }) {
                        if (batch) DCheckbox(id in picked, { toggle(id) })
                        else DSwitch(id in selected, { select(if (it) selected + id else selected - id) }, enabled)
                    }
                }
            }
        }
    }
    if (adding) {
        var id by remember { mutableStateOf("") }
        DDialog({ adding = false }, stringResource(R.string.magpie_add_model), buttons = {
            DButton(stringResource(R.string.cancel), { adding = false }, variant = BtnVariant.Ghost)
            DButton(stringResource(R.string.ms_add_enable), { add(id.trim()); adding = false; filter = 0; query = ""; capability = null },
                enabled = id.isNotBlank() && id.trim() !in models)
        }) { SettingsField(id, { id = it }, stringResource(R.string.magpie_manual_model)) }
    }
    inspecting?.let { id ->
        ServiceSheet(id, { inspecting = null }) {
            SettingsRow(stringResource(R.string.magpie_set_models), divider = false, onClick = { inspecting = null; edit(id) }, trailing = { DIcon(R.drawable.dsw_chevron_right_outline) })
            checks[id]?.forEachIndexed { i, row -> MagpieProbeResult(row, i > 0) }
            DButton(stringResource(R.string.ms_probe), { inspecting = null; probe(listOf(id)) }, Modifier.fillMaxWidth(), enabled = canQuery, variant = BtnVariant.Outline)
            if (id in manual || id in missing) DButton(stringResource(R.string.delete), { inspecting = null; remove(id) }, variant = BtnVariant.Danger)
        }
    }
    if (menu) ServiceSheet(stringResource(R.string.ms_count, picked.size), { menu = false }) {
        SettingsRow(stringResource(R.string.ms_enable), divider = false, onClick = { select(selected + picked); finishBatch() })
        SettingsRow(stringResource(R.string.ms_disable), onClick = { select(selected - picked); finishBatch() })
        SettingsRow(stringResource(R.string.ms_batch_probe), onClick = if (canQuery) ({ probe(models.filter { it in picked }); finishBatch() }) else null)
    }
}
