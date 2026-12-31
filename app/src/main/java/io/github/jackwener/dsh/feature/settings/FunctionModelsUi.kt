package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import kotlin.math.roundToInt
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET
import io.github.jackwener.dsh.core.provider.ReasoningLevel
import io.github.jackwener.dsh.core.session.SessionTitles
import io.github.jackwener.dsh.nav.MagpieRoute
import io.github.jackwener.dsh.nav.Route
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class FunctionModelGroup(val title: Int, val icon: Int) {
    Chat(R.string.fr_chat, R.drawable.dsw_data_outline),
    Search(R.string.search_settings_title, R.drawable.dsw_search_outline),
    Vision(R.string.fr_vision, R.drawable.dsw_browse_outline),
    Image(R.string.fr_image, R.drawable.dsw_apps_add_outline),
    Video(R.string.fr_video, R.drawable.dsw_play_outline),
    Subagent(R.string.subagent_model, R.drawable.dsw_users_outline),
    Compress(R.string.function_compaction, R.drawable.dsw_context_injection_outline),
    Title(R.string.title_group, R.drawable.dsw_edit_outline);
    val id get() = name.lowercase()
    val media get() = this == Vision || this == Image || this == Video
}

private fun JSONObject.catalogPlan(kind: String): FunctionPlan? {
    val route = optJSONObject("features")?.optJSONObject(kind) ?: return null
    val config = JSONObject(route.toString())
    config.remove("disabled")
    val plan = FunctionPlan.decode(config.toString()) ?: return null
    val rows = optJSONArray("providers") ?: return null
    val providers = List(rows.length()) { rows.getJSONObject(it) }.associateBy { it.getString("id") }
    return plan.copy(enabled = !route.optBoolean("disabled") && plan.preferred?.id?.let { it != "group" } == true, vendors = plan.vendors.filterNot { it.id == "group" }.map { v ->
        val p = providers[v.id]
        v.copy(name = p?.optString("name").orEmpty().ifBlank { v.id },
            icon = p?.optString("iconData").orEmpty().ifBlank { "builtin:${p?.optString("icon").orEmpty()}" })
    })
}

private enum class RouteStatus(val label: Int) {
    Ready(R.string.fr_state_ready), Configured(R.string.fr_state_configured),
    Stopped(R.string.fr_state_stopped), Starting(R.string.fr_state_starting),
    Syncing(R.string.fr_state_syncing), Disabled(R.string.fr_state_disabled),
    Missing(R.string.fr_state_missing), Unavailable(R.string.fr_state_unavailable), Loading(R.string.fr_state_loading)
}

private fun routeStatus(kind: FunctionModelGroup, plan: FunctionPlan?, state: MagpieUiState,
                        engine: EngineState, registered: Boolean?): RouteStatus {
    if (kind.media && state.error != null) return RouteStatus.Unavailable
    if (plan == null) return if (state.loading || state.snapshot == null) RouteStatus.Loading else RouteStatus.Unavailable
    if (kind.media && state.snapshot?.optJSONObject("features")?.optJSONObject(kind.id)?.optBoolean("disabled") == true)
        return RouteStatus.Disabled
    if (plan.vendors.isEmpty()) return if (state.loading) RouteStatus.Loading else RouteStatus.Missing
    if (kind == FunctionModelGroup.Subagent && plan.strategy == MODEL_DECIDES) return RouteStatus.Configured
    if (!plan.enabled) return RouteStatus.Disabled
    if (plan.first == null) return RouteStatus.Missing
    if (!kind.generated) return RouteStatus.Configured
    return when (engine) {
        EngineState.Stopped -> RouteStatus.Stopped
        EngineState.Starting -> RouteStatus.Starting
        is EngineState.Failed -> RouteStatus.Unavailable
        EngineState.Ready -> when (registered) {
            true -> RouteStatus.Ready
            false -> RouteStatus.Unavailable
            null -> RouteStatus.Syncing
        }
    }
}

@Composable
private fun functionStatusTint(status: RouteStatus): androidx.compose.ui.graphics.Color {
    val c = Dsh.colors
    return when (status) {
        RouteStatus.Configured, RouteStatus.Ready -> c.success
        RouteStatus.Unavailable -> c.error
        RouteStatus.Missing, RouteStatus.Starting, RouteStatus.Syncing -> c.warnLabel
        else -> c.labelTertiary
    }
}

