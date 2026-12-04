package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.border
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.clipRect
import io.github.jackwener.dsh.core.designsystem.SugarCandy
import io.github.jackwener.dsh.core.designsystem.SugarCandyMark
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.WorkDetails
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshMarkdown
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.LocalDshColors
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.LocalReducedMotion
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.designsystem.elevated
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.EndReason
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.SteerMessage
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.provider.NetDiagnose
import io.github.jackwener.dsh.core.session.TurnError
import io.github.jackwener.dsh.core.session.TurnStatus
import io.github.jackwener.dsh.core.session.UserMsg
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import io.github.jackwener.dsh.core.session.ForkKind
import io.github.jackwener.dsh.core.session.Lineage
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.MenuDivider
import io.github.jackwener.dsh.core.designsystem.MenuItem
import androidx.compose.foundation.gestures.detectTapGestures
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The message stream (dsh ChatView): user bubbles, per-turn header, folded process rows, plain
 * markdown replies, error rows and the running whale.
 *
 * Follows the tail: while following, the list is kept at the bottom whenever anything below the
 * viewport grows — new events, and also items that lay out late (markdown parses off the main
 * thread, so a reopened conversation's replies grow after the first frame; a one-shot scroll on
 * open used to land mid-conversation, #76). A gesture toward the bottom or the explicit button can
 * resume following. A layout change on its own must not resume it. Following is saved with the list position.
 */
@Composable
internal fun ChatStream(
    conv: Conversation,
    live: SessionLive,
    details: WorkDetails,
    listState: LazyListState,
    onInspect: (String) -> Unit,
    onRetry: (TurnError) -> Unit,
    onOpenSettings: (section: String) -> Unit,
    modifier: Modifier = Modifier,
    onContinue: () -> Unit = {},
    compact: Boolean = false,
    /** 编辑 / 重试 / 从这里分叉 on messages (#2); null: none (the quick panel). */
    actions: MessageActions? = null,
    /** Where the conversation stands among its forks: a line above its messages. */
    lineage: Lineage = Lineage(),
    onOpenSession: (String) -> Unit = {},
    artifacts: WorkspaceArtifacts? = null,
    engineState: io.github.jackwener.dsh.core.engine.EngineState? = null,
    agentScreenActive: Boolean = false,
    showRunStatusInStream: Boolean = true,
    runOutlineReducedMotion: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val expanded = rememberSaveable(live.sessionId, saver = mapSaver(
        save = { it.toMap() },
        restore = { restored -> mutableStateMapOf<String, Boolean>().apply { restored.forEach { (key, value) -> put(key, value as Boolean) } } },
    )) { mutableStateMapOf<String, Boolean>() }
    val following = rememberSaveable(live.sessionId) { mutableStateOf(true) }
    var follow by following
    val savedExpansion = expanded.toMap()
    val rows = remember(conv.turns, details, savedExpansion) { conversationRows(conv, details, savedExpansion) }
    val artifactDirectories = if (artifacts != null) remember(conv.turns) { artifactDirectoriesByTurn(conv.turns) } else emptyMap()
    var anchorKey by rememberSaveable(live.sessionId) { mutableStateOf<String?>(null) }
    var anchorOffset by rememberSaveable(live.sessionId) { mutableStateOf(0) }
    val restoreKey = remember(listState, following) { anchorKey.takeUnless { follow } }
    val restoreOffset = remember(listState, following) { anchorOffset }
    val hasLineage by rememberUpdatedState(!lineage.isEmpty)
    val currentRows by rememberUpdatedState(rows)
    val pauseFollowing by rememberUpdatedState({ follow = false })
    val mascotOutcome = rememberMascotOutcome(live, conv.turns.lastOrNull())
    val followThreshold = with(LocalDensity.current) { 16.dp.roundToPx() }
    val scrollIntent = remember(listState, following, followThreshold) {
        object : NestedScrollConnection {
            private var movingTowardBottom = false
            private var indexBeforeScroll = 0
            private var offsetBeforeScroll = 0
            private var listMovedTowardBottom = false

            private fun listMoved() = indexBeforeScroll != listState.firstVisibleItemIndex ||
                offsetBeforeScroll != listState.firstVisibleItemScrollOffset

            private fun nearTail(): Boolean {
                if (!listState.canScrollForward) return true
                val layout = listState.layoutInfo
                val last = layout.visibleItemsInfo.lastOrNull()?.takeIf { it.index == layout.totalItemsCount - 1 }
                    ?: return false
                return last.offset + last.size + layout.afterContentPadding - layout.viewportEndOffset <= followThreshold
            }

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                indexBeforeScroll = listState.firstVisibleItemIndex
                offsetBeforeScroll = listState.firstVisibleItemScrollOffset
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    movingTowardBottom = available.y < 0f
                    if (!movingTowardBottom) listMovedTowardBottom = false
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                val moved = listMoved()
                if (movingTowardBottom && moved) listMovedTowardBottom = true
                if (source == NestedScrollSource.UserInput) {
                    val pushedAtEnd = available.y < 0f && !listState.canScrollForward
                    if (movingTowardBottom && (listMovedTowardBottom || pushedAtEnd) && nearTail()) {
                        follow = true
                    } else if (moved) {
                        // Scrolling within a tool's own output does not change the chat position.
                        pauseFollowing()
                    }
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (movingTowardBottom && listMovedTowardBottom && nearTail()) follow = true
                movingTowardBottom = false
                listMovedTowardBottom = false
                return Velocity.Zero
            }
        }
    }
    val atBottom by remember(listState) { derivedStateOf { !listState.canScrollForward } }
    LaunchedEffect(listState, following) {
        if (restoreKey != null && !follow) {
            val rowIndex = currentRows.indexOfFirst { it.key == restoreKey }
            val index = when {
                restoreKey == "lineage" && hasLineage -> 0
                rowIndex >= 0 -> rowIndex + if (hasLineage) 1 else 0
                else -> -1
            }
            if (index >= 0) listState.scrollToItem(index, restoreOffset)
        }
        snapshotFlow {
            if (follow || listState.isScrollInProgress) null else {
                val index = listState.firstVisibleItemIndex
                (listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key as? String)
                    ?.let { it to listState.firstVisibleItemScrollOffset }
            }
        }.collect { anchor ->
            if (anchor != null) {
                anchorKey = anchor.first
                anchorOffset = anchor.second
            }
        }
    }
    LaunchedEffect(listState, following) {
        fun tailScroll(): Pair<Int, Int?>? {
            if (!follow || listState.isScrollInProgress || !listState.canScrollForward) return null
            val layout = listState.layoutInfo
            val lastIndex = layout.totalItemsCount - 1
            if (lastIndex < 0) return null
            val last = layout.visibleItemsInfo.lastOrNull()?.takeIf { it.index == lastIndex }
            val overflow = last?.let { it.offset + it.size + layout.afterContentPadding - layout.viewportEndOffset }
            return lastIndex to overflow
        }
        snapshotFlow { tailScroll() }.collect { target ->
            if (target != null) {
                // A gesture can cancel this scroll through Compose's MutatorMutex. Keep observing.
                coroutineScope {
                    launch {
                        withFrameNanos { }
                        val (index, overflow) = tailScroll() ?: return@launch
                        if (overflow == null) listState.scrollToItem(index)
                        else if (overflow > 0) listState.scrollBy(overflow.toFloat())
                    }
                }
            }
        }
    }
    val scrolling by remember(listState) { derivedStateOf { listState.isScrollInProgress } }

    val reduceMotion = LocalReducedMotion.current
    // Avoid stretching the chat or a tool output when it has no more content in that direction.
    CompositionLocalProvider(
        LocalReducedMotion provides (reduceMotion || scrolling),
        LocalOverscrollFactory provides null,
    ) {
    Box(modifier) {
        LazyColumn(Modifier.fillMaxSize().nestedScroll(scrollIntent),
            state = listState, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp)) {
            if (!lineage.isEmpty) item(key = "lineage") { LineageRow(lineage, onOpenSession) }
            // Forking needs the conversation at rest (no turn running, no fork being made).
            val turnActions = actions?.takeIf { !live.running }
            itemsIndexed(rows, key = { _, it -> it.key }, contentType = { _, it -> it.javaClass }) { index, row ->
                val turn = row.turn
                val rowActions = actions?.let { TurnActions(it, conv.turns, turn, turnActions != null) }
                // 对照稿 v1: everything after the user's message is one white card per turn, drawn row by row.
                val previous = rows.getOrNull(index - 1)
                val cardTop = previous == null || previous is ConversationRow.User || previous.turn.key != turn.key
                val cardBottom = row is ConversationRow.Footer
                Box(if (row is ConversationRow.User) Modifier else Modifier.fillMaxWidth().turnCard(cardTop, cardBottom)) {
                when (row) {
                    is ConversationRow.User -> turn.user?.let { user ->
                        if (DshNotice.isNotice(user.text)) DshNoticeRow(user.text)
                        else UserMessage(user, compact, rowActions?.takeIf { user.messageId != null }, live.hostId == null, pauseFollowing)
                    }
                    is ConversationRow.Header -> Column(Modifier.padding(bottom = if (row.expanded) 4.dp else 0.dp)) {
                        // Finished turns fold their process into the step strip under the reply.
                        val onToggle: (() -> Unit)? = if (row.hasProcess && turn.status == TurnStatus.Running) ({
                            pauseFollowing()
                            expanded[processExpansionKey(turn)] = !row.expanded
                        }) else null
                        val latest = turn.key == conv.turns.lastOrNull()?.key
                        val outline = if (showRunStatusInStream) null else modelRunOutline(turn, live, latest)
                        val runningLabel = if (latest && live.running && turn.status == TurnStatus.Running) {
                            when {
                                live.waitingForNetwork -> R.string.waiting_network
                                live.startingEngine -> R.string.preparing_turn
                                else -> when (val phase = RunPhase.of(turn)) {
                                    is RunPhase.Tool -> ToolPresentation.info(phase.tool.name).activity.live
                                    else -> modelActivityLabel(live, turn)
                                }
                            }
                        } else R.string.reply_process_running
                        TurnHeader(turn, row.expanded, onToggle, outline, runOutlineReducedMotion, runningLabel)
                    }
                    is ConversationRow.Outcome -> Column {
                        InlineDataCharts(turn, artifacts)
                        InlineWorkspaceImages(turn, artifacts, artifactDirectories[turn.key])
                        if (artifacts != null) {
                            val replies = finalReplyBlocks(turn)
                            if (replies.isNotEmpty() || turn.browserAttachments.isNotEmpty()) TurnFileList(
                                workspaceTurnFiles(artifacts, replies, turn.endTime, artifactDirectories[turn.key], turn.browserAttachments), artifacts.open,
                            )
                        }
                        TurnOutcome(turn, turn.key == conv.turns.lastOrNull()?.key, live.running, onRetry, onOpenSettings, onContinue)
                    }
                    is ConversationRow.Steps -> Box(Modifier.padding(top = 10.dp, bottom = if (row.expanded) 4.dp else 0.dp)) {
                        SugarStepStrip(row.process, row.expanded) {
                            pauseFollowing()
                            expanded[processExpansionKey(turn)] = !row.expanded
                        }
                    }
                    is ConversationRow.Group -> StepGroupHeader(row.tools, row.live, row.expanded) {
                        pauseFollowing()
                        expanded[row.expansionKey] = !row.expanded
                    }
                    is ConversationRow.Step -> Box(Modifier.padding(start = if (row.grouped) 8.dp else 0.dp, top = 2.dp, bottom = 2.dp)) {
                        when (val block = row.block) {
                            is Block.Compaction -> CompactionRow(block, pauseFollowing)
                            is Block.Notice -> NoticeRow(block)
                            is Block.Reasoning -> ReplyLinkPreview { ReasoningRow(block, row.live, pauseFollowing) }
                            else -> StepBlock(block, row.live, live.sessionId, onInspect, pauseFollowing)
                        }
                    }
                    is ConversationRow.Text -> Column(Modifier.padding(top = 10.dp, bottom = 2.dp)) {
                        ReplyLinkPreview {
                            val reply: @Composable () -> Unit = { SelectionContainer { DshMarkdown(row.block.text) } }
                            if (row.isReply && artifacts != null) {
                                WorkspaceReplyLinks(artifacts, turn.endTime, artifactDirectories[turn.key], reply)
                            } else reply()
                        }
                    }
                    is ConversationRow.Footer -> TurnFooter(turn, rowActions)
                }
                }
            }
            // Sent into the running turn, not logged yet: the logged user/message takes its place.
            items(live.steers, key = { "steer/${it.id}" }) { PendingSteer(it, pauseFollowing) }
            item(key = "tail") {
                Box(Modifier.fillMaxWidth().heightIn(min = 8.dp)) {
                    if (showRunStatusInStream && live.running) {
                        RunningIndicator(live, conv.turns.lastOrNull(), engineState, agentScreenActive)
                    } else if (mascotOutcome != null) {
                        SugarMascotAction(mascotOutcome)
                    }
                }
            }
        }
        AnimatedVisibility(!follow && !atBottom, Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 12.dp), enter = fadeIn(), exit = fadeOut()) {
            val running = live.running && !live.waitingForNetwork && !live.waitingForUnlock &&
                live.approval == null && live.question == null && live.permission == null && live.takeover == null
            val last = conv.turns.lastOrNull()
            val failed = !live.running && (last?.status == TurnStatus.Failed || last?.error != null)
            val completed = !live.running && !failed && last?.status == TurnStatus.Completed
            BackToBottomButton(running, failed, completed, reduceMotion) {
                follow = true
                scope.launch {
                    val last = listState.layoutInfo.totalItemsCount - 1
                    if (last >= 0) listState.animateScrollToItem(last)
                }
            }
        }
    }
    }
}

