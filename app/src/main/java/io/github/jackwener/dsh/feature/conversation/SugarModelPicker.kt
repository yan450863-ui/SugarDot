package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.onFocusChanged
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
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.SugarMainBrush
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.extensions.BETA_PROVIDER
import io.github.jackwener.dsh.core.magpie.MAGPIE_GROUP_PROVIDER
import io.github.jackwener.dsh.core.provider.ModelChoice
import io.github.jackwener.dsh.core.provider.ModelSearch
import io.github.jackwener.dsh.core.provider.ProviderConfig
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
    var editorProgress = 0f
        private set
    var returningToEditor by mutableStateOf(false)
        private set
    val open: Boolean get() = heightPx > 0

    fun show(keyboardHeightPx: Int, fallbackHeightPx: Int, progress: Float) {
        if (open) return
        returningToEditor = false
        editorProgress = progress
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

private data class ModelRoute(val id: String, val name: String, val provider: ProviderConfig?, val models: List<String>)
private data class ModelDraft(val provider: String, val model: String, val level: String?, val effortChanged: Boolean = false)

@Composable
internal fun SugarModelPicker(
    current: ResolvedModel,
    settings: Settings,
    height: Dp,
    nativeAvailable: Boolean,
    modelPending: Boolean,
    onManage: () -> Unit,
    onConfirm: (String, String, String?, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Dsh.colors
    val officialDeepSeek = stringResource(R.string.deepseek_official_title)
    val routes = remember(settings.providers, nativeAvailable, officialDeepSeek) {
        val configured = settings.providers.filter { it.enabled && it.models.isNotEmpty() }
            .map { ModelRoute(it.id, it.name, it, it.models) }
        if (nativeAvailable) configured + ModelRoute("", officialDeepSeek, null, Models.map { it.first }) else configured
    }
    val initial = current.selection
    var draft by remember { mutableStateOf(ModelDraft(initial.provider, initial.model, initial.reasoningOverride ?: initial.effort)) }
    var tab by remember { mutableStateOf(initial.provider) }
    val route = routes.firstOrNull { it.id == tab } ?: routes.firstOrNull()
    val validDraft = routes.firstOrNull { it.id == draft.provider && draft.model in it.models }
    var query by remember(route?.id) { mutableStateOf("") }
    var searchFocused by remember(route?.id) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val confirm = stringResource(R.string.sugar_model_confirm)
    val shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    Box(modifier.fillMaxWidth().then(if (searchFocused) Modifier.imePadding() else Modifier)) {
        Column(Modifier.fillMaxWidth().height(height).clip(shape).background(ChatPalette.composer)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onManage, modifier = Modifier.height(30.dp).clip(CircleShape)
                    .background(colors.info.copy(alpha = .10f)), contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Text(stringResource(R.string.sugar_manage), style = DshType.xs13m, color = colors.info, maxLines = 1)
                }
                IconButton(onClick = { onConfirm(draft.provider, draft.model, draft.level, draft.effortChanged) },
                    enabled = validDraft != null, modifier = Modifier.size(40.dp).semantics { contentDescription = confirm }) {
                    Box(Modifier.size(40.dp).clip(CircleShape)
                        .then(if (validDraft != null) Modifier.background(SugarMainBrush)
                            else Modifier.background(colors.buttonPrimaryDimmed)),
                        contentAlignment = Alignment.Center) {
                        DIcon(R.drawable.dsw_check_outline, size = 22.dp, tint = Color.White)
                    }
                }
            }
            if (route == null) {
                Text(stringResource(R.string.search_models_none), style = DshType.s14, color = colors.labelSecondary)
                return@Column
            }

            val listState = key(route.id) {
                rememberLazyListState(if (draft.provider == route.id) route.models.indexOf(draft.model).coerceAtLeast(0) else 0)
            }
            LaunchedEffect(query, listState) {
                if (query.isNotEmpty()) listState.scrollToItem(0)
            }
            fun label(id: String) = route.provider?.modelNames?.get(id) ?: modelLabel(id)
            val shown = route.models.filter { ModelSearch.matches(query, it, label(it), route.name) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.sugar_picker_provider), Modifier.weight(.32f).padding(start = 3.dp).alignByBaseline(),
                    style = DshType.xxs12m, color = colors.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.model), Modifier.weight(.68f).padding(start = 3.dp).alignByBaseline(),
                    style = DshType.xxs12m, color = colors.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LazyColumn(
                    state = rememberLazyListState(routes.indexOfFirst { it.id == route.id }.coerceAtLeast(0)),
                    modifier = Modifier.weight(.32f).fillMaxHeight().clip(RoundedCornerShape(13.dp))
                        .background(colors.bgLayer3).selectableGroup(),
                    contentPadding = PaddingValues(vertical = 5.dp),
                ) {
                    items(routes, key = { it.id }) { candidate ->
                        val selected = candidate.id == route.id
                        val candidateName = if (candidate.id == MAGPIE_GROUP_PROVIDER) stringResource(R.string.magpie_groups) else candidate.name
                        Row(Modifier.fillMaxWidth().height(38.dp)
                            .background(if (selected) colors.selector else Color.Transparent)
                            .selectable(selected, role = Role.Tab) {
                                tab = candidate.id
                                focus.clearFocus()
                                keyboard?.hide()
                            }, verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Box(Modifier.padding(start = 6.dp).size(20.dp).clip(CircleShape)
                                .background(colors.info.copy(alpha = .14f)), contentAlignment = Alignment.Center) {
                                Text(candidateName.take(1).ifBlank { "·" }, style = DshType.xxs12m, color = colors.info,
                                    maxLines = 1)
                            }
                            Text(candidateName, Modifier.weight(1f).padding(end = 6.dp), style = DshType.xs13m,
                                color = if (selected) colors.labelPrimary else colors.labelSecondary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Column(Modifier.weight(.68f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (ModelSearch.shown(route.models.size)) {
                        DInput(query, { query = it }, Modifier.onFocusChanged { searchFocused = it.isFocused },
                            placeholder = stringResource(R.string.search_models), minHeight = 34.dp)
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().selectableGroup(), state = listState,
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (shown.isEmpty()) item {
                            Text(stringResource(R.string.search_models_none), style = DshType.s14, color = colors.labelSecondary)
                        }
                        items(shown, key = { it }) { id ->
                            val selected = draft.provider == route.id && draft.model == id
                            val card = RoundedCornerShape(10.dp)
                            val window = Fmt.tokens(ModelChoice(route.provider, id).contextWindow)
                                .replace(".0M", "M").replace(".0K", "K")
                            Row(Modifier.fillMaxWidth().height(40.dp).clip(card)
                                .background(if (selected) colors.selector else colors.floating)
                                .border(1.dp, if (selected) colors.info else colors.borderL2, card)
                                .selectable(selected, role = Role.RadioButton) {
                                    if (!selected) {
                                        val level = if (route.id == initial.provider && id == initial.model) {
                                            initial.reasoningOverride ?: initial.effort
                                        } else SessionModels.configuredEffort(SessionModel(route.id, id), settings).effort
                                        draft = ModelDraft(route.id, id, level)
                                    }
                                    focus.clearFocus()
                                    keyboard?.hide()
                                }
                                .padding(horizontal = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(label(id), Modifier.weight(1f), style = DshType.xs13m, color = colors.labelPrimary,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(window, style = DshType.mono11, color = colors.labelSecondary, maxLines = 1)
                                if (selected) DIcon(R.drawable.dsw_check_outline, size = 16.dp, tint = colors.info)
                            }
                        }
                    }
                }
            }

            if (modelPending) Text(stringResource(R.string.model_applies_next), color = colors.labelSecondary,
                style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (validDraft?.id == BETA_PROVIDER) {
                Box(Modifier.fillMaxWidth().height(42.dp), contentAlignment = Alignment.CenterStart) {
                    Text(stringResource(R.string.beta_effort), color = colors.labelSecondary, style = DshType.xs13m)
                }
            } else if (validDraft != null) {
                val options = if (validDraft.id.isEmpty()) Effort.entries.map { it.id to it.label }
                    else validDraft.provider?.let { ReasoningLevels.of(it, draft.model, settings.reasoningCatalog) }
                        ?.levels.orEmpty().map { it.id to it.name }
                if (options.size >= 2) {
                    key(draft.provider, draft.model) {
                        ReasoningRail(options, draft.level) { draft = draft.copy(level = it, effortChanged = true) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReasoningRail(options: List<Pair<String, String>>, level: String?, onPick: (String?) -> Unit) {
    val colors = Dsh.colors
    val label = stringResource(R.string.sugar_reasoning_strength)
    val defaultLabel = stringResource(R.string.sugar_reasoning_default)
    val steps: List<Pair<String?, String>> = listOf(null to defaultLabel) + options
    val index = steps.indexOfFirst { it.first == level }.coerceAtLeast(0)
    val visibleValue = steps[index].second
    var dragging by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        // Reserve space inside the footer so the value never overlaps the model list or clips.
        Box(Modifier.fillMaxWidth().heightIn(min = 22.dp), contentAlignment = Alignment.Center) {
            if (dragging) {
                Text(
                    visibleValue,
                    Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF14161C))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    style = DshType.xxs12m,
                    color = Color.White,
                    maxLines = 1,
                )
            }
        }
        Slider(
            value = index.toFloat(),
            onValueChange = {
                dragging = true
                onPick(steps[it.roundToInt().coerceIn(steps.indices)].first)
            },
            onValueChangeFinished = { dragging = false },
            valueRange = 0f..steps.lastIndex.toFloat(),
            steps = steps.size - 2,
            modifier = Modifier.fillMaxWidth().height(40.dp)
                .semantics { contentDescription = label; stateDescription = visibleValue },
            thumb = {
                Box(Modifier.size(34.dp).background(Color.White, CircleShape)
                    .border(1.dp, colors.borderL2, CircleShape))
            },
            track = { state ->
                Canvas(Modifier.fillMaxWidth().height(24.dp)) {
                    val reversed = layoutDirection == LayoutDirection.Rtl
                    fun point(fraction: Float) = Offset(size.width * (if (reversed) 1f - fraction else fraction), center.y)
                    val fraction = (state.value / steps.lastIndex).coerceIn(0f, 1f)
                    val trackWidth = 24.dp.toPx()
                    drawLine(Color(0xFFE7E8EA), point(0f), point(1f), strokeWidth = trackWidth, cap = StrokeCap.Round)
                    if (fraction > 0f) drawLine(Color(0xFF14161C), point(0f), point(fraction), strokeWidth = trackWidth, cap = StrokeCap.Round)
                    for (step in steps.indices) {
                        val tick = step.toFloat() / steps.lastIndex
                        drawCircle(Color(0xFFC4C6CA), radius = 3.dp.toPx(), center = point(tick))
                    }
                }
            },
        )
    }
}
