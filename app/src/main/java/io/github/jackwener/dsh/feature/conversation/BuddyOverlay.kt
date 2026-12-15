package io.github.jackwener.dsh.feature.conversation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*

internal data class BuddyProgress(val turn: Turn?, val activity: SessionActivity, val updatedAt: Long) {
    val success get() = turn?.endReason == EndReason.Done
    val label get() = when (turn?.endReason) {
        EndReason.Done -> R.string.reply_status_done_short
        EndReason.Error -> R.string.sugar_status_failed
        EndReason.NeedsUser -> R.string.waiting_answer_inline
        EndReason.MaxTokens -> R.string.output_cap
        null -> if (activity.kind == SessionActivityKind.Idle) R.string.subagent_idle else sessionActivityLabel(activity)
        else -> R.string.turn_stopped
    }
}

internal data class Buddy(val id: String, val style: BuddyStyle, val progress: BuddyProgress?, val title: String) {
    val label get() = progress?.label ?: R.string.preparing_turn
    val active get() = progress == null || progress.activity.kind != SessionActivityKind.Idle && progress.turn?.endReason == null
}

internal val LocalBuddies = compositionLocalOf { emptyList<Buddy>() }

@Composable
private fun BuddyCard(buddy: Buddy, position: IntOffset, bounds: BuddyBounds, diameter: Int,
                      occupied: Collection<IntOffset>, close: () -> Unit, dress: () -> Unit) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val colors = Dsh.colors
    val progress = buddy.progress
    val turn = progress?.turn
    val status = stringResource(buddy.label)
    val tool = progress?.activity?.tool
    val detail = when {
        turn?.error != null -> turn.error.message
        turn?.reply != null -> turn.reply?.text
        tool != null -> stringResource(ToolPresentation.info(tool.name).title)
        else -> turn?.todos?.firstOrNull { it.status == "in_progress" }?.content
    }?.trim()?.take(360).orEmpty()
    Surface(Modifier.absoluteOffset { bounds.cardPosition(position, size, diameter, occupied) }
        .widthIn(max = 248.dp).onSizeChanged { size = it }.zIndex(1f),
        shape = Radius.lg, color = colors.bgLayer2, shadowElevation = 6.dp) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 14.dp, end = 6.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(buddy.style.role.label), Modifier.weight(1f), style = DshType.base16m, color = colors.labelPrimary)
                IconBtn(R.drawable.dsw_close_outline, close, size = 44.dp, contentDescription = stringResource(R.string.close))
            }
            if (buddy.title.isNotBlank() && buddy.title != detail) Text(buddy.title, style = DshType.s14m,
                color = colors.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank() && detail != status) Text(detail, Modifier.padding(end = 8.dp), style = DshType.s14,
                color = colors.labelSecondary, maxLines = 5, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(status, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = DshType.xs13,
                    color = when {
                        progress?.success == true -> colors.success
                        turn?.error != null -> colors.error
                        else -> colors.selectionAccent
                    })
                TextButton(onClick = dress) { Text(stringResource(R.string.buddy_dress)) }
            }
        }
    }
}