@Composable
private fun BackToBottomButton(running: Boolean, failed: Boolean, completed: Boolean, reduceMotion: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    val angle = if (running && !reduceMotion) rememberInfiniteTransition(label = "return-to-bottom").animateFloat(
        0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "border-angle",
    ) else null
    val label = stringResource(R.string.back_to_bottom)
    val status = when {
        running -> stringResource(R.string.reply_process_running)
        failed -> stringResource(R.string.turn_failed)
        completed -> stringResource(R.string.turn_done)
        else -> null
    }
    Box(Modifier.size(34.dp).elevated(CircleShape, c.borderL2).clip(CircleShape).background(c.floating)
        .drawBehind {
            if (running || failed || completed) {
                val stroke = 2.dp.toPx()
                val radius = size.minDimension / 2 - stroke / 2
                val color = when {
                    failed -> c.error
                    completed -> c.info
                    else -> c.success
                }
                if (angle == null) drawCircle(color, radius, style = Stroke(stroke))
                else {
                    drawCircle(color.copy(alpha = .22f), radius, style = Stroke(stroke))
                    drawArc(color, angle.value, 100f, useCenter = false, topLeft = Offset(stroke / 2, stroke / 2),
                        size = Size(radius * 2, radius * 2), style = Stroke(stroke, cap = StrokeCap.Round))
                }
            }
        }.pressable(onClick, CircleShape).semantics {
            contentDescription = label
            role = androidx.compose.ui.semantics.Role.Button
            if (status != null) stateDescription = status
        }, contentAlignment = Alignment.Center) {
        Chevron(size = 16.dp, tint = c.labelSecondary)
    }
}