@Composable
internal fun FunctionModelsSection(vm: SettingsViewModel, onAddProvider: () -> Unit, open: (Route) -> Unit, initialGroup: FunctionModelGroup? = null) {
    val st by vm.settings.collectAsStateWithLifecycle()
    val searchVm: SearchSettingsViewModel = hiltViewModel()
    val search by searchVm.settings.collectAsStateWithLifecycle()
    val native by vm.nativeDeepSeekAvailable.collectAsStateWithLifecycle(initialValue = false)
    val engineState by vm.engineState.collectAsStateWithLifecycle()
    val imageTool by vm.imageTool.collectAsStateWithLifecycle()
    val videoTool by vm.videoTool.collectAsStateWithLifecycle()
    val service: MagpieSettingsViewModel = hiltViewModel()
    val state by service.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(service) { service.refresh(); onPauseOrDispose {} }
    var active by remember(initialGroup) { mutableStateOf(initialGroup) }
    val scope = rememberCoroutineScope()
    val current = stringResource(R.string.fr_current)
    val follow = stringResource(R.string.title_model_follow)
    val newChat = stringResource(R.string.sugar_new_conversation)
    val recent = stringResource(R.string.fr_recent)
    val plans = remember(st, native, state.snapshot, current, recent, follow, newChat) {
        FunctionModelGroup.entries.associateWith { kind ->
            when (kind) {
                FunctionModelGroup.Subagent -> st.subagentPlan(follow)
                FunctionModelGroup.Chat -> st.textPlan(kind.id, native, newChat, recent)
                FunctionModelGroup.Title, FunctionModelGroup.Compress -> st.textPlan(kind.id, native, current, follow)
                else -> state.snapshot?.catalogPlan(kind.id)
            }
        }
    }
    val resolvedChat = remember(plans, st.lastConversationProvider, st.lastConversationModel) {
        defaultChatLabel(plans[FunctionModelGroup.Chat], st.lastConversationProvider, st.lastConversationModel)
    }
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val groups = listOf(
            0 to listOf(FunctionModelGroup.Chat), R.string.fr_assist to listOf(FunctionModelGroup.Title, FunctionModelGroup.Compress, FunctionModelGroup.Subagent),
                R.string.fr_extend to listOf(FunctionModelGroup.Vision, FunctionModelGroup.Search), R.string.fr_generate to listOf(FunctionModelGroup.Image, FunctionModelGroup.Video)
        )
        groups.forEach { (label, section) ->
            if (label != 0) Text(stringResource(label), Modifier.padding(start = 14.dp, top = 8.dp),
                style = DshType.xs13m, color = Dsh.colors.labelSecondary)
            CapabilityGroup {
                section.forEachIndexed { index, kind ->
                    val plan = plans[kind]
                    val top = plan?.first
                    val status = if (kind == FunctionModelGroup.Search) {
                        if (search.enabled) RouteStatus.Configured else RouteStatus.Disabled
                    } else routeStatus(kind, plan, state, engineState,
                        if (kind == FunctionModelGroup.Image) imageTool else videoTool)
                    val isChat = kind == FunctionModelGroup.Chat
                    val isAgent = kind == FunctionModelGroup.Subagent
                    val follows = top?.id == FunctionPlan.FOLLOW || plan?.preferChat == true
                    val linked = !isChat && !isAgent && follows && status == RouteStatus.Configured
                    val summary = when {
                        kind == FunctionModelGroup.Search -> if (search.enabled)
                            stringResource(R.string.cap_search_count, search.maxResults) else stringResource(R.string.fr_built)
                        status == RouteStatus.Disabled -> plan?.preferred?.first?.name
                        status == RouteStatus.Loading -> null
                        plan == null -> stringResource(if (state.loading) R.string.fr_loading else R.string.function_model_unavailable)
                        isAgent -> delegationSummary(plan, plan.delegationTarget())
                        isChat -> resolvedChat?.name ?: top?.first?.name ?: stringResource(R.string.sugar_select_model)
                        linked -> resolvedChat?.name ?: stringResource(R.string.title_model_follow)
                        top == null -> stringResource(if (plan.vendors.isEmpty()) R.string.fr_missing else R.string.fr_none)
                        kind == FunctionModelGroup.Vision && plan.preferNative -> stringResource(R.string.prefer_native)
                        kind == FunctionModelGroup.Vision -> stringResource(R.string.cap_vision_fallback, top.first!!.name)
                        top.id.startsWith("@") -> top.name
                        else -> top.first!!.name
                    }
                    val extra = if (plan?.auto == true && plan.enabled && !isChat && !isAgent && !kind.generated)
                        (plan.vendors.sumOf { v -> if (v.on) v.models.count { it.on } else 0 } - 1).coerceAtLeast(0) else 0
                    val statusLabel = when {
                        !isChat || status != RouteStatus.Configured -> stringResource(status.label)
                        follows -> stringResource(R.string.cap_last)
                        else -> newChat
                    }
                    CapabilityEntry(kind, summary, statusLabel, functionStatusTint(status), index > 0,
                        resolvedChat, linked, extra, status == RouteStatus.Disabled, onClick = { active = kind })
                }
            }
        }
        MagpieStatus(state, service::refresh)
    }
    val stats = remember(state.snapshot) {
        val entries = state.snapshot?.optJSONArray("entries")
        buildMap {
            for (i in 0 until (entries?.length() ?: 0)) {
                val item = entries!!.getJSONObject(i)
                put(item.getString("id"), RouteStat(item.optBoolean("free"),
                    item.optDouble("cost").takeIf { it.isFinite() }, item.optDouble("latency").takeIf { it > 0 }))
            }
        }
    }
    val kind = active
    if (kind == FunctionModelGroup.Search) {
        var failed by remember { mutableStateOf(false) }
        SettingsPanel(stringResource(kind.title), { active = null }) {
            SaveWarning(failed)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                SettingsRow(stringResource(R.string.fr_built), divider = false) {
                    DSwitch(search.enabled, {
                        failed = false
                        searchVm.setEnabled(it) { failed = true }
                    }, !searchVm.busy)
                }
                Row(Modifier.fillMaxWidth().background(Dsh.colors.bgLayer1, androidx.compose.foundation.shape.RoundedCornerShape(18.dp)).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.cap_count), Modifier.weight(1f), style = DshType.xs13m)
                    fun adjust(delta: Int) {
                        failed = false
                        searchVm.setMaxResults((search.maxResults + delta).coerceIn(1, 20)) { failed = true }
                    }
                    TextButton(enabled = search.enabled && !searchVm.busy && search.maxResults > 1,
                        onClick = { adjust(-1) }, modifier = Modifier.semantics { contentDescription = "减少条数" }) { Text("−") }
                    Text(search.maxResults.toString(), style = DshType.base16m)
                    TextButton(enabled = search.enabled && !searchVm.busy && search.maxResults < 20,
                        onClick = { adjust(1) }, modifier = Modifier.semantics { contentDescription = "增加条数" }) { Text("+") }
                }
                if (failed) Text(stringResource(R.string.fr_failed), color = MaterialTheme.colorScheme.error)
            }
        }
    } else if (kind != null && plans[kind] != null) key(kind) {
        val original = plans.getValue(kind)!!
        val live = when {
            kind.generated -> original.copy(auto = false, strategy = "fixed")
            kind == FunctionModelGroup.Title || kind == FunctionModelGroup.Compress -> original.copy(preferChat = false)
            else -> original
        }
        var edits by remember { mutableStateOf<FunctionPlan?>(null) }
        val draft = remember(live, edits) { edits?.merge(live.vendors) ?: live }
        val selected = draft.preferred?.let { it.id to it.first!!.id }
        var effort by remember(selected, st.titleEffort) { mutableStateOf(st.titleEffort.takeIf {
            selected == live.preferred?.let { v -> v.id to v.first!!.id }
        }) }
        var busy by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        val saving = busy || state.working
        val feedback = rememberFeedback()
        val saved = stringResource(R.string.saved)
        fun save(then: () -> Unit) {
            if (busy || state.working) return
            if (edits == null && (kind != FunctionModelGroup.Title || effort == st.titleEffort)) {
                then()
                return
            }
            if (kind.media) {
                val target = if (kind.generated) {
                    val chosen = draft.preferred
                    val rows = draft.rows()
                    draft.arranged(rows, rows.filter { it.vendor.id == chosen?.id && it.model.id == chosen?.first?.id }
                        .map { it.key }.toSet(), stats)
                } else draft
                service.saveFunction(kind.id, JSONObject(target.encodeMedia())) { then(); feedback.show(saved) }
            }
            else {
                busy = true
                failed = false
                scope.launch {
                    try {
                        vm.saveFunction(kind.id, draft, effort)
                        then()
                        feedback.show(saved)
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { failed = true } finally { busy = false }
                }
            }
        }
        if (kind == FunctionModelGroup.Subagent) {
            DelegationModelSheet(live, live.delegationTarget(), live.preferred?.first?.id,
                false, saving, failed, { active = null }, fallbackChat = resolvedChat) { target, owner ->
                if (!busy && target != null) {
                    busy = true
                    failed = false
                    scope.launch {
                        try {
                            vm.saveFunction(kind.id, live.withDelegation(target, owner), null)
                        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                        catch (_: Exception) { failed = true } finally { busy = false }
                    }
                }
            }
        } else if (kind == FunctionModelGroup.Chat) {
            SubagentPicker(live.copy(vendors = live.vendors.sortedByDescending { it.id == FunctionPlan.FOLLOW }),
                selected, saving, failed, { active = null }, title = R.string.cap_new_chat_model) { vendor, model ->
                val choice = FunctionPlan(false, listOf(vendor.copy(on = true, models = listOf(model.copy(on = true)))))
                busy = true
                failed = false
                scope.launch {
                    try {
                        vm.saveFunction(kind.id, choice, null)
                        active = null
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { failed = true } finally { busy = false }
                }
            }
        } else FunctionSheet(kind, draft, stats,
            when {
                kind.media -> null
                st.followLastConversationModel -> st.lastConversationModel?.let { st.lastConversationProvider.orEmpty() to it }
                else -> st.provider to st.model
            }, { if (!busy && !state.working) edits = it }, saving, if (failed) R.string.fr_failed else state.error,
            { if (draft.enabled && draft.first == null) active = null else save { active = null } }, effortControl = {
            if (kind == FunctionModelGroup.Title && selected != null && draft.enabled) {
                val fixed = selected.takeUnless { draft.preferChat || it.first == FunctionPlan.FOLLOW }
                TitleEffort(st.copy(titleProvider = fixed?.first, titleModel = fixed?.second, titleEffort = effort), !saving) { effort = it }
            }
        }) {
            if (draft.vendors.isEmpty()) TextButton(enabled = !saving, onClick = { active = null; onAddProvider() }) { Text(stringResource(R.string.prov_add)) }
            if (kind == FunctionModelGroup.Image && draft.first != null) TextButton(enabled = !saving, onClick = {
                save { active = null; open(MagpieRoute(MagpiePageKind.Preview.name)) }
            }) { Text(stringResource(R.string.magpie_preview)) }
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
        SettingsRow(stringResource(R.string.title_effort), label(effort, levels.firstOrNull { it.id == effort }?.name ?: effort),
            onClick = if (enabled) ({ menu = true }) else null, divider = false) { Chevron(open = menu) }
        DMenu(menu, { menu = false }) {
            levels.forEach { level -> MenuItem(label(level.id, level.name), {
                menu = false; select(level.id.takeUnless { it == SessionTitles.LOWEST })
            }, selected = level.id == effort) }
        }
    }
}

@Composable
private fun SaveWarning(failed: Boolean) {
    val host = rememberFeedback()
    val message = stringResource(R.string.fr_failed)
    LaunchedEffect(failed) { if (failed) host.show(message, error = true) }
}

@Composable
private fun ModelSearch(query: String, change: (String) -> Unit) {
    SettingsSearch(query, Modifier.padding(vertical = 6.dp), hintId = R.string.search_models) { change(it.take(120)) }
}

@Composable
private fun modelRowHeight() = with(LocalDensity.current) {
    maxOf(64.dp, DshType.s14m.lineHeight.toDp() + DshType.xs13.lineHeight.toDp() + 16.dp)
}

@Composable
private fun ModelOption(
    vendor: FunctionVendor, model: FunctionChoice, checked: Boolean, enabled: Boolean,
    modifier: Modifier, multiple: Boolean = false, rank: Int? = null, free: Boolean = false,
    choose: () -> Unit,
) {
    val c = Dsh.colors
    val source = remember { MutableInteractionSource() }
    val selection = if (multiple) Modifier.toggleable(checked, source, null, enabled, Role.Checkbox) { choose() }
        else Modifier.selectable(checked, source, null, enabled, Role.RadioButton, choose)
    Row(modifier.pressMotion(source, Radius.md, .992f).clip(Radius.md).then(selection),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
            if (vendor.id.startsWith("@")) DIcon(R.drawable.dsw_link_outline, size = 22.dp, tint = c.actionInk)
            else ProviderMark(vendor.icon, vendor.name, 30.dp)
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(if (rank == null) model.name else "$rank. ${model.name}", style = DshType.s14m,
                color = if (enabled) c.labelPrimary else c.labelSecondary,
                maxLines = if (rank == null) 2 else 1, overflow = TextOverflow.Ellipsis)
            val subtitle = vendor.name.takeUnless { it == model.name && vendor.id.startsWith("@") }.orEmpty()
            if (subtitle.isNotBlank() || free) Text(subtitle + if (free) " · " + stringResource(R.string.fr_zero) else "",
                color = c.labelSecondary, style = DshType.xs13, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
            if (multiple) DCheckbox(checked, null, enabled = enabled) else DRadioButton(checked, null, enabled = enabled)
        }
    }
}

@Composable
internal fun SubagentPicker(plan: FunctionPlan, selected: Pair<String, String>?, busy: Boolean, failed: Boolean,
                           dismiss: () -> Unit, title: Int = R.string.subagent_model,
                           showModels: Boolean = true, session: Boolean = false, controls: (@Composable () -> Unit)? = null,
    choose: (FunctionVendor, FunctionChoice) -> Unit) {
    var query by remember { mutableStateOf("") }
    val options = remember(plan, query) {
        plan.vendors.flatMap { vendor -> vendor.models.map { vendor to it } }.filter { (vendor, model) ->
            "${vendor.name} ${model.name} ${model.id}".contains(query.trim(), ignoreCase = true)
        }
    }
    val close = { if (!busy) dismiss() }
    @Composable fun Picker(body: Modifier) {
        Column(body) {
            if (!session) SaveWarning(failed)
            if (session) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(title), Modifier.weight(1f).padding(vertical = 12.dp), style = DshType.base16m)
            }
            controls?.invoke()
            if (!showModels) {
                if (failed) Text(stringResource(R.string.fr_failed), color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(16.dp))
                return@Column
            }
            ModelSearch(query) { query = it }
            if (failed || selected == null) Text(stringResource(if (failed) R.string.fr_failed else if (title == R.string.cap_new_chat_model) R.string.sugar_select_model else R.string.function_model_unavailable),
                color = MaterialTheme.colorScheme.error, style = DshType.xs13)
            if (options.isEmpty()) Text(stringResource(R.string.search_models_none), Modifier.padding(vertical = 8.dp),
                style = DshType.xs13, color = Dsh.colors.labelSecondary)
            val height = modelRowHeight()
            LazyColumn(Modifier.weight(1f, fill = false).selectableGroup()) {
                items(options.size) { index ->
                    val (vendor, model) = options[index]
                    ModelOption(vendor, model, selected == (vendor.id to model.id), !busy,
                        Modifier.fillMaxWidth().heightIn(min = height).padding(start = 8.dp)) { choose(vendor, model) }
                }
            }
        }
    }
    if (session) CapabilitySheet(close) { Picker(it.padding(horizontal = 16.dp)) }
    else SettingsWindow(close, stringResource(title)) { Picker(Modifier.fillMaxWidth()) }
}

private val FunctionModelGroup.generated get() = this == FunctionModelGroup.Video || this == FunctionModelGroup.Image
private fun policyLabel(policy: String) = when (policy) {
    "free" -> R.string.fr_free
    "cheap" -> R.string.fr_cheap
    "fast" -> R.string.fr_fast
    "fixed" -> R.string.fr_fixed
    else -> R.string.fr_order
}

@Composable
private fun FunctionSheet(
    kind: FunctionModelGroup, plan: FunctionPlan, stats: Map<String, RouteStat>, currentChat: Pair<String, String>?,
    change: (FunctionPlan) -> Unit, busy: Boolean, error: Int?, dismiss: () -> Unit,
    effortControl: @Composable () -> Unit, extra: @Composable () -> Unit,
) {
    val c = Dsh.colors
    val rows = remember(plan, stats) { plan.sortedRows(plan.rows(), stats) }
    var restorePolicy by remember(kind) { mutableStateOf<String?>(null) }
    val chosen = remember(plan) {
        val top = plan.preferred
        rows.filter { if (plan.auto) it.checked else it.vendor.id == top?.id && it.model.id == top?.first?.id }
            .map { it.key }.toSet()
    }
    val canDisable = kind.media || kind == FunctionModelGroup.Title
    val editable = !busy && plan.enabled
    val vision = kind == FunctionModelGroup.Vision
    var query by remember { mutableStateOf("") }
    val visible = remember(rows, query, plan.freeOnly, stats) {
        val candidates = if (plan.freeOnly) rows.filter { stats[it.model.id]?.free == true } else rows
        if (query.isBlank()) candidates else candidates.filter {
            "${it.vendor.name} ${it.model.name} ${it.model.id}".contains(query.trim(), true)
        }
    }
    fun apply(next: FunctionPlan = plan, list: List<FunctionRow> = rows, selection: Set<String> = chosen) {
        change(next.arranged(list, selection, stats))
    }
    val listState = rememberLazyListState()
    val feedback = LocalHapticFeedback.current
    val height = modelRowHeight()
    val step = with(LocalDensity.current) { height.roundToPx() }
    var source by remember(visible) { mutableIntStateOf(-1) }
    var travel by remember { mutableFloatStateOf(0f) }
    var finger by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(source) {
        if (source < 0) return@LaunchedEffect
        while (source >= 0) {
            withFrameNanos { }
            val bottom = listState.layoutInfo.viewportEndOffset
            val amount = when {
                finger < step * .45f -> -step * .085f
                finger > bottom - step * .45f -> step * .085f
                else -> 0f
            }
            if (amount != 0f) travel += listState.scrollBy(amount)
        }
    }
    val slot = if (source < 0) -1 else (source + .5f + travel / step).roundToInt().coerceIn(0, visible.size)
    val dest = if (slot > source) slot - 1 else slot
    val up = stringResource(R.string.fr_up)
    val down = stringResource(R.string.fr_down)
    fun move(from: Int, to: Int) {
        if (from !in visible.indices || to !in visible.indices || from == to) return
        val manual = if (plan.policy in setOf("free", "cheap", "fast")) {
            restorePolicy = plan.policy
            plan.copy(strategy = "order")
        } else plan
        apply(manual, rows.moveVisible(visible, from, to))
    }
    val title = stringResource(kind.title)
    SettingsWindow({ if (!busy && source < 0) dismiss() }, title, actions = {
        if (plan.enabled && !kind.generated) SettingsHelp(stringResource(R.string.fr_help)) {
            if (vision && plan.preferNative) Text(stringResource(R.string.fr_native_hint))
            val note = when {
                plan.freeOnly -> R.string.fr_free_only
                plan.policy == "cheap" -> R.string.fr_price_note
                plan.policy == "fast" -> R.string.fr_speed_note
                plan.policy == "free" -> R.string.fr_free_note
                else -> null
            }
            if (note != null) Text(stringResource(note))
            Text(stringResource(R.string.fr_hint))
        }
        if (canDisable) NamedSwitch(title, plan.enabled, !busy) { change(plan.copy(enabled = it)) }
    }) {
        Column(Modifier.fillMaxWidth()) {
            SaveWarning(error != null)
            if (error != null) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
            val count = if (plan.enabled) visible.size else 0
            val sortable = editable && count > 1
            val latestMove by rememberUpdatedState<(Int, Int) -> Unit> { from, to -> move(from, to) }
            LazyColumn(Modifier.weight(1f, fill = false).pointerInput(sortable, visible, step) {
                if (sortable) detectDragGesturesAfterLongPress(
                    onDragStart = { point ->
                        val index = listState.layoutInfo.visibleItemsInfo.firstOrNull {
                            point.y >= it.offset && point.y < it.offset + it.size
                        }?.index?.minus(1) // The controls occupy the first list item.
                        if (point.x <= 44.dp.toPx() && index != null && index in 0 until count) {
                            travel = 0f
                            finger = point.y
                            source = index
                            feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    }, onDragCancel = { source = -1 }, onDragEnd = {
                        val from = source
                        source = -1
                        if (from >= 0) {
                            val gap = (from + .5f + travel / step).roundToInt().coerceIn(0, count)
                            latestMove(from, if (gap > from) gap - 1 else gap)
                        }
                    }) { event, delta ->
                        if (source >= 0) {
                            event.consume()
                            finger = event.position.y
                            travel += delta.y
                        }
                    }
            }.drawWithContent {
                drawContent()
                if (source >= 0 && source != dest) {
                    val anchor = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index in 1..count }
                        ?: return@drawWithContent
                    val y = (anchor.offset + (slot + 1 - anchor.index) * step).toFloat().coerceIn(0f, size.height)
                    val left = Offset(7.dp.toPx(), y)
                    val right = Offset(size.width - left.x, y)
                    val accent = c.selectionAccent
                    for (width in 10 downTo 4 step 3) drawLine(accent.copy(alpha = .13f), left, right, width.dp.toPx())
                    drawLine(accent, left, right, 3.dp.toPx())
                    drawCircle(accent, 4.dp.toPx(), left)
                    drawCircle(accent, 4.dp.toPx(), right)
                }
            }, state = listState, userScrollEnabled = source < 0) {
                item {
                    if (plan.enabled) Column(Modifier.fillMaxWidth()) {
                        if (!kind.generated) {
                            CapabilityPolicies(plan.policy, editable, { stringResource(policyLabel(it)) }) { policy ->
                                val current = plan.preferred
                                val selection = if (policy == "fixed") rows.filter {
                                    it.vendor.id == current?.id && it.model.id == current?.first?.id
                                }.map { it.key }.toSet() else chosen
                                restorePolicy = null
                                val next = plan.copy(strategy = policy, auto = policy != "fixed")
                                apply(next, next.sortedRows(rows, stats), selection)
                            }
                            restorePolicy?.let { policy ->
                                TextButton(enabled = editable, onClick = {
                                    val next = plan.copy(strategy = policy, auto = true)
                                    apply(next, next.sortedRows(rows, stats))
                                    restorePolicy = null
                                }) { Text(stringResource(R.string.cap_restore_order)) }
                            }
                            effortControl()
                            if (vision) CapabilitySwitch(stringResource(R.string.prefer_native), plan.preferNative, editable) {
                                change(plan.copy(preferNative = it))
                            }
                            CapabilitySwitch(stringResource(R.string.cap_only_free), plan.freeOnly, editable) {
                                apply(plan.copy(freeOnly = it))
                            }
                        }
                        if (kind == FunctionModelGroup.Video) {
                            Text(stringResource(R.string.video_billing_note), color = c.labelSecondary, style = DshType.xs13)
                        }
                        if (rows.size > 8) ModelSearch(query) { query = it }
                        val message = when {
                            visible.isEmpty() && query.isNotBlank() -> R.string.search_models_none
                            visible.isEmpty() && plan.freeOnly -> R.string.cap_no_free
                            visible.isEmpty() -> R.string.fr_missing
                            chosen.isEmpty() -> R.string.cap_keep_previous
                            else -> null
                        }
                        if (message != null) Text(stringResource(message), Modifier.padding(vertical = 8.dp),
                            style = DshType.xs13, color = c.labelSecondary)
                    }
                }
                items(count, key = { visible[it].key }) { i ->
                    val item = visible[i]
                    val v = item.vendor
                    val m = item.model
                    val checked = item.key in chosen
                    val stat = stats[m.id]
                    val available = editable && (!plan.freeOnly || stat?.free == true)
                    val lifted = source == i
                    val currentMove by rememberUpdatedState<(Int) -> Unit> { move(i, it) }
                    Row(Modifier.fillMaxWidth().height(height).zIndex(if (lifted) 2f else 0f)
                        .graphicsLayer {
                            translationY = if (lifted) travel else 0f
                            shadowElevation = if (lifted) 7.dp.toPx() else 0f
                            shape = Radius.md
                        }.then(if (lifted) Modifier.background(c.bgLayer2, Radius.md) else Modifier),
                        verticalAlignment = Alignment.CenterVertically) {
                        Canvas(Modifier.width(44.dp).fillMaxHeight().alpha(if (sortable) 1f else .3f)
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown || !sortable) false
                            else when {
                                event.key == Key.Escape && source >= 0 -> { source = -1; true }
                                event.key == Key.DirectionUp && i > 0 -> { currentMove(i - 1); true }
                                event.key == Key.DirectionDown && i + 1 < count -> { currentMove(i + 1); true }
                                else -> false
                            }
                        }.focusable(enabled = sortable).semantics {
                            contentDescription = m.name
                            if (sortable) customActions = buildList {
                                if (i > 0) add(CustomAccessibilityAction(up) { currentMove(i - 1); true })
                                if (i < count - 1) add(CustomAccessibilityAction(down) { currentMove(i + 1); true })
                            }
                        }) {
                            for (x in listOf(-3, 3)) for (y in listOf(-6, 0, 6))
                                drawCircle(if (lifted) c.selectionAccent else c.labelTertiary, 1.7.dp.toPx(), center + Offset(x.dp.toPx(), y.dp.toPx()))
                        }
                        ModelOption(v, m, checked, available, Modifier.weight(1f).fillMaxHeight(),
                            multiple = plan.auto, rank = i + 1, free = stat?.free == true) {
                            apply(selection = plan.toggleTarget(rows, chosen, item, currentChat))
                        }
                    }
                }
                item { extra() }
            }
        }
    }
}