@Composable
internal fun BuddyOverlay(vm: HomeViewModel, parent: String, start: Long, content: @Composable () -> Unit) {
    val children by remember(vm, parent) { vm.subagents(parent) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val current = remember(children, parent, start) {
        children.filter { it.parentId == parent && (it.running || it.createdAt >= start) }
            .sortedWith(compareBy({ it.createdAt }, { it.id }))
    }
    val preferences = LocalContext.current.getSharedPreferences(BuddyStyle.PREFERENCES, 0)
    val ids = current.map { it.id }
    val styles = remember(parent, ids) {
        assignBuddies(ids, preferences.buddyStyle(BuddyStyle.FAVORITE)) { preferences.buddyStyle("agent/$it") }
            .toList().toMutableStateMap()
    }
    LaunchedEffect(parent, ids) {
        if (ids.isNotEmpty()) {
            val editor = preferences.edit()
            for (id in ids) if (!preferences.contains("agent/$id")) editor.putString("agent/$id", styles.getValue(id).encode())
            editor.apply()
        }
    }
    val buddies = current.map { child ->
        key(child.id) {
            val progress by remember(vm, child.id) { vm.buddyProgress(child.id) }.collectAsStateWithLifecycle(initialValue = null)
            Buddy(child.id, styles.getValue(child.id), progress, child.title)
        }
    }
    CompositionLocalProvider(LocalBuddies provides buddies) { content() }
    if (buddies.isNotEmpty()) key(parent, start) {
        BuddyLayer(buddies) { id, style ->
            styles[id] = style
            preferences.edit().putString("agent/$id", style.encode()).apply()
        }
    }
}

@Composable
private fun BuddyLayer(buddies: List<Buddy>, change: (String, BuddyStyle) -> Unit) {
    val docks = remember { mutableStateMapOf<String, BuddyDock>() }
    var selected by remember { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val density = LocalDensity.current
    val diameter = with(density) { 48.dp.roundToPx() }
    val gap = with(density) { 56.dp.roundToPx() }
    BoxWithConstraints(Modifier.fillMaxSize().padding(4.dp)) {
        if (constraints.maxWidth < diameter || constraints.maxHeight < diameter) return@BoxWithConstraints
        val bounds = remember(constraints, diameter, gap) {
            BuddyBounds(constraints.maxWidth - diameter, constraints.maxHeight - diameter, gap)
        }
        val positions = remember(bounds, buddies.map { it.id }, docks.toMap()) {
            val result = linkedMapOf<String, IntOffset>()
            buddies.forEachIndexed { index, buddy ->
                val dock = docks[buddy.id] ?: BuddyDock(BuddyEdge.Left, (.56f + index * .13f).coerceAtMost(1f))
                bounds.available(dock, result.values)?.let { result[buddy.id] = it }
            }
            result
        }
        fun move(id: String, target: IntOffset) {
            val taken = positions.filterKeys { it != id }.values
            val point = bounds.available(bounds.nearest(target), taken) ?: return
            docks[id] = bounds.nearest(point)
        }
        val focus = buddies.find { it.id == selected && it.id in positions }
        if (focus != null) {
            BackHandler { selected = null }
            Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null,
                onClickLabel = stringResource(R.string.close)) { selected = null })
        }
        buddies.forEach { buddy ->
            val position = positions[buddy.id] ?: return@forEach
            key(buddy.id) {
                BuddyButton(buddy, position, bounds, selected == buddy.id,
                    toggle = { selected = if (selected == buddy.id) null else buddy.id },
                    dragStart = { selected = null }, drop = { move(buddy.id, it) })
            }
        }
        if (focus != null) {
            BuddyCard(focus, positions.getValue(focus.id), bounds, diameter, positions.values,
                close = { selected = null }, dress = { editing = focus.id })
        }
    }
    buddies.find { it.id == editing }?.let { buddy ->
        BuddyWardrobe(buddy.style, false, { editing = null }) { choice ->
            if (choice != null) change(buddy.id, choice)
            editing = null
        }
    }
}

@Composable
private fun BuddyButton(buddy: Buddy, position: IntOffset, bounds: BuddyBounds, selected: Boolean,
                        toggle: () -> Unit, dragStart: () -> Unit, drop: (IntOffset) -> Unit) {
    var dragging by remember(bounds) { mutableStateOf<Offset?>(null) }
    val latestDrop by rememberUpdatedState(drop)
    val animated by animateIntOffsetAsState(dragging?.round() ?: position,
        if (dragging != null) androidx.compose.animation.core.snap() else tween(640, easing = CubicBezierEasing(.2f, .73f, .22f, 1f)),
        label = "dock")
    val label = stringResource(buddy.style.role.label) + " · " + stringResource(buddy.label)
    val moveLeft = stringResource(R.string.buddy_left)
    val moveRight = stringResource(R.string.buddy_right)
    Box(Modifier.absoluteOffset { bounds.clamp(dragging?.round() ?: animated) }.size(48.dp)
        .zIndex(if (dragging != null) 2f else 0f)
        .pointerInput(bounds) {
            detectDragGestures(
                onDragStart = { dragStart(); dragging = animated.toOffset() },
                onDragCancel = { dragging = null },
                onDragEnd = { dragging?.let { latestDrop(it.round()) }; dragging = null },
            ) { change, delta ->
                change.consume()
                val point = (dragging ?: animated.toOffset()) + delta
                dragging = Offset(point.x.coerceIn(0f, bounds.right.toFloat()), point.y.coerceIn(0f, bounds.bottom.toFloat()))
            }
        }
        .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = toggle)
        .semantics {
            contentDescription = label
            this.selected = selected
            customActions = listOf(
                CustomAccessibilityAction(moveLeft) { drop(IntOffset(0, position.y)); true },
                CustomAccessibilityAction(moveRight) { drop(IntOffset(bounds.right, position.y)); true },
            )
        }) {
        BuddyPortrait(buddy.style, Modifier.fillMaxSize(), buddy.active && dragging == null)
        val progress = buddy.progress
        if (progress != null && (progress.success || progress.turn?.error != null)) {
            DIcon(if (progress.success) R.drawable.dsw_check_outline else R.drawable.dsw_warning_outline,
                Modifier.align(Alignment.BottomEnd).background(Dsh.colors.bgLayer2, CircleShape).padding(2.dp),
                size = 14.dp, tint = if (progress.success) Dsh.colors.success else Dsh.colors.error)
        }
    }
}