/** What a finished turn left: why it stopped early (继续) and its error, right under the reply. 已停止 is in the status row. */
@Composable
private fun TurnOutcome(
    turn: Turn, isLast: Boolean, sessionRunning: Boolean,
    onRetry: (TurnError) -> Unit, onOpenSettings: (String) -> Unit, onContinue: () -> Unit,
) {
    val end = turn.endReason
    if (end != null && end.continuable) EndCard(turn, end, canContinue = isLast && !sessionRunning, onContinue, onOpenSettings)
    turn.error?.let { ErrorRow(it, onRetry, onOpenSettings, retryable = isLast && !sessionRunning) }
}

@Composable
private fun TurnFooter(turn: Turn, actions: TurnActions?) {
    val running = turn.status == TurnStatus.Running
    Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp)) {
        if (!running && (finalReplyBlocks(turn).isNotEmpty() || !turn.usage.isEmpty || actions != null)) {
            ReplyActions(turn, actions?.let { it::fork }, forkEnabled = actions?.enabled == true)
        }
    }
}

/**
 * One row of a turn's card: [top] and [bottom] round its ends,
 * so the rows of one turn read as a single card while staying separate lazy items.
 */
@Composable
private fun Modifier.turnCard(top: Boolean, bottom: Boolean): Modifier {
    val c = Dsh.colors
    val edge = c.borderL2
    val fill = if (c.isDark) c.bgLayer2 else Color.White
    return padding(top = if (top) 10.dp else 0.dp, bottom = if (bottom) 12.dp else 0.dp).drawBehind {
        val radius = 20.dp.toPx()
        val stroke = 1.dp.toPx()
        val start = if (top) 0f else -radius * 2
        val end = if (bottom) size.height else size.height + radius * 2
        clipRect {
            drawRoundRect(fill, Offset(0f, start), Size(size.width, end - start), CornerRadius(radius))
            drawRoundRect(edge, Offset(stroke / 2, start + stroke / 2), Size(size.width - stroke, end - start - stroke),
                CornerRadius(radius), style = Stroke(stroke))
        }
    }.padding(start = 14.dp, end = 14.dp, top = if (top) 10.dp else 0.dp, bottom = if (bottom) 4.dp else 0.dp)
}

