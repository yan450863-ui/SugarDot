package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET
import io.github.jackwener.dsh.core.provider.ReasoningLevel
import io.github.jackwener.dsh.core.session.SessionTitles
import io.github.jackwener.dsh.nav.MagpieRoute
import io.github.jackwener.dsh.nav.Route
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class FunctionModelGroup(val title: Int, val icon: Int) {
    Chat(R.string.settings_chat_model, R.drawable.dsw_data_outline),
    Vision(R.string.fr_vision, R.drawable.dsw_browse_outline),
    Image(R.string.fr_image, R.drawable.dsw_apps_add_outline),
    Video(R.string.fr_video, R.drawable.dsw_play_outline),
    Search(R.string.search_settings_title, R.drawable.dsw_search_outline),
    Subagent(R.string.subagent_model, R.drawable.dsw_users_outline),
    Compress(R.string.function_compaction, R.drawable.dsw_context_injection_outline),
    Title(R.string.title_group, R.drawable.dsw_edit_outline);
    val id get() = name.lowercase()
    val media get() = this == Vision || this == Image || this == Video
}

private fun JSONObject.catalogPlan(kind: String, group: String): FunctionPlan? {
    val route = optJSONObject("features")?.optJSONObject(kind) ?: return null
    val config = JSONObject(route.toString())
    config.remove("disabled")
    val plan = FunctionPlan.decode(config.toString()) ?: return null
    val rows = optJSONArray("providers") ?: return null
    val providers = List(rows.length()) { rows.getJSONObject(it) }.associateBy { it.getString("id") }
    return plan.copy(enabled = !route.optBoolean("disabled") && plan.preferred != null, vendors = plan.vendors.map { v ->
        val p = providers[v.id]
        v.copy(name = if (v.id == "group") group else p?.optString("name").orEmpty().ifBlank { v.id },
            icon = p?.optString("iconData").orEmpty().ifBlank { "builtin:${p?.optString("icon").orEmpty()}" })
    })
}

