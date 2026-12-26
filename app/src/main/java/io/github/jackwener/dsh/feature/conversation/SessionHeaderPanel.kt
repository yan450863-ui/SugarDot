package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import io.github.jackwener.dsh.core.mainchat.RecordKind
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.data.subagentPlan
import io.github.jackwener.dsh.core.data.FunctionChoice
import io.github.jackwener.dsh.core.data.FunctionVendor
import io.github.jackwener.dsh.feature.settings.SubagentPicker
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.magpie.MAGPIE_GROUP_PROVIDER
import io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.isNativeDeepSeek
import io.github.jackwener.dsh.core.provider.nativeDeepSeekProvider
import io.github.jackwener.dsh.core.provider.BalanceSource
import io.github.jackwener.dsh.core.provider.BalanceType
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.s
import io.github.jackwener.dsh.core.session.o
import io.github.jackwener.dsh.feature.settings.MagpieSettingsViewModel
import io.github.jackwener.dsh.feature.settings.ProviderBalanceViewModel
import io.github.jackwener.dsh.feature.settings.RoutedProviderBalanceViewModel
import io.github.jackwener.dsh.feature.settings.ProviderBalanceSettings
import io.github.jackwener.dsh.feature.settings.SettingsSection
import io.github.jackwener.dsh.feature.sessiondetails.AgentExportModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class ContextMeter(val tokens: Long, window: Long) {
    val fraction = (tokens.toFloat() / window.coerceAtLeast(1)).coerceIn(0f, 1f)
    val percent = (fraction * 100).toInt().coerceAtLeast(if (tokens > 0) 1 else 0)
}

internal fun planDraft(text: String, enabled: Boolean): String = if (enabled) {
    "/plan " + text.removePrefix("/goal ").removePrefix("/plan ")
} else text.removePrefix("/plan ")

@Composable
internal fun SessionHeaderPanel(
    vm: HomeViewModel, title: String, live: SessionLive, conversation: Conversation?,
    onMenu: () -> Unit, onSettings: (String?) -> Unit, openBrowser: (() -> Unit)?,
) {
    val model by vm.model.collectAsStateWithLifecycle()
    val remote by vm.remote.collectAsStateWithLifecycle()
    val local = live.hostId == null
    val meter = ContextMeter(conversation?.contextTokens ?: 0L, model.choice.contextWindow)
    ChatTopBar(title, onMenu, trailing = {
        if (conversation != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(1.dp))
                ControlPopup(vm, live, meter, HeaderPage.Permission) { open ->
                    HeaderStatus(stringResource(R.string.sugar_current_permission, stringResource(sugarPermissionLabel(live.preset))), open) {
                        SugarShield(live.preset)
                    }
                }
                if (local) {
                    Spacer(Modifier.width(1.dp))
                    ControlPopup(vm, live, meter, HeaderPage.Context) { open ->
                        HeaderStatus(stringResource(R.string.sugar_context_percent, meter.percent), open) {
                            SugarContextRing(meter.fraction, meter.percent, 21.dp)
                        }
                    }
                }
            }
        }
    }) {
        if (openBrowser != null) IconBtn(R.drawable.dsw_globe_outline, openBrowser, size = 48.dp,
            iconSize = 20.dp, contentDescription = stringResource(R.string.browser_title))
        else remote?.let {
            Box(Modifier.widthIn(max = 96.dp)) {
                RemoteBadge(it, vm::disconnectRemote, vm::connectRemote) { onSettings(SettingsSection.Remote.name) }
            }
        }
    }
}

@Composable
private fun HeaderStatus(label: String, open: () -> Unit, icon: @Composable () -> Unit) {
    Box(Modifier.size(48.dp).semantics { contentDescription = label }
        .pressable(open, CircleShape, onClickLabel = label), contentAlignment = Alignment.Center) { icon() }
}