/** Elapsed time and disclosure of the turn's process. */
@Composable
private fun TurnHeader(turn: Turn, open: Boolean, onToggle: (() -> Unit)?,
                       outline: ModelRunOutline?, reduceOutline: Boolean, runningLabel: Int) {
    val context = LocalContext.current
    val running = turn.status == TurnStatus.Running
    var now by remember(turn.key) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(turn.key, running) {
        if (running) while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val c = Dsh.colors
    // 对照稿 v1 status row: the state in its own colour, the time it took, the clock time it ended.
    val (label, candy, tone) = when (turn.status) {
        TurnStatus.Completed -> if (turn.endReason?.continuable == true) Triple(R.string.turn_stopped, SugarCandy.Think, c.amber)
            else Triple(R.string.turn_done, SugarCandy.Done, c.success)
        TurnStatus.MaxTokens -> Triple(R.string.output_cap, SugarCandy.Context, c.amber)
        TurnStatus.Failed -> Triple(R.string.sugar_status_failed, SugarCandy.Confirm, c.error)
        TurnStatus.Stopped -> Triple(R.string.turn_stopped, SugarCandy.Think, c.labelSecondary)
        TurnStatus.Steered -> Triple(R.string.turn_steered, SugarCandy.Tool, c.labelSecondary)
        TurnStatus.Running -> Triple(runningLabel, SugarCandy.Tool, c.info)
    }
    val duration = (if (running) now else turn.endTime)?.let { Fmt.duration(context, it - (turn.user?.time ?: turn.startTime)) }
    val ended = turn.endTime?.takeIf { !running }?.let { Fmt.stamp(context, it) }
    val disclosure = if (onToggle == null) Modifier else {
        val state = stringResource(if (open) R.string.reply_process_expanded else R.string.reply_process_collapsed)
        Modifier.pressable(onToggle, Radius.sm).semantics {
            role = androidx.compose.ui.semantics.Role.Button
            stateDescription = state
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).then(disclosure).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (outline == null) {
            SugarCandyMark(candy, 15.dp)
            Text(stringResource(label), style = DshType.xs13.copy(fontWeight = FontWeight(600)), color = tone, maxLines = 1)
        } else {
            val capsuleLabel = when (outline) {
                ModelRunOutline.Generating -> label
                ModelRunOutline.NeedsAction -> R.string.sugar_generation_needs_action
                ModelRunOutline.Error -> label
            }
            ModelRunCapsule(stringResource(capsuleLabel), outline, reduceOutline)
        }
        Text(duration?.let { stringResource(R.string.sugar_elapsed, it) }.orEmpty(), Modifier.weight(1f), style = DshType.xxs12,
            color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        ended?.let { Text(it, style = DshType.xxs12, color = c.labelTertiary, maxLines = 1) }
        if (onToggle != null) Chevron(open = open, tint = c.labelTertiary)
    }
}

/**
 * A human message. With [actions] (it reached the engine), a long press opens 编辑 / 重试 / 从这里分叉 / 复制
 * (#2; greyed while the conversation runs) and the row below it has 编辑 next to 复制.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserMessage(u: UserMsg, compact: Boolean, actions: TurnActions?, local: Boolean, onDisclosure: () -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val maxW = (LocalConfiguration.current.screenWidthDp * 0.82f).dp
    var menu by remember { mutableStateOf(false) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val longPress = actions?.let { { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true } }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Box {
            Column(horizontalAlignment = Alignment.End) {
                val imageBlocks = remember(u.attachments) { u.attachments.filter { (it["type"] as? JsonPrimitive)?.contentOrNull == "image" } }
                if (imageBlocks.isNotEmpty()) {
                    FlowRow(Modifier.widthIn(max = maxW).padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        imageBlocks.forEach { SentImagePreview(it, local) }
                    }
                }
                val unlistedImages = (u.images - imageBlocks.size).coerceAtLeast(0)
                if (unlistedImages > 0 || u.files > 0) {
                    Row(Modifier.padding(bottom = 8.dp).then(longPress?.let { Modifier.longPress(it) } ?: Modifier), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (unlistedImages > 0) Tag(stringResource(R.string.images_n, unlistedImages))
                        if (u.files > 0) Tag(stringResource(R.string.files_n, u.files))
                    }
                }
                if (u.text.isNotBlank()) UserBubble(u.text, Modifier.widthIn(max = maxW), onLongPress = longPress, onDisclosure = onDisclosure)
            }
            if (actions != null) DMenu(menu, { menu = false }) {
                if (actions.canReplaceSource) {
                    MenuItem(stringResource(R.string.msg_edit), { menu = false; actions.edit(u) }, R.drawable.dsw_edit_outline,
                        stringResource(R.string.msg_edit_desc), enabled = actions.enabled)
                    MenuItem(stringResource(R.string.msg_retry), { menu = false; actions.retry(u) }, R.drawable.dsw_refresh_outline,
                        stringResource(R.string.msg_retry_desc), enabled = actions.enabled)
                }
                MenuItem(stringResource(R.string.msg_fork), { menu = false; actions.fork() }, R.drawable.dsw_branch_outline,
                    stringResource(R.string.msg_fork_desc), enabled = actions.enabled)
                MenuDivider()
                MenuItem(stringResource(R.string.copy_message), { menu = false; copyText(context, u.text) }, R.drawable.dsw_copy_outline)
            }
        }
        if (!compact) Row(Modifier.padding(top = 2.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(remember(context, u.time) { android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(u.time)) },
                Modifier.padding(horizontal = 4.dp), style = DshType.xxs12, color = c.labelTertiary)
            if (u.text.isNotBlank()) IconBtn(R.drawable.dsw_copy_outline, { copyText(context, u.text) }, size = 34.dp, iconSize = 15.dp,
                tint = c.labelTertiary, contentDescription = stringResource(R.string.copy_message))
            if (actions != null) IconBtn(R.drawable.dsw_edit_outline, { actions.edit(u) }, size = 34.dp, iconSize = 15.dp,
                tint = c.labelTertiary, enabled = actions.enabled, contentDescription = stringResource(R.string.msg_edit))
        }
    }
}

/** A long press (no ripple, no tap action): the message menu. */
private fun Modifier.longPress(onLongPress: () -> Unit): Modifier =
    pointerInput(onLongPress) { detectTapGestures(onLongPress = { onLongPress() }) }

/**
 * The user's words in a bubble, as markdown (#85) with every line break kept: what was typed or pasted
 * keeps its shape. A long one (#76) is folded to [USER_FOLD_LINES] lines with 展开全部 / 收起.
 */
@Composable
internal fun UserBubble(text: String, modifier: Modifier = Modifier, onLongPress: (() -> Unit)? = null, onDisclosure: () -> Unit) {
    val c = Dsh.colors
    val bubble = Color(0xFF2A2D35) // 对照稿 v1：淡黑底白字
    val foreground = Color.White
    val bubbleColors = remember(c) {
        c.copy(labelPrimary = foreground, labelSecondary = Color(0xFFD4D3D9), link = Color(0xFFB5C7FF),
            codeBlock = Color(0xFF202127), inlineCode = Color(0xFF3C3F48), borderL2 = Color(0xFF52545C),
            bgModule = Color(0xFF353740))
    }
    val density = LocalDensity.current
    val foldPx = with(density) { (DshType.body.lineHeight * USER_FOLD_LINES).roundToPx() + 12.dp.roundToPx() }
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var long by remember(text) { mutableStateOf(false) }
    val folded = long && !expanded
    // With a message menu the long press opens it (复制 is there); text selection is for bubbles without one.
    val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 6.dp, bottomStart = 20.dp)
    Column(modifier.clip(shape).background(bubble).then(onLongPress?.let { Modifier.longPress(it) } ?: Modifier).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Box(Modifier.clipToBounds()
            .drawWithContent {
                drawContent()
                if (folded) drawRect(Brush.verticalGradient(listOf(Color.Transparent, bubble), startY = size.height - 28.dp.toPx(), endY = size.height))
            }
            .layout { m, cs ->
                val p = m.measure(cs.copy(maxHeight = Constraints.Infinity))
                // Fold only what is clearly longer: hiding one or two lines behind a button helps no one.
                val isLong = p.height > foldPx * 3 / 2
                if (isLong != long) long = isLong
                layout(p.width, if (isLong && !expanded) foldPx else p.height) { p.place(0, 0) }
            }) {
            CompositionLocalProvider(LocalDshColors provides bubbleColors) {
                if (onLongPress != null) DshMarkdown(text, breaks = true)
                else SelectionContainer { DshMarkdown(text, breaks = true) }
            }
        }
        if (long) Text(stringResource(if (expanded) R.string.user_msg_collapse else R.string.user_msg_expand),
            Modifier.padding(top = 2.dp, bottom = 4.dp).clip(Radius.sm).pressable({ onDisclosure(); expanded = !expanded }, Radius.sm).padding(vertical = 2.dp),
            style = DshType.xs13m, color = bubbleColors.labelSecondary)
    }
}

/** Lines a long user message shows while folded. */
private const val USER_FOLD_LINES = 5

/** A message steered into the running turn that dsh has not logged yet: the user bubble, dimmed, with its state. */
@Composable
private fun PendingSteer(m: SteerMessage, onDisclosure: () -> Unit) {
    val maxW = (LocalConfiguration.current.screenWidthDp * 0.82f).dp
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).alpha(0.6f), horizontalAlignment = Alignment.End) {
        if (m.images > 0) Tag(stringResource(R.string.images_n, m.images), modifier = Modifier.padding(bottom = 8.dp))
        if (m.text.isNotBlank()) UserBubble(m.text, Modifier.widthIn(max = maxW), onDisclosure = onDisclosure)
        Spacer(Modifier.height(6.dp))
        Tag(stringResource(R.string.steer_pending), Tone.Neutral)
    }
}

