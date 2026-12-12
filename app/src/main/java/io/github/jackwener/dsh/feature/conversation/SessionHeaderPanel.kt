package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.clip
import io.github.jackwener.dsh.core.mainchat.RecordKind
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.feature.settings.MagpieUsageSection
import io.github.jackwener.dsh.feature.settings.ProviderBalanceSettings
import io.github.jackwener.dsh.feature.settings.SettingsSection
import kotlinx.coroutines.delay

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
    openPanel: (HeaderPage) -> Unit, onMenu: () -> Unit, onSettings: (String?) -> Unit,
    openBrowser: (() -> Unit)?, closeEditor: () -> Unit,
) {
    val model by vm.model.collectAsStateWithLifecycle()
    val remote by vm.remote.collectAsStateWithLifecycle()
    val local = live.hostId == null
    val meter = ContextMeter(conversation?.contextTokens ?: 0L, model.choice.contextWindow)
    fun show(target: HeaderPage) {
        closeEditor()
        openPanel(target)
    }
    ChatTopBar(title, onMenu, if (conversation == null) null else ({ show(HeaderPage.Menu) }), trailing = {
        if (conversation != null) {
            IconButton({ show(HeaderPage.Permission) }, Modifier.size(44.dp)) {
                SugarShield(live.preset, stringResource(R.string.sugar_current_permission,
                    stringResource(sugarPermissionLabel(live.preset))), 26.dp)
            }
            if (local) {
                val description = stringResource(R.string.sugar_context_percent, meter.percent)
                IconButton({ show(HeaderPage.Context) }, Modifier.size(44.dp).semantics { contentDescription = description }) {
                    SugarContextRing(meter.fraction, meter.percent, 27.dp)
                }
            }
        }
    }) {
        if (openBrowser != null) IconBtn(R.drawable.dsw_globe_outline, openBrowser, size = 44.dp,
            iconSize = 20.dp, contentDescription = stringResource(R.string.browser_title))
        else remote?.let {
            Box(Modifier.widthIn(max = 96.dp)) {
                RemoteBadge(it, { vm.disconnectRemote() }, { onSettings(SettingsSection.Remote.name) })
            }
        }
    }
}

