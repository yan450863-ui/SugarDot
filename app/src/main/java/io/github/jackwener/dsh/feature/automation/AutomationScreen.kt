package io.github.jackwener.dsh.feature.automation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.RuleDao
import io.github.jackwener.dsh.core.data.RuleEntity
import io.github.jackwener.dsh.core.data.RuleRunEntity
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.ChoiceStrip
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.EmptyNote
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.KeyValue
import io.github.jackwener.dsh.core.designsystem.NamedSwitch
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.choiceTile
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.model.Condition
import io.github.jackwener.dsh.core.model.RuleAction
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.Trigger
import io.github.jackwener.dsh.core.trigger.RuleTime
import io.github.jackwener.dsh.core.trigger.TriggerHub
import io.github.jackwener.dsh.feature.conversation.rememberHomeMotion
import io.github.jackwener.dsh.feature.settings.HeaderSearch
import io.github.jackwener.dsh.feature.settings.SettingsPage
import io.github.jackwener.dsh.feature.settings.isZh
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class RuleRow(val entity: RuleEntity, val spec: RuleSpec?)

@HiltViewModel
class AutomationViewModel @Inject constructor(private val hub: TriggerHub, private val dao: RuleDao, saved: SavedStateHandle) : ViewModel() {
    val rules = dao.observe().map { list -> list.map { RuleRow(it, hub.decode(it)) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val ruleId: Long? = saved.get<String>("id")?.toLongOrNull()
    val rule = (ruleId?.let { id -> dao.observeOne(id).map { e -> e?.let { RuleRow(it, hub.decode(it)) } } } ?: emptyFlow())
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val runs: Flow<List<RuleRunEntity>> = ruleId?.let { dao.runs(it) } ?: emptyFlow()
    fun toggle(id: Long, on: Boolean, failed: () -> Unit) = viewModelScope.launch {
        try {
            hub.setEnabled(id, on)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed()
        }
    }
    suspend fun delete(id: Long) = hub.delete(id)
    var saving by mutableStateOf(false)
        private set
    var saveFailed by mutableStateOf(false)
        private set

    fun startEditing() { saveFailed = false }

    fun save(spec: RuleSpec, done: (Long) -> Unit) {
        if (saving) return
        saving = true
        saveFailed = false
        viewModelScope.launch {
            val savedId = try {
                if (ruleId == null) hub.create(spec) else {
                    checkNotNull(hub.update(ruleId, spec, null))
                    ruleId
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                saveFailed = true
                return@launch
            } finally {
                saving = false
            }
            done(savedId)
        }
    }
}

private enum class RuleFilter { All, On, Off }

@Composable
private fun TaskOptions(labels: List<String>, selected: Int, enabled: Boolean = true, choose: (Int) -> Unit) {
    ChoiceStrip(labels, selected, Modifier.fillMaxWidth(), enabled = { enabled }, onSelect = choose)
}

@Composable
fun AutomationScreen(onBack: () -> Unit, onNew: (String) -> Unit, onOpenRule: (Long) -> Unit, vm: AutomationViewModel = hiltViewModel()) {
    val zh = isZh()
    val context = LocalContext.current
    val rules by vm.rules.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(RuleFilter.All) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val feedback = rememberFeedback()
    val browsing = rememberLazyListState()
    val results = key(query, filter) { rememberLazyListState() } // Keep the unfiltered list at its previous position.
    fun closeSearch() { focus.clearFocus(); searching = false; query = "" }
    BackHandler(searching && !creating) { closeSearch() }
    val chat = { onNew(context.getString(R.string.new_rule_prefill)) }
    val create = { vm.startEditing(); creating = true }
    if (creating) {
        TaskEditor(null, vm, { creating = false }, {
            creating = false
            closeSearch()
            filter = RuleFilter.All
            feedback.show(context.getString(R.string.saved))
            onOpenRule(it)
        }, { creating = false; chat() })
        return
    }
    val matches = rules.filter { row ->
        query.isBlank() || row.spec?.let { it.name.contains(query.trim(), true) || describeTrigger(it.trigger, zh).contains(query.trim(), true) } == true
    }
    val enabledCount = matches.count { it.entity.enabled }
    val shown = matches.filter { r ->
        when (filter) { RuleFilter.All -> true; RuleFilter.On -> r.entity.enabled; RuleFilter.Off -> !r.entity.enabled }
    }
    SettingsPage(stringResource(R.string.automation), if (searching) ::closeSearch else onBack,
        scrollContent = false,
        searchField = if (searching) ({
            HeaderSearch(true, query, R.string.search_rules, rememberHomeMotion(), ::closeSearch) { query = it }
        }) else null,
        actions = {
            if (!searching && rules.isNotEmpty()) {
                IconBtn(R.drawable.dsw_search_outline, { searching = true }, size = 48.dp, iconSize = 20.dp,
                    contentDescription = stringResource(R.string.search_rules))
                DButton(stringResource(R.string.new_), create, size = BtnSize.Sm, icon = R.drawable.dsw_plus_outline)
            }
        }) {
        if (rules.isEmpty()) {
            SettingsCard(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState())) {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DIcon(R.drawable.dsw_alarm_clock_outline, size = 28.dp, tint = Dsh.colors.actionInk)
                    Text(stringResource(R.string.rules_empty_title), style = DshType.base16m)
                    DButton(if (zh) "新建任务" else stringResource(R.string.new_), create, Modifier.fillMaxWidth())
                    DButton(if (zh) "用对话创建" else stringResource(R.string.new_rule_via_chat), chat,
                        Modifier.fillMaxWidth(), variant = BtnVariant.Outline)
                }
            }
        } else {
            TaskOptions(listOf(
                "${stringResource(R.string.filter_all_rules)}  ${matches.size}",
                "${stringResource(R.string.filter_on)}  $enabledCount",
                "${stringResource(R.string.filter_off)}  ${matches.size - enabledCount}",
            ), filter.ordinal) { filter = RuleFilter.entries[it] }
            LazyColumn(Modifier.navigationBarsPadding(), state = if (query.isBlank() && filter == RuleFilter.All) browsing else results,
                contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (shown.isEmpty()) item { EmptyNote(stringResource(R.string.no_matching_rules)) }
                items(shown, key = { it.entity.id }) { r ->
                    RuleCard(r, zh, { onOpenRule(r.entity.id) }) {
                        vm.toggle(r.entity.id, it) { feedback.show(context.getString(R.string.settings_rule_failed), error = true) }
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleCard(r: RuleRow, zh: Boolean, onClick: () -> Unit, onToggle: (Boolean) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val name = r.spec?.name ?: "#${r.entity.id}"
    val last = r.entity.lastFiredAt?.let { stringResource(R.string.rule_last_fired, Fmt.relative(context, it)) }
        ?: stringResource(R.string.rule_never_fired)
    val summary = r.spec?.let { spec ->
        val mode = stringResource(if (spec.action is RuleAction.Steps) R.string.rule_fixed_steps else R.string.rule_agent_run)
        "${describeTrigger(spec.trigger, zh)}\n$mode · $last"
    } ?: last
    SettingsCard {
        SettingsRow(name, summary, onClick, divider = false, leading = {
            DIcon(if (r.spec?.trigger is Trigger.Time) R.drawable.dsw_alarm_clock_outline else R.drawable.dsw_clock_outline,
                size = 22.dp, tint = if (r.entity.enabled) c.actionInk else c.labelSecondary)
        }) { NamedSwitch(name, r.entity.enabled, change = onToggle) }
    }
}

@Composable
private fun TaskEditor(original: RuleSpec?, vm: AutomationViewModel, close: () -> Unit, saved: (Long) -> Unit, chat: (() -> Unit)? = null) {
    val zh = isZh()
    val colors = Dsh.colors
    val feedback = rememberFeedback()
    val failure = stringResource(R.string.sugar_settings_save_failed)
    androidx.compose.runtime.LaunchedEffect(vm.saveFailed) {
        if (vm.saveFailed) feedback.show(failure, error = true)
    }
    val schedule = original?.trigger as? Trigger.Time
    val editableTime = original == null || schedule?.at != null || schedule?.everyMinutes != null
    val agent = original?.action as? RuleAction.Agent
    val steps = original?.action as? RuleAction.Steps
    var name by rememberSaveable { mutableStateOf(original?.name.orEmpty()) }
    var prompt by rememberSaveable { mutableStateOf(agent?.prompt.orEmpty()) }
    var interval by rememberSaveable { mutableStateOf(schedule?.everyMinutes != null) }
    var minutes by rememberSaveable { mutableStateOf(schedule?.everyMinutes?.toString() ?: "60") }
    var time by rememberSaveable { mutableStateOf(schedule?.at ?: "09:00") }
    var days by rememberSaveable { mutableStateOf(schedule?.days.orEmpty()) }
    val invalid = editableTime && if (interval) (minutes.toIntOrNull() ?: 0) < 15 else RuleTime.parse(time) == null
    val ready = !vm.saving && !invalid && name.isNotBlank() && (steps != null || prompt.isNotBlank())
    val back = { if (!vm.saving) close() }
    BackHandler(onBack = back)
    val title = if (original == null) (if (zh) "新建任务" else "New task") else (if (zh) "编辑任务" else "Edit task")
    SettingsPage(title, back, footer = {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (vm.saveFailed) Text(if (zh) "保存失败，请检查任务设置后重试" else "Could not save. Check task settings.",
                Modifier.padding(8.dp), color = colors.error, style = DshType.xs13)
            DButton(when {
                vm.saving -> stringResource(R.string.system_preset_saving)
                original == null -> if (zh) "创建并开启" else "Create and enable"
                else -> stringResource(R.string.save)
            }, {
                val trigger = when {
                    !editableTime -> requireNotNull(original).trigger
                    interval -> Trigger.Time(everyMinutes = minutes.toIntOrNull())
                    else -> Trigger.Time(at = time.trim(), days = days)
                }
                val action = steps ?: RuleAction.Agent(prompt.trim())
                vm.save(original?.copy(name = name.trim(), trigger = trigger, action = action)
                    ?: RuleSpec(name.trim(), trigger, action = action), saved)
            }, Modifier.fillMaxWidth(), enabled = ready)
        }
    }) {
        Column {
            SettingsGroupTitle(if (zh) "任务名称" else "Task name")
            DInput(name, { name = it }, enabled = !vm.saving, placeholder = if (zh) "例如：每日简报" else "Daily briefing")
            SettingsGroupTitle(stringResource(R.string.rule_trigger))
            if (editableTime) {
                TaskOptions(if (zh) listOf("定时", "间隔") else listOf("Time", "Interval"), if (interval) 1 else 0, enabled = !vm.saving) { interval = it == 1 }
                Spacer(Modifier.height(8.dp))
                if (interval) {
                    DInput(minutes, { minutes = it }, enabled = !vm.saving, keyboardType = androidx.compose.ui.text.input.KeyboardType.Number, isError = invalid)
                    Text(if (zh) "间隔分钟数，至少 15 分钟" else "Minutes, minimum 15", Modifier.padding(6.dp), style = DshType.xs13, color = if (invalid) colors.error else colors.labelSecondary)
                } else {
                    DInput(time, { time = it }, enabled = !vm.saving, placeholder = "09:00", isError = invalid)
                    if (invalid) Text(if (zh) "请输入 24 小时时间，如 09:00" else "Use 24-hour time, e.g. 09:00", style = DshType.xs13, color = colors.error)
                    SettingsGroupTitle(if (zh) "重复 · 不选则每天执行" else "Repeat · no selection means daily")
                    Row(Modifier.fillMaxWidth().background(colors.bgLayer1, Radius.lg).padding(4.dp)) {
                        for (day in 1..7) {
                            val checked = day in days
                            Box(Modifier.weight(1f).heightIn(min = 48.dp)
                                .choiceTile(checked, Radius.md, enabled = !vm.saving, role = Role.Checkbox) {
                                    days = if (checked) days - day else (days + day).sorted()
                                }, contentAlignment = Alignment.Center) {
                                Text(weekday(day, zh), style = DshType.xs13m, color = if (checked) colors.selectedInk else colors.labelSecondary)
                            }
                        }
                    }
                }
            } else if (original != null) {
                Text(describeTrigger(original.trigger, zh), Modifier.fillMaxWidth().background(colors.bgLayer1, Radius.lg).padding(16.dp), style = DshType.s14, color = colors.labelPrimary)
            }
            original?.conditions?.forEach { Text(describeCondition(it, zh), Modifier.padding(6.dp), style = DshType.xs13, color = colors.labelSecondary) }
            if (steps == null) {
                SettingsGroupTitle(stringResource(R.string.rule_then))
                DInput(prompt, { prompt = it }, enabled = !vm.saving, placeholder = if (zh) "告诉智能体要做什么" else "What should the agent do?", singleLine = false, minLines = 3, maxLines = 8)
            } else {
                SettingsGroupTitle(stringResource(R.string.rule_fixed_steps))
                steps.steps.forEach { Text("${it.tool} ${it.args}", style = DshType.mono12, color = colors.labelSecondary) }
            }
            if (!original?.allowedTools.isNullOrEmpty()) {
                SettingsGroupTitle(stringResource(R.string.rule_allowed_tools))
                Text(original!!.allowedTools.joinToString(", "), style = DshType.mono12, color = colors.labelSecondary)
            }
            if (chat != null) {
                Spacer(Modifier.height(16.dp))
                DButton(if (zh) "用对话创建" else stringResource(R.string.new_rule_via_chat), chat,
                    Modifier.fillMaxWidth(), variant = BtnVariant.Outline, enabled = !vm.saving)
            }
        }
    }
}

@Composable
fun RuleDetailScreen(onBack: () -> Unit, onOpenSession: (String) -> Unit, vm: AutomationViewModel = hiltViewModel()) {
    val zh = isZh()
    val context = LocalContext.current
    val row by vm.rule.collectAsStateWithLifecycle()
    val runs by vm.runs.collectAsStateWithLifecycle(emptyList())
    var deleting by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var removeFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val r = row
    var editing by rememberSaveable { mutableStateOf(false) }
    val feedback = rememberFeedback()
    if (editing && r?.spec != null) {
        TaskEditor(r.spec, vm, { editing = false }, {
            editing = false
            feedback.show(context.getString(R.string.saved))
        })
        return
    }
    SettingsPage(r?.spec?.name ?: stringResource(R.string.automation), onBack, actions = {
        if (r?.spec != null) DButton(stringResource(R.string.tool_edit), { vm.startEditing(); editing = true }, size = BtnSize.Sm)
    }) {
        if (r == null) return@SettingsPage
        val c = Dsh.colors
        Column {
            val s = r.spec
            SettingsCard {
                val label = stringResource(if (r.entity.enabled) R.string.filter_on else R.string.filter_off)
                SettingsRow(label, divider = false) {
                    NamedSwitch(s?.name ?: label, r.entity.enabled) {
                        vm.toggle(r.entity.id, it) { feedback.show(context.getString(R.string.settings_rule_failed), error = true) }
                    }
                }
            }
            SettingsGroupTitle(stringResource(R.string.rule_when))
            SettingsCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    KeyValue(stringResource(R.string.rule_trigger), s?.let { describeTrigger(it.trigger, zh) } ?: "—")
                    s?.conditions?.forEach { KeyValue(stringResource(R.string.rule_condition), describeCondition(it, zh)) }
                    KeyValue(stringResource(R.string.rule_created), Fmt.dateTime(r.entity.createdAt))
                    KeyValue(stringResource(R.string.rule_last_trigger), r.entity.lastFiredAt?.let { Fmt.dateTime(it) } ?: stringResource(R.string.rule_never_fired))
                }
            }
            SettingsGroupTitle(stringResource(R.string.rule_then))
            SettingsCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when (val a = s?.action) {
                        is RuleAction.Agent -> { Tag(stringResource(R.string.rule_agent_run), Tone.Info); Text(a.prompt, style = DshType.s14, color = c.labelPrimary) }
                        is RuleAction.Steps -> { Tag(stringResource(R.string.rule_fixed_steps), Tone.Success); a.steps.forEachIndexed { i, st -> Text("${i + 1}. ${st.tool} ${st.args}", style = DshType.mono12, color = c.labelSecondary) } }
                        null -> Text("—")
                    }
                    if (!s?.allowedTools.isNullOrEmpty()) {
                        Text(stringResource(R.string.rule_allowed_tools), style = DshType.xs13m, color = c.labelSecondary)
                        Text(s!!.allowedTools.joinToString(", "), style = DshType.mono12, color = c.labelSecondary)
                    }
                }
            }
            SettingsGroupTitle(stringResource(R.string.rule_recent_runs))
            SettingsCard {
                if (runs.isEmpty()) SettingsRow(stringResource(R.string.rule_no_runs), divider = false)
                runs.forEachIndexed { i, run ->
                    val outcome = when {
                        run.outcome == "ok" -> stringResource(R.string.run_outcome_ok)
                        run.outcome == "started" -> stringResource(R.string.run_outcome_started)
                        run.outcome.startsWith("fail") || run.outcome.startsWith("error") ->
                            stringResource(R.string.run_outcome_failed, run.outcome.substringAfter(':', "").trim().ifEmpty { run.outcome })
                        else -> run.outcome
                    }
                    SettingsRow(Fmt.dateTime(run.firedAt), outcome, onClick = run.sessionId?.let { sid -> { onOpenSession(sid) } }, divider = i > 0,
                        leading = { StateDot(when { run.outcome == "ok" -> DotKind.Done; run.outcome == "started" -> DotKind.Info; run.outcome.startsWith("fail") || run.outcome.startsWith("error") -> DotKind.Error; else -> DotKind.Idle }) },
                        trailing = if (run.sessionId != null) ({ Text(stringResource(R.string.open_session), style = DshType.xs13, color = c.actionInk) }) else null)
                }
            }
            Spacer(Modifier.height(20.dp))
            DButton(stringResource(R.string.delete_rule), { removeFailed = false; deleting = true }, variant = BtnVariant.Danger, modifier = Modifier.fillMaxWidth())
        }
    }
    if (deleting && r != null) DDialog({ if (!removing) deleting = false }, stringResource(R.string.delete_rule), buttons = {
        val dialogFeedback = rememberFeedback()
        DButton(stringResource(R.string.cancel), { deleting = false }, variant = BtnVariant.Outline, enabled = !removing)
        DButton(stringResource(R.string.delete), {
            removing = true
            removeFailed = false
            scope.launch {
                try {
                    vm.delete(r.entity.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    removeFailed = true
                    dialogFeedback.show(context.getString(R.string.settings_delete_failed), error = true)
                    return@launch
                } finally {
                    removing = false
                }
                deleting = false
                feedback.show(context.getString(R.string.chat_deleted))
                onBack()
            }
        }, variant = BtnVariant.Danger, enabled = !removing)
    }) {
        if (removeFailed) Text(stringResource(R.string.settings_delete_failed), color = Dsh.colors.error, style = DshType.xs13)
        Text(r.spec?.name ?: "#${r.entity.id}", style = DshType.base16m, color = Dsh.colors.labelPrimary)
        Text(stringResource(R.string.delete_rule_body), style = DshType.s14)
    }
}

fun describeTrigger(t: Trigger, zh: Boolean): String = when (t) {
    is Trigger.Time -> t.at?.let { time ->
        val repeatDays = if (t.days.isEmpty() || t.days.toSet().size == 7) (if (zh) "每天" else "Daily")
            else t.days.sorted().joinToString(if (zh) "、" else ", ", prefix = if (zh) "每周" else "") { weekday(it, zh) }
        "$repeatDays $time"
    }
        ?: t.everyMinutes?.let { if (zh) "每 $it 分钟" else "Every $it min" }
        ?: t.onceAtEpochMs?.let { (if (zh) "单次 · " else "Once · ") + Fmt.dateTime(it) } ?: (if (zh) "单次" else "Once")
    is Trigger.Wifi -> (if (t.connected) (if (zh) "连上 Wi‑Fi" else "Wi‑Fi connected") else (if (zh) "断开 Wi‑Fi" else "Wi‑Fi disconnected")) + (t.ssid?.let { " $it" } ?: "")
    is Trigger.Bluetooth -> (if (t.connected) (if (zh) "蓝牙连接" else "Bluetooth connected") else (if (zh) "蓝牙断开" else "Bluetooth disconnected")) + (t.deviceName?.let { " $it" } ?: "")
    is Trigger.Power -> if (t.connected) (if (zh) "开始充电" else "Charger connected") else (if (zh) "拔掉充电器" else "Charger removed")
    is Trigger.BatteryLow -> (if (zh) "电量降到 " else "Battery at ") + "${t.percent}%"
    is Trigger.Headset -> if (t.plugged) (if (zh) "插入耳机" else "Headset plugged") else (if (zh) "拔出耳机" else "Headset unplugged")
    is Trigger.Screen -> when (t.event) { "on" -> if (zh) "屏幕点亮" else "Screen on"; "off" -> if (zh) "屏幕关闭" else "Screen off"; else -> if (zh) "解锁手机" else "Phone unlocked" }
    is Trigger.Notification -> (if (zh) "收到通知 " else "Notification ") + listOfNotNull(t.packageName, t.keyword).joinToString(" · ")
    is Trigger.AppOpened -> (if (zh) "打开 " else "Opened ") + t.packageName
    is Trigger.Geofence -> (if (t.enter) (if (zh) "到达" else "Arrive") else (if (zh) "离开" else "Leave")) + " ${"%.4f".format(t.lat)},${"%.4f".format(t.lng)}"
}

fun describeCondition(c: Condition, zh: Boolean): String = when (c) {
    is Condition.TimeRange -> (if (zh) "时间 " else "Time ") + "${c.from}–${c.to}"
    is Condition.Days -> (if (zh) "星期" else "Days ") + c.days.joinToString(if (zh) "、" else ", ") { weekday(it, zh) }
    is Condition.Battery -> (if (zh) "电量 " else "Battery ") + listOfNotNull(c.min?.let { "≥$it%" }, c.max?.let { "≤$it%" }).joinToString(" ")
    is Condition.Charging -> if (c.charging) (if (zh) "充电中" else "Charging") else (if (zh) "未充电" else "Not charging")
}

/** 1 = Monday … 7 = Sunday (ISO), as 一…日 / Mon…Sun. */
private fun weekday(d: Int, zh: Boolean): String =
    runCatching { java.time.DayOfWeek.of(d) }.getOrNull()?.let {
        if (zh) "一二三四五六日"[it.value - 1].toString() else it.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
    } ?: d.toString()