/** dsh turn error: red dot | title + message + code, with a retry affordance. */
@Composable
private fun ErrorRow(e: TurnError, onRetry: (TurnError) -> Unit, onOpenSettings: (String) -> Unit, retryable: Boolean) {
    val c = Dsh.colors
    val account = io.github.jackwener.dsh.feature.account.LocalAccount.current
    val openPlatform = io.github.jackwener.dsh.feature.account.rememberPlatformOpener()
    // No credential at all, or the account route refused the request (dsh modelSignInRequired).
    val needsSignIn = e.kind == "no_credentials" || e.kind == "no_key" || e.code == "ACCOUNT_SIGN_IN_REQUIRED" || e.code == "ACCOUNT_TOKEN_INVALID"
    val accountQuota = e.code == "ACCOUNT_QUOTA"
    // A third-party endpoint that could not be reached: what it means + what to check (js patch 14).
    val net = remember(e) { NetDiagnose.ofEngineError(e.code, e.message) }
    // The provider answered in a shape the adapter cannot read (js patch 16): not the network.
    val format = remember(e) { NetDiagnose.formatErrorOf(e.code, e.message) }
    // The account has not enabled the model (js patch 18): not the key, not the network.
    val unavailable = remember(e) { NetDiagnose.modelUnavailableOf(e.code, e.message) }
    val title = when {
        needsSignIn -> stringResource(R.string.provider_unified_credential_title)
        net != null -> stringResource(R.string.net_title)
        unavailable != null -> stringResource(R.string.err_model_unavailable_title)
        accountQuota -> stringResource(R.string.acct_quota_title)
        e.kind == "engine" -> stringResource(R.string.err_engine_title)
        e.kind == "engine_lost" -> stringResource(R.string.err_engine_lost_title)
        e.kind == io.github.jackwener.dsh.core.remote.RemoteErrors.KIND -> stringResource(R.string.remote_error_title)
        else -> stringResource(R.string.turn_error_title)
    }
    val message = when {
        e.kind == "no_credentials" || e.kind == "no_key" -> stringResource(R.string.provider_unified_credential_body)
        needsSignIn -> ""
        accountQuota -> stringResource(R.string.acct_quota_desc)
        net != null -> stringResource(net.cause.message) + (net.cause.hint?.let { " " + stringResource(it) } ?: "")
        format != null -> stringResource(R.string.err_provider_format, format)
        unavailable != null -> stringResource(R.string.err_model_unavailable, unavailable.model ?: "?", unavailable.serverText)
        e.code?.contains("auth", true) == true || e.message.contains("401") -> stringResource(R.string.err_invalid_key)
        e.message.contains("402") || e.message.contains("insufficient", true) -> stringResource(R.string.err_quota)
        else -> e.message
    }
    // 对照稿 v1: the failure sits in a pale red box with its short red title.
    val errorFill = if (c.isDark) c.error.copy(alpha = 0.12f) else Color(0xFFFFF1EF)
    val errorEdge = if (c.isDark) c.error.copy(alpha = 0.32f) else Color(0xFFFFD8D2)
    Row(Modifier.padding(top = 10.dp).fillMaxWidth().clip(Radius.md).background(errorFill)
        .border(1.dp, errorEdge, Radius.md).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Box(Modifier.padding(top = 5.dp).size(10.dp).clip(CircleShape).background(c.error))
        Spacer(Modifier.width(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = DshType.xs13.copy(fontWeight = FontWeight(600)), color = c.error)
            if (message.isNotBlank()) SelectionContainer { Text(message.take(600), style = DshType.xs13, color = c.labelSecondary) }
            if (net != null) SelectionContainer { Text(net.detail.take(300), style = DshType.mono11, color = c.labelTertiary) }
            else if (e.code != null && e.kind != "engine" && !needsSignIn && !accountQuota) Text(e.code.take(300), style = DshType.mono11, color = c.labelTertiary)
            if (e.kind == "engine" && e.code != null) Text(e.code.take(600), style = DshType.mono11, color = c.labelTertiary)
            if (retryable) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    needsSignIn -> {
                        DButton(stringResource(R.string.err_open_model_settings), { onOpenSettings("Model") }, size = BtnSize.Sm)
                        if (e.kind != "no_credentials" && e.kind != "no_key" || account?.signedIn == true)
                            DButton(stringResource(R.string.retry), { onRetry(e) }, size = BtnSize.Sm, variant = BtnVariant.Outline, icon = R.drawable.dsw_refresh_outline)
                    }
                    accountQuota -> {
                        DButton(stringResource(R.string.acct_quota_top_up), { openPlatform(account?.state?.value?.topUpUrl ?: "https://platform.deepseek.com/top_up") }, size = BtnSize.Sm)
                        DButton(stringResource(R.string.retry), { onRetry(e) }, size = BtnSize.Sm, variant = BtnVariant.Outline, icon = R.drawable.dsw_refresh_outline)
                    }
                    unavailable != null -> {
                        DButton(stringResource(R.string.err_open_model_settings), { onOpenSettings("Model") }, size = BtnSize.Sm)
                        DButton(stringResource(R.string.retry), { onRetry(e) }, size = BtnSize.Sm, variant = BtnVariant.Outline, icon = R.drawable.dsw_refresh_outline)
                    }
                    // Remote mode (#51): the computer could not be reached, refused us, or has no usable dsh.
                    e.kind == io.github.jackwener.dsh.core.remote.RemoteErrors.KIND -> {
                        DButton(stringResource(R.string.retry), { onRetry(e) }, size = BtnSize.Sm, icon = R.drawable.dsw_refresh_outline)
                        DButton(stringResource(R.string.remote_open_settings), { onOpenSettings("Remote") }, size = BtnSize.Sm, variant = BtnVariant.Outline)
                    }
                    e.kind == "engine" || e.kind == "engine_lost" -> {
                        DButton(stringResource(R.string.restart_engine_retry), { onRetry(e) }, size = BtnSize.Sm, icon = R.drawable.dsw_refresh_outline)
                        // Settings → 关于: engine status, 自检 (crash breaker, last exit), engine log, exit record.
                        DButton(stringResource(R.string.err_open_doctor), { onOpenSettings("About") }, size = BtnSize.Sm, variant = BtnVariant.Outline)
                    }
                    else -> DButton(stringResource(R.string.retry), { onRetry(e) }, size = BtnSize.Sm, variant = BtnVariant.Outline, icon = R.drawable.dsw_refresh_outline)
                }
            }
        }
    }
}

