package io.github.jackwener.dsh.feature.automation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import io.github.jackwener.dsh.core.trigger.RuleTime
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import io.github.jackwener.dsh.core.designsystem.EmptyNote
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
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
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.DTopBar
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.KeyValue
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.model.Condition
import io.github.jackwener.dsh.core.model.RuleAction
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.Trigger
import io.github.jackwener.dsh.core.trigger.TriggerHub
import io.github.jackwener.dsh.feature.settings.isZh
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class RuleRow(val entity: RuleEntity, val spec: RuleSpec?)

@HiltViewModel
class AutomationViewModel @Inject constructor(private val hub: TriggerHub, private val dao: RuleDao, saved: SavedStateHandle) : ViewModel() {
    val rules = dao.observe().map { list -> list.map { RuleRow(it, hub.decode(it)) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val ruleId: Long? = saved.get<String>("id")?.toLongOrNull()
    val rule = (ruleId?.let { id -> dao.observeOne(id).map { e -> e?.let { RuleRow(it, hub.decode(it)) } } } ?: emptyFlow())
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val runs: Flow<List<RuleRunEntity>> = ruleId?.let { dao.runs(it) } ?: emptyFlow()
    fun toggle(id: Long, on: Boolean) = viewModelScope.launch { hub.setEnabled(id, on) }
    fun delete(id: Long) = viewModelScope.launch { hub.delete(id) }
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
private fun taskBackground() = if (Dsh.colors.isDark) Dsh.colors.bgBase else Color(0xFFF1F4FA)

@Composable
private fun taskAccent() = if (Dsh.colors.isDark) Color(0xFFA3C4FF) else Color(0xFF275EC5)

@Composable
private fun TaskOptions(labels: List<String>, selected: Int, choose: (Int) -> Unit) {
    val colors = Dsh.colors
    Row(Modifier.fillMaxWidth().selectableGroup().background(colors.bgLayer1, Radius.lg).padding(4.dp)) {
        labels.forEachIndexed { index, label ->
            val active = index == selected
            Box(Modifier.weight(1f).clip(Radius.md)
                .background(if (active) taskAccent() else Color.Transparent)
                .selectable(active, role = Role.RadioButton) { choose(index) }
                .heightIn(min = 40.dp).padding(4.dp), contentAlignment = Alignment.Center) {
                Text(label, style = DshType.xs13m, color = if (active) colors.bgLayer1 else colors.labelSecondary)
            }
        }
    }
}

@Composable
private fun TaskHeading(label: String) {
    Text(label, Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp), style = DshType.xs13m, color = Dsh.colors.labelSecondary)
}

@Composable
fun AutomationScreen(onBack: () -> Unit, onNew: (String) -> Unit, onOpenRule: (Long) -> Unit, vm: AutomationViewModel = hiltViewModel()) {
    val c = Dsh.colors
    val zh = isZh()
    val context = LocalContext.current
    val rules by vm.rules.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(RuleFilter.All) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val chat = { onNew(context.getString(R.string.new_rule_prefill)) }
    val create = { vm.startEditing(); creating = true }
    if (creating) {
        TaskEditor(null, vm, { creating = false }, {
            creating = false
            query = ""
            filter = RuleFilter.All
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
    Column(Modifier.fillMaxSize().background(taskBackground()).statusBarsPadding().imePadding()) {
        DTopBar(stringResource(R.string.automation), onBack) {
            DButton(stringResource(R.string.new_), create, size = BtnSize.Sm, icon = R.drawable.dsw_plus_outline, modifier = Modifier.padding(end = 8.dp))
        }
        if (rules.isNotEmpty()) Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DInput(query, { query = it }, placeholder = stringResource(R.string.search_rules), minHeight = 36.dp)
            TaskOptions(listOf(
                "${stringResource(R.string.filter_all_rules)}  ${matches.size}",
                "${stringResource(R.string.filter_on)}  $enabledCount",
                "${stringResource(R.string.filter_off)}  ${matches.size - enabledCount}",
            ), filter.ordinal) { filter = RuleFilter.entries[it] }
        }
        if (rules.isEmpty()) Column(Modifier.padding(16.dp).fillMaxWidth().background(c.bgLayer1, Radius.xl).verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            DIcon(R.drawable.dsw_alarm_clock_outline, size = 32.dp, tint = taskAccent())
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.rules_empty_title), style = DshType.base16m, color = c.labelPrimary)
            Spacer(Modifier.height(6.dp))
            Text(if (zh) "设置时间和执行内容，或直接告诉智能体。" else stringResource(R.string.rules_empty_body), style = DshType.xs13, color = c.labelSecondary)
            Spacer(Modifier.height(16.dp))
            DButton(if (zh) "新建任务" else stringResource(R.string.new_), create, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            DButton(if (zh) "用对话创建" else stringResource(R.string.new_rule_via_chat), chat, Modifier.fillMaxWidth(), variant = BtnVariant.Outline)
        } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (shown.isEmpty()) item { EmptyNote(stringResource(R.string.no_matching_rules)) }
            items(shown, key = { it.entity.id }) { r -> RuleCard(r, zh, { onOpenRule(r.entity.id) }) { vm.toggle(r.entity.id, it) } }
            item { Spacer(Modifier.navigationBarsPadding()) }
        }
    }
}

@Composable
private fun RuleCard(r: RuleRow, zh: Boolean, onClick: () -> Unit, onToggle: (Boolean) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().clip(Radius.lg).background(c.bgLayer1).border(Hairline, c.borderL2, Radius.lg).pressable(onClick, Radius.lg)
        .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val tint = if (r.entity.enabled) taskAccent() else c.labelTertiary
        Box(Modifier.size(36.dp).clip(Radius.tile).background(tint.copy(alpha = 0.1f)), contentAlignment = Alignment.Center) {
            DIcon(if (r.spec?.trigger is Trigger.Time) R.drawable.dsw_alarm_clock_outline else R.drawable.dsw_clock_outline, size = 18.dp, tint = tint)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(r.spec?.name ?: "#${r.entity.id}", style = DshType.s14m, color = if (r.entity.enabled) c.labelPrimary else c.labelTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            r.spec?.let { Text(describeTrigger(it.trigger, zh), style = DshType.xs13, color = c.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                r.spec?.let { Tag(stringResource(if (it.action is RuleAction.Steps) R.string.rule_fixed_steps else R.string.rule_agent_run), if (it.action is RuleAction.Steps) Tone.Success else Tone.Info) }
                Text(r.entity.lastFiredAt?.let { stringResource(R.string.rule_last_fired, Fmt.relative(context, it)) } ?: stringResource(R.string.rule_never_fired),
                    style = DshType.xxs12, color = c.labelTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            DSwitch(r.entity.enabled, onToggle)
            Text(stringResource(if (r.entity.enabled) R.string.filter_on else R.string.filter_off), style = DshType.xxs12, color = tint)
        }
    }
}

@Composable
private fun TaskEditor(original: RuleSpec?, vm: AutomationViewModel, close: () -> Unit, saved: (Long) -> Unit, chat: (() -> Unit)? = null) {
    val zh = isZh()
    val colors = Dsh.colors
    val schedule = original?.trigger as? Trigger.Time
    val editableTime = original == null || schedule?.at != null || schedule?.everyMinutes != null
    val agent = original?.action as? RuleAction.Agent
    var name by rememberSaveable { mutableStateOf(original?.name.orEmpty()) }
    var prompt by rememberSaveable { mutableStateOf(agent?.prompt.orEmpty()) }
    var interval by rememberSaveable { mutableStateOf(schedule?.everyMinutes != null) }
    var minutes by rememberSaveable { mutableStateOf(schedule?.everyMinutes?.toString() ?: "60") }
    var time by rememberSaveable { mutableStateOf(schedule?.at ?: "09:00") }
    var days by rememberSaveable { mutableStateOf(schedule?.days.orEmpty()) }
    val invalid = editableTime && if (interval) (minutes.toIntOrNull() ?: 0) < 15 else RuleTime.parse(time) == null
    val ready = !vm.saving && !invalid && name.isNotBlank() && (original?.action is RuleAction.Steps || prompt.isNotBlank())
    val back = { if (!vm.saving) close() }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(taskBackground()).statusBarsPadding().imePadding()) {
        DTopBar(if (original == null) (if (zh) "新建任务" else "New task") else (if (zh) "编辑任务" else "Edit task"), back)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp)) {
            if (chat != null) DButton(if (zh) "用对话创建复杂任务" else stringResource(R.string.new_rule_via_chat), chat,
                Modifier.fillMaxWidth(), variant = BtnVariant.Outline, enabled = !vm.saving)
            TaskHeading(if (zh) "任务名称" else "Task name")
            DInput(name, { name = it }, placeholder = if (zh) "例如：每日简报" else "Daily briefing")
            TaskHeading(stringResource(R.string.rule_trigger))
            if (editableTime) {
                TaskOptions(if (zh) listOf("定时", "间隔") else listOf("Time", "Interval"), if (interval) 1 else 0) { interval = it == 1 }
                Spacer(Modifier.height(8.dp))
                if (interval) {
                    DInput(minutes, { minutes = it }, keyboardType = androidx.compose.ui.text.input.KeyboardType.Number, isError = invalid)
                    Text(if (zh) "间隔分钟数，至少 15 分钟" else "Minutes, minimum 15", Modifier.padding(6.dp), style = DshType.xs13, color = if (invalid) colors.error else colors.labelSecondary)
                } else {
                    DInput(time, { time = it }, placeholder = "09:00", isError = invalid)
                    if (invalid) Text(if (zh) "请输入 24 小时时间，如 09:00" else "Use 24-hour time, e.g. 09:00", style = DshType.xs13, color = colors.error)
                    TaskHeading(if (zh) "重复 · 不选则每天执行" else "Repeat · no selection means daily")
                    Row(Modifier.fillMaxWidth().background(colors.bgLayer1, Radius.lg).padding(4.dp)) {
                        for (day in 1..7) {
                            val checked = day in days
                            Box(Modifier.weight(1f).clip(Radius.md).background(if (checked) taskAccent() else Color.Transparent)
                                .selectable(checked, role = Role.Checkbox) { days = if (checked) days - day else (days + day).sorted() }
                                .heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                                Text(weekday(day, zh), style = DshType.xs13m, color = if (checked) colors.bgLayer1 else colors.labelSecondary)
                            }
                        }
                    }
                }
            } else if (original != null) {
                Text(describeTrigger(original.trigger, zh), Modifier.fillMaxWidth().background(colors.bgLayer1, Radius.lg).padding(16.dp), style = DshType.s14, color = colors.labelPrimary)
            }
            original?.conditions?.forEach { Text(describeCondition(it, zh), Modifier.padding(6.dp), style = DshType.xs13, color = colors.labelSecondary) }
            val steps = original?.action as? RuleAction.Steps
            if (steps == null) {
                TaskHeading(if (zh) "执行内容" else "Instructions")
                DInput(prompt, { prompt = it }, placeholder = if (zh) "告诉智能体要做什么" else "What should the agent do?", singleLine = false, minLines = 3, maxLines = 8)
            } else {
                TaskHeading(stringResource(R.string.rule_fixed_steps))
                steps.steps.forEach { Text("${it.tool} ${it.args}", style = DshType.mono12, color = colors.labelSecondary) }
            }
            if (!original?.allowedTools.isNullOrEmpty()) {
                TaskHeading(stringResource(R.string.rule_allowed_tools))
                Text(original!!.allowedTools.joinToString(", "), style = DshType.mono12, color = colors.labelSecondary)
            }
            if (vm.saveFailed) Text(if (zh) "保存失败，请检查任务设置后重试" else "Could not save. Check task settings.", Modifier.padding(8.dp), color = colors.error, style = DshType.xs13)
            Spacer(Modifier.height(20.dp))
            DButton(when {
                vm.saving -> if (zh) "保存中…" else "Saving…"
                original == null -> if (zh) "创建并开启" else "Create and enable"
                else -> if (zh) "保存修改" else "Save changes"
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
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun RuleDetailScreen(onBack: () -> Unit, onOpenSession: (String) -> Unit, vm: AutomationViewModel = hiltViewModel()) {
    val c = Dsh.colors
    val zh = isZh()
    val context = LocalContext.current
    val row by vm.rule.collectAsStateWithLifecycle()
    val runs by vm.runs.collectAsStateWithLifecycle(emptyList())
    var deleting by remember { mutableStateOf(false) }
    val r = row
    var editing by rememberSaveable { mutableStateOf(false) }
    if (editing && r?.spec != null) {
        TaskEditor(r.spec, vm, { editing = false }, { editing = false })
        return
    }
    Column(Modifier.fillMaxSize().background(taskBackground()).statusBarsPadding()) {
        DTopBar(r?.spec?.name ?: stringResource(R.string.automation), onBack) {
            if (r?.spec != null) DButton(if (zh) "编辑" else "Edit", { vm.startEditing(); editing = true }, Modifier.padding(end = 8.dp), size = BtnSize.Sm)
        }
        if (r == null) return@Column
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding()) {
            val s = r.spec
            SettingsCard {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (r.entity.enabled) R.string.filter_on else R.string.filter_off), Modifier.weight(1f), style = DshType.s14m, color = if (r.entity.enabled) taskAccent() else c.labelSecondary)
                    DSwitch(r.entity.enabled, { on -> vm.toggle(r.entity.id, on) })
                }
            }
            TaskHeading(stringResource(R.string.rule_when))
            SettingsCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    KeyValue(stringResource(R.string.rule_trigger), s?.let { describeTrigger(it.trigger, zh) } ?: "—")
                    s?.conditions?.forEach { KeyValue(stringResource(R.string.rule_condition), describeCondition(it, zh)) }
                    KeyValue(stringResource(R.string.rule_created), Fmt.dateTime(r.entity.createdAt))
                    KeyValue(stringResource(R.string.rule_last_trigger), r.entity.lastFiredAt?.let { Fmt.dateTime(it) } ?: stringResource(R.string.rule_never_fired))
                }
            }
            TaskHeading(stringResource(R.string.rule_then))
            SettingsCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when (val a = s?.action) {
                        is RuleAction.Agent -> { Tag(stringResource(R.string.rule_agent_run), Tone.Info); Text(a.prompt, style = DshType.s14, color = c.labelPrimary) }
                        is RuleAction.Steps -> { Tag(stringResource(R.string.rule_fixed_steps), Tone.Success); a.steps.forEachIndexed { i, st -> Text("${i + 1}. ${st.tool} ${st.args}", style = DshType.mono12, color = c.labelSecondary) } }
                        null -> Text("—")
                    }
                    if (!s?.allowedTools.isNullOrEmpty()) {
                        Text(stringResource(R.string.rule_allowed_tools), style = DshType.xs13m, color = c.labelTertiary)
                        Text(s!!.allowedTools.joinToString(", "), style = DshType.mono12, color = c.labelSecondary)
                    }
                }
            }
            TaskHeading(stringResource(R.string.rule_recent_runs))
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
                        trailing = if (run.sessionId != null) ({ Text(stringResource(R.string.open_session), style = DshType.xs13, color = c.link) }) else null)
                }
            }
            Spacer(Modifier.height(20.dp))
            DButton(stringResource(R.string.delete_rule), { deleting = true }, variant = BtnVariant.Danger, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(24.dp))
        }
    }
    if (deleting && r != null) DDialog({ deleting = false }, stringResource(R.string.delete_rule), buttons = {
        DButton(stringResource(R.string.cancel), { deleting = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.delete), { deleting = false; vm.delete(r.entity.id); onBack() }, variant = BtnVariant.Danger)
    }) { Text(stringResource(R.string.delete_rule_body), style = DshType.s14) }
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