@Composable
internal fun FunctionModelsSection(vm: SettingsViewModel, onAddProvider: () -> Unit, open: (Route) -> Unit, initialGroup: FunctionModelGroup? = null) {
    val st by vm.settings.collectAsStateWithLifecycle()
    val native by vm.nativeDeepSeekAvailable.collectAsStateWithLifecycle(initialValue = false)
    val service: MagpieSettingsViewModel = hiltViewModel()
    val state by service.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(service) { service.refresh(); onPauseOrDispose {} }
    val searchVm: SearchSettingsViewModel = hiltViewModel()
    val search by searchVm.settings.collectAsStateWithLifecycle()
    val searchForm = rememberSearchFormDraft(search, searchVm)
    var config by remember { mutableStateOf(false) }
    var active by remember(initialGroup) { mutableStateOf(initialGroup) }
    val scope = rememberCoroutineScope()
    val current = stringResource(R.string.fr_current)
    val follow = stringResource(R.string.title_model_follow)
    val newChat = stringResource(R.string.sugar_new_conversation)
    val recent = stringResource(R.string.function_model_follow_last)
    val group = stringResource(R.string.magpie_groups)
    val built = stringResource(R.string.fr_built)
    val web = stringResource(R.string.fr_web)
    val configured = st.providers.firstOrNull { it.id == search.gatewayProviderId }?.name
        ?: stringResource(sourceLabelId(search.manualSource))
    val plans = remember(st, native, state.snapshot, search, current, group, built, web, configured, recent, follow, newChat) {
        FunctionModelGroup.entries.associateWith { kind ->
            when (kind) {
                FunctionModelGroup.Subagent -> st.subagentPlan(follow)
                FunctionModelGroup.Chat -> st.textPlan(kind.id, native, newChat, recent)
                FunctionModelGroup.Title, FunctionModelGroup.Compress -> st.textPlan(kind.id, native, current, follow)
                FunctionModelGroup.Search -> search.resolvePlan(st.decodedPlans[kind.id],
                    state.snapshot?.catalogPlan("search", group)?.vendors.orEmpty(), web, built, configured)
                else -> state.snapshot?.catalogPlan(kind.id, group)
            }
        }
    }
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MagpieStatus(state, service::refresh)
        FunctionModelGroup.entries.chunked(5).forEach { section ->
            SettingsCard {
                section.forEachIndexed { i, kind ->
                    val plan = plans[kind]
                    val top = plan?.first
                    val summary = when {
                        plan == null -> stringResource(if (state.loading) R.string.fr_loading else R.string.function_model_unavailable)
                        kind == FunctionModelGroup.Subagent && top == null -> stringResource(R.string.function_model_unavailable)
                        kind.media && !plan.enabled && plan.vendors.isNotEmpty() -> stringResource(R.string.filter_off)
                        kind == FunctionModelGroup.Chat && top == null -> stringResource(R.string.sugar_select_model)
                        top == null -> stringResource(if (plan.vendors.isEmpty()) R.string.fr_missing else R.string.fr_none)
                        kind == FunctionModelGroup.Vision && plan.preferNative -> stringResource(R.string.prefer_native)
                        plan.preferChat -> stringResource(R.string.prefer_chat_model)
                        top.id == FunctionPlan.FOLLOW && !plan.auto -> top.first!!.name
                        else -> stringResource(if (plan.auto) R.string.fr_auto else R.string.fr_lock) + " · " +
                            if (top.id.startsWith("@") && top.id != FunctionPlan.FOLLOW) top.name else top.first!!.name
                    }
                    SettingsRow(stringResource(kind.title), summary, divider = i > 0, onClick = { active = kind },
                        leading = { SettingsRowIcon(kind.icon) }, trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp) })
                }
            }
        }
    }
    val kind = active
    if (kind != null && plans[kind] != null) key(kind) {
        val live = plans.getValue(kind)!!
        var edits by remember { mutableStateOf<FunctionPlan?>(null) }
        val draft = remember(live, edits) { edits?.merge(live.vendors) ?: live }
        val selected = draft.preferred?.let { it.id to it.first!!.id }
        var effort by remember(selected, st.titleEffort) { mutableStateOf(st.titleEffort.takeIf {
            selected == live.preferred?.let { v -> v.id to v.first!!.id }
        }) }
        var busy by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        val saving = busy || state.working
        fun save(then: () -> Unit) {
            if (busy || state.working) return
            if (edits == null && (kind != FunctionModelGroup.Title || effort == st.titleEffort)) {
                then()
                return
            }
            if (kind.media) service.saveFunction(kind.id, JSONObject(draft.encodeMedia()), then)
            else {
                busy = true
                failed = false
                scope.launch {
                    try {
                        if (kind == FunctionModelGroup.Search) searchVm.saveRoute(draft)
                        else vm.saveFunction(kind.id, draft, effort)
                        then()
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { failed = true } finally { busy = false }
                }
            }
        }
        if (kind == FunctionModelGroup.Subagent) {
            SubagentPicker(live, selected, saving, failed, { active = null }, { save { active = null } }) { vendor, model ->
                edits = FunctionPlan(false, listOf(vendor.copy(on = true, models = listOf(model.copy(on = true)))))
            }
        } else FunctionSheet(kind, draft, { if (!busy && !state.working) edits = it }, saving, if (failed) R.string.fr_failed else state.error,
            { active = null }, { save { active = null } }) {
            if (draft.vendors.isEmpty()) TextButton(enabled = !saving, onClick = { active = null; onAddProvider() }) { Text(stringResource(R.string.prov_add)) }
            if (kind == FunctionModelGroup.Image && draft.first != null) TextButton(enabled = !saving, onClick = {
                save { active = null; open(MagpieRoute(MagpiePageKind.Preview.name)) }
            }) { Text(stringResource(R.string.magpie_preview)) }
            if (kind == FunctionModelGroup.Search) TextButton(enabled = !saving, onClick = { config = true }) { Text(stringResource(R.string.fr_config)) }
            if (kind == FunctionModelGroup.Title) {
                SettingsRow(stringResource(R.string.title_group), trailing = {
                    DSwitch(draft.first != null, { enabled ->
                        edits = if (enabled && draft.preferred == null) draft.copy(enabled = true,
                            vendors = draft.vendors.mapIndexed { i, v -> v.enabled(i == 0) })
                        else draft.copy(enabled = enabled)
                    }, !saving)
                })
                if (selected != null && draft.enabled) {
                    val fixed = selected.takeUnless { draft.preferChat || it.first == FunctionPlan.FOLLOW }
                    TitleEffort(st.copy(titleProvider = fixed?.first, titleModel = fixed?.second, titleEffort = effort), !saving) { effort = it }
                }
            }
        }
    }
    if (config) {
        var official by remember { mutableStateOf(false) }
        val dismiss = { if (official) official = false else config = false }
        DDialog(dismiss, stringResource(if (official) R.string.search_source_deepseek else R.string.search_settings_title),
            buttons = { DButton(stringResource(R.string.close), dismiss, variant = BtnVariant.Outline) }) {
            if (official) OfficialSearchCredentialsCard(searchVm, onSearch = { official = false })
            else SearchSettingsCard(st.providers.filterNot { it.preset == MAGPIE_PRESET }, search, searchForm, searchVm) { official = true }
        }
    }
}

