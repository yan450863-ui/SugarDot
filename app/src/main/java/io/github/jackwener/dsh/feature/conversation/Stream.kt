package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.designsystem.*

import io.github.jackwener.dsh.core.designsystem.Hairline
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.rememberTransition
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
import io.github.jackwener.dsh.core.designsystem.DDialog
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
import io.github.jackwener.dsh.core.session.LLM_RETRY
import io.github.jackwener.dsh.core.session.EndReason
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.SteerMessage
import io.github.jackwener.dsh.core.session.SessionActivity
import io.github.jackwener.dsh.core.session.SessionActivityKind
import io.github.jackwener.dsh.core.session.sessionActivity
import io.github.jackwener.dsh.core.session.Turn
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
import kotlin.math.roundToInt

// Change the measured height so the following rows move with the drawer.
private fun Modifier.disclose(progress: State<Float>, merging: Boolean = false) = clipToBounds().layout { measurable, constraints ->
    val child = measurable.measure(constraints)
    val fraction = if (merging) 1f - progress.value else progress.value
    val height = (child.height * fraction).roundToInt()
    layout(child.width, height) {
        if (merging) child.placeRelative(0, 0)
        else child.placeRelativeWithLayer(0, height - child.height) { alpha = fraction }
    }
}

@Composable
private fun rememberToolBatch(rows: List<ConversationRow>, motion: Boolean): Pair<Set<String>, State<Float>> {
    val tools = remember(rows, motion) { if (motion) rows.joiningTools() else emptySet() }
    var settled by remember(motion) { mutableStateOf(tools) }
    val latest by rememberUpdatedState(tools)
    val joining = tools - settled
    val progress = remember(joining.isNotEmpty()) { Animatable(0f) }
    // A fixed window absorbs more completions without restarting on every token.
    LaunchedEffect(joining.isNotEmpty()) {
        if (joining.isNotEmpty()) {
            delay(140)
            progress.animateTo(1f, tween(260))
        }
        settled = latest
    }
    return joining to progress.asState()
}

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
    planCardTurn: String? = null,
    planCard: (@Composable () -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val readAloud = rememberReadAloud(live.sessionId)
    val expanded = rememberSaveable(live.sessionId, saver = mapSaver(
        save = { it.toMap() },
        restore = { restored -> mutableStateMapOf<String, Boolean>().apply { restored.forEach { (key, value) -> put(key, value as Boolean) } } },
    )) { mutableStateMapOf<String, Boolean>() }
    val following = rememberSaveable(live.sessionId) { mutableStateOf(true) }
    var follow by following
    val draft = LocalImageDraft.current
    val outgoing = draft?.outgoing
    val latestUser = if (outgoing == null) null else conv.turns.lastOrNull { it.user != null }?.user?.seq
    val pending = outgoing?.takeIf { it.previousUser == latestUser }
    LaunchedEffect(outgoing, latestUser) {
        if (outgoing != null && draft.outgoing === outgoing) {
            if (pending == null) draft.outgoing = null else if (!pending.failed) follow = true
        }
    }
    // Sending another message resumes follow. A layout change, history load or streaming token does not.
    val latestMessage = conv.turns.lastOrNull()?.user?.seq
    var previousMessage by remember(live.sessionId) { mutableStateOf(latestMessage) }
    LaunchedEffect(latestMessage) {
        if (latestMessage != null) {
            val previous = conv.turns.getOrNull(conv.turns.lastIndex - 1)
            if (previousMessage != null && previousMessage != latestMessage && live.running &&
                previous?.status != TurnStatus.Steered && previous?.endReason != EndReason.NeedsUser) follow = true
            previousMessage = latestMessage
        }
    }
    val lastTurn = conv.turns.lastOrNull()
    val motion = rememberHomeMotion()
    var clicked by remember(live.sessionId) { mutableStateOf<String?>(null) }
    val savedExpansion = expanded.toMap()
    // Keep the children mounted while a manual close is in progress.
    val manual = clicked
    val mounted = if (manual != null) savedExpansion + (manual to true) else savedExpansion
    val rowCache = remember(live.sessionId) { ConversationRowCache() }
    val projected = remember(conv.turns, mounted, rowCache) { rowCache.project(conv, mounted) }
    val header = projected.lastOrNull { it is ConversationRow.Header && it.turn === lastTurn } as? ConversationRow.Header
    val drawer = manual ?: header?.expansionKey
    val open = if (manual != null) savedExpansion[manual] == true else header?.hasProcess != true || header.expanded
    val state = remember(live.sessionId, drawer, motion) { MutableTransitionState(if (manual == null) open else !open) }
    // Only a settled reply can close the process. Let the last tool batch finish first.
    val automatic = manual == null && !open && drawer != null && drawer !in savedExpansion
    var closeReady by remember(live.sessionId, drawer, automatic) { mutableStateOf(false) }
    val pendingClose = automatic && state.currentState && !closeReady
    state.targetState = open || pendingClose
    val transition = rememberTransition(state, label = "process")
    val reveal = transition.animateFloat(transitionSpec = { tween(280) }, label = "height") { if (it) 1f else 0f }
    val moving = motion && !state.isIdle
    LaunchedEffect(manual, moving) { if (!moving) clicked = null }
    // Keep the outgoing process mounted throughout the drawer animation.
    var visibleProcess by remember(live.sessionId, lastTurn?.key) { mutableStateOf<List<ConversationRow>?>(null) }
    val holding = automatic && (state.targetState || moving)
    val staged = if (holding) visibleProcess ?: projected else projected
    if (!holding) SideEffect { visibleProcess = projected.takeIf { header?.hasProcess == true && header.expanded } }
    val (joining, progress) = key(live.sessionId, lastTurn?.key) { rememberToolBatch(staged, motion && follow) }
    val rows = remember(staged, joining) { staged.stageToolBatch(joining) }
    LaunchedEffect(drawer, pendingClose, joining.isEmpty()) {
        if (pendingClose && joining.isEmpty()) closeReady = true
    }
    val animating = moving || manual != null
    val children = remember(rows, animating, drawer) {
        if (animating && drawer != null) rows.disclosureRows(drawer) else emptySet()
    }
    var anchorKey by rememberSaveable(live.sessionId) { mutableStateOf<String?>(null) }
    var anchorOffset by rememberSaveable(live.sessionId) { mutableStateOf(0) }
    val restoreKey = remember(listState, following) { anchorKey.takeUnless { follow } }
    val restoreOffset = remember(listState, following) { anchorOffset }
    val hasLineage by rememberUpdatedState(!lineage.isEmpty)
    val currentRows by rememberUpdatedState(rows)
    val pauseFollowing by rememberUpdatedState({ follow = false })
    val turnPicker = remember(live.sessionId) { TurnPickerState() }
    val mascotOutcome = rememberMascotOutcome(live, conv.turns.lastOrNull())
    val followThreshold = with(LocalDensity.current) { 16.dp.roundToPx() }
    val turnStarts by rememberUpdatedState(remember(rows, hasLineage) {
        val offset = if (hasLineage) 1 else 0
        lazy(LazyThreadSafetyMode.NONE) { turnStartIndices(rows, offset) }
    })
    val scrollIntent = remember(listState, following, followThreshold, turnPicker, compact) {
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
                if (!compact && moved && !turnPicker.visible) {
                    turnPicker.onMove(indexBeforeScroll, listState.firstVisibleItemIndex,
                        source == NestedScrollSource.UserInput, turnStarts)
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
                if (movingTowardBottom && listMovedTowardBottom && nearTail()) follow = true
                movingTowardBottom = false
                listMovedTowardBottom = false
                turnPicker.endScroll()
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
    LaunchedEffect(listState, following, motion) {
        var viewportHeight = 0
        fun tailScroll(): Pair<Int, Int?>? {
            if (!follow || listState.isScrollInProgress || !listState.canScrollForward) return null
            val layout = listState.layoutInfo
            val lastIndex = layout.totalItemsCount - 1
            if (lastIndex < 0) return null
            val last = layout.visibleItemsInfo.lastOrNull()?.takeIf { it.index == lastIndex }
            val overflow = last?.let { it.offset + it.size + layout.afterContentPadding - layout.viewportEndOffset }
            return lastIndex to overflow
        }
        snapshotFlow { listState.layoutInfo.viewportSize.height to tailScroll() }.collect { (height, target) ->
            val resizing = height != viewportHeight
            viewportHeight = height
            if (target != null) {
                // A gesture can cancel this scroll through Compose's MutatorMutex. Keep observing.
                coroutineScope {
                    launch {
                        // The keyboard and composer already animate the viewport. Follow their size directly.
                        if (!resizing) withFrameNanos { }
                        val (index, overflow) = tailScroll() ?: return@launch
                        val smooth = motion && !resizing && height == listState.layoutInfo.viewportSize.height
                        if (overflow == null) {
                            if (smooth) listState.animateScrollToItem(index) else listState.scrollToItem(index)
                        } else if (overflow > 0) {
                            // Re-evaluate the remaining distance each frame, including new lines.
                            val step = if (smooth) (overflow * .16f).coerceAtLeast(1f) else overflow.toFloat()
                            listState.scrollBy(step)
                        }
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
        val skin = LocalSkin.current
        LazyColumn(Modifier.fillMaxSize().then(listModifier).nestedScroll(scrollIntent),
            state = listState, contentPadding = PaddingValues(horizontal = skin.margin.dp, vertical = 16.dp)) {
            if (!lineage.isEmpty) item(key = "lineage") { LineageRow(lineage, onOpenSession) }
            // Forking needs the conversation at rest (no turn running, no fork being made).
            val turnActions = actions?.takeIf { !live.running }
            items(rows, key = { it.key }, contentType = { it.javaClass }) { row ->
                val turn = row.turn
                val rowActions = actions?.let { TurnActions(it, conv.turns, turn, turnActions != null) }
                val merging = row is ConversationRow.Step && row.turn === staged.last().turn && row.block.key in joining
                val movement = when {
                    row.key in children -> Modifier.disclose(reveal)
                    merging && row is ConversationRow.Step && !row.grouped -> Modifier.disclose(progress, merging = true)
                    motion && row is ConversationRow.Text && row.isReply -> Modifier.animateItem(tween(145), null, null)
                    else -> Modifier
                }
                when (row) {
                    is ConversationRow.User -> turn.user?.let { user ->
                        if (DshNotice.isNotice(user.text)) DshNoticeRow(user.text)
                        else if (user.seq < 0 && turn.error?.retryText != null) OutgoingBubble(user.text, true, pauseFollowing)
                        else UserMessage(user, compact, rowActions?.takeIf { user.messageId != null }, live.hostId == null, pauseFollowing)
                    }
                    is ConversationRow.Header, is ConversationRow.Group, is ConversationRow.Step, is ConversationRow.ReplyDivider ->
                        Box(movement) {
                            val displayed = when {
                                !state.targetState && row is ConversationRow.Header && row.expansionKey == drawer -> row.copy(expanded = false)
                                !state.targetState && row is ConversationRow.Group && row.expansionKey == drawer -> row.copy(expanded = false)
                                else -> row
                            }
                            TurnProcessRow(displayed, live.sessionId, artifacts?.changes(turn.endTime), pauseFollowing,
                                if (merging) progress else null) { name, show ->
                                expanded[name] = show
                                clicked = if (motion) name else null
                            }
                        }
                    is ConversationRow.Outcome -> Column {
                        InlineDataCharts(turn, artifacts)
                        InlineWorkspaceImages(turn, artifacts, row.directory)
                        if (artifacts != null) {
                            val replies = finalReplyBlocks(turn)
                            if (replies.isNotEmpty() || turn.browserAttachments.isNotEmpty()) TurnFileList(
                                workspaceTurnFiles(artifacts, replies, turn.endTime, row.directory, turn.browserAttachments), artifacts,
                            )
                        }
                        TurnOutcome(turn, turn.key == conv.turns.lastOrNull()?.key, live.running, onRetry, onOpenSettings, onContinue)
                    }
                    is ConversationRow.Text -> Column(movement.padding(vertical = skin.gap.dp)) {
                        val raw = row.block.text
                        val localReply = live.hostId == null && row.isReply && !compact && live.sessionId.isNotBlank()
                        val hasMarker = localReply && THEME_TAG in raw && raw.takeLast(2049).trimEnd().substringAfterLast('\n').startsWith(THEME_TAG)
                        val visible = if (hasMarker) raw.trimEnd().substringBeforeLast('\n', "").trimEnd() else raw
                        if (visible.isNotBlank()) ReplySurface { ReplyLinkPreview {
                            val reply: @Composable () -> Unit = {
                                AssistantMarkdown(visible, row.block.streaming, canvas = conv.canvas, turn = turn, blockKey = row.block.key)
                            }
                            if (row.isReply && artifacts != null) {
                                WorkspaceReplyLinks(artifacts, turn.endTime, row.directory, reply)
                            } else reply()
                        } }
                        if (hasMarker && turn.status == TurnStatus.Completed && turn.reply?.key == row.block.key) {
                            val book = LocalThemeLibrary.current
                            val session = live.sessionId
                            val offer = remember(session, turn, book) { book?.let { themeOffer(session, conv.turns, turn, it) } }
                            if (offer == null) Text(stringResource(R.string.skin_invalid), color = Dsh.colors.labelSecondary)
                            else androidx.compose.runtime.key(session, offer.skin.id) {
                                val workspace = artifacts?.takeIf { files ->
                                    offer.files.isNotEmpty() && files.sessionId == session && offer.files.all { path ->
                                        isWorkspaceImagePath(path) && conv.turns.takeWhile { it.key != turn.key }
                                            .plus(turn).any { path in files.changedFiles(it.endTime) }
                                    }
                                }
                                ThemeReplyCard(offer, book?.personal?.get(offer.skin.id), workspace)
                            }
                        }
                    }
                    is ConversationRow.Footer -> {
                        if (turn.status != TurnStatus.Steered || !live.running) TurnFooter(turn, row.metrics, rowActions, readAloud)
                        if (turn.key == planCardTurn && turn.status != TurnStatus.Running) planCard?.invoke()
                    }
                }
            }
            if (pending != null) item(key = "outgoing") {
                OutgoingBubble(pending.text, pending.failed, pauseFollowing, pending.images)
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
        if (!compact && conv.turns.size > 1) {
            TurnPicker(turnPicker, listState, turnStarts, Modifier.align(Alignment.CenterEnd).offset(y = (-60).dp)) { target ->
                pauseFollowing()
                scope.launch { listState.scrollToItem(target) }
            }
        }
        var showJump by remember(listState) { mutableStateOf(false) }
        val scrolling = listState.isScrollInProgress
        LaunchedEffect(scrolling, follow, atBottom) {
            if (follow || atBottom) showJump = false
            else if (scrolling) showJump = true
            else {
                kotlinx.coroutines.delay(1550)
                showJump = false
            }
        }
        AnimatedVisibility(showJump && !follow && !atBottom, Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 12.dp), enter = fadeIn(), exit = fadeOut()) {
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
internal fun BackToBottomButton(running: Boolean, failed: Boolean, completed: Boolean, onClick: () -> Unit) {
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
    if (turn.error == null && end != null && end.continuable) EndCard(turn, end, canContinue = isLast && !sessionRunning, onContinue, onOpenSettings)
    turn.error?.let { error ->
        ErrorRow(turn, error, onRetry, onOpenSettings, onContinue, retryable = isLast && !sessionRunning)
    }
}

@Composable
private fun TurnFooter(turn: Turn, metrics: ReplyMetrics, actions: TurnActions?, readAloud: ReadAloud) {
    val running = turn.status == TurnStatus.Running
    Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 16.dp)) {
        if (!running && (finalReplyBlocks(turn).isNotEmpty() || !metrics.usage.isEmpty || actions != null || turn.endTime != null)) {
            ReplyActions(turn, metrics, actions?.let { it::fork }, readAloud, forkEnabled = actions?.enabled == true)
        }
    }
}


@Composable
internal fun TurnProcessRow(
    row: ConversationRow, sessionId: String,
    changes: io.github.jackwener.dsh.core.workspace.WorkspaceChangeSet?,
    onDisclosure: () -> Unit, merge: State<Float>? = null, toggle: (String, Boolean) -> Unit,
) {
    val turn = row.turn
    when (row) {
        is ConversationRow.Header -> Column(Modifier.padding(top = 12.dp, bottom = 4.dp)) {
            val onToggle: (() -> Unit)? = if (row.hasProcess) ({
                onDisclosure()
                toggle(row.expansionKey, !row.expanded)
            }) else null
            TurnHeader(turn, row.process, row.elapsed, row.expanded, onToggle, changes)
        }
        is ConversationRow.ReplyDivider -> Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val ink = ChatPalette.processInk
            val line = Modifier.weight(1f).height(Hairline).background(ink.copy(alpha = .22f))
            Spacer(line)
            Text(stringResource(R.string.process_reply_below), style = ChatPalette.wallStyle(DshType.xxs12), color = ink)
            Spacer(line)
        }
        is ConversationRow.Group -> ProcessItem(grouped = row.method != null) {
            StepGroupHeader(row.tools, row.expanded, row.method) {
                onDisclosure()
                toggle(row.expansionKey, !row.expanded)
            }
        }
        is ConversationRow.Step -> ProcessItem(row.grouped) {
            when (val block = row.block) {
                is Block.Compaction -> CompactionRow(block, onDisclosure)
                is Block.Notice -> if (block.kind == LLM_RETRY) ReconnectNotice(block, onDisclosure) else NoticeRow(block)
                is Block.Reasoning -> ReplyLinkPreview { ReasoningRow(block, row.live, onDisclosure, initiallyOpen = true) }
                is Block.Tool -> ToolRow(block, sessionId, onDisclosure, row.grouped, merge)
                else -> Unit
            }
        }
        else -> Unit
    }
}

@Composable
internal fun AssistantMarkdown(text: String, streaming: Boolean, offline: Boolean = false,
                               canvas: Map<String, io.github.jackwener.dsh.core.session.CanvasRegion> = emptyMap(),
                               turn: Turn? = null, blockKey: String? = null) {
    ChatSelection {
        ReplyMarkdown(text, streaming = streaming, offlinePreview = offline, canvas = canvas, turn = turn, blockKey = blockKey)
    }
}

/** Elapsed time and disclosure of the turn's process. */
@Composable
private fun TurnHeader(turn: Turn, process: List<Block>, elapsed: Long?, open: Boolean, onToggle: (() -> Unit)?,
                       changes: io.github.jackwener.dsh.core.workspace.WorkspaceChangeSet?) {
    val context = LocalContext.current
    val summary = remember(process) { executionSummary(process) }
    val counts = remember(process) { processCounts(process) }
    val commandCount = counts[ProcessKind.Command] ?: 0
    val (label, glyph) = when (turn.status) {
        TurnStatus.Completed -> when {
            turn.endReason == EndReason.NeedsUser -> R.string.waiting_answer_inline to R.drawable.dsw_warning_outline
            turn.endReason?.continuable == true -> R.string.turn_stopped to R.drawable.dsw_stop_fill
            else -> R.string.turn_done to R.drawable.dsw_check_outline
        }
        TurnStatus.MaxTokens -> R.string.output_cap to SugarActivity.Context.glyph
        TurnStatus.Failed -> R.string.sugar_status_failed to R.drawable.dsw_warning_outline
        TurnStatus.Stopped -> R.string.turn_stopped to R.drawable.dsw_stop_fill
        TurnStatus.Steered -> R.string.turn_steered to SugarActivity.Tool.glyph
        TurnStatus.Running -> R.string.desktop_running to SugarActivity.Command.glyph
    }
    val headline = if (turn.status == TurnStatus.Running && commandCount > 0)
        stringResource(R.string.commands_running, commandCount) else stringResource(label)
    val duration = elapsed?.takeIf { turn.status != TurnStatus.Steered && turn.startTime > 0 }?.let { Fmt.duration(context, it) }
    val muted = ChatPalette.processInk
    val details = counts.filterKeys { turn.status != TurnStatus.Running || it != ProcessKind.Command }
        .map { (kind, count) -> stringResource(kind.label) + "\u00a0" + count }.joinToString(" · ")
    Column(Modifier.fillMaxWidth()) {
        SugarActivityRow(SugarActivity.Context, headline, details, open, onToggle, icon = glyph, maxLines = 2) {
            duration?.let { Text(it, style = ChatPalette.wallStyle(DshType.xxs12), color = muted, maxLines = 1) }
        }
        if (changes != null) {
            val files = remember(changes) { changeSummary(changes) }
            if (!files.isNullOrBlank()) Text(files, style = DshType.xxs12, color = muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (open && summary.hasIssues) Text(summary.issues, Modifier.padding(start = 22.dp, bottom = 5.dp),
            style = DshType.xxs12, color = muted)
    }
}

/**
 * A human message. With [actions] (it reached the engine), a long press opens 编辑 / 重试 / 从这里分叉 / 复制
 * (#2; greyed while the conversation runs) and the row below it has 编辑 next to 复制.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserMessage(u: UserMsg, compact: Boolean, actions: TurnActions?, local: Boolean, onDisclosure: () -> Unit) {
    val context = LocalContext.current
    val skin = LocalSkin.current
    val maxW = skin.userMaxWidth
    var menu by remember { mutableStateOf(false) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val longPress = actions?.let { { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true } }
    val prompt = remember(u.text) { messageFiles(u.text) }
    val storedNames = remember(u.attachments) { u.attachments.mapNotNull(::storedFileName) }
    val copyLabel = remember(prompt, storedNames) {
        (storedNames + listOfNotNull(prompt.summary.takeIf { it.isNotBlank() })).joinToString(" · ")
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = skin.userAlignment) {
        Box {
            Column(horizontalAlignment = skin.userAlignment) {
                val imageBlocks = remember(u.attachments) { u.attachments.filter { (it["type"] as? JsonPrimitive)?.contentOrNull == "image" } }
                if (imageBlocks.isNotEmpty()) {
                    SentImageGroup(imageBlocks, local, Modifier.widthIn(max = maxW).padding(bottom = 8.dp))
                }
                val unlistedImages = (u.images - imageBlocks.size).coerceAtLeast(0)
                val unlistedFiles = u.files - storedNames.size
                if (unlistedImages > 0 || unlistedFiles > 0) {
                    Row(Modifier.padding(bottom = 8.dp).then(longPress?.let { Modifier.longPress(it) } ?: Modifier), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (unlistedImages > 0) Tag(stringResource(R.string.images_n, unlistedImages))
                        if (unlistedFiles > 0) Tag(stringResource(R.string.files_n, unlistedFiles))
                    }
                }
                (storedNames + prompt.files.map { it.name }).forEach { name ->
                    SentFileCard(name, Modifier.widthIn(max = maxW).padding(bottom = 8.dp)
                        .then(longPress?.let { Modifier.longPress(it) } ?: Modifier))
                }
                if (prompt.body.isNotBlank()) {
                    val shown = if (prompt.body.startsWith("Explain the selected answer visually in its language. Use the original question and answer below as quoted source material.\n"))
                        stringResource(R.string.canvas_visualize_request) else prompt.body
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
                MenuItem(stringResource(R.string.copy_message), { menu = false; copyText(context, copyLabel) }, R.drawable.dsw_copy_outline)
            }
        }
        if (!compact) Row(Modifier.padding(top = 2.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(remember(context, u.time) { android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(u.time)) },
                Modifier.padding(horizontal = 4.dp), style = ChatPalette.wallStyle(DshType.xxs12), color = ChatPalette.mutedInk)
            if (copyLabel.isNotBlank()) IconBtn(R.drawable.dsw_copy_outline, { copyText(context, copyLabel) }, size = 34.dp, iconSize = 15.dp,
                tint = ChatPalette.usageIcon, contentDescription = stringResource(R.string.copy_message))
            if (actions != null) IconBtn(R.drawable.dsw_edit_outline, { actions.edit(u) }, size = 34.dp, iconSize = 15.dp,
                tint = ChatPalette.usageIcon, enabled = actions.enabled, contentDescription = stringResource(R.string.msg_edit))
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
internal fun UserBubble(text: String, modifier: Modifier = Modifier, onLongPress: (() -> Unit)? = null, offline: Boolean = false, onDisclosure: () -> Unit) {
    val open = LocalBoard.current
    val (plain, cards) = remember(text) { splitMarketCards(text) }
    val (body, boards) = remember(plain, open) { if (open == null) plain to emptyList() else splitBoardMessage(plain) }
    if (boards.isNotEmpty() || cards.isNotEmpty()) {
        Column(modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (body.isNotBlank()) UserTextBubble(body, Modifier, onLongPress, offline, onDisclosure)
            for (part in cards) DraftComponentTile(part, onLongPress = onLongPress)
            for (part in boards) {
                BoardMessageCard(part.boardId.orEmpty(), part.request, onLongPress = onLongPress)
            }
        }
    } else UserTextBubble(text, modifier, onLongPress, offline, onDisclosure)
}

@Composable
private fun UserTextBubble(text: String, modifier: Modifier, onLongPress: (() -> Unit)?, offline: Boolean, onDisclosure: () -> Unit) {
    val c = Dsh.colors
    val skin = LocalSkin.current
    val bubble = skin.userFill()
    val foreground = skin.messageInk(true, bubble, c)
    val bubbleColors = remember(c, foreground, skin.showUserBox) {
        if (!skin.showUserBox) c.copy(labelPrimary = foreground)
        else if (foreground.luminance() < .5f) SugarDsh.copy(labelPrimary = foreground, link = foreground)
        else c.copy(labelPrimary = foreground, labelSecondary = Color(0xFFD4D3D9), link = Color(0xFFB5C7FF),
            codeBlock = Color(0xFF202127), inlineCode = Color(0xFF3C3F48), borderL2 = Color(0xFF52545C),
            bgModule = Color(0xFF353740))
    }
    val density = LocalDensity.current
    val foldPx = with(density) { skin.chatStyle(DshType.chatBody).lineHeight.roundToPx() * USER_FOLD_LINES + 12.dp.roundToPx() }
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var long by remember(text) { mutableStateOf(false) }
    val folded = long && !expanded
    // With a message menu the long press opens it (复制 is there); text selection is for bubbles without one.
    Column(modifier.then(onLongPress?.let { Modifier.longPress(it) } ?: Modifier).userSurface(skin, c)) {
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
                if (onLongPress != null) DshMarkdown(text, breaks = true, chat = true, offlinePreview = offline)
                else ChatSelection { DshMarkdown(text, breaks = true, chat = true, offlinePreview = offline) }
            }
        }
        if (long) Text(stringResource(if (expanded) R.string.user_msg_collapse else R.string.user_msg_expand),
            Modifier.padding(top = 2.dp, bottom = 4.dp).clip(Radius.sm).pressable({ onDisclosure(); expanded = !expanded }, Radius.sm).padding(vertical = 2.dp),
            style = DshType.xs13m, color = bubbleColors.labelSecondary)
    }
}

/** Lines a long user message shows while folded. */
private const val USER_FOLD_LINES = 5

@Composable
internal fun OutgoingBubble(text: String, failed: Boolean, onDisclosure: () -> Unit = {}, images: Int = 0,
    desktopFiles: List<String>? = null) {
    val label = stringResource(if (failed) R.string.outgoing_failed else R.string.outgoing_sending)
    val skin = LocalSkin.current
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = if (skin.layout == "chat") Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically) {
        if (failed) DIcon(R.drawable.dsw_warning_outline, size = 16.dp, tint = Dsh.colors.error, contentDescription = label)
        else if (!rememberHomeMotion()) DIcon(R.drawable.dsw_loading_outline, size = 15.dp, tint = ChatPalette.processInk, contentDescription = label)
        else androidx.compose.material3.CircularProgressIndicator(Modifier.size(15.dp).semantics { contentDescription = label },
            color = ChatPalette.processInk, strokeWidth = 1.5.dp)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.widthIn(max = skin.userMaxWidth), horizontalAlignment = skin.userAlignment) {
            if (images > 0) Tag(stringResource(R.string.images_n, images), modifier = Modifier.padding(bottom = 4.dp))
            if (desktopFiles != null) {
                desktopFiles.forEach { SentFileCard(it, Modifier.padding(bottom = 4.dp), desktop = true) }
                if (text.isNotBlank()) UserBubble(text, offline = true, onDisclosure = onDisclosure)
            } else PendingUserContent(text, onDisclosure, offline = true)
        }
    }
}

@Composable
private fun PendingUserContent(text: String, onDisclosure: () -> Unit, offline: Boolean = false) {
    val prompt = remember(text) { messageFiles(text) }
    prompt.files.forEach { SentFileCard(it.name, Modifier.padding(bottom = 4.dp)) }
    if (prompt.body.isNotBlank()) UserBubble(prompt.body, offline = offline, onDisclosure = onDisclosure)
}

/** A message steered into the running turn that dsh has not logged yet: the user bubble, dimmed, with its state. */
@Composable
private fun PendingSteer(m: SteerMessage, onDisclosure: () -> Unit) {
    val skin = LocalSkin.current
    val maxW = skin.userMaxWidth
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).alpha(0.6f), horizontalAlignment = skin.userAlignment) {
        if (m.images > 0) Tag(stringResource(R.string.images_n, m.images), modifier = Modifier.padding(bottom = 8.dp))
        Column(Modifier.widthIn(max = maxW), horizontalAlignment = skin.userAlignment) {
            PendingUserContent(m.text, onDisclosure)
        }
        Spacer(Modifier.height(6.dp))
        Tag(stringResource(if (m.messageId == null) R.string.steer_pending else R.string.steer_received), Tone.Neutral)
    }
}

/** Only real turn events can offer actions; model-authored cards cannot enter this path. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ErrorRow(
    turn: Turn, e: TurnError, onRetry: (TurnError) -> Unit, onOpenSettings: (String) -> Unit,
    onContinue: () -> Unit, retryable: Boolean,
) {
    val c = Dsh.colors
    val issue = remember(e) { diagnoseTurn(e) }
    val tools = turn.blocks.filterIsInstance<Block.Tool>()
    val interrupted = e.kind == "engine_lost"
    val canRetry = retryable && (interrupted ||
        (issue.retry && tools.isEmpty() && turn.user != null && turn.blocks.none { it is Block.Notice }))
    val accent = when (issue.source) {
        "SugarDot" -> c.link
        "上游服务" -> if (c.isDark) Color(0xFFC0ABFF) else Color(0xFF6844BE)
        "原因待确认" -> c.labelSecondary
        else -> c.warnLabel
    }
    var details by rememberSaveable(turn.key, issue.code) { mutableStateOf(false) }
    CardSurface(accent, Modifier.padding(top = 10.dp).fillMaxWidth()) {
        Text(issue.title, style = DshType.s14, color = c.labelPrimary, fontWeight = FontWeight.Bold)
        Text(if (interrupted) issue.advice else issue.cause, style = DshType.xs13, color = c.labelSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DButton(stringResource(R.string.retry), {
                if (interrupted) onContinue() else onRetry(e)
            }, size = BtnSize.Sm, enabled = canRetry)
            DButton(stringResource(R.string.optimization_feedback), { onOpenSettings("About") },
                size = BtnSize.Sm, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.turn_view_details), { details = true },
                size = BtnSize.Sm, variant = BtnVariant.Outline)
        }
    }
    if (details) {
        val report = diagnosticReport(issue, operationStatus(tools.map { it.state }), turn)
        val close = { details = false }
        DDialog(close, stringResource(R.string.diag_title), buttons = {
            DButton(stringResource(R.string.close), close, size = BtnSize.Sm)
        }) {
            SelectionContainer { Text(report, style = DshType.xs13, color = c.labelPrimary) }
            io.github.jackwener.dsh.feature.DiagnosticActions(report)
            if (retryable) {
                if (e.code == "ACCOUNT_QUOTA") {
                    val account = io.github.jackwener.dsh.feature.account.LocalAccount.current
                    val openPlatform = io.github.jackwener.dsh.feature.account.rememberPlatformOpener()
                    DButton(stringResource(R.string.acct_quota_top_up), {
                        close()
                        openPlatform(account?.state?.value?.topUpUrl ?: "https://platform.deepseek.com/top_up")
                    }, size = BtnSize.Sm)
                } else issue.route?.let { route ->
                    val label = when (route) {
                        "About" -> R.string.err_open_doctor
                        "Remote" -> R.string.remote_open_settings
                        else -> R.string.err_open_model_settings
                    }
                    DButton(stringResource(label), { close(); onOpenSettings(route) }, size = BtnSize.Sm)
                }
            }
        }
    }
}


/**
 * Show why the turn stopped and offer 继续 only on the last turn while nothing runs.
 */
@Composable
private fun EndCard(turn: Turn, end: EndReason, canContinue: Boolean, onContinue: () -> Unit, onOpenSettings: (String) -> Unit) {
    val c = Dsh.colors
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
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().clip(Radius.md).background(c.selector).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = DshType.xs13.copy(fontWeight = FontWeight(600)), color = c.amber)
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

@Composable
internal fun DockedRunStatus(text: String, active: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.wrapContentWidth().heightIn(min = 24.dp), contentAlignment = Alignment.CenterStart) {
        ShimmerText(text, ChatPalette.wallStyle(DshType.row13), ChatPalette.processInk, active && rememberHomeMotion(),
            highlight = when (LocalWallInk.current.body) {
                Color.White -> Color(0xFFCCE1FF)
                Color.Black -> Color(0xFF364667)
                else -> Dsh.colors.labelPrimary
            })
    }
}

/** Current run status. It stays on one line while the conversation scrolls or the keyboard opens. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RunningIndicator(live: SessionLive, lastTurn: Turn?, engineState: io.github.jackwener.dsh.core.engine.EngineState? = null,
                     screenRoute: io.github.jackwener.dsh.core.capability.ScreenRoute = io.github.jackwener.dsh.core.capability.ScreenRoute.Unknown,
                     docked: Boolean = false, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    val context = LocalContext.current
    val retry = (lastTurn?.blocks?.lastOrNull() as? Block.Notice)?.retry
    val activity = sessionActivity(live, lastTurn)
    val working = activity.kind in setOf(SessionActivityKind.Tool, SessionActivityKind.NextStep,
        SessionActivityKind.Thinking, SessionActivityKind.WaitingModel)
    val runningTool = activity.tool
    val status = when (activity.kind) {
        SessionActivityKind.Starting -> stringResource(if (live.hostId == null && engineState == io.github.jackwener.dsh.core.engine.EngineState.Starting)
            R.string.starting_engine else R.string.preparing_turn)
        SessionActivityKind.Replying -> stringResource(R.string.run_replying)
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
    if (docked) {
        val reconnecting = retry != null && activity.kind in setOf(SessionActivityKind.WaitingModel, SessionActivityKind.NextStep)
        DockedRunStatus(if (reconnecting) reconnectTitle(checkNotNull(retry)) else text,
            working || activity.kind == SessionActivityKind.Replying || activity.kind == SessionActivityKind.Starting, modifier)
        return
    }
    val now = visibleClock(live.running)
    val start = lastTurn?.takeIf { it.status == TurnStatus.Running }?.let { it.user?.time ?: it.startTime } ?: live.runStartedAt ?: now
    Column(Modifier.padding(top = 2.dp, start = 4.dp)) {
        Row(Modifier.height(28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            runningMascotAction(live, lastTurn, modelActive = working)?.let { SugarMascotAction(it) }
            val label = Modifier.weight(1f, fill = false)
            Text(text, label,
                style = DshType.xxs12, color = c.deepDiving, maxLines = 1, softWrap = false,
                overflow = TextOverflow.Ellipsis)
            if (working && lastTurn?.status != TurnStatus.Running) Text(stringResource(R.string.run_elapsed, Fmt.duration(context, now - start)),
                style = DshType.xxs12, color = c.labelTertiary, maxLines = 1)
        }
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
