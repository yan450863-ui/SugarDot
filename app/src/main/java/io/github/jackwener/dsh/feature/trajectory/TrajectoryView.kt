package io.github.jackwener.dsh.feature.trajectory

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.jackwener.dsh.feature.settings.SettingsPage
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshColors
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.ChoiceStrip
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.RecordKind
import io.github.jackwener.dsh.core.session.RecordStatus
import io.github.jackwener.dsh.core.session.TrajRecord
import io.github.jackwener.dsh.core.session.TrajTurn
import io.github.jackwener.dsh.feature.conversation.ConversationController
import io.github.jackwener.dsh.feature.conversation.ToolPresentation

private const val PAGE_TURNS = 12

private val TrajRecord.toolCall get() = kind == RecordKind.Tool || kind == RecordKind.Subtool
private val TrajRecord.lane get() = when {
    toolCall -> 2
    kind == RecordKind.User || kind == RecordKind.Context -> 0
    else -> 1
}
private val TrajRecord.issue get() = kind == RecordKind.Error || status == RecordStatus.Failed || status == RecordStatus.Interrupted
private enum class RecordFilter {
    All, Tools, Issues;
    fun accepts(record: TrajRecord) = when (this) {
        All -> true
        Tools -> record.toolCall
        Issues -> record.issue
    }
}

private sealed interface Row_ { val key: String }
private data class TurnRow(val turn: TrajTurn) : Row_ { override val key get() = "h_" + turn.key }
private data class RecRow(val rec: TrajRecord, val turn: TrajTurn) : Row_ { override val key get() = "r_" + rec.id + "_" + turn.key }