@Composable
private fun TitleEffort(settings: Settings, enabled: Boolean, select: (String?) -> Unit) {
    val effort = SessionTitles.effort(settings)
    val levels = listOf(ReasoningLevel(SessionTitles.LOWEST, "")) + SessionTitles.levels(settings)
    var menu by remember { mutableStateOf(false) }
    @Composable fun label(id: String, name: String) = when (id) {
        SessionTitles.LOWEST -> stringResource(R.string.title_effort_lowest)
        SessionTitles.CONVERSATION -> stringResource(R.string.title_effort_conversation)
        else -> name
    }
    Box {
        SettingsRow(stringResource(R.string.title_effort), label(effort, levels.firstOrNull { it.id == effort }?.name ?: effort), onClick = if (enabled) ({ menu = true }) else null)
        DMenu(menu, { menu = false }) {
            levels.forEach { level -> MenuItem(label(level.id, level.name), {
                menu = false; select(level.id.takeUnless { it == SessionTitles.LOWEST })
            }, selected = level.id == effort) }
        }
    }
}

@Composable
internal fun SubagentPicker(plan: FunctionPlan, selected: Pair<String, String>?, busy: Boolean, failed: Boolean,
                           dismiss: () -> Unit, save: () -> Unit, hint: Int = R.string.subagent_hint,
                           choose: (FunctionVendor, FunctionChoice) -> Unit) {
    var query by remember { mutableStateOf("") }
    val options = remember(plan, query) {
        plan.vendors.flatMap { vendor -> vendor.models.map { vendor to it } }.filter { (vendor, model) ->
            "${vendor.name} ${model.name} ${model.id}".contains(query.trim(), ignoreCase = true)
        }
    }
    CapabilitySheet(onDismissRequest = { if (!busy) dismiss() }) { body ->
        Column(body.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.subagent_model), Modifier.weight(1f), style = DshType.base16m)
                TextButton(enabled = !busy && selected != null, onClick = save) { Text(stringResource(R.string.fr_finish)) }
            }
            Text(stringResource(hint), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            SettingsSearch(query) { query = it.take(120) }
            if (failed || selected == null) Text(stringResource(if (failed) R.string.fr_failed else R.string.function_model_unavailable),
                color = MaterialTheme.colorScheme.error, style = DshType.xs13)
            if (options.isEmpty()) Text(stringResource(R.string.ms_empty), Modifier.padding(12.dp))
            androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f, fill = false)) {
                items(options.size) { index ->
                    val (vendor, model) = options[index]
                    val checked = selected == (vendor.id to model.id)
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = !busy, role = Role.RadioButton) {
                        choose(vendor, model)
                    }.semantics { this.selected = checked }, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(model.name, style = DshType.s14m)
                            if (!vendor.id.startsWith("@")) Text(vendor.name, style = DshType.xs13, color = Dsh.colors.labelSecondary)
                        }
                        RadioButton(checked, onClick = null, enabled = !busy)
                    }
                }
            }
        }
    }
}