@Composable
internal fun delegationSummary(plan: FunctionPlan, target: String?): String = when (target) {
    MODEL_DECIDES -> stringResource(R.string.cap_decide)
    FunctionPlan.FOLLOW -> stringResource(R.string.cap_force) + " · " + stringResource(R.string.title_model_follow)
    else -> plan.vendors.asSequence().flatMap { it.models.asSequence() }.find { it.id == target }
        ?.let { stringResource(R.string.cap_force) + " · " + it.name } ?: stringResource(R.string.function_model_unavailable)
}

@Composable
internal fun DelegationModelSheet(
    plan: FunctionPlan, target: String?, previous: String?, session: Boolean,
    busy: Boolean, failed: Boolean, dismiss: () -> Unit, fallbackChat: DefaultChatLabel? = null, save: (String?, String?) -> Unit
) {
    val inherit = session && target == null
    val forced = !inherit && target != MODEL_DECIDES
    val selected = plan.vendors.firstOrNull { v -> v.models.any { it.id == target } }
    val last = previous?.takeIf { id -> plan.vendors.any { v -> v.models.any { it.id == id } } }
        ?: FunctionPlan.FOLLOW
    SubagentPicker(plan, selected?.let { it.id to requireNotNull(target) }, busy, failed, dismiss,
        showModels = forced, session = session, controls = {
            val modes = buildList {
                if (session) add(stringResource(R.string.session_subagent_default))
                add(stringResource(R.string.cap_decide))
                add(stringResource(R.string.cap_force))
            }
            val offset = if (session) 1 else 0
            CapabilityChoices(modes, when { inherit -> 0; forced -> offset + 1; else -> offset }, !busy,
                Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                when (it - offset) {
                    -1 -> save(null, null)
                    0 -> save(MODEL_DECIDES, null)
                    else -> save(last, null)
                }
            }
            if (inherit) CapabilityRoute(delegationSummary(plan, plan.delegationTarget()))
            else if (!forced && fallbackChat != null) CapabilityRoute(stringResource(R.string.cap_unspecified), fallbackChat)
        }) { vendor, model -> save(model.id, vendor.id) }
}
