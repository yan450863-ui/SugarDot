package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.ui.zIndex
import androidx.compose.ui.BiasAlignment
import io.github.jackwener.dsh.feature.settings.ProviderMark
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.animation.core.*
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.SugarMainBrush
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.pressMotion
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.extensions.BETA_PROVIDER
import io.github.jackwener.dsh.core.provider.ModelChoice
import io.github.jackwener.dsh.core.provider.ReasoningLevels
import io.github.jackwener.dsh.core.session.ResolvedModel
import io.github.jackwener.dsh.core.session.SessionModel
import io.github.jackwener.dsh.core.session.SessionModels
import kotlin.math.roundToInt

internal class ModelPickerDock {
    var viewportHeightPx = 0
    var heightPx by mutableIntStateOf(0)
        private set
    var reservedHeightPx = 0
        private set
    var returningToEditor by mutableStateOf(false)
        private set
    val open: Boolean get() = heightPx > 0

    fun show(keyboardHeightPx: Int, fallbackHeightPx: Int) {
        if (open) return
        returningToEditor = false
        // The measured IME space excludes the navigation bar, which the host consumes separately.
        reservedHeightPx = keyboardHeightPx
        heightPx = keyboardHeightPx.takeIf { it > 0 }
            ?: (viewportHeightPx / 2).takeIf { it > 0 } ?: fallbackHeightPx
    }

    fun dismiss() {
        returningToEditor = false
        heightPx = 0
    }

    fun returnToEditor() {
        returningToEditor = true
        heightPx = 0
    }

    fun finishReturn() { returningToEditor = false }
}

internal val LocalModelPickerDock = staticCompositionLocalOf<ModelPickerDock?> { null }

@Composable
internal fun BoxScope.ModelPickerBackdrop(
    composer: ComposerOutsideTap,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cancel = stringResource(R.string.cancel)
    val edit = stringResource(R.string.sugar_composer_hint)
    val editAction by rememberUpdatedState(onEdit)
    val dismissAction by rememberUpdatedState(onDismiss)
    var position by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(Modifier.matchParentSize()
        .onGloballyPositioned { position = it }
        .pointerInput(composer) {
            detectTapGestures { tap ->
                val root = position?.takeIf { it.isAttached }?.localToRoot(tap)
                if (root != null && composer.bounds?.contains(root) == true) editAction() else dismissAction()
            }
        }
        .semantics {
            onClick(label = cancel) { dismissAction(); true }
            customActions = listOf(CustomAccessibilityAction(edit) { editAction(); true })
        })
}

internal fun reasoningSteps(options: List<Pair<String, String>>) = options.filterNot {
    it.first.isBlank() || it.first.equals("default", ignoreCase = true)
}.distinctBy { it.first }

internal fun ModelDraft.reasoningLabel(steps: List<Pair<String, String>>) = steps.firstOrNull { it.first == level }?.second