private fun <T> List<T>.move(from: Int, to: Int, item: T = this[from]) = toMutableList().apply {
    removeAt(from)
    add(to.coerceIn(0, size), item)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FunctionSheet(kind: FunctionModelGroup, plan: FunctionPlan, change: (FunctionPlan) -> Unit,
                          busy: Boolean, error: Int?, dismiss: () -> Unit, save: () -> Unit, extra: @Composable () -> Unit) {
    val c = Dsh.colors
    val top = plan.first
    val hint = when {
        kind == FunctionModelGroup.Chat && top == null -> stringResource(R.string.sugar_select_model)
        top == null -> stringResource(if (plan.vendors.isEmpty()) R.string.fr_missing else R.string.fr_empty)
        plan.auto -> stringResource(R.string.fr_fallback)
        else -> stringResource(R.string.fr_only, top.name + " · " + top.first!!.name)
    }
    CapabilitySheet(onDismissRequest = { if (!busy) dismiss() }) { body ->
        Column(body.padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(kind.title), Modifier.weight(1f), style = DshType.base16)
                if (kind.media) {
                    val label = stringResource(kind.title)
                    Box(Modifier.semantics { contentDescription = label }) {
                        DSwitch(plan.enabled, { enabled ->
                            val vendors = if (enabled && plan.preferred == null) plan.vendors.mapIndexed { index, vendor ->
                                vendor.enabled(index == 0)
                            } else plan.vendors
                            change(plan.copy(enabled = enabled, vendors = vendors))
                        }, !busy && plan.vendors.isNotEmpty())
                    }
                }
                TextButton(onClick = save, enabled = !busy) { Text(stringResource(R.string.fr_finish), color = c.selectionAccent) }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val automatic = stringResource(R.string.fr_auto)
                Text(automatic, Modifier.weight(1f), style = DshType.s14m)
                Box(Modifier.semantics { contentDescription = automatic }) {
                    DSwitch(plan.auto, { change(plan.copy(auto = it)) }, !busy && plan.enabled)
                }
                if (kind == FunctionModelGroup.Vision) {
                    val label = stringResource(R.string.prefer_native)
                    Text(label, Modifier.weight(1.8f), style = DshType.s14m)
                    Box(Modifier.semantics { contentDescription = label }) {
                        DSwitch(plan.preferNative, { change(plan.copy(preferNative = it)) }, !busy && plan.enabled)
                    }
                } else if (kind == FunctionModelGroup.Title || kind == FunctionModelGroup.Compress || kind == FunctionModelGroup.Search) {
                    val label = stringResource(R.string.prefer_chat_model)
                    Text(label, Modifier.weight(1.8f), style = DshType.s14m)
                    Box(Modifier.semantics { contentDescription = label }) {
                        DSwitch(plan.preferChat, { change(plan.copy(preferChat = it)) }, !busy && plan.enabled)
                    }
                }
            }
            if (kind == FunctionModelGroup.Vision && plan.enabled || kind == FunctionModelGroup.Video) {
                Text(stringResource(when {
                    kind == FunctionModelGroup.Video -> R.string.video_billing_note
                    plan.preferNative -> R.string.prefer_native_on
                    else -> R.string.prefer_native_off
                }), Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = DshType.xs13, color = c.labelSecondary)
            }
            Text(if (plan.preferChat && top != null) stringResource(if (plan.auto) R.string.prefer_chat_auto else R.string.prefer_chat_locked, top.first!!.name) else hint,
                Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp), style = DshType.xs13, color = c.labelSecondary)
            if (error != null) Text(stringResource(error), color = MaterialTheme.colorScheme.error, style = DshType.xs13)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                val editable = !busy && plan.enabled
                plan.vendors.forEachIndexed { i, v -> key(v.id) {
                    fun replace(next: FunctionVendor, dest: Int = i) = change(plan.copy(vendors = plan.vendors.move(i, dest, next)))
                    val shape = RoundedCornerShape(15.dp)
                    val highlight = if (v.id == top?.id) Modifier.background(c.selectionAccent.copy(alpha = .07f), shape)
                        .border(1.dp, c.selectionAccent.copy(alpha = .45f), shape) else Modifier
                    Row(Modifier.fillMaxWidth().height(56.dp).then(highlight).padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Grip(v.name, i, plan.vendors.size, 56.dp, editable) { replace(v, it) }
                        Row(Modifier.weight(1f).fillMaxHeight().alpha(if (v.on) 1f else .5f).clickable(enabled = editable) { replace(v.enabled(true), 0) },
                            verticalAlignment = Alignment.CenterVertically) {
                            if (v.id.startsWith("@")) DIcon(kind.icon, size = 20.dp) else ProviderMark(v.icon, v.name, 21.dp)
                            Text(v.name, Modifier.padding(start = 6.dp), style = DshType.s14m, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                            var expanded by remember { mutableStateOf(false) }
                            Row(Modifier.fillMaxHeight().clickable(enabled = editable) { expanded = true }.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(v.first?.name ?: stringResource(R.string.fr_inactive), Modifier.weight(1f, false), color = c.labelSecondary,
                                    style = DshType.xs13, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                DIcon(R.drawable.dsw_chevron_down_outline, size = 14.dp, tint = c.labelSecondary)
                            }
                            DropdownMenu(expanded && editable, { expanded = false }, Modifier.width(292.dp).heightIn(max = 288.dp),
                                shape = RoundedCornerShape(18.dp), containerColor = c.bgLayer2) {
                                v.models.forEachIndexed { j, m -> key(m.id) {
                                    fun update(next: FunctionChoice, dest: Int = j) = replace(v.copy(models = v.models.move(j, dest, next)))
                                    Row(Modifier.fillMaxWidth().height(48.dp).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Grip(m.name, j, v.models.size, 48.dp, editable) { update(m, it) }
                                        Row(Modifier.weight(1f).fillMaxHeight().clickable(enabled = editable) { update(m.copy(on = true), 0); expanded = false },
                                            verticalAlignment = Alignment.CenterVertically) {
                                            Text(m.name, Modifier.weight(1f), style = DshType.s14, color = if (m.on) c.labelPrimary else c.labelTertiary,
                                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            if (m.id == v.first?.id) Text(stringResource(R.string.fr_preferred), Modifier.padding(horizontal = 5.dp),
                                                style = DshType.xs13m, color = c.selectionAccent)
                                        }
                                        Box(Modifier.semantics { contentDescription = m.name }) { DSwitch(m.on, { update(m.copy(on = it)) }, editable) }
                                    }
                                } }
                            }
                        }
                        Box(Modifier.semantics { contentDescription = v.name }) { DSwitch(v.on, { replace(v.enabled(it)) }, editable) }
                    }
                } }
                extra()
            }
            Text(stringResource(R.string.fr_hint), Modifier.align(Alignment.CenterHorizontally).padding(vertical = 10.dp),
                color = c.labelTertiary, style = DshType.xs13)
        }
    }
}

