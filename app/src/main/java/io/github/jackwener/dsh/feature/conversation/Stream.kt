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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.border
import io.github.jackwener.dsh.core.designsystem.SugarCandy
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
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import io.github.jackwener.dsh.core.session.SessionActivity
import io.github.jackwener.dsh.core.session.SessionActivityKind
import io.github.jackwener.dsh.core.session.sessionActivity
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
    screenRoute: io.github.jackwener.dsh.core.capability.ScreenRoute = io.github.jackwener.dsh.core.capability.ScreenRoute.Unknown,
    showRunStatusInStream: Boolean = true,
    fadeTopEdge: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val readAloud = rememberReadAloud(live.sessionId)
    var expandedCanvas by rememberSaveable(live.sessionId) { mutableStateOf<String?>(null) }
    val expanded = rememberSaveable(live.sessionId, saver = mapSaver(
        save = { it.toMap() },
        restore = { restored -> mutableStateMapOf<String, Boolean>().apply { restored.forEach { (key, value) -> put(key, value as Boolean) } } },
    )) { mutableStateMapOf<String, Boolean>() }
    val following = rememberSaveable(live.sessionId) { mutableStateOf(true) }
    var follow by following
    // Sending another message resumes follow. A layout change, history load or streaming token does not.
    val latestMessage = conv.turns.lastOrNull()?.user?.seq
    var previousMessage by remember(live.sessionId) { mutableStateOf(latestMessage) }
    LaunchedEffect(latestMessage) {
        if (latestMessage != null) {
            if (previousMessage != null && previousMessage != latestMessage && live.running) follow = true
            previousMessage = latestMessage
        }
    }
    val savedExpansion = expanded.toMap()
    val rowCache = remember(live.sessionId) { ConversationRowCache() }
    val rows = remember(conv.turns, savedExpansion, rowCache) { rowCache.project(conv, savedExpansion) }
    val rowKeys = remember(rows) { rows.map { it.key } }
    val artifactDirectories = if (artifacts != null) remember(conv.turns) { artifactDirectoriesByTurn(conv.turns) } else emptyMap()
    var anchorKey by rememberSaveable(live.sessionId) { mutableStateOf<String?>(null) }
    var anchorOffset by rememberSaveable(live.sessionId) { mutableStateOf(0) }
    val restoreKey = remember(listState, following) { anchorKey.takeUnless { follow } }
    val restoreOffset = remember(listState, following) { anchorOffset }
    val hasLineage by rememberUpdatedState(!lineage.isEmpty)
    val currentRows by rememberUpdatedState(rows)
    val pauseFollowing by rememberUpdatedState({ follow = false })
    var userScrolling by remember { mutableStateOf(false) }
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
                    userScrolling = true
                    movingTowardBottom = available.y < 0f
                    if (!movingTowardBottom) listMovedTowardBottom = false
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                val moved = listMoved()
                if (source == NestedScrollSource.UserInput && moved) {
                    val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }
                    val key = visible?.key as? String
                    if (key != null) {
                        anchorKey = key
                        anchorOffset = listState.firstVisibleItemScrollOffset
                    }
                }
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
                val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }
                (visible?.key as? String)?.let {
                    anchorKey = it
                    anchorOffset = listState.firstVisibleItemScrollOffset
                }
                if (movingTowardBottom && listMovedTowardBottom && nearTail()) follow = true
                movingTowardBottom = false
                listMovedTowardBottom = false
                userScrolling = false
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
    LaunchedEffect(rowKeys) {
        if (follow || userScrolling || anchorKey == null) return@LaunchedEffect
        withFrameNanos { }
        if (follow || userScrolling) return@LaunchedEffect
        val key = anchorKey ?: return@LaunchedEffect
        val index = currentRows.indexOfFirst { it.key == key }
        if (index >= 0 && listState.firstVisibleItemIndex != index) {
            listState.scrollToItem(index, anchorOffset)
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
            if (target != null && !userScrolling) {
                // A gesture can cancel this scroll through Compose's MutatorMutex. Keep observing.
                coroutineScope {
                    launch {
                        withFrameNanos { }
                        if (userScrolling) return@launch
                        val (index, overflow) = tailScroll() ?: return@launch
                        if (userScrolling) return@launch
                        if (overflow == null) listState.scrollToItem(index)
                        else if (overflow > 0) listState.scrollBy(overflow.toFloat())
                    }
                }
            }
        }
    }
    // Avoid stretching the chat or a tool output when it has no more content in that direction.
    CompositionLocalProvider(
        LocalPhotoOwner provides live.sessionId,
        LocalOverscrollFactory provides null,
    ) {
    Box(modifier) {
        val topFade = fadeTopEdge && listState.canScrollBackward
        val listModifier = if (topFade) Modifier.graphicsLayer {
            compositingStrategy = CompositingStrategy.Offscreen
        }.drawWithCache {
            val mask = Brush.verticalGradient(listOf(Color.Transparent, Color.Black),
                endY = minOf(20.dp.toPx(), size.height).coerceAtLeast(1f))
            onDrawWithContent {
                drawContent()
                drawRect(mask, blendMode = BlendMode.DstIn)
            }
        } else Modifier
        LazyColumn(Modifier.fillMaxSize().then(listModifier).nestedScroll(scrollIntent),
            state = listState, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp)) {
            if (!lineage.isEmpty) item(key = "lineage") { LineageRow(lineage, onOpenSession) }
            // Forking needs the conversation at rest (no turn running, no fork being made).
            val turnActions = actions?.takeIf { !live.running }
            items(rows, key = { it.key }, contentType = { it.javaClass }) { row ->
                val turn = row.turn
                val rowActions = actions?.let { TurnActions(it, conv.turns, turn, turnActions != null) }
                when (row) {
                    is ConversationRow.User -> turn.user?.let { user ->
                        if (DshNotice.isNotice(user.text)) DshNoticeRow(user.text)
                        else UserMessage(user, compact, rowActions?.takeIf { user.messageId != null }, live.hostId == null, pauseFollowing)
                    }
                    is ConversationRow.Header -> Column(Modifier.padding(top = 12.dp, bottom = if (row.expanded) 4.dp else 0.dp)) {
                        val onToggle: (() -> Unit)? = if (row.hasProcess) ({
                            pauseFollowing()
                            expanded[processExpansionKey(turn)] = !row.expanded
                        }) else null
                        val latest = turn.key == conv.turns.lastOrNull()?.key
                        val activity = if (latest && live.running && turn.status == TurnStatus.Running)
                            sessionActivity(live, turn) else null
                        TurnHeader(turn, row.process, row.expanded, onToggle, activity, artifacts?.changes(turn.endTime),
                            showTail = !showRunStatusInStream)
                    }
                    is ConversationRow.Outcome -> Column {
                        InlineDataCharts(turn, artifacts)
                        InlineWorkspaceImages(turn, artifacts, artifactDirectories[turn.key])
                        if (artifacts != null) {
                            val replies = finalReplyBlocks(turn)
                            if (replies.isNotEmpty() || turn.browserAttachments.isNotEmpty()) TurnFileList(
                                workspaceTurnFiles(artifacts, replies, turn.endTime, artifactDirectories[turn.key], turn.browserAttachments), artifacts,
                            )
                        }
                        TurnOutcome(turn, turn.key == conv.turns.lastOrNull()?.key, live.running, onRetry, onOpenSettings, onContinue)
                    }
                    is ConversationRow.Group -> TimelineItem {
                        StepGroupHeader(row.tools, row.expanded) {
                            pauseFollowing()
                            expanded[row.expansionKey] = !row.expanded
                        }
                    }
                    is ConversationRow.Step -> TimelineItem(row.block, row.grouped) {
                        when (val block = row.block) {
                            is Block.Compaction -> CompactionRow(block, pauseFollowing)
                            is Block.Notice -> NoticeRow(block)
                            is Block.Reasoning -> ReplyLinkPreview { ReasoningRow(block, row.live, pauseFollowing) }
                            else -> StepBlock(block, row.live, live.sessionId, onInspect, pauseFollowing)
                        }
                    }
                    is ConversationRow.Text -> Column((if (row.isReply) Modifier else Modifier.timelineTrack())
                        .padding(top = 10.dp, bottom = 2.dp)) {
                        ReplyLinkPreview {
                            val reply: @Composable () -> Unit = {
                                val prefix = "${row.block.key}/"
                                ChatSelection {
                                    ReplyMarkdown(row.block.text, streaming = row.block.streaming, canvas = conv.canvas,
                                        expandedRegion = expandedCanvas?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix),
                                        onCanvasToggle = { region ->
                                            pauseFollowing()
                                            val anchor = prefix + region
                                            expandedCanvas = anchor.takeUnless { it == expandedCanvas }
                                        })
                                }
                            }
                            if (row.isReply && artifacts != null) {
                                WorkspaceReplyLinks(artifacts, turn.endTime, artifactDirectories[turn.key], reply)
                            } else reply()
                        }
                    }
                    is ConversationRow.Footer -> TurnFooter(turn, rowActions, readAloud)
                }
            }
            // Sent into the running turn, not logged yet: the logged user/message takes its place.
            items(live.steers, key = { "steer/${it.id}" }) { PendingSteer(it, pauseFollowing) }
            item(key = "tail") {
                Box(Modifier.fillMaxWidth().heightIn(min = 8.dp)) {
                    if (showRunStatusInStream && live.running && !live.hasActionCard) {
                        RunningIndicator(live, conv.turns.lastOrNull(), engineState, screenRoute)
                    } else if (mascotOutcome != null) {
                        SugarMascotAction(mascotOutcome)
                    }
                }
            }
        }
        FastConversationScrubber(listState, Modifier.align(Alignment.CenterEnd))
        AnimatedVisibility(!follow && !atBottom, Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 12.dp), enter = fadeIn(), exit = fadeOut()) {
            val running = live.running && !live.waitingForNetwork && !live.waitingForUnlock &&
                live.approval == null && live.question == null && live.permission == null && live.takeover == null
            val last = conv.turns.lastOrNull()
            val failed = !live.running && (last?.status == TurnStatus.Failed || last?.error != null)
            val completed = !live.running && !failed && last?.status == TurnStatus.Completed
            BackToBottomButton(running, failed, completed) {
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
private fun FastConversationScrubber(listState: LazyListState, modifier: Modifier) {
    val total = listState.layoutInfo.totalItemsCount
    if (total < 12) return
    val first = listState.firstVisibleItemIndex
    val fraction = (first.toFloat() / (total - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
    val scope = rememberCoroutineScope()
    val c = Dsh.colors
    Box(modifier
        .padding(top = 24.dp, bottom = 24.dp, end = 2.dp)
        .width(24.dp)
        .fillMaxHeight()
        .pointerInput(total) {
            detectDragGestures { change, _ ->
                change.consume()
                val target = ((change.position.y / size.height) * (total - 1)).toInt().coerceIn(0, total - 1)
                scope.launch { listState.scrollToItem(target) }
            }
        }
        .drawBehind {
            drawRoundRect(c.borderL2.copy(alpha = .22f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
                size = Size(3.dp.toPx(), size.height), topLeft = Offset(size.width - 5.dp.toPx(), 0f))
            val thumbY = (size.height - 40.dp.toPx()) * fraction
            drawRoundRect(c.labelSecondary.copy(alpha = .75f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()),
                size = Size(7.dp.toPx(), 40.dp.toPx()), topLeft = Offset(size.width - 7.dp.toPx(), thumbY))
        }
        .semantics { contentDescription = "对话快速定位" })
}

@Composable
private fun BackToBottomButton(running: Boolean, failed: Boolean, completed: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    val angle = if (running) rememberInfiniteTransition(label = "return-to-bottom").animateFloat(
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
private fun TurnFooter(turn: Turn, actions: TurnActions?, readAloud: ReadAloud) {
    val running = turn.status == TurnStatus.Running
    Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 16.dp)) {
        if (!running && (finalReplyBlocks(turn).isNotEmpty() || !turn.usage.isEmpty || actions != null || turn.endTime != null)) {
            ReplyActions(turn, actions?.let { it::fork }, readAloud, forkEnabled = actions?.enabled == true)
        }
    }
}

/** Elapsed time and disclosure of the turn's process. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TurnHeader(turn: Turn, process: List<Block>, open: Boolean, onToggle: (() -> Unit)?, activity: SessionActivity?,
                       changes: io.github.jackwener.dsh.core.workspace.WorkspaceChangeSet?, showTail: Boolean) {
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
    val waiting = when (activity?.kind) {
        SessionActivityKind.Unlock, SessionActivityKind.Takeover, SessionActivityKind.Approval,
        SessionActivityKind.Question, SessionActivityKind.Offline -> true
        else -> false
    }
    val summary = remember(process) { executionSummary(process) }
    val current = when {
        waiting -> SugarActivity.Attention
        activity?.kind == SessionActivityKind.Thinking -> SugarActivity.Thinking
        else -> activity?.tool?.sugarActivity() ?: SugarActivity.Tool
    }
    val (label, candy, tone) = when (turn.status) {
        TurnStatus.Completed -> when {
            turn.endReason == EndReason.NeedsUser -> Triple(R.string.waiting_answer_inline, SugarCandy.Confirm, c.warnLabel)
            turn.endReason?.continuable == true -> Triple(R.string.turn_stopped, SugarCandy.Think, c.amber)
            summary.hasIssues -> Triple(R.string.reply_process_issues, SugarCandy.Confirm, c.labelSecondary)
            else -> Triple(R.string.reply_status_done_short, SugarCandy.Done, c.success)
        }
        TurnStatus.MaxTokens -> Triple(R.string.output_cap, SugarCandy.Context, c.amber)
        TurnStatus.Failed -> Triple(R.string.sugar_status_failed, SugarCandy.Confirm, c.error)
        TurnStatus.Stopped -> Triple(R.string.turn_stopped, SugarCandy.Think, c.labelSecondary)
        TurnStatus.Steered -> Triple(R.string.turn_steered, SugarCandy.Tool, c.labelSecondary)
        TurnStatus.Running -> Triple(activity?.let(::sessionActivityLabel) ?: R.string.reply_process_running,
            current.candy, if (waiting) c.warnLabel else if (c.isDark) current.candy.start else current.candy.ink)
    }
    val duration = (if (running) now else turn.endTime)?.let { Fmt.duration(context, it - (turn.user?.time ?: turn.startTime)) }
    val glyph = if (running) current.glyph else when (candy) {
        SugarCandy.Done -> R.drawable.dsw_check_outline
        SugarCandy.Confirm -> R.drawable.dsw_warning_outline
        SugarCandy.Context -> SugarActivity.Context.glyph
        SugarCandy.Think -> R.drawable.dsw_stop_fill
        else -> SugarActivity.Tool.glyph
    }
    val operation = activity?.tool
    val operationLabel = remember(operation, context) {
        operation?.let { ToolPresentation.runningSummary(context, it) }?.take(160)
    }
    val todos = turn.todoCounts?.takeIf { it.total > 0 }
    val disclosure = if (onToggle == null) Modifier else {
        val state = stringResource(if (open) R.string.reply_process_expanded else R.string.reply_process_collapsed)
        Modifier.pressable(onToggle, Radius.lg).semantics {
            role = androidx.compose.ui.semantics.Role.Button
            stateDescription = state
        }
    }
    val muted = if (c.isDark) c.labelSecondary else ChatPalette.mutedInk
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(if (c.isDark) c.bgModule else ChatPalette.detail)
        .then(disclosure).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            ProcessMark(candy, glyph, running && !waiting)
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(label), style = DshType.xs13.copy(fontWeight = FontWeight.SemiBold), color = tone)
                if (running && current == SugarActivity.Command) {
                    val count = process.asReversed().takeWhile { it.sugarActivity() == current }.size
                    if (count > 1) Text("· $count", style = DshType.xs13m, color = tone)
                }
                if (running && summary.active > 1) Text("${summary.active} 步并行", style = DshType.xs13, color = muted)
                if (todos != null) Text("计划 ${todos.completed}/${todos.total}", style = DshType.xs13, color = muted)
            }
            duration?.let { Text(it, style = DshType.xxs12, color = muted, maxLines = 1) }
            if (onToggle != null) {
                Text(stringResource(if (open) R.string.magpie_collapse else R.string.magpie_expand),
                    style = DshType.xxs12, color = muted, maxLines = 1)
                Chevron(open = open, tint = muted)
            }
        }
        if (!open) ProcessTrace(process, running, now, muted)
        if (showTail && !open && !waiting && activity != null && activity.kind != SessionActivityKind.Replying &&
            turn.blocks.lastOrNull() !is Block.Text) {
            BuddyProgressTail(muted)
        } else if (process.isEmpty() && !operationLabel.isNullOrBlank()) Text(operationLabel, Modifier.padding(start = 22.dp, bottom = 5.dp),
            style = DshType.xxs12, color = muted, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        if (summary.hasIssues) Text(summary.issues, Modifier.padding(start = 22.dp, bottom = 5.dp),
            style = DshType.xxs12, color = if (summary.failed > 0) c.error else c.warnLabel)
        if (!running && changes != null) remember(changes) { changeSummary(changes) }?.let { text ->
            Text(text, Modifier.padding(start = 22.dp, bottom = 5.dp), style = DshType.xxs12, color = muted)
        }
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
                    SentImageGroup(imageBlocks, local, Modifier.widthIn(max = maxW).padding(bottom = 8.dp))
                }
                val unlistedImages = (u.images - imageBlocks.size).coerceAtLeast(0)
                if (unlistedImages > 0 || u.files > 0) {
                    Row(Modifier.padding(bottom = 8.dp).then(longPress?.let { Modifier.longPress(it) } ?: Modifier), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (unlistedImages > 0) Tag(stringResource(R.string.images_n, unlistedImages))
                        if (u.files > 0) Tag(stringResource(R.string.files_n, u.files))
                    }
                }
                if (u.text.isNotBlank()) {
                    val shown = if (u.text.startsWith("Explain the selected answer visually in its language. Use the original question and answer below as quoted source material.\n"))
                        stringResource(R.string.canvas_visualize_request) else u.text
                    UserBubble(shown, Modifier.widthIn(max = maxW), onLongPress = longPress, onDisclosure = onDisclosure)
                }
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
                Modifier.padding(horizontal = 4.dp), style = DshType.xxs12, color = ChatPalette.mutedInk)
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
    val bubble = ChatPalette.userBubble
    val foreground = ChatPalette.userInk
    val bubbleColors = remember(c) {
        c.copy(labelPrimary = foreground, labelSecondary = Color(0xFFD4D3D9), link = Color(0xFFB5C7FF),
            codeBlock = Color(0xFF202127), inlineCode = Color(0xFF3C3F48), borderL2 = Color(0xFF52545C),
            bgModule = Color(0xFF353740))
    }
    val density = LocalDensity.current
    val foldPx = with(density) { DshType.chatBody.lineHeight.roundToPx() * USER_FOLD_LINES + 12.dp.roundToPx() }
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
                if (onLongPress != null) DshMarkdown(text, breaks = true, chat = true)
                else ChatSelection { DshMarkdown(text, breaks = true, chat = true) }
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
    val modelRoute = e.kind == io.github.jackwener.dsh.core.session.MODEL_ROUTE_ERROR
    val modelPending = e.kind == io.github.jackwener.dsh.core.session.MODEL_SETTINGS_PENDING
    // No credential at all, or the account route refused the request (dsh modelSignInRequired).
    val needsSignIn = e.kind == "no_credentials" || e.kind == "no_key" || e.code == "ACCOUNT_SIGN_IN_REQUIRED" || e.code == "ACCOUNT_TOKEN_INVALID"
    val accountQuota = e.code == "ACCOUNT_QUOTA"
    // A third-party endpoint that could not be reached: what it means + what to check (js patch 14).
    val net = remember(e) { if (modelRoute || modelPending) null else NetDiagnose.ofEngineError(e.code, e.message) }
    // The provider answered in a shape the adapter cannot read (js patch 16): not the network.
    val format = remember(e) { NetDiagnose.formatErrorOf(e.code, e.message) }
    // The account has not enabled the model (js patch 18): not the key, not the network.
    val unavailable = remember(e) { NetDiagnose.modelUnavailableOf(e.code, e.message) }
    val title = when {
        modelRoute -> stringResource(R.string.model_route_unavailable_title)
        modelPending -> stringResource(R.string.model_route_pending_title)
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
        modelRoute || modelPending -> e.message
        e.kind == "no_credentials" || e.kind == "no_key" -> stringResource(R.string.provider_unified_credential_body)
        needsSignIn -> ""
        accountQuota -> stringResource(R.string.acct_quota_desc)
        net != null -> stringResource(net.cause.message) + (net.cause.hint?.let { " " + stringResource(it) } ?: "")
        format != null -> stringResource(R.string.err_provider_format, format)
        unavailable != null -> stringResource(R.string.err_model_unavailable, unavailable.model ?: "?", unavailable.serverText)
        e.code.equals("invalid_api_key", true) -> stringResource(R.string.err_invalid_key)
        e.code?.contains("auth", true) == true || e.code == "401" || Regex("""\b401\b""").containsMatchIn(e.message) -> stringResource(R.string.err_provider_auth)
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
                    modelRoute || unavailable != null && !modelPending -> {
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

internal val SessionLive.hasActionCard get() = approval != null || permission != null || question != null || takeover != null

internal fun sessionActivityLabel(activity: SessionActivity): Int = when (activity.kind) {
    SessionActivityKind.Starting -> R.string.preparing_turn
    SessionActivityKind.Unlock -> R.string.waiting_unlock
    SessionActivityKind.Offline -> R.string.waiting_network
    SessionActivityKind.Takeover -> R.string.takeover_title
    SessionActivityKind.Approval -> R.string.waiting_approval_inline
    SessionActivityKind.Question -> R.string.waiting_answer_inline
    SessionActivityKind.Replying -> R.string.sugar_generating_reply
    SessionActivityKind.Thinking -> R.string.sugar_generating_thinking
    SessionActivityKind.NextStep -> R.string.run_waiting_model
    SessionActivityKind.Tool -> activity.tool?.let { ToolPresentation.info(it.name).activity.live } ?: R.string.run_waiting_model
    else -> R.string.run_waiting_model
}

/** Current run status. It stays on one line while the conversation scrolls or the keyboard opens. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RunningIndicator(live: SessionLive, lastTurn: Turn?, engineState: io.github.jackwener.dsh.core.engine.EngineState? = null,
                     screenRoute: io.github.jackwener.dsh.core.capability.ScreenRoute = io.github.jackwener.dsh.core.capability.ScreenRoute.Unknown, docked: Boolean = false) {
    val c = Dsh.colors
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    val start = lastTurn?.takeIf { it.status == TurnStatus.Running }?.let { it.user?.time ?: it.startTime } ?: live.runStartedAt ?: now
    val generating = docked && lastTurn != null && modelRunOutline(lastTurn, live, true) == ModelRunOutline.Generating
    val activity = sessionActivity(live, lastTurn)
    val working = activity.kind in setOf(SessionActivityKind.Tool, SessionActivityKind.NextStep,
        SessionActivityKind.Thinking, SessionActivityKind.WaitingModel)
    val runningTool = activity.tool
    val status = when (activity.kind) {
        SessionActivityKind.Starting -> stringResource(if (live.hostId == null && engineState == io.github.jackwener.dsh.core.engine.EngineState.Starting)
            R.string.starting_engine else R.string.preparing_turn)
        SessionActivityKind.Replying -> stringResource(if (docked) R.string.sugar_generating_reply else R.string.run_replying)
        SessionActivityKind.NextStep -> if (activity.completedTools == 0) stringResource(R.string.run_waiting_model)
            else stringResource(R.string.run_next_step, activity.completedTools)
        SessionActivityKind.Tool -> {
            val label = stringResource(sessionActivityLabel(activity))
            runningTool?.let { ToolPresentation.runningSummary(context, it) }
                ?.let { stringResource(R.string.run_tool, label, it) } ?: label
        }
        else -> stringResource(sessionActivityLabel(activity))
    }
    val text = if (working) when (screenRoute) {
        io.github.jackwener.dsh.core.capability.ScreenRoute.Agent -> stringResource(R.string.run_agent_screen, status)
        io.github.jackwener.dsh.core.capability.ScreenRoute.Main -> stringResource(R.string.run_main_screen, status)
        else -> status
    } else status
    // The turn's card above already separates this line from the work (对照稿 v1): no divider.
    Column(Modifier.padding(top = 2.dp, start = 4.dp)) {
        Row(Modifier.height(28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            runningMascotAction(live, lastTurn, modelActive = generating || working)?.let { SugarMascotAction(it) }
            val label = Modifier.weight(1f, fill = false)
            Text(text, label.basicMarquee(iterations = Int.MAX_VALUE),
                style = DshType.xxs12, color = c.deepDiving, maxLines = 1, softWrap = false,
                overflow = TextOverflow.Clip)
            if (working && lastTurn?.status != TurnStatus.Running) Text(stringResource(R.string.run_elapsed, Fmt.duration(context, now - start)),
                style = DshType.xxs12, color = c.labelTertiary, maxLines = 1)
        }
    }
}

private fun modelRunOutline(turn: Turn, live: SessionLive, isLatest: Boolean): ModelRunOutline? = when {
    turn.status == TurnStatus.Failed || (turn.status != TurnStatus.Running && turn.error != null) -> ModelRunOutline.Error
    !isLatest || turn.status != TurnStatus.Running -> null
    else -> when (sessionActivity(live, turn).kind) {
        SessionActivityKind.Takeover, SessionActivityKind.Approval, SessionActivityKind.Question, SessionActivityKind.Unlock -> ModelRunOutline.NeedsAction
        SessionActivityKind.Idle, SessionActivityKind.Starting, SessionActivityKind.Offline, SessionActivityKind.Tool -> null
        else -> ModelRunOutline.Generating
    }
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