internal data class ModelRoute(
    val id: String, val name: String, val models: List<String>, val mark: String = "",
    val label: (String) -> String = ::modelLabel,
    val window: (String) -> Long? = { null }, val levels: (String) -> List<Pair<String, String>> = { emptyList() },
    val defaultLevel: (String) -> String? = { null },
)
internal data class ModelDraft(val provider: String, val model: String, val level: String?, val effortChanged: Boolean = false)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SugarModelPicker(
    current: ResolvedModel,
    fastRoute: Pair<String, String>?,
    settings: Settings,
    height: Dp,
    nativeAvailable: Boolean,
    modelPending: Boolean,
    onManage: () -> Unit,
    onConfirm: (String, String, String?, Boolean, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val officialDeepSeek = stringResource(R.string.deepseek_official_title)
    val routes = remember(settings, nativeAvailable, officialDeepSeek) {
        val configured = settings.providers.directChatProviders().filter { it.enabled && it.models.isNotEmpty() }.map { provider ->
            ModelRoute(provider.id, provider.name, provider.models, provider.displayIcon.orEmpty(),
                label = { provider.modelNames[it] ?: modelLabel(it) },
                window = { ModelChoice(provider, it).contextWindow },
                levels = { id -> ReasoningLevels.of(provider, id, settings.reasoningCatalog)?.levels.orEmpty().map { it.id to it.name } },
                defaultLevel = { id -> SessionModels.configuredEffort(SessionModel(provider.id, id), settings).effort })
        }
        if (nativeAvailable) configured + ModelRoute("", officialDeepSeek, Models.map { it.first }, "builtin:deepseek-color",
            window = { ModelChoice(null, it).contextWindow }, levels = { Effort.entries.map { it.id to it.label } },
            defaultLevel = { id -> SessionModels.configuredEffort(SessionModel("", id), settings).effort })
        else configured
    }
    val initial = current.selection
    SugarPickerContent(routes, ModelDraft(initial.provider, initial.model, initial.reasoningOverride ?: initial.effort),
        height, onConfirm, modifier, onManage = onManage, modelPending = modelPending, fastRoute = fastRoute)
}

/** One keyboard dock and one set of controls. A route carries only the capabilities of its source. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SugarPickerContent(
    routes: List<ModelRoute>, initial: ModelDraft, height: Dp,
    onConfirm: (String, String, String?, Boolean, Boolean) -> Unit,
    modifier: Modifier = Modifier, onManage: (() -> Unit)? = null,
    onDismiss: () -> Unit = {}, modelPending: Boolean = false,
    fastRoute: Pair<String, String>? = null,
) {
    val colors = Dsh.colors
    var draft by remember { mutableStateOf(initial) }
    var tab by remember { mutableStateOf(initial.provider) }
    val route = routes.firstOrNull { it.id == tab } ?: routes.firstOrNull()
    // Browsing providers must never apply a model from a different column.
    val validDraft = route?.takeIf { it.id == draft.provider && draft.model in it.models }
    val showFast = onManage != null && validDraft != null && validDraft.id != BETA_PROVIDER &&
        draft.model.substringAfterLast('/').startsWith("gpt-", ignoreCase = true) && draft.model.substringAfterLast('/').getOrNull(4)?.isDigit() == true
    var fast by remember(draft.provider, draft.model, fastRoute) { mutableStateOf(fastRoute == (draft.provider to draft.model)) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val confirm = stringResource(R.string.sugar_model_confirm)
    val manage = stringResource(if (onManage == null) R.string.close else R.string.sugar_manage)
    val manageSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val confirmSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    val motion = rememberHomeMotion()
    val reveal = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(motion) { if (motion) reveal.animateTo(1f, tween(280)) else reveal.snapTo(1f) }
    Box(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().height(height).graphicsLayer {
            translationY = (1f - reveal.value) * 24.dp.toPx()
            alpha = reveal.value
        }.clip(shape).background(if (colors.isDark) ChatPalette.composer else Color(0xFFF9FBFE))
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val reasoningOptions = reasoningSteps(validDraft?.levels?.invoke(draft.model).orEmpty())
            Row(Modifier.fillMaxWidth().zIndex(1f).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (showFast) 2.dp else 8.dp)) {
                if (reasoningOptions.isNotEmpty()) {
                    key(draft.provider, draft.model) {
                        if (reasoningOptions.size > 1) {
                            val current = draft.reasoningLabel(reasoningOptions) ?: stringResource(R.string.sugar_reasoning_default)
                            Text(current, Modifier.widthIn(max = 72.dp).padding(start = 4.dp),
                                style = DshType.xs13m, color = colors.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        ReasoningRail(reasoningOptions, draft.level, Modifier.weight(1f)) {
                            draft = draft.copy(level = it, effortChanged = true)
                        }
                    }
                } else {
                    Text(stringResource(R.string.sugar_select_model), Modifier.weight(1f).padding(start = 4.dp),
                        style = DshType.base16m, color = colors.labelPrimary)
                }
                if (showFast) {
                    val label = stringResource(R.string.gpt_priority)
                    androidx.compose.material3.IconToggleButton(checked = fast, onCheckedChange = {
                        fast = it
                    }, modifier = Modifier.size(48.dp).semantics { contentDescription = label }) {
                        Box(Modifier.size(32.dp).background(if (fast) Color(0xFFFFCF55) else colors.selector, CircleShape), contentAlignment = Alignment.Center) {
                            DIcon(R.drawable.dsw_bolt_outline, size = 18.dp, tint = if (fast) Color(0xFF573600) else colors.labelSecondary)
                        }
                    }
                }
                IconButton(onClick = onManage ?: onDismiss, modifier = Modifier.size(48.dp).pressMotion(manageSource, CircleShape)
                    .clip(CircleShape).semantics { contentDescription = manage }, interactionSource = manageSource) {
                    Box(Modifier.size(36.dp).background(colors.selector, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                        DIcon(if (onManage == null) R.drawable.dsw_close_outline else R.drawable.dsw_settings_outline, size = 18.dp, tint = colors.labelSecondary)
                    }
                }
                IconButton(onClick = { onConfirm(draft.provider, draft.model, draft.level, draft.effortChanged, showFast && fast) },
                    enabled = validDraft != null, modifier = Modifier.size(48.dp).pressMotion(confirmSource, CircleShape)
                        .clip(CircleShape).semantics { contentDescription = confirm }, interactionSource = confirmSource) {
                    Box(Modifier.size(36.dp).clip(CircleShape)
                        .then(if (validDraft != null) Modifier.background(SugarMainBrush)
                            else Modifier.background(colors.buttonPrimaryDimmed)),
                        contentAlignment = Alignment.Center) {
                        DIcon(R.drawable.dsw_check_outline, size = 18.dp, tint = Color.White)
                    }
                }
            }
            if (route == null) {
                Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Text("还没有可用模型", style = DshType.s14, color = colors.labelSecondary)
                    if (onManage != null) androidx.compose.material3.TextButton(onClick = onManage) { Text("去配置模型服务") }
                }
                return@Column
            }

            val listState = key(route.id) {
                rememberLazyListState(if (draft.provider == route.id) route.models.indexOf(draft.model).coerceAtLeast(0) else 0)
            }
            fun label(id: String) = route.label(id)
            val selectedInk = if (colors.isDark) workBlue else Color(0xFF456BA6)
            val left = rememberLazyListState((routes.indexOfFirst { it.id == route.id } - 1).coerceAtLeast(0))
            val mutedInk = if (colors.isDark) workMuted else Color(0xFF586F90)
            val rail = if (colors.isDark) colors.bgLayer3 else Color(0xFFF0F4FA)
            Row(Modifier.weight(1f).fillMaxWidth().padding(bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                LazyColumn(state = left, modifier = Modifier.weight(.36f).fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp)).background(rail).selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(3.dp), contentPadding = PaddingValues(4.dp)) {
                    items(routes, key = { it.id }) { candidate ->
                        val active = candidate.id == route.id
                        val name = candidate.name
                        val mark = candidate.mark.takeUnless { it.isBlank() || it == "builtin:" }
                            ?: when {
                                name.contains("deepseek", true) -> "builtin:deepseek-color"
                                name.contains("chatgpt", true) || name.contains("openai", true) -> "builtin:openai"
                                else -> ""
                            }
                        val t by pickerProgress(active, motion)
                        val tile = RoundedCornerShape(10.dp)
                        TooltipBox(
                            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                            tooltip = { PlainTooltip { Text(name) } }, state = rememberTooltipState(),
                        ) {
                            Row(Modifier.fillMaxWidth().heightIn(min = (37 + 17 * t).dp).clip(tile)
                                .background(colors.floating.copy(alpha = t)).border(1.dp, workBlue.copy(alpha = .16f * t), tile)
                                .selectable(active, role = Role.Tab) {
                                    tab = candidate.id
                                    focus.clearFocus()
                                    keyboard?.hide()
                                }.padding(horizontal = 5.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                // Scale the artwork inside a fixed slot so selection never reflows the label.
                                Box(Modifier.size(28.dp).graphicsLayer {
                                    scaleX = (20f + 8f * t) / 28f
                                    scaleY = scaleX
                                }, contentAlignment = Alignment.Center) {
                                    ProviderMark(mark, name, 28.dp)
                                }
                                Text(name, Modifier.weight(1f), style = DshType.xxs12m,
                                    color = androidx.compose.ui.graphics.lerp(mutedInk, selectedInk, t),
                                    softWrap = false, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                            }
                        }
                    }
                }
                key(route.id) {
                    val enter = remember { Animatable(if (motion) 0f else 1f) }
                    LaunchedEffect(motion) { if (motion) enter.animateTo(1f, tween(250)) else enter.snapTo(1f) }
                    LazyColumn(Modifier.weight(.64f).fillMaxHeight().graphicsLayer {
                        alpha = enter.value
                        translationX = 10.dp.toPx() * (1f - enter.value)
                    }.selectableGroup(), state = listState, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        items(route.models, key = { it }) { id ->
                            val active = draft.provider == route.id && draft.model == id
                            val t by pickerProgress(active, motion)
                            val card = RoundedCornerShape(11.dp)
                            val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                            val window = route.window(id)?.let { Fmt.tokens(it).replace(".0M", "M").replace(".0K", "K") }
                            Row(Modifier.fillMaxWidth().heightIn(min = (38 + 18 * t).dp).clip(card)
                                .background(Brush.horizontalGradient(listOf(workBlue.copy(.14f * t), workBlue.copy(.06f * t))))
                                .border(1.dp, workBlue.copy(.18f * t), card)
                                .pressMotion(press, card, .98f)
                                .selectable(active, role = Role.RadioButton, interactionSource = press) {
                                    if (!active) {
                                        val level = if (route.id == initial.provider && id == initial.model) {
                                            initial.level
                                        } else route.defaultLevel(id)
                                        draft = ModelDraft(route.id, id, level)
                                    }
                                    focus.clearFocus()
                                    keyboard?.hide()
                                }.padding(horizontal = 7.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(label(id), Modifier.weight(1f), style = DshType.xs13m.copy(fontSize = (11.5f + t * 1.5f).sp),
                                    color = androidx.compose.ui.graphics.lerp(workInk, selectedInk, t), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (window != null) Text(window, Modifier.background(androidx.compose.ui.graphics.lerp(rail, workBlue.copy(.12f), t), CircleShape)
                                    .padding(horizontal = 5.dp, vertical = 2.dp), style = DshType.mono11.copy(fontSize = (9 + t).sp),
                                    color = androidx.compose.ui.graphics.lerp(mutedInk, selectedInk, t), maxLines = 1)
                                if (t > 0f) Box(Modifier.size((16 * t).dp).graphicsLayer { alpha = t }.background(workBlue, CircleShape), contentAlignment = Alignment.Center) {
                                    DIcon(R.drawable.dsw_check_outline, size = 11.dp, tint = colors.labelOnPrimary)
                                }
                            }
                        }
                    }
                }
            }

            if (modelPending) Text(stringResource(R.string.model_applies_next), color = colors.labelSecondary,
                style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (onManage != null && validDraft?.id == BETA_PROVIDER) {
                Box(Modifier.fillMaxWidth().height(42.dp), contentAlignment = Alignment.CenterStart) {
                    Text(stringResource(R.string.beta_effort), color = colors.labelSecondary, style = DshType.xs13m)
                }
            }
        }
    }
}

@Composable
internal fun ReasoningRail(
    options: List<Pair<String, String>>,
    level: String?,
    modifier: Modifier = Modifier,
    onPick: (String?) -> Unit,
) {
    val colors = Dsh.colors
    val label = stringResource(R.string.sugar_reasoning_strength)
    val steps = reasoningSteps(options)
    if (steps.isEmpty()) return
    if (steps.size == 1) {
        Text(steps.single().second, modifier.clickable { onPick(steps.single().first) }.padding(8.dp), style = DshType.s14m)
        return
    }
    val index = steps.indexOfFirst { it.first == level }.coerceAtLeast(0)
    val motion = rememberHomeMotion()
    val last = steps.lastIndex
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
    val update by rememberUpdatedState(onPick)
    val selected by rememberUpdatedState(index)
    var drag by remember(steps) { mutableStateOf<Float?>(null) }
    val position = remember(steps) { Animatable(index.toFloat()) }
    var settle by remember(steps) { mutableIntStateOf(0) }
    var start by remember(steps) { mutableStateOf<Float?>(null) }
    LaunchedEffect(steps, index, settle, motion) {
        if (drag == null) {
            start?.let { position.snapTo(it) }
            start = null
            if (motion) position.animateTo(index.toFloat(), tween(280, easing = CubicBezierEasing(.2f,.78f,.25f,1f)))
            else position.snapTo(index.toFloat())
        }
    }
    val displayed = (drag ?: start ?: position.value).coerceIn(0f, last.toFloat())
    val nearest = (drag ?: index.toFloat()).roundToInt().coerceIn(0, last)
    val palette = listOf(0xFF9AADD0, 0xFF80BDA9, 0xFF84ADE1, 0xFFA48BD9, 0xFFDFA77D)
    val tone = Color(palette[when (steps[nearest].first.lowercase()) {
        "auto", "none", "off" -> 0
        "low", "minimal" -> 1
        "medium", "normal" -> 2
        "high" -> 3
        "xhigh", "max", "extra_high" -> 4
        else -> (4f * nearest / last).roundToInt()
    }])
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(nearest, motion) {
        if (motion && drag != null) { pulse.snapTo(0f); pulse.animateTo(1f, tween(430)) }
        else pulse.snapTo(1f)
    }
    val track = if (colors.isDark) colors.bgLayer3 else Color(0xFFE6ECF5)
    val fraction = displayed / last
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box(modifier.height(48.dp).semantics {
        contentDescription = label
        stateDescription = steps[nearest].second
        progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..last.toFloat(), last - 1)
        setProgress { v ->
            val next = v.roundToInt().coerceIn(0, last)
            if (next != index) update(steps[next].first)
            next != index
        }
    }.onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) false else {
            val direction = when (e.key) {
                Key.DirectionRight -> if (rtl) -1 else 1
                Key.DirectionLeft -> if (rtl) 1 else -1
                else -> 0
            }
            if (direction != 0) update(steps[(index + direction).coerceIn(0, last)].first)
            direction != 0
        }
    }.focusable().pointerInput(steps, rtl) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val pad = 13.dp.toPx()
            fun move(x: Float) {
                val f = ((x - pad) / (size.width - pad * 2).coerceAtLeast(1f)).coerceIn(0f, 1f)
                val v = (if (rtl) 1f - f else f) * last
                if (v.roundToInt() != (drag?.roundToInt() ?: selected)) haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                drag = v
            }
            move(down.position.x)
            try {
                while (true) {
                    val p = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (p.isConsumed) break
                    move(p.position.x)
                    p.consume()
                    if (!p.pressed) {
                        drag?.let { update(steps[it.roundToInt()].first) }
                        break
                    }
                }
            } finally { start = drag; drag = null; settle++ }
        }
    }) {
        Canvas(Modifier.fillMaxWidth().height(48.dp)) {
            val pad = 13.dp.toPx()
            fun point(v: Float) = Offset(pad + (size.width - 2 * pad) * if (rtl) (1f - v) else v, center.y)
            val thumb = point(fraction)
            val w = 17.dp.toPx()
            drawLine(track, point(0f), point(1f), strokeWidth = w, cap = StrokeCap.Round)
            if (fraction > .001f) drawLine(Brush.linearGradient(listOf(tone.copy(.48f), tone), point(0f), thumb),
                point(0f), thumb, strokeWidth = w, cap = StrokeCap.Round)
            for (step in 0..last) drawCircle(if (step < displayed) Color.White.copy(.77f) else Color(0xFFB4C3D9),
                2.dp.toPx(), point(step.toFloat() / last))
            drawCircle(tone.copy(if (drag == null) .13f else .25f), 16.dp.toPx(), thumb)
            if (pulse.value < 1f) drawCircle(tone.copy(.65f * (1 - pulse.value)), (13 + 9 * pulse.value).dp.toPx(),
                thumb, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            drawCircle(tone, 12.5.dp.toPx(), thumb)
            drawCircle(Color.White, 11.2.dp.toPx(), thumb)
        }
        if (drag != null) Box(Modifier.align(BiasAlignment(fraction * 2 - 1f, 0f)).size(25.dp)) {
            androidx.compose.ui.window.Popup(alignment = Alignment.TopCenter,
                offset = androidx.compose.ui.unit.IntOffset(0, with(androidx.compose.ui.platform.LocalDensity.current) { (-37).dp.roundToPx() })) {
                Text(steps[nearest].second, Modifier.clip(RoundedCornerShape(10.dp)).background(colors.floating)
                    .border(1.dp, tone.copy(.65f), RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
                    style = DshType.xs13m, color = androidx.compose.ui.graphics.lerp(colors.labelPrimary, tone, .55f))
            }
        }
    }
}

@Composable
private fun pickerProgress(active: Boolean, motion: Boolean) = animateFloatAsState(if (active) 1f else 0f,
    if (motion) tween(280, easing = CubicBezierEasing(.22f, .82f, .24f, 1f)) else snap(), label = "picker selection")