@Composable
private fun Grip(name: String, index: Int, count: Int, height: Dp, enabled: Boolean, move: (Int) -> Unit) {
    val color = Dsh.colors.labelTertiary
    val up = stringResource(R.string.fr_up)
    val down = stringResource(R.string.fr_down)
    val current by rememberUpdatedState(index)
    val relocate by rememberUpdatedState(move)
    Canvas(Modifier.width(32.dp).fillMaxHeight().semantics {
        contentDescription = name
        if (enabled) customActions = buildList {
            if (index > 0) add(CustomAccessibilityAction(up) { move(index - 1); true })
            if (index + 1 < count) add(CustomAccessibilityAction(down) { move(index + 1); true })
        }
    }.pointerInput(count, enabled) {
        if (!enabled) return@pointerInput
        val step = height.toPx()
        var distance = 0f
        var start = 0
        detectDragGesturesAfterLongPress(onDragStart = { start = current; distance = 0f }) { event, delta ->
            event.consume()
            distance += delta.y
            val target = (start + kotlin.math.round(distance / step).toInt()).coerceIn(0, count - 1)
            if (target != current) relocate(target)
        }
    }) {
        for (x in listOf(-3, 3)) for (y in listOf(-6, 0, 6)) drawCircle(color, 1.5.dp.toPx(), center + Offset(x.dp.toPx(), y.dp.toPx()))
    }
}