@Composable
internal fun TraceHost(vm: ConversationController) {
    val request by vm.traceRequest.collectAsStateWithLifecycle()
    val entry = request ?: return
    val live by vm.live.collectAsStateWithLifecycle()
    if (entry.sessionId != live.sessionId) {
        LaunchedEffect(entry) { vm.traceRequest.compareAndSet(entry, null) }
        return
    }
    Dialog(onDismissRequest = vm::closeDetails,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = androidx.compose.ui.platform.LocalView.current
        val dark = Dsh.colors.isDark
        androidx.compose.runtime.SideEffect {
            val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
            if (window != null) androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        SettingsPage(stringResource(R.string.w_trace), vm::closeDetails, scrollContent = false, serviceStyle = true) {
            TrajectoryView(vm, entry.start, entry.number)
        }
    }
}

@Composable
fun TrajectoryView(vm: ConversationController, start: Long? = null, number: Int? = null) {
    val c = Dsh.colors
    val traj by vm.trajectory.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val focus by vm.focusRecord.collectAsStateWithLifecycle()
    val t = traj
    if (t == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.traj_loading), style = DshType.xs13, color = c.labelTertiary) }
        return
    }
    val context = LocalContext.current
    var shownTurns by remember(live.sessionId) { mutableIntStateOf(PAGE_TURNS) }
    var locating by remember(live.sessionId, start, number) { mutableStateOf(start != null || number != null) }
    val initial = remember(t, start, number) {
        t.turns.firstOrNull { it.start == start && it.number == number }
            ?: number?.let { n -> t.turns.firstOrNull { it.number == n } }
    }
    val collapsed = remember(live.sessionId) { mutableStateMapOf<String, Boolean>() }
    var inspecting by remember(live.sessionId) { mutableStateOf<TrajRecord?>(null) }
    var filter by remember(live.sessionId) { mutableStateOf(RecordFilter.All) }
    val records = remember(t) { t.records }
    val turns = remember(t, filter) { t.turns.filter { turn -> turn.records.any(filter::accepts) } }
    val rows = remember(turns, shownTurns, filter, collapsed.toMap()) {
        turns.takeLast(shownTurns).flatMap { turn ->
            listOf<Row_>(TurnRow(turn)) + if (collapsed[turn.key] == true) emptyList()
            else turn.records.filter(filter::accepts).map { RecRow(it, turn) }
        }
    }
    val list = rememberLazyListState()
    var jump by remember(live.sessionId) { mutableStateOf<String?>(null) }
    val hasMore = turns.size > shownTurns
    val offset = if (hasMore) 1 else 0
    var follow by remember(live.sessionId) { mutableStateOf(!locating) }
    val atBottom by remember { derivedStateOf { !list.canScrollForward } }
    LaunchedEffect(list.isScrollInProgress) { if (!locating && !list.isScrollInProgress) follow = atBottom }
    LaunchedEffect(locating, initial?.key, rows.size, offset) {
        if (!locating) return@LaunchedEffect
        if (initial != null && initial in turns) {
            val index = rows.indexOfFirst { it is TurnRow && it.turn.key == initial.key }
            if (index < 0) {
                shownTurns = turns.size - turns.indexOf(initial)
                return@LaunchedEffect
            }
            list.scrollToItem(index + offset)
        }
        locating = false
    }
    val target = focus ?: jump
    LaunchedEffect(rows.size, live.running, filter) { if (!locating && !list.isScrollInProgress && follow && target == null && rows.isNotEmpty()) list.scrollToItem(rows.size - 1 + offset) }
    LaunchedEffect(target, t, rows, offset, filter) {
        val id = target ?: return@LaunchedEffect
        if (focus != null && filter != RecordFilter.All) {
            filter = RecordFilter.All
            return@LaunchedEffect
        }
        val turnIdx = turns.indexOfFirst { tt -> tt.records.any { it.id == id } }
        if (turnIdx < 0) return@LaunchedEffect
        follow = false
        val idx = rows.indexOfFirst { it is RecRow && it.rec.id == id }
        if (idx < 0) {
            shownTurns = maxOf(shownTurns, turns.size - turnIdx)
            collapsed.remove(turns[turnIdx].key)
            return@LaunchedEffect
        }
        list.scrollToItem(idx + offset)
        jump = null
        if (focus == id) {
            inspecting = (rows[idx] as RecRow).rec
            vm.focusRecord.value = null
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 420.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.45f
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val calls = remember(records) { records.count { it.toolCall } }
            val failed = remember(records) { records.count { it.issue } }
            if (!compact) Column(Modifier.fillMaxWidth().background(c.floating, Radius.lg).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.header_counts, t.turns.count { it.number != null }, calls),
                    style = DshType.s14m, color = c.labelPrimary)
                val metrics = listOfNotNull(
                    (t.end - t.start).takeIf { it > 0 }?.let { Fmt.duration(context, it) },
                    if (!t.usage.isEmpty) stringResource(R.string.traj_io_tokens, Fmt.tokens(t.usage.input), Fmt.tokens(t.usage.output)) else null,
                    t.usage.cacheHitRate?.let { stringResource(R.string.usage_cache_hit_short, (if (t.usage.cachePartial) "≈" else "") + Fmt.percent(it)) }
                )
                if (metrics.isNotEmpty()) Text(metrics.joinToString(" · "), style = DshType.xxs12, color = c.labelSecondary)
                if (records.isNotEmpty()) {
                    Timeline(records, t.start, t.end, Modifier) { rec ->
                        if (!filter.accepts(rec)) filter = RecordFilter.All
                        jump = rec.id
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                        for (kind in listOf(RecordKind.User, RecordKind.Assistant, RecordKind.Tool)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(7.dp).background(kindColor(kind, c), Radius.sm))
                                Text(stringResource(kindLabel(kind)), Modifier.padding(start = 5.dp), style = DshType.xxs12, color = c.labelSecondary)
                            }
                        }
                    }
                }
            }
            ChoiceStrip(listOf(stringResource(R.string.sd_filter_all), stringResource(R.string.traj_tool_filter) + " $calls",
                stringResource(R.string.traj_issues, failed)), filter.ordinal, Modifier.fillMaxWidth()) { index ->
                filter = RecordFilter.entries[index]
                jump = null
                follow = true
                shownTurns = PAGE_TURNS
                collapsed.clear()
            }
            LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
                if (hasMore) item(key = "more") {
                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        DButton(stringResource(R.string.traj_load_earlier), { follow = false; shownTurns += PAGE_TURNS }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                    }
                }
                items(rows, key = { it.key }) { r ->
                    when (r) {
                        is TurnRow -> TurnHeaderRow(r.turn, collapsed[r.turn.key] == true) { collapsed[r.turn.key] = !(collapsed[r.turn.key] ?: false) }
                        is RecRow -> RecordRow(r.rec, r.turn) { inspecting = r.rec }
                    }
                }
                if (turns.isEmpty()) item { Text(stringResource(if (records.isEmpty()) R.string.traj_empty else R.string.traj_filter_empty),
                    Modifier.padding(24.dp), style = DshType.xs13, color = c.labelTertiary) }
            }
        }
    }
    inspecting?.let { rec -> Inspector(rec, live.sessionId) { inspecting = null } }
}