/**
 * A turn that ended with work left (#37): why it stopped, the todo progress, what is next, and 继续
 * (only on the last turn while nothing runs). Never looks like a normal reply.
 */
@Composable
private fun EndCard(turn: Turn, end: EndReason, canContinue: Boolean, onContinue: () -> Unit, onOpenSettings: (String) -> Unit) {
    val c = Dsh.colors
    val todos = turn.todoCounts
    val title = when (end) {
        EndReason.PendingWork -> stringResource(R.string.end_pending_title)
        EndReason.ContinueLimit -> stringResource(R.string.end_limit_title, turn.outcome?.nudges ?: 0)
        EndReason.Budget -> stringResource(R.string.end_budget_title)
        else -> stringResource(R.string.output_cap)
    }
    val hint = when (end) {
        EndReason.Budget -> stringResource(R.string.end_budget_hint)
        EndReason.MaxTokens -> stringResource(R.string.output_cap_hint)
        else -> stringResource(R.string.end_continue_hint)
    }
    val next = turn.todos?.firstOrNull { it.status == "in_progress" } ?: turn.todos?.firstOrNull { it.status == "pending" }
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().clip(Radius.md).background(c.selector).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = DshType.xs13.copy(fontWeight = FontWeight(600)), color = c.amber)
        if (todos != null && todos.total > 0) Text(stringResource(R.string.end_progress, todos.completed, todos.total), style = DshType.xs13, color = c.labelSecondary)
        next?.let { Text(stringResource(R.string.end_next, it.content), style = DshType.xs13, color = c.labelSecondary) }
        Text(hint, style = DshType.xs13, color = c.labelTertiary)
        if (canContinue) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DButton(stringResource(R.string.continue_task), onContinue, size = BtnSize.Sm)
            if (end == EndReason.Budget) DButton(stringResource(R.string.end_budget_settings), { onOpenSettings("Agent") }, size = BtnSize.Sm, variant = BtnVariant.Outline)
        }
    }
}