@Composable
internal fun SessionPanel(vm: HomeViewModel, composer: ComposerState, current: HeaderPage, recordId: String?,
    allowInfo: Boolean, onPage: (HeaderPage) -> Unit, onSettings: (String?) -> Unit, close: () -> Unit,
    tasks: @Composable () -> Unit) {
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
    val levels = when {
        !local -> emptyList()
        selection.isDeepSeek -> if (nativeAvailable) Effort.entries.map { it.id to it.label } else emptyList()
        else -> model.reasoning(settings.reasoningCatalog)?.levels.orEmpty().map { it.id to it.name }
    }
    val level = selection.reasoningOverride ?: selection.effort
    val summary = model.choice.provider?.let {
        stringResource(R.string.sugar_model_with_provider, it.name, it.modelNames[model.choice.model] ?: modelLabel(model.choice.model))
    } ?: if (nativeAvailable) modelLabel(model.choice.model) else stringResource(R.string.sugar_select_model)
    fun details(tab: Int) { close(); vm.openDetails(tab) }
    fun settingsPage(section: SettingsSection) { close(); onSettings(section.name) }
    fun back() = onPage(if (current == HeaderPage.ConfirmFull || current == HeaderPage.PermissionHelp) HeaderPage.Permission else HeaderPage.Menu)
    val scroll = rememberScrollState()
    val context = LocalContext.current
    val root = current == HeaderPage.Menu || current == HeaderPage.Tasks
    val record = when (current) {
        HeaderPage.Notes -> RecordKind.NOTE
        HeaderPage.Memory -> RecordKind.MEMORY
        HeaderPage.Plans -> RecordKind.PLAN
        else -> null
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 62.dp), verticalAlignment = Alignment.CenterVertically) {
            if (root) {
                val pill = RoundedCornerShape(50)
                Row(Modifier.weight(1f).clip(pill).background(Dsh.colors.selector).padding(3.dp).selectableGroup()) {
                    listOf(HeaderPage.Menu to R.string.header_info, HeaderPage.Tasks to R.string.header_tasks).forEach { (target, label) ->
                        val selected = current == target
                        val enabled = target == HeaderPage.Tasks || (allowInfo && conversation != null)
                        Box(Modifier.weight(1f).heightIn(min = 42.dp).clip(pill)
                            .then(if (selected) Modifier.background(Dsh.colors.floating) else Modifier)
                            .selectable(selected, enabled = enabled, role = Role.Tab) { onPage(target) }, contentAlignment = Alignment.Center) {
                            Text(stringResource(label), style = DshType.s14m, color = if (selected) Dsh.colors.labelPrimary else Dsh.colors.labelSecondary)
                        }
                    }
                }
            } else {
                IconBtn(R.drawable.dsw_chevron_left_outline, ::back, contentDescription = stringResource(R.string.back))
                Text(when (record) {
                    RecordKind.NOTE -> stringResource(R.string.chat_note)
                    RecordKind.MEMORY -> stringResource(R.string.chat_memory)
                    RecordKind.PLAN -> stringResource(R.string.chat_plan)
                    else -> title
                }, Modifier.weight(1f), style = DshType.base16m, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconBtn(R.drawable.dsw_close_outline, close, contentDescription = stringResource(R.string.close))
        }
        if (current == HeaderPage.Tasks) { tasks(); return@Column }
        if (record != null) {
            key(record) { ChatRecordsPanel(ChatRecordsRequest(record, id = recordId)) { receipt ->
                val message = listOfNotNull(receipt.label, receipt.detail).joinToString(" · ") { context.getString(it) }
                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
            } }
            return@Column
        }
        if (conversation == null) return@Column
        key(current) {
            Column(Modifier.verticalScroll(if (current == HeaderPage.Menu) scroll else rememberScrollState())
                .padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (current) {
                    HeaderPage.Menu -> {
                        PanelGroup {
                            Text(title, Modifier.padding(start = 16.dp, top = 12.dp, end = 12.dp), style = DshType.l20, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            SessionStats(conversation, live.running) { details(0) }
                            if (local) {
                                PanelItem(R.drawable.dsw_context_injection_outline, stringResource(R.string.sd_context),
                                    "${meter.percent}%  ${Fmt.tokens(meter.tokens)} / ${Fmt.tokens(model.choice.contextWindow)}") { onPage(HeaderPage.Context) }
                                LinearProgressIndicator(progress = { meter.fraction }, modifier = Modifier.fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp), color = Dsh.colors.info,
                                    trackColor = Dsh.colors.selector, drawStopIndicator = {})
                            }
                        }
                        PanelGroup {
                            if (local) {
                                PanelItem(R.drawable.dsw_folder_open_outline, stringResource(R.string.remote_workspace),
                                    directory?.trimEnd('/')?.substringAfterLast('/')?.ifBlank { null } ?: stringResource(R.string.sd_files)) { details(2) }
                                PanelItem(R.drawable.dsw_sliders_two_outline, stringResource(R.string.header_reasoning),
                                    if (levels.isEmpty()) "—" else levels.find { it.first == level }?.second ?: stringResource(R.string.sugar_reasoning_default),
                                    enabled = levels.isNotEmpty()) { onPage(HeaderPage.Reasoning) }
                            }
                            PanelItem(R.drawable.dsw_shield_outline, stringResource(R.string.sugar_permission_menu_title),
                                stringResource(sugarPermissionLabel(live.preset))) { onPage(HeaderPage.Permission) }
                            Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 14.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                DIcon(R.drawable.dsw_plan_outline, size = 20.dp, tint = Dsh.colors.labelSecondary)
                                val label = stringResource(R.string.header_plan)
                                Text(label, Modifier.weight(1f), style = DshType.base16m)
                                Box(Modifier.semantics(mergeDescendants = true) { contentDescription = label }) {
                                    DSwitch(composer.text.startsWith("/plan "), { composer.text = planDraft(composer.text, it) })
                                }
                            }
                            if (local) PanelItem(R.drawable.dsw_agent_preset_outline, stringResource(R.string.header_agent)) {
                                settingsPage(SettingsSection.SystemPresets)
                            }
                            PanelItem(R.drawable.dsw_workspace_tree_outline, stringResource(R.string.header_host),
                                if (local) stringResource(R.string.remote_this_phone) else remote?.label ?: live.hostId) { settingsPage(SettingsSection.Remote) }
                            if (local) PanelItem(R.drawable.dsw_gauge_outline, stringResource(R.string.header_usage),
                                if (conversation.usage.isEmpty) null else "${Fmt.tokens(conversation.usage.total)} 词元") { onPage(HeaderPage.Usage) }
                            PanelItem(R.drawable.dsw_info_outline, stringResource(R.string.header_version), "SugarDot ${BuildConfig.VERSION_NAME}") {
                                settingsPage(SettingsSection.About)
                            }
                        }
                        if (local) PanelGroup {
                            PanelItem(R.drawable.dsw_flat_list_outline, stringResource(R.string.chat_note)) { onPage(HeaderPage.Notes) }
                            PanelItem(R.drawable.dsw_context_injection_outline, stringResource(R.string.chat_memory)) { onPage(HeaderPage.Memory) }
                            PanelItem(R.drawable.dsw_plan_outline, stringResource(R.string.chat_plan)) { onPage(HeaderPage.Plans) }
                        }
                    }
                    HeaderPage.Usage -> {
                        ProviderBalanceSettings(hiltViewModel()) { settingsPage(SettingsSection.Model) }
                        MagpieUsageSection()
                    }
                    HeaderPage.Reasoning -> PanelGroup {
                        var draft by remember(selection) { mutableStateOf(level) }
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.header_reasoning), style = DshType.base16m)
                            if (levels.isNotEmpty()) {
                                ReasoningRail(levels, draft, Modifier.fillMaxWidth()) { draft = it }
                                DButton(stringResource(R.string.sugar_model_confirm), {
                                    if (draft != level) vm.confirmModelSelection(live.sessionId, selection.provider, selection.model, draft, true)
                                    back()
                                }, modifier = Modifier.align(Alignment.End))
                            }
                        }
                    }
                    else -> PanelGroup {
                        SessionControlCard(current, live.preset, { vm.setPreset(it) }, local, model.choice,
                            meter, summary, { onPage(it) }, { close() })
                        if (current == HeaderPage.Context) PanelItem(R.drawable.dsw_flat_list_outline,
                            stringResource(R.string.sd_context)) { details(4) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionStats(conversation: Conversation, running: Boolean, onClick: () -> Unit) {
    val last = conversation.turns.lastOrNull()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running, last?.key) {
        while (running) { now = System.currentTimeMillis(); delay(1000) }
    }
    val elapsed = last?.let { turn -> (turn.endTime ?: now.takeIf { running })?.let { (it - turn.startTime).coerceAtLeast(0) } }
    val steps = remember(conversation.turns) { conversation.turns.sumOf { turn ->
        turn.blocks.count { it is io.github.jackwener.dsh.core.session.Block.Tool }
    } }
    PanelItem(R.drawable.dsw_flat_list_outline, stringResource(R.string.sd_trajectory),
        elapsed?.let { Fmt.duration(LocalContext.current, it) }, onClick = onClick)
    Text(stringResource(R.string.header_counts, conversation.turns.size, steps), Modifier.padding(start = 16.dp, bottom = 10.dp),
        style = DshType.xs13, color = Dsh.colors.labelSecondary)
}

@Composable
private fun PanelGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = Radius.lg, color = Dsh.colors.floating, contentColor = Dsh.colors.labelPrimary) {
        Column(Modifier.padding(vertical = 4.dp), content = content)
    }
}

@Composable
private fun PanelItem(icon: Int, label: String, value: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DIcon(icon, size = 20.dp, tint = c.labelSecondary)
        Text(label, Modifier.weight(1f).padding(start = 4.dp), style = DshType.base16m, color = if (enabled) c.labelPrimary else c.labelTertiary)
        if (value != null) Text(value, Modifier.weight(1.35f), textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = DshType.xs13, color = c.labelSecondary)
        if (enabled) DIcon(R.drawable.dsw_chevron_right_outline, size = 15.dp, tint = c.labelTertiary)
    }
}