fun kindColor(k: RecordKind, c: DshColors): Color = when (k) {
    RecordKind.User -> c.kindMessages
    RecordKind.Context -> c.kindSystem
    RecordKind.Assistant -> c.business
    RecordKind.Tool -> c.kindTools
    RecordKind.Subtool -> c.kindTools.copy(alpha = 0.6f)
    RecordKind.Compaction -> c.warn
    RecordKind.Error -> c.error
}

fun kindLabel(k: RecordKind) = when (k) {
    RecordKind.User -> R.string.kind_user
    RecordKind.Context -> R.string.kind_context
    RecordKind.Assistant -> R.string.kind_assistant
    RecordKind.Tool -> R.string.kind_tool
    RecordKind.Subtool -> R.string.kind_subtool
    RecordKind.Compaction -> R.string.kind_compacted
    RecordKind.Error -> R.string.kind_error
}

/** Overview strip: every record as a segment on the session's time axis, colored by kind. */
@Composable
private fun Timeline(records: List<TrajRecord>, start: Long, end: Long, modifier: Modifier, onPick: (TrajRecord) -> Unit) {
    val c = Dsh.colors
    val span = (end - start).coerceAtLeast(1)
    val pick by rememberUpdatedState(onPick)
    Canvas(modifier.fillMaxWidth().height(48.dp).clip(Radius.sm).background(c.selector).pointerInput(records, start, end) {
        detectTapGestures { p ->
            val at = start + (p.x / size.width * span).toLong()
            val lane = ((p.y - 4.dp.toPx()) * 3 / (size.height - 8.dp.toPx())).toInt().coerceIn(0, 2)
            records.filter { it.lane == lane }.ifEmpty { records }.minByOrNull { r ->
                if (at in r.start..(r.end ?: end)) 0L
                else minOf(kotlin.math.abs(r.start - at), kotlin.math.abs((r.end ?: end) - at))
            }?.let(pick)
        }
    }) {
        val laneH = (size.height - 8.dp.toPx()) / 3
        records.forEach { r ->
            val x = ((r.start - start).toFloat() / span * size.width).coerceIn(0f, (size.width - 2.dp.toPx()).coerceAtLeast(0f))
            val w = (((r.end ?: end) - r.start).toFloat() / span * size.width).coerceAtLeast(2.dp.toPx())
            val y = 4.dp.toPx() + r.lane * laneH
            drawRoundRect(kindColor(r.kind, c), Offset(x, y + 1), Size(w, laneH - 2), CornerRadius(2.dp.toPx()))
        }
    }
}

@Composable
private fun TurnHeaderRow(turn: TrajTurn, collapsed: Boolean, onToggle: () -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().clip(Radius.lg)
        .background(c.brandPrimary.copy(alpha = if (c.isDark) .15f else .08f))
        .pressable(onToggle, Radius.lg).heightIn(min = 48.dp).padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(turn.number?.let { stringResource(R.string.traj_turn, it) } ?: stringResource(R.string.traj_between),
                Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary)
            Text(Fmt.dateTime(turn.start), style = DshType.xxs12, color = c.labelSecondary)
            Spacer(Modifier.width(6.dp))
            Chevron(open = !collapsed)
        }
        if (turn.number != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            turnSummary(context, turn).forEach { Text(it, style = DshType.xxs12, color = c.labelSecondary) }
        }
    }
}