/**
 * What a running turn is doing, for the status line (#76). dsh logs a step only when it ends, so between
 * tool calls the model is reading the results and writing its next step: that is said, with the count of
 * steps done, instead of the bare 深度求索中 a long multi-tool run used to show throughout.
 */
sealed interface RunPhase {
    /** No tool yet: the model works on the request. */
    data object Thinking : RunPhase
    /** A tool call runs. */
    data class Tool(val tool: Block.Tool) : RunPhase
    /** Between steps: [done] tool calls have finished; the model decides the next one. */
    data class NextStep(val done: Int) : RunPhase

    companion object {
        fun of(turn: Turn?): RunPhase {
            val blocks = turn?.takeIf { it.status == TurnStatus.Running }?.blocks ?: return Thinking
            (blocks.lastOrNull { it is Block.Tool && it.state == ToolState.Running } as Block.Tool?)?.let { return Tool(it) }
            val done = blocks.count { it is Block.Tool }
            return if (done == 0) Thinking else NextStep(done)
        }
    }
}

private fun modelActivityLabel(live: SessionLive, turn: Turn?): Int {
    val lastBlock = turn?.takeIf { it.status == TurnStatus.Running }?.blocks?.lastOrNull()
    return when {
        !live.assistantPreview?.text.isNullOrEmpty() || (lastBlock as? Block.Text)?.streaming == true ->
            R.string.sugar_generating_reply
        lastBlock is Block.Reasoning -> R.string.sugar_generating_thinking
        else -> R.string.run_waiting_model
    }
}