@Composable
private fun ControlPopup(vm: HomeViewModel, live: SessionLive, meter: ContextMeter, target: HeaderPage,
    details: (() -> Unit)? = null, anchor: @Composable (() -> Unit) -> Unit) {
    var page by remember(live.sessionId, target) { mutableStateOf<HeaderPage?>(null) }
    Box {
        anchor { page = target }
        DMenu(page != null, { page = null }, Modifier.width(296.dp)) {
            val model by vm.model.collectAsStateWithLifecycle()
            val choice = model.choice
            val summary = choice.provider?.let {
                stringResource(R.string.sugar_model_with_provider, it.name, it.modelNames[choice.model] ?: modelLabel(choice.model))
            } ?: modelLabel(choice.model)
            SessionControlCard(page ?: target, live.preset, { vm.setPreset(it) }, live.hostId == null,
                choice, meter, summary, { page = it }, { page = null })
            if (target == HeaderPage.Context) {
                Text(stringResource(R.string.header_remaining, Fmt.tokens((choice.contextWindow - meter.tokens).coerceAtLeast(0L))),
                    Modifier.padding(horizontal = 10.dp), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                if (details != null) PanelItem(R.drawable.dsw_flat_list_outline, stringResource(R.string.task_details)) {
                    page = null
                    details()
                }
            }
        }
    }
}

@Composable
internal fun SessionPanel(vm: HomeViewModel, current: HeaderPage, recordId: String?,
    allowInfo: Boolean, onPage: (HeaderPage) -> Unit, onSettings: (String?) -> Unit, close: () -> Unit,
    taskCount: Int, command: (String) -> Unit, tasks: @Composable () -> Unit) {
    val live by vm.live.collectAsStateWithLifecycle()
    val projection by vm.conversationBySession.collectAsStateWithLifecycle()
    val id by vm.currentId.collectAsStateWithLifecycle()
    val conversation = projection?.second?.takeIf { projection?.first == id && live.sessionId == id }
    val model by vm.model.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val remote by vm.remote.collectAsStateWithLifecycle()
    val local = live.hostId == null
    val meter = ContextMeter(conversation?.contextTokens ?: 0L, model.choice.contextWindow)
    val title = live.title.takeIf { conversation != null && (!conversation.isEmpty || live.running) }.orEmpty().ifBlank {
        conversation?.turns?.firstOrNull()?.user?.text?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.sugar_new_conversation)
    }
    val directory by vm.workingDirectory.collectAsStateWithLifecycle()
    val nativeAvailable by vm.nativeDeepSeekAvailable.collectAsStateWithLifecycle(initialValue = false)
    val selection = model.selection
    val levels = reasoningSteps(when {
        !local -> emptyList()
        selection.isDeepSeek -> if (nativeAvailable) Effort.entries.map { it.id to it.label } else emptyList()
        else -> model.reasoning(settings.reasoningCatalog)?.levels.orEmpty().map { it.id to it.name }
    })
    val level = selection.reasoningOverride ?: selection.effort
    val summary = model.choice.provider?.let {
        stringResource(R.string.sugar_model_with_provider, it.name, it.modelNames[model.choice.model] ?: modelLabel(model.choice.model))
    } ?: if (nativeAvailable) modelLabel(model.choice.model) else stringResource(R.string.sugar_select_model)
    fun details(tab: Int) { vm.openDetails(tab) }
    fun settingsPage(section: SettingsSection) { close(); onSettings(section.name) }
    fun back() = onPage(if (current == HeaderPage.ConfirmFull || current == HeaderPage.PermissionHelp) HeaderPage.Permission else HeaderPage.Menu)
    val scroll = rememberScrollState()
    val agentsScroll = rememberScrollState()
    val children by remember(vm, id) { vm.subagents(id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val savedTabs = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val view by vm.view.collectAsStateWithLifecycle()
    var expanded by remember(id) { mutableStateOf(false) }
    if (view == SessionView.Details) {
        io.github.jackwener.dsh.feature.sessiondetails.SessionDetailsView(vm, vm.workspaceRepository, vm::closeDetails)
        return
    }
    val context = LocalContext.current
    val providers = remember(settings.providers) { settings.providers.associate { it.id to it.name } }
    val modelId = model.choice.model
    val source = conversation?.let { workRouteSource(live, it) }
    val sourceId = source?.s("provider")
    val active = model.choice.provider ?: settings.providers.firstOrNull {
        it.id == sourceId && (modelId in it.models || modelId == source.s("model"))
    } ?: settings.providers.singleOrNull { it.enabled && modelId in it.models }
    val nativeModel = nativeAvailable && selection.isDeepSeek &&
        io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS.any { it.first == modelId }
    val providerName = active?.name ?: if (nativeModel) "DeepSeek" else "?"
    val displayModel = active?.modelNames?.get(modelId)?.takeIf { it.isNotBlank() && it != modelId }
        ?: modelLabel(modelId).substringAfter('/').ifBlank { summary }
    val magpie = local && io.github.jackwener.dsh.BuildConfig.HAS_MAGPIE
    val reply = remember(live.sessionId, live.events.lastOrNull()?.seq) { live.events.lastOrNull { it.type == "assistant/message" } }
    val turnStart = conversation?.turns?.lastOrNull { it.startTime <= (reply?.time ?: 0L) }?.startTime
    var parts by remember(live.sessionId, modelId) { mutableStateOf(emptyMap<String, Int>()) }
    val routeName = source?.s("model")
    val routeKey = listOf(live.sessionId, reply?.seq, reply?.time, sourceId, routeName, modelId).joinToString("|")
    var reading by remember(routeKey) { mutableStateOf<LastBalance?>(null) }
    var balanceName by remember(routeKey) { mutableStateOf<String?>(null) }
    var loading by remember(routeKey) { mutableStateOf(false) }
    var retry by remember(routeKey) { mutableIntStateOf(0) }
    var handledRetry by remember(routeKey) { mutableIntStateOf(0) }
    var stale by remember(routeKey) { mutableStateOf(false) }
    val routes = remember(providers, sourceId) { (providers.keys + listOfNotNull(sourceId)).filter { it.startsWith("$MAGPIE_PRESET-") } }
    suspend fun meterData(amount: Boolean) = io.github.jackwener.dsh.core.magpie.MagpieGateway.from(context).sessionMeter(
        live.sessionId, routes, checkNotNull(turnStart), checkNotNull(reply).time, amount, sourceId, routeName,
        io.github.jackwener.dsh.core.session.Usage.of(reply.data.o("usage")))
    LaunchedEffect(magpie, routeKey, turnStart, routes) {
        if (!magpie || reply == null || turnStart == null) return@LaunchedEffect
        try {
            val data = meterData(false)
            parts = data.optJSONObject("parts")?.let { obj -> obj.keys().asSequence().associateWith { obj.optInt(it) } }.orEmpty()
            balanceName = providers["$MAGPIE_PRESET-" + data.optString("provider")] ?: providers[sourceId]
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { parts = emptyMap() }
    }
    val usageVisible = current == HeaderPage.Menu || current == HeaderPage.Usage
    LaunchedEffect(magpie, routeKey, turnStart, routes, usageVisible, retry) {
        if (!magpie || !usageVisible || reply == null || turnStart == null || routes.isEmpty()) return@LaunchedEffect
        val cache = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { PanelBalanceCache(context.applicationContext) }
        val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { cache.read(routeKey) }
        reading = saved
        stale = saved != null && !saved.fresh(System.currentTimeMillis())
        if (retry == handledRetry && saved != null && !stale) return@LaunchedEffect
        handledRetry = retry
        loading = true
        try {
            val data = meterData(true)
            val amount = data.optString("amount").takeIf { it.isNotBlank() && it != "?" && it != "null" }
            stale = amount == null
            if (amount != null) {
                val updated = LastBalance(amount, System.currentTimeMillis())
                reading = updated
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { cache.save(routeKey, updated) }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { stale = true }
        finally { loading = false }
    }
    val balance = reading?.value ?: if (loading) "…" else "?"
    val tabs = listOf(HeaderPage.Menu, HeaderPage.Agents, HeaderPage.Tasks)
    val root = current in tabs
    val record = when (current) {
        HeaderPage.Notes -> RecordKind.NOTE
        HeaderPage.Memory -> RecordKind.MEMORY
        HeaderPage.Plans -> RecordKind.PLAN
        else -> null
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 62.dp), verticalAlignment = Alignment.CenterVertically) {
            if (root) {
                WorkTabs(
                    labels = listOf(stringResource(R.string.work_session), stringResource(R.string.subagent_section), stringResource(R.string.header_tasks)),
                    selected = tabs.indexOf(current),
                    modifier = Modifier.weight(1f),
                    enabled = { it == 2 || (allowInfo && conversation != null) },
                    badge = { tab ->
                        val n = when (tab) { 1 -> children.count { it.running }; 2 -> taskCount; else -> 0 }
                        if (n == 0) null else if (n > 99) "99+" else n.toString()
                    },
                    onSelect = { onPage(tabs[it]) },
                )
            } else {
                IconBtn(R.drawable.dsw_chevron_left_outline, ::back, contentDescription = stringResource(R.string.back))
                Text(when (record) {
                    RecordKind.NOTE -> stringResource(R.string.chat_note)
                    RecordKind.MEMORY -> stringResource(R.string.chat_memory)
                    RecordKind.PLAN -> stringResource(R.string.header_schedule)
                    else -> when (current) {
                        HeaderPage.Route -> stringResource(R.string.work_route)
                        HeaderPage.Controls -> stringResource(R.string.header_controls)
                        HeaderPage.Context -> stringResource(R.string.sd_context)
                        HeaderPage.Usage -> stringResource(R.string.header_usage)
                        HeaderPage.Reasoning -> stringResource(R.string.header_reasoning)
                        HeaderPage.Permission, HeaderPage.PermissionHelp, HeaderPage.ConfirmFull -> stringResource(R.string.sugar_permission_menu_title)
                        else -> title
                    }
                }, Modifier.weight(1f), style = DshType.base16m, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!root) IconBtn(R.drawable.dsw_close_outline, close, size = 48.dp, contentDescription = stringResource(R.string.close))
        }
        if (current == HeaderPage.Tasks) { savedTabs.SaveableStateProvider("tasks/$id") { tasks() }; return@Column }
        if (record != null) {
            key(record, id) { ChatRecordsPanel(ChatRecordsRequest(record, id = recordId, notebookSession = id.takeIf { record == RecordKind.NOTE }), projectId = vm.workspaceRepository.binding(id)?.projectId, projectName = { vm.workspaceRepository.project(it)?.name }, review = { vm.reviewMemory() }) { receipt ->
                val message = listOfNotNull(receipt.label, receipt.detail).joinToString(" · ") { context.getString(it) }
                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
            } }
            return@Column
        }
        if (conversation == null) return@Column
        val motion = rememberHomeMotion()
        key(current) {
            val entrance = remember { androidx.compose.animation.core.Animatable(if (motion) 0f else 1f) }
            LaunchedEffect(current) { if (motion) entrance.animateTo(1f, androidx.compose.animation.core.tween(300, easing = androidx.compose.animation.core.CubicBezierEasing(.32f,.72f,0f,1f))) }
            Column(Modifier.weight(1f).graphicsLayer {
                alpha = entrance.value
                translationX = (1f - entrance.value) * 30.dp.toPx()
            }.verticalScroll(when (current) {
                HeaderPage.Menu -> scroll
                HeaderPage.Agents -> agentsScroll
                else -> rememberScrollState()
            })
                .padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (current) {
                    HeaderPage.Menu -> {
                        WorkHeading(title, stringResource(R.string.w_now)) {
                            IconBtn(R.drawable.dsw_sliders_two_outline, { onPage(HeaderPage.Controls) }, size = 36.dp,
                                iconSize = 17.dp, tint = workMuted, contentDescription = stringResource(R.string.header_controls))
                            if (local) Row(Modifier.heightIn(min = 44.dp).pressable({ onPage(HeaderPage.Notes) }, Radius.md)
                                .padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                DIcon(R.drawable.dsw_flat_list_outline, size = 17.dp, tint = Dsh.colors.link)
                                Text(stringResource(R.string.chat_note), style = DshType.xs13m, color = Dsh.colors.link)
                            }
                        }
                        if (local) WorkContext(providerName, displayModel, meter, conversation, model.choice.contextWindow, parts)
                        WorkRoute(live, conversation, false, providers) { onPage(HeaderPage.Route) }
                        WorkTrace(conversation.turns.lastOrNull(), expanded) { expanded = !expanded }
                        if (expanded) PanelGroup {
                            Box(Modifier.fillMaxWidth().height(408.dp)) {
                                io.github.jackwener.dsh.feature.trajectory.TrajectoryView(vm, inline = true)
                            }
                        }
                        WorkCard {
                            val todo = conversation.turns.lastOrNull()?.todos.orEmpty()
                            val count = todo.count { it.status == "completed" }
                            WorkTitle(R.drawable.dsw_checklist_outline, stringResource(R.string.w_progress)) {
                                if (todo.isNotEmpty()) Text("$count/" + todo.size, style = DshType.xxs12m, color = workBlue)
                            }
                            if (todo.isNotEmpty()) {
                                LinearProgressIndicator(progress = { count.toFloat() / todo.size }, modifier = Modifier.fillMaxWidth(),
                                    color = Dsh.colors.success, trackColor = workLine, drawStopIndicator = {})
                                todo.forEach { row ->
                                    val active = row.status == "in_progress"
                                    val done = row.status == "completed"
                                    Row(Modifier.fillMaxWidth().background(workBlue.copy(alpha = if (active) .09f else 0f), Radius.md)
                                        .padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(if (done) "✓" else if (active) "●" else "○", color = if (done) Dsh.colors.success else workBlue)
                                        Text(row.content, style = DshType.xxs12, color = if (active) workInk else workMuted)
                                    }
                                }
                            }
                            CommandCard(command)
                        }
                        val folder = if (local) hiltViewModel<AgentExportModel>().export.destinationLabel() else null
                        WorkEnvironment(if (local) stringResource(R.string.w_local) else remote?.label ?: live.hostId.orEmpty(),
                            directory?.trimEnd('/')?.substringAfterLast('/')?.ifBlank { null } ?: stringResource(R.string.sd_project_root), folder)
                        if (local) key(id, directory) {
                            GitHistoryCard(vm.workspaceRepository, id, directory, live.running)
                        }
                        if (local) {
                            val provider = model.choice.provider ?: if (nativeAvailable && selection.isDeepSeek)
                                nativeDeepSeekProvider(settings.deepSeekProvider, true) else null
                            val tokens = conversation.usage.takeUnless { it.isEmpty }?.let { Fmt.tokens(it.total) + " token" }
                            if (magpie) PanelSummary(R.drawable.dsw_gauge_outline, stringResource(R.string.header_usage),
                                listOfNotNull(if (stale && reading != null) "上次" else balanceName, tokens).joinToString(" · "),
                                balance, androidx.compose.ui.graphics.Color(0xFF369A83)) { onPage(HeaderPage.Usage) }
                            else key(provider) {
                                SessionBalance(provider, conversation.usage.takeUnless { it.isEmpty }?.let { Fmt.tokens(it.total) }) { onPage(HeaderPage.Usage) }
                            }
                            PanelGroup {
                                PanelItem(R.drawable.dsw_code_outline, stringResource(R.string.developer_tools_title)) { details(5) }
                            }
                        }
                    }
                    HeaderPage.Controls -> {
                        PanelGroup {
                            if (local) {
                                key(id, selection) {
                                    StrengthMenu(levels, level) { draft ->
                                        vm.confirmModelSelection(live.sessionId, selection.provider, selection.model, draft, true)
                                    }
                                }
                            }
                            ControlPopup(vm, live, meter, HeaderPage.Permission) { open ->
                                PanelItem(R.drawable.dsw_shield_outline, stringResource(R.string.sugar_permission_menu_title),
                                    stringResource(sugarPermissionLabel(live.preset)), popup = true,
                                    leading = { SugarShield(live.preset) }, onClick = open)
                            }
                            if (local) PanelItem(R.drawable.dsw_flat_list_outline, stringResource(R.string.sd_instructions)) { details(3) }
                        }
                        PanelGroup {
                            PanelItem(R.drawable.dsw_workspace_tree_outline, stringResource(R.string.header_host),
                                if (local) stringResource(R.string.remote_this_phone) else remote?.label ?: live.hostId) { settingsPage(SettingsSection.Remote) }
                        }
                    }
                    HeaderPage.Agents -> {
                        key(id) {
                            WorkAgents(children)

                            val follow = stringResource(R.string.title_model_follow)
                            val plan = remember(settings, follow) { settings.subagentPlan(follow) }
                            val saved = settings.sessionSubagents[id]
                            val target = if (saved == null) plan.first?.first else plan.vendors.flatMap { it.models }.find { it.id == saved }
                            var picking by remember { mutableStateOf(false) }
                            if (picking && local) {
                                val fallback = FunctionVendor("@default", models = listOf(FunctionChoice("@default",
                                    name = stringResource(R.string.session_subagent_default))))
                                val options = listOf(fallback) + plan.vendors
                                var choice by remember { mutableStateOf(saved ?: fallback.id) }
                                val owner = options.firstOrNull { vendor -> vendor.models.any { it.id == choice } }
                                val scope = rememberCoroutineScope()
                                var saving by remember { mutableStateOf(false) }
                                var failed by remember { mutableStateOf(false) }
                                SubagentPicker(plan.copy(vendors = options), owner?.let { it.id to choice }, saving, failed,
                                    { picking = false }, R.string.session_subagent_hint) { _, model ->
                                        choice = model.id
                                        saving = true
                                        scope.launch {
                                            try {
                                                vm.setSessionSubagent(id, model.id.takeUnless { it == fallback.id })
                                                picking = false
                                            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                                            catch (_: Exception) { failed = true } finally { saving = false }
                                        }
                                    }
                            }
                            PanelSection(R.string.w_agent_settings) {
                                if (local) {
                                    PanelItem(R.drawable.dsw_data_outline, stringResource(R.string.subagent_model),
                                        target?.name ?: stringResource(R.string.function_model_unavailable)) { picking = true }
                                    HDivider(Modifier.padding(horizontal = 14.dp))
                                }
                                BuddyLibrary()
                            }
                        }
                    }
                    HeaderPage.Route -> WorkRoute(live, conversation, true, providers) {}
                    HeaderPage.Usage -> {
                        if (magpie) {
                            WorkCard {
                                WorkTitle(R.drawable.dsw_gauge_outline, balanceName ?: "?") {
                                    if (loading) Spinner(16.dp) else IconBtn(R.drawable.dsw_refresh_outline, { retry++ },
                                        size = 40.dp, iconSize = 17.dp, tint = workBlue, contentDescription = stringResource(R.string.magpie_check_balance))
                                }
                                Text(balance, style = DshType.base16m, color = workInk)
                                reading?.let { item ->
                                    Text((if (stale) "上次更新 · " else "更新于 ") + Fmt.stamp(context, item.checked),
                                        style = DshType.xxs12, color = workMuted)
                                }
                            }
                            io.github.jackwener.dsh.feature.settings.UsageCalendar()
                        } else ProviderBalanceSettings(hiltViewModel()) { settingsPage(SettingsSection.Model) }

                    }
                    else -> LaunchedEffect(current) { onPage(HeaderPage.Menu) }
                }
            }
        }
        if (local && current == HeaderPage.Menu) {
            PanelShortcuts { page -> if (page == HeaderPage.Files) details(2) else onPage(page) }
        }
    }
}

@Composable
private fun StrengthMenu(levels: List<Pair<String, String>>, level: String?, confirm: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        PanelItem(R.drawable.dsw_sliders_two_outline, stringResource(R.string.sugar_reasoning_strength),
            if (levels.isEmpty()) "—" else levels.find { it.first == level }?.second ?: stringResource(R.string.sugar_reasoning_default),
            enabled = levels.isNotEmpty(), popup = true) { open = true }
        DMenu(open, { open = false }, Modifier.width(296.dp)) {
            var draft by remember(level, open) { mutableStateOf(level) }
            Text(levels.find { it.first == draft }?.second ?: stringResource(R.string.sugar_reasoning_default),
                Modifier.padding(start = 12.dp), style = DshType.s14m)
            Row(Modifier.width(288.dp).padding(start = 12.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                ReasoningRail(levels, draft, Modifier.weight(1f)) { draft = it }
                IconButton({
                    if (draft != level) confirm(draft)
                    open = false
                }) {
                    Box(Modifier.size(36.dp).clip(RoundedCornerShape(50)).background(SugarMainBrush),
                        contentAlignment = Alignment.Center) {
                        DIcon(R.drawable.dsw_check_outline, size = 18.dp, tint = androidx.compose.ui.graphics.Color.White,
                            contentDescription = stringResource(R.string.sugar_model_confirm))
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandCard(command: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(Triple("/plan", R.string.w_plan, R.drawable.dsw_plan_outline),
            Triple("/goal", R.string.w_goal, R.drawable.dsw_goal_outline)).forEach { (prefix, label, icon) ->
            val color = if (prefix == "/plan") Dsh.colors.link else if (Dsh.colors.isDark)
                androidx.compose.ui.graphics.Color(0xFFCAB1FF) else androidx.compose.ui.graphics.Color(0xFF7442C7)
            Row(Modifier.weight(1f).clip(Radius.md).background(color.copy(alpha = .09f))
                .pressable({ command("$prefix ") }, Radius.md).padding(horizontal = 5.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally)) {
                DIcon(icon, size = 14.dp, tint = color)
                Text(stringResource(label), Modifier.weight(1f), style = DshType.xxs12m, color = color)
                Text(prefix + "  +", style = DshType.xxxs11, color = color.copy(alpha = .8f))
            }
        }
    }
}

@Composable
private fun PanelSection(label: Int, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(label), Modifier.padding(start = 8.dp), style = DshType.xs13m, color = Dsh.colors.labelSecondary)
        PanelGroup(content)
    }
}

@Composable
private fun SessionBalance(provider: ProviderConfig?, tokens: String?, onUsage: () -> Unit) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var amount by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val query: (suspend () -> String?)? = when {
        provider == null || provider.id == MAGPIE_GROUP_PROVIDER -> null
        provider.preset == MAGPIE_PRESET -> {
            val vm = hiltViewModel<MagpieSettingsViewModel>()
            suspend { vm.savedBalance(provider.id.removePrefix("$MAGPIE_PRESET-")) }
        }
        provider.isNativeDeepSeek -> {
            val vm = hiltViewModel<ProviderBalanceViewModel>()
            suspend { vm.refresh(provider).amounts.joinToString(" · ") { "${it.total} ${it.currency}" } }
        }
        else -> {
            val vm = hiltViewModel<RoutedProviderBalanceViewModel>()
            suspend {
                val result = vm.balances.refresh(provider).result
                val reading = result.readings.firstOrNull { it.type == BalanceType.Wallet } ?: result.readings.firstOrNull()
                when {
                    reading != null -> {
                        val unit = reading.unit.ifBlank {
                            if (result.source == BalanceSource.NewApi) context.getString(R.string.routed_balance_raw_unit) else ""
                        }
                        "${reading.amount} $unit".trim()
                    }
                    result.unlimited -> context.getString(R.string.routed_balance_unlimited)
                    else -> null
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 52.dp).pressable(onUsage, Radius.md)
            .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DIcon(R.drawable.dsw_gauge_outline, size = 20.dp, tint = c.labelSecondary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(stringResource(R.string.header_usage), style = DshType.s14m)
                if (failed) Text(stringResource(R.string.magpie_balance_unavailable), style = DshType.xxs12, color = c.warnLabel)
                amount?.let { Text(it, style = DshType.s14m, color = c.link) }
                tokens?.let { Text(stringResource(R.string.header_tokens, it), style = DshType.xxs12, color = c.labelSecondary) }
            }
            DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
        }
        if (busy) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Spinner(16.dp) }
        else if (query != null) IconBtn(R.drawable.dsw_refresh_outline, {
            if (!busy) scope.launch {
                busy = true
                failed = false
                amount = null
                try {
                    amount = query()?.takeIf { it.isNotBlank() }
                    failed = amount == null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                } finally {
                    busy = false
                }
            }
        }, size = 48.dp, iconSize = 18.dp, tint = c.link, contentDescription = stringResource(R.string.magpie_check_balance))
    }
}

@Composable
private fun PanelGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = Radius.lg, color = Dsh.colors.floating, contentColor = Dsh.colors.labelPrimary) {
        Column(Modifier.padding(vertical = 4.dp), content = content)
    }
}

/** One stable entry for both workspace roots. The large hit area opens the file viewer,
 * while the small trailing action chooses the external export folder. */
@Composable
internal fun WorkspaceFolderItem(
    internalName: String, externalName: String, onOpen: () -> Unit, onBrowse: () -> Unit,
) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 78.dp).padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.weight(1f).heightIn(min = 64.dp).pressable(onOpen, Radius.md).padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DIcon(R.drawable.dsw_folder_open_outline, size = 20.dp, tint = c.labelSecondary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(stringResource(R.string.header_workspace_files), style = DshType.s14m, color = c.labelPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.header_workspace_internal_summary, internalName),
                    style = DshType.xxs12, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.header_workspace_external_summary, externalName),
                    style = DshType.xxs12, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
        }
        IconBtn(R.drawable.dsw_upload_outline, onBrowse, size = 48.dp, iconSize = 18.dp, tint = c.link,
            contentDescription = stringResource(R.string.header_external))
    }
}

@Composable
internal fun PanelItem(icon: Int, label: String, value: String? = null, enabled: Boolean = true,
                      popup: Boolean = false, leading: (@Composable () -> Unit)? = null,
                      onClick: () -> Unit) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).pressable(onClick, Radius.md, enabled)
        .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (leading != null) leading() else DIcon(icon, size = 20.dp, tint = c.labelSecondary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, Modifier.weight(1f, fill = false), style = DshType.s14m,
                    color = if (enabled) c.labelPrimary else c.labelTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (value != null) Text(value, Modifier.weight(1f), textAlign = TextAlign.End,
                    maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = DshType.xs13, color = c.labelSecondary)
            }
        }
        if (enabled) DIcon(if (popup) R.drawable.dsw_chevron_down_outline else R.drawable.dsw_chevron_right_outline,
            size = 14.dp, tint = c.labelTertiary)
    }
}