/** 用时 · 调用次数 · Token · 缓存命中 · 首次反馈 for one turn; parts the log has no data for are left out. */
private fun turnSummary(context: android.content.Context, turn: TrajTurn): List<String> {
    return listOfNotNull(
        turn.end?.let { context.getString(R.string.traj_turn_took, Fmt.duration(context, it - turn.start)) },
        context.getString(R.string.traj_turn_calls, turn.toolCalls),
        turn.usage.takeIf { !it.isEmpty }?.let { "${Fmt.tokens(it.total)} Token" },
        turn.usage.takeIf { !it.isEmpty }?.let { usage ->
            val rate = usage.cacheHitRate?.let { (if (usage.cachePartial) "≈" else "") + Fmt.percent(it) } ?: "—"
            context.getString(R.string.usage_cache_hit_short,
                rate)
        },
        turn.firstOutputMs?.let { context.getString(R.string.traj_turn_first, Fmt.shortDuration(it)) },
    )
}

@Composable
private fun RecordRow(r: TrajRecord, turn: TrajTurn, onClick: () -> Unit) {
    val c = Dsh.colors
    val title = when (r.kind) {
        RecordKind.Tool, RecordKind.Subtool -> stringResource(ToolPresentation.info(r.toolName ?: r.title).title) + " · " + (r.toolName ?: r.title)
        RecordKind.Compaction -> stringResource(R.string.traj_compaction, r.title)
        RecordKind.Assistant -> r.title.ifBlank { stringResource(R.string.traj_tool_calls_only) }
        else -> r.title
    }
    val turnSpan = ((turn.end ?: System.currentTimeMillis()) - turn.start).coerceAtLeast(1)
    val accent = if (r.issue) c.error else kindColor(r.kind, c)
    Row(Modifier.padding(top = 5.dp, start = if (r.kind == RecordKind.Subtool) 16.dp else 0.dp)
        .fillMaxWidth().clip(Radius.md).background(c.floating).pressable(onClick, Radius.md)
        .heightIn(min = 56.dp).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.padding(top = 5.dp).size(8.dp).background(accent, Radius.sm).align(Alignment.Top))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tag(stringResource(kindLabel(r.kind)), when (r.kind) { RecordKind.Error -> Tone.Error; RecordKind.User -> Tone.Info; RecordKind.Compaction -> Tone.Warn; else -> Tone.Neutral })
                if (r.step != null && r.kind == RecordKind.Assistant) Text(stringResource(R.string.traj_step, r.step), style = DshType.xxxs11, color = c.labelCaption)
                Text(Fmt.dateTime(r.start).substringAfter(' '), style = DshType.xxxs11, color = c.labelSecondary)
                if (r.status == RecordStatus.Pending) Spinner(12.dp)
                else r.duration?.takeIf { r.kind != RecordKind.User && r.kind != RecordKind.Context }?.let { Text(Fmt.shortDuration(it), style = DshType.mono11, color = c.labelTertiary) }
                r.usage?.takeIf { !it.isEmpty }?.let { Text("${Fmt.tokens(it.total)} Token", style = DshType.mono11, color = c.labelCaption) }
            }
            Text(title.take(320).replace('\n', ' '), style = DshType.s14m, color = if (r.issue) c.error else c.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (r.toolCall) r.output?.take(512)?.trimStart()?.takeUnless {
                it.startsWith("{") || it.startsWith("[{")
            }?.lineSequence()?.firstOrNull { it.isNotBlank() }?.let {
                Text(it.take(160), style = DshType.xxs12, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // Relative duration bar inside the turn.
            r.duration?.let { d ->
                Box(Modifier.padding(top = 3.dp).fillMaxWidth().height(2.dp)) {
                    val startFrac = ((r.start - turn.start).toFloat() / turnSpan).coerceIn(0f, 1f)
                    Row(Modifier.fillMaxWidth()) {
                        if (startFrac > 0f) Spacer(Modifier.weight(startFrac))
                        Box(Modifier.weight((d.toFloat() / turnSpan).coerceIn(0.005f, 1f)).height(2.dp).clip(Radius.xs).background(kindColor(r.kind, c).copy(alpha = 0.5f)))
                        val rest = 1f - startFrac - (d.toFloat() / turnSpan).coerceIn(0.005f, 1f)
                        if (rest > 0f) Spacer(Modifier.weight(rest))
                    }
                }
            }
        }
    }
}