/** Current run status. It stays on one line while the conversation scrolls or the keyboard opens. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RunningIndicator(live: SessionLive, lastTurn: Turn?, engineState: io.github.jackwener.dsh.core.engine.EngineState? = null,
                     agentScreenActive: Boolean = false, docked: Boolean = false) {
    val c = Dsh.colors
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    val start = lastTurn?.takeIf { it.status == TurnStatus.Running }?.let { it.user?.time ?: it.startTime } ?: live.runStartedAt ?: now
    val reducedMotion = LocalReducedMotion.current
    val generating = docked && lastTurn != null && modelRunOutline(lastTurn, live, true) == ModelRunOutline.Generating
    val modelActivity = modelActivityLabel(live, lastTurn)
    var working = false
    val status = when {
        live.startingEngine -> stringResource(if (live.hostId == null && engineState == io.github.jackwener.dsh.core.engine.EngineState.Starting)
            R.string.starting_engine else R.string.preparing_turn)
        live.waitingForUnlock -> stringResource(R.string.waiting_unlock)
        live.waitingForNetwork -> stringResource(R.string.waiting_network)
        live.takeover != null -> stringResource(R.string.takeover_title)
        live.approval != null || live.permission != null -> stringResource(R.string.waiting_approval_inline)
        live.question != null -> stringResource(R.string.waiting_answer_inline)
        modelActivity == R.string.sugar_generating_reply ->
            stringResource(if (docked) modelActivity else R.string.run_replying)
        else -> {
            working = true
            when (val phase = RunPhase.of(lastTurn)) {
                RunPhase.Thinking -> stringResource(modelActivity)
                is RunPhase.NextStep -> stringResource(R.string.run_next_step, phase.done)
                is RunPhase.Tool -> {
                    val activity = stringResource(ToolPresentation.info(phase.tool.name).activity.live)
                    ToolPresentation.runningSummary(context, phase.tool)
                        ?.let { stringResource(R.string.run_tool, activity, it) } ?: activity
                }
            }
        }
    }
    val text = if (agentScreenActive && working && RunPhase.of(lastTurn).let { phase ->
            phase is RunPhase.Tool && (phase.tool.name.startsWith("screen_") || phase.tool.name in setOf("app_launch", "app_open_link")) &&
                (phase.tool.args?.get("screen") as? JsonPrimitive)?.contentOrNull != "main"
        }) stringResource(R.string.run_agent_screen, status) else status
    // The turn's card above already separates this line from the work (对照稿 v1): no divider.
    Column(Modifier.padding(top = 2.dp, start = 4.dp)) {
        Row(Modifier.height(28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            runningMascotAction(live, lastTurn, modelActive = generating || working)?.let { SugarMascotAction(it) }
            val label = Modifier.weight(1f, fill = false)
            Text(text, if (reducedMotion) label else label.basicMarquee(iterations = Int.MAX_VALUE),
                style = DshType.xxs12, color = c.deepDiving, maxLines = 1, softWrap = false,
                overflow = if (reducedMotion) TextOverflow.Ellipsis else TextOverflow.Clip)
            if (working && lastTurn?.status != TurnStatus.Running) Text(stringResource(R.string.run_elapsed, Fmt.duration(context, now - start)),
                style = DshType.xxs12, color = c.labelTertiary, maxLines = 1)
        }
    }
}

private fun modelRunOutline(turn: Turn, live: SessionLive, isLatest: Boolean): ModelRunOutline? = when {
    turn.status == TurnStatus.Failed || (turn.status != TurnStatus.Running && turn.error != null) -> ModelRunOutline.Error
    !isLatest || !live.running || turn.status != TurnStatus.Running -> null
    live.takeover != null || live.approval != null || live.permission != null || live.question != null ||
        live.waitingForUnlock -> ModelRunOutline.NeedsAction
    live.startingEngine || live.waitingForNetwork || RunPhase.of(turn) is RunPhase.Tool -> null
    else -> ModelRunOutline.Generating
}

/**
 * Prompts DSH itself sends as the user (e.g. the continuation after an engine crash) start with
 * this marker; they render as a system notice, not as the user's own bubble. SessionStore owns the
 * texts (CONTINUE_AFTER_CRASH); keep the prefix in sync with it.
 */
object DshNotice {
    const val PREFIX = "[DSH]"
    fun isNotice(text: String) = text.startsWith(PREFIX)
    fun isCrashContinuation(text: String) = isNotice(text) && "stopped unexpectedly" in text
}

@Composable
private fun DshNoticeRow(text: String) {
    val c = Dsh.colors
    val shown = if (DshNotice.isCrashContinuation(text)) stringResource(R.string.dsh_notice_crash) else text.removePrefix(DshNotice.PREFIX).trim()
    val label = stringResource(R.string.dsh_notice)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) { contentDescription = "$label: $shown" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(c.warn))
        Spacer(Modifier.width(8.dp))
        Text(shown, Modifier.weight(1f, fill = false), style = DshType.xs13, color = c.labelSecondary)
    }
}

/**
 * 编辑 / 重试 / 从这里分叉 (#2), from the screen that owns the composer. Each makes a new conversation from
 * this one (dsh's fork); [onFork] gets the turns shown and the turn to keep to its end.
 */
class MessageActions(
    val onEdit: (UserMsg) -> Unit,
    val onRetry: (UserMsg) -> Unit,
    val onFork: (List<Turn>, Turn) -> Unit,
    val canReplaceSource: Boolean = true,
)

/** [MessageActions] bound to one turn; [enabled] while nothing runs. */
class TurnActions(private val a: MessageActions, private val turns: List<Turn>, private val turn: Turn, val enabled: Boolean) {
    val canReplaceSource: Boolean get() = a.canReplaceSource
    fun edit(u: UserMsg) { if (enabled && canReplaceSource) a.onEdit(u) }
    fun retry(u: UserMsg) { if (enabled && canReplaceSource) a.onRetry(u) }
    fun fork() { if (enabled) a.onFork(turns, turn) }
}

/** Above the messages of a forked or replaced conversation (#2): where it came from, or that a newer version exists. */
@Composable
private fun LineageRow(l: Lineage, onOpen: (String) -> Unit) {
    val c = Dsh.colors
    val newer = l.newer
    val source = l.source
    val (text, link, target) = when {
        newer != null -> Triple(stringResource(R.string.lineage_newer), stringResource(R.string.lineage_open_newer), newer.id)
        source != null && l.kind != null -> Triple(when (l.kind) {
            ForkKind.Edit -> stringResource(R.string.lineage_edit)
            ForkKind.Retry -> stringResource(R.string.lineage_retry)
            ForkKind.Fork -> stringResource(R.string.lineage_fork, source.title.ifBlank { stringResource(R.string.untitled) })
        }, stringResource(R.string.lineage_open_source), source.id)
        else -> return
    }
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        io.github.jackwener.dsh.core.designsystem.DIcon(R.drawable.dsw_branch_outline, size = 13.dp, tint = c.labelTertiary)
        Spacer(Modifier.width(6.dp))
        Text(text, Modifier.weight(1f, fill = false), style = DshType.xxs12, color = c.labelTertiary, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Spacer(Modifier.width(8.dp))
        Text(link, Modifier.clip(Radius.sm).pressable({ onOpen(target) }, Radius.sm).padding(horizontal = 4.dp, vertical = 2.dp),
            style = DshType.xxs12m, color = c.labelSecondary, maxLines = 1)
    }
}
