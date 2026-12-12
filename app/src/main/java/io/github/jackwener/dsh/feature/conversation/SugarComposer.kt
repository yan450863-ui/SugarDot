package io.github.jackwener.dsh.feature.conversation

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.SugarCandy
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.DCheckbox
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.provider.ModelChoice
import io.github.jackwener.dsh.feature.settings.PrivacySettingsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class SugarOverlay { Attachments, Permission, Context, PermissionHelp, ConfirmFull }

private data class SugarSlashGroup(
    val id: String,
    val title: String,
    val icon: Int,
    val commands: List<ComposerCommand>,
)

internal class ComposerOutsideTap {
    var host: LayoutCoordinates? = null
    var bounds: Rect? = null
    var dismiss: (() -> Unit)? = null

    fun Modifier.observe(): Modifier = onGloballyPositioned { host = it }.pointerInput(this@ComposerOutsideTap) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val close = dismiss ?: return@awaitEachGesture
            val coordinates = host?.takeIf { it.isAttached } ?: return@awaitEachGesture
            if (bounds?.contains(coordinates.localToRoot(down.position)) != false) return@awaitEachGesture
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                val touch = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                if (touch.isConsumed || (touch.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                if (touch.changedToUpIgnoreConsumed()) {
                    if (dismiss === close) close()
                    break
                }
                if (!touch.pressed) break
            }
        }
    }
}

internal val LocalComposerOutsideTap = staticCompositionLocalOf<ComposerOutsideTap?> { null }

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun SugarComposer(
    state: ComposerState,
    preset: PermissionPreset,
    onPreset: (PermissionPreset?) -> Unit,
    model: ModelChoice,
    contextTokens: Long,
    onSend: () -> Unit,
    onStop: () -> Unit,
    running: Boolean,
    onTakePicture: () -> Unit,
    actions: ComposerActions,
    modelNotice: String?,
    remoteLabel: String?,
    nativeDeepSeekAvailable: Boolean,
    defaultPreset: PermissionPreset? = null,
    followsDefault: Boolean = false,
) {
    val colors = Dsh.colors
    var overlay by remember(state) { mutableStateOf<SugarOverlay?>(null) }
    var openSlashGroup by remember(state) { mutableStateOf<String?>(null) }
    var fullFollowsDefault by remember(state) { mutableStateOf(false) }
    var focused by remember(state) { mutableStateOf(false) }
    var editing by remember(state) { mutableStateOf(false) }
    var keyboardWasVisible by remember(state) { mutableStateOf(false) }
    var hardwareFallback by remember(state) { mutableStateOf(false) }
    var handledFocusRequest by remember(state) { mutableIntStateOf(state.focusRequest) }
    val focus = remember(state) { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val navBars = WindowInsets.navigationBars
    val imeFrom = WindowInsets.imeAnimationSource
    val imeTo = WindowInsets.imeAnimationTarget
    // Observe the visibility edge here. Only layout needs the keyboard height on every frame.
    val keyboardVisible by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val modelPicker = LocalModelPickerDock.current
    val closeEditor = remember(state, focusManager, keyboard, modelPicker) {
        {
            editing = false
            focusManager.clearFocus()
            keyboard?.hide()
            modelPicker?.finishReturn()
            Unit
        }
    }
    val outsideTap = LocalComposerOutsideTap.current
    SideEffect { outsideTap?.dismiss = closeEditor.takeIf { (editing || focused) && overlay == null && modelPicker?.open != true } }
    DisposableEffect(outsideTap, state) {
        onDispose { outsideTap?.dismiss = null; outsideTap?.bounds = null }
    }
    val closeOverlay = { overlay = null }
    BackHandler(overlay != null) { closeOverlay() }
    val placeholder = stringResource(R.string.sugar_composer_hint)
    val modelUnavailable = model.isDeepSeek && !nativeDeepSeekAvailable
    val providerName = if (model.provider?.id == io.github.jackwener.dsh.core.magpie.MAGPIE_GROUP_PROVIDER)
        stringResource(R.string.magpie_groups) else model.provider?.name ?: "DeepSeek"
    val modelName = if (modelUnavailable) stringResource(R.string.sugar_select_model) else model.provider?.modelNames?.get(model.model) ?: modelLabel(model.model)
    val compactModelName = if (modelUnavailable) modelName else remember(modelName, model.model) {
        compactModelLabel(modelName, model.model)
    }
    val modelSummary = if (modelUnavailable) modelName else stringResource(R.string.sugar_model_with_provider, providerName, modelName)
    val contextFraction = (contextTokens.toFloat() / model.contextWindow.coerceAtLeast(1)).coerceIn(0f, 1f)
    val contextPercent = (contextFraction * 100).toInt().coerceAtLeast(if (contextTokens > 0) 1 else 0)
    val contextDescription = stringResource(R.string.sugar_context_percent, contextPercent)
    val permissionDescription = stringResource(R.string.sugar_current_permission, stringResource(sugarPermissionLabel(preset)))
    val fallbackProgress = animateFloatAsState(
        if (editing && hardwareFallback && !keyboardWasVisible) 1f else 0f,
        animationSpec = tween(180), label = "composer-height",
    )
    val progress = remember(state, ime, imeFrom, imeTo, density, fallbackProgress, modelPicker) {
        derivedStateOf {
            if (modelPicker?.open == true) return@derivedStateOf modelPicker.editorProgress
            if (modelPicker?.returningToEditor == true) return@derivedStateOf 1f
            val extent = maxOf(imeFrom.getBottom(density), imeTo.getBottom(density))
            val actual = ime.getBottom(density)
            val trackingIme = editing || focused || keyboardWasVisible
            when {
                trackingIme && extent > 0 -> (actual.toFloat() / extent).coerceIn(0f, 1f)
                trackingIme && actual > 0 -> 1f
                keyboardWasVisible -> 0f
                else -> fallbackProgress.value
            }
        }
    }
    val openModelPicker = {
        val keyboardHeight = (ime.getBottom(density) - navBars.getBottom(density)).coerceAtLeast(0)
        modelPicker?.show(keyboardHeight, with(density) { 240.dp.roundToPx() }, progress.value)
        closeEditor()
    }
    val showCompactPreview by remember(progress) { derivedStateOf { progress.value < 0.45f } }
    val compactPreview = when {
        state.text.isNotBlank() -> state.text
        state.pending > 0 -> stringResource(R.string.attachments_loading)
        state.files.isNotEmpty() -> state.files.first().name
        state.images.isNotEmpty() || !state.editing?.attachments.isNullOrEmpty() -> stringResource(R.string.menu_image)
        else -> placeholder
    }
    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGES)) { uris ->
        scope.launch { addImages(context, state, uris) }
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { addFile(context, state, uri) }
    }
    val openImages = { images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val openFile = { file.launch(arrayOf("*/*")) }
    val commands = buildList {
        add(ComposerCommand("camera", stringResource(R.string.sugar_camera), R.drawable.sugar_camera) {
            keyboard?.hide()
            focusManager.clearFocus()
            onTakePicture()
        })
        add(ComposerCommand("image", stringResource(R.string.menu_image), R.drawable.dsw_fullscreen_outline, run = openImages))
        if (remoteLabel == null) add(ComposerCommand("file", stringResource(R.string.menu_file), R.drawable.dsw_paperclip_outline, run = openFile))
        add(ComposerCommand("approval", stringResource(R.string.session_approval), PresetUi.icon(preset)) { overlay = SugarOverlay.Permission })
        if (remoteLabel == null) add(ComposerCommand("model", stringResource(R.string.cmd_model), R.drawable.dsw_data_outline, run = openModelPicker))
        actions.onNewSession?.let { add(ComposerCommand("new", stringResource(R.string.new_session), R.drawable.dsw_new_chat_outline, run = it)) }
        actions.onTrajectory?.let { add(ComposerCommand("trajectory", stringResource(R.string.view_trajectory), R.drawable.dsw_inspect_outline, run = it)) }
        actions.onWorkingDirectory?.let { add(ComposerCommand("cwd", stringResource(R.string.workdir_cmd), R.drawable.dsw_folder_open_outline, run = it)) }
        actions.onAutomation?.let { add(ComposerCommand("automation", stringResource(R.string.automation), R.drawable.dsw_clock_outline, run = it)) }
        actions.onPlan?.let { add(ComposerCommand("plan", stringResource(R.string.chat_plan), R.drawable.dsw_plan_outline, run = it)) }
        actions.onGoal?.let { add(ComposerCommand("goal", stringResource(R.string.chat_goal), R.drawable.dsw_goal_outline, run = it)) }
    }
    val slash = SlashCommands.query(state.text)?.let { q -> commands.filter { SlashCommands.matches(q, it.id, it.label) } }.orEmpty()
    val slashGroups = if (SlashCommands.query(state.text) == null) emptyList() else listOf(
        SugarSlashGroup("skills", stringResource(R.string.ext_skills), R.drawable.dsw_skill_outline,
            slash.filter { it.id in setOf("approval", "model") }),
        SugarSlashGroup("workspace", stringResource(R.string.remote_workspace), R.drawable.dsw_workspace_tree_outline,
            slash.filter { it.id in setOf("new", "trajectory", "cwd", "automation", "plan", "goal") }),
        SugarSlashGroup("attachments", stringResource(R.string.menu_file), R.drawable.dsw_paperclip_outline,
            slash.filter { it.id in setOf("camera", "image", "file") }),
    ).filter { it.commands.isNotEmpty() }
    LaunchedEffect(state.focusRequest) {
        if (state.focusRequest != handledFocusRequest) {
            handledFocusRequest = state.focusRequest
            editing = true
        }
    }
    LaunchedEffect(editing) {
        if (editing && modelPicker?.open != true) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    LaunchedEffect(editing, keyboardVisible) {
        hardwareFallback = false
        if (editing && !keyboardVisible && !keyboardWasVisible) {
            // Use a separate animation only if the keyboard supplies no resize animation.
            delay(240)
            hardwareFallback = ime.getBottom(density) == 0 && imeTo.getBottom(density) == 0
        }
    }
    val pickerOwnsIme = modelPicker?.open == true || modelPicker?.returningToEditor == true
    LaunchedEffect(keyboardVisible, pickerOwnsIme) {
        if (pickerOwnsIme) keyboardWasVisible = false
        else if (keyboardVisible && (editing || focused)) keyboardWasVisible = true
        else if (!keyboardVisible && keyboardWasVisible) {
            keyboardWasVisible = false
            hardwareFallback = false
            if ((editing || focused) && overlay == null && imeTo.getBottom(density) == 0) closeEditor()
        }
    }

    Surface(
        modifier = Modifier.onGloballyPositioned { outsideTap?.bounds = it.boundsInRoot() },
        shape = RoundedCornerShape(24.dp),
        color = ChatPalette.composer,
        contentColor = colors.labelPrimary,
        shadowElevation = 4.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            Layout(modifier = Modifier.fillMaxWidth().clipToBounds(), content = {
                Column {
                    if (slashGroups.isNotEmpty()) Column(Modifier.fillMaxWidth().heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 2.dp)) {
                        slashGroups.forEach { group ->
                            SugarSlashGroupRow(group.title, group.icon, group.commands.size, openSlashGroup == group.id,
                                onClick = { openSlashGroup = if (openSlashGroup == group.id) null else group.id })
                            if (openSlashGroup == group.id) group.commands.forEach { command ->
                                SugarMenuLine(command.icon, command.label) { state.text = ""; openSlashGroup = null; command.run() }
                            }
                        }
                    }
                    state.editing?.let { target ->
                        EditStrip(target, onCancel = { state.editing = null; state.text = "" },
                            onDropAttachments = { state.editing = target.copy(attachments = emptyList()) })
                    }
                    if (state.images.isNotEmpty() || state.files.isNotEmpty()) Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        state.images.forEachIndexed { index, image ->
                            Row(Modifier.clip(RoundedCornerShape(12.dp)).background(colors.floating).padding(start = 4.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Image(image.thumb.asImageBitmap(), "${stringResource(R.string.menu_image)} ${index + 1}",
                                    Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                                IconButton({ state.images.remove(image) }, Modifier.size(44.dp)) {
                                    DIcon(R.drawable.dsw_close_outline, size = 14.dp, contentDescription = stringResource(R.string.remove_attachment))
                                }
                            }
                        }
                        state.files.forEach { attachment ->
                            SugarAttachment(attachment.name, R.drawable.sugar_doc_outline) { state.files.remove(attachment) }
                        }
                    }
                    if ((state.images.isNotEmpty() || state.pending > 0) && !model.acceptsImages) Text(
                        stringResource(if (model.isDeepSeek) R.string.images_text_only_deepseek else R.string.images_text_only, modelName),
                        Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = DshType.xxs12, color = colors.warn,
                    )
                    modelNotice?.let { Text(it, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = DshType.xxs12, color = colors.warn) }
                    BasicTextField(
                        value = state.editorValue,
                        onValueChange = { state.editorValue = it },
                        textStyle = DshType.chatInput.copy(color = colors.labelPrimary),
                        cursorBrush = SolidColor(colors.info),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp, max = 176.dp).padding(horizontal = 12.dp, vertical = 10.dp)
                            .focusRequester(focus).onFocusChanged { next ->
                                if (focused && !next.isFocused && overlay == null) editing = false
                                focused = next.isFocused
                            },
                        decorationBox = { inner ->
                            Box {
                                if (state.text.isEmpty()) Text(placeholder, style = DshType.chatInput, color = colors.labelSecondary)
                                inner()
                            }
                        },
                    )
                }
            }) { measurables, constraints ->
                val panel = measurables.single().measure(constraints)
                val height = constraints.constrainHeight((panel.height * progress.value).roundToInt())
                layout(panel.width, height) {
                    if (height > 0) panel.placeRelative(0, 0)
                    else if (editing || focused) panel.placeRelative(0, -panel.height)
                }
            }
            var actionsTop by remember { mutableIntStateOf(0) }
            Box(Modifier.fillMaxWidth().onGloballyPositioned { actionsTop = it.boundsInRoot().top.roundToInt() }) {
                Row(
                    Modifier.fillMaxWidth().height(52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { overlay = SugarOverlay.Attachments },
                        contentAlignment = Alignment.Center) {
                        DIcon(R.drawable.dsw_plus_outline, size = 24.dp, tint = colors.labelPrimary,
                            contentDescription = stringResource(R.string.plus_hint))
                    }
                    if (!showCompactPreview) IconButton({ overlay = SugarOverlay.Permission }, Modifier.size(44.dp)) {
                        SugarShield(preset, description = permissionDescription, iconSize = 26.dp)
                    }
                    Box(Modifier.weight(1f).height(48.dp)) {
                        if (showCompactPreview) Box(
                            Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) { editing = true }.padding(horizontal = 4.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(compactPreview, style = DshType.chatInput,
                                color = if (compactPreview == placeholder) colors.labelSecondary else colors.labelPrimary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else if (remoteLabel != null) {
                            Text(remoteLabel, Modifier.align(Alignment.CenterStart), style = DshType.xs13m,
                                color = colors.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else {
                            val modelPickerLabel = stringResource(R.string.sugar_select_model)
                            TooltipBox(
                                positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                                tooltip = { PlainTooltip { Text(modelSummary) } },
                                state = rememberTooltipState(),
                            ) {
                                Row(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp))
                                    .clickable(role = Role.Button, onClickLabel = modelPickerLabel, onClick = openModelPicker)
                                    .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(compactModelName, Modifier.weight(1f), style = DshType.s14m,
                                        color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    DIcon(R.drawable.dsw_chevron_down_outline, size = 18.dp, tint = colors.labelSecondary)
                                }
                            }
                        }
                    }
                    if (remoteLabel == null) {
                        IconButton({ overlay = SugarOverlay.Context }, Modifier.size(44.dp)
                            .semantics { contentDescription = contextDescription }) {
                            SugarContextRing(contextFraction, contextPercent, 26.dp)
                        }
                    }
                    val editingMessage = state.editing != null
                    val stop = running && state.isEmpty && !editingMessage
                    val sendEnabled = stop || (!state.isEmpty && state.pending == 0 && !(running && editingMessage))
                    val sendIcon = when {
                        stop -> R.drawable.dsw_stop_fill
                        editingMessage -> R.drawable.sugar_resend
                        else -> R.drawable.sugar_send_arrow
                    }
                    val sendLabel = when {
                        stop -> R.string.stop_generating
                        editingMessage -> R.string.edit_resend
                        else -> R.string.send_message
                    }
                    val sendFill = when {
                        stop || sendEnabled -> Modifier.background(Color(0xFF14161C))
                        else -> Modifier.background(colors.buttonPrimaryDimmed)
                    }
                    IconButton(onClick = { if (stop) onStop() else { closeEditor(); onSend() } }, enabled = sendEnabled, modifier = Modifier.size(44.dp)) {
                        Box(Modifier.size(40.dp).clip(CircleShape).then(sendFill), contentAlignment = Alignment.Center) {
                            DIcon(sendIcon, size = 20.dp, tint = if (sendEnabled) Color.White else colors.labelTertiary,
                                contentDescription = stringResource(sendLabel))
                        }
                    }
                }

                val popupHeight = with(density) {
                    (actionsTop - WindowInsets.statusBars.getTop(density)).toDp().minus(18.dp).coerceIn(64.dp, 340.dp)
                }
                when (overlay) {
                    SugarOverlay.Attachments -> SugarPopup(180.dp, popupHeight, false, closeOverlay) {
                        commands.take(if (remoteLabel == null) 4 else 3).forEach { command ->
                            SugarMenuLine(command.icon, command.label) { closeOverlay(); command.run() }
                        }
                    }
                    SugarOverlay.Permission -> SugarPopup(286.dp, popupHeight, false, closeOverlay) {
                        SugarPermissionHeader(showPrivacy = remoteLabel == null, onHelp = { overlay = SugarOverlay.PermissionHelp })
                        Column(Modifier.selectableGroup()) {
                            defaultPreset?.let { inherited ->
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(18.dp))
                                    .background(if (followsDefault) colors.selector else colors.floating)
                                    .selectable(followsDefault, role = Role.RadioButton) {
                                        if (inherited == PermissionPreset.Full && preset != PermissionPreset.Full) {
                                            fullFollowsDefault = true
                                            overlay = SugarOverlay.ConfirmFull
                                        } else {
                                            onPreset(null)
                                            closeOverlay()
                                        }
                                    }.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    DIcon(PresetUi.icon(inherited), size = 18.dp)
                                    Text(stringResource(R.string.permission_follow_default,
                                        stringResource(sugarPermissionLabel(inherited))), Modifier.weight(1f), style = DshType.s14m)
                                    if (followsDefault) DIcon(R.drawable.dsw_check_outline, size = 18.dp)
                                }
                            }
                            PermissionPreset.entries.forEach { candidate ->
                                val selected = !followsDefault && preset == candidate
                                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(18.dp))
                                    .background(if (selected) colors.selector else colors.floating)
                                    .selectable(selected, role = Role.RadioButton) {
                                        if (candidate == PermissionPreset.Full && preset != PermissionPreset.Full) {
                                            fullFollowsDefault = false
                                            overlay = SugarOverlay.ConfirmFull
                                        } else {
                                            if (!selected) onPreset(candidate)
                                            closeOverlay()
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    SugarShield(candidate)
                                    Column(Modifier.weight(1f)) {
                                        Text(stringResource(sugarPermissionLabel(candidate)), style = DshType.s14m)
                                        Text(stringResource(PresetUi.desc(candidate)), style = DshType.xxs12, color = colors.labelSecondary)
                                    }
                                    if (selected) DIcon(R.drawable.dsw_check_outline, size = 16.dp, tint = colors.labelPrimary)
                                }
                            }
                        }
                    }
                    SugarOverlay.Context -> SugarPopup(310.dp, popupHeight, true, closeOverlay) {
                        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(contextDescription, Modifier.weight(1f), style = DshType.base16m)
                                Text(stringResource(R.string.sugar_context_counts, Fmt.tokens(contextTokens), Fmt.tokens(model.contextWindow)),
                                    color = colors.labelSecondary, style = DshType.xxs12)
                            }
                            Text(modelSummary,
                                Modifier.clip(CircleShape).background(colors.selector).padding(horizontal = 10.dp, vertical = 4.dp),
                                color = colors.labelPrimary, style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(6.dp).clip(CircleShape).background(colors.selector)) {
                                Box(Modifier.fillMaxWidth(contextFraction).height(6.dp).clip(CircleShape).background(colors.info))
                            }
                            model.contextSource?.let { source ->
                                Text(stringResource(R.string.context_window_src, Fmt.tokens(model.contextWindow),
                                    stringResource(io.github.jackwener.dsh.feature.settings.limitSourceLabel(source))),
                                    color = colors.labelSecondary, style = DshType.xxs12)
                            }
                        }
                    }
                    SugarOverlay.PermissionHelp -> SugarPopup(286.dp, popupHeight, false, closeOverlay) {
                        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.sugar_permission_title), style = DshType.base16m)
                            PermissionPreset.entries.forEach { candidate ->
                                Text(stringResource(sugarPermissionLabel(candidate)), style = DshType.s14m)
                                Text(stringResource(PresetUi.desc(candidate)), style = DshType.xs13)
                            }
                            if (remoteLabel == null) {
                                Text(stringResource(R.string.privacy_enabled), style = DshType.s14m)
                                Text(stringResource(R.string.privacy_permission_help), style = DshType.xs13)
                            }
                            TextButton(onClick = { overlay = SugarOverlay.Permission }) { Text(stringResource(android.R.string.ok)) }
                        }
                    }
                    SugarOverlay.ConfirmFull -> SugarPopup(286.dp, popupHeight, false, closeOverlay) {
                        var checked by remember { mutableStateOf(false) }
                        val openedAt = remember { android.os.SystemClock.uptimeMillis() }
                        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.full_confirm_title), style = DshType.base16m)
                            Text(stringResource(R.string.full_confirm_body), style = DshType.xs13, color = colors.labelSecondary)
                            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(checked, role = Role.Checkbox) {
                                if (android.os.SystemClock.uptimeMillis() - openedAt >= 500) checked = it
                            }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                DCheckbox(checked, null)
                                Text(stringResource(R.string.full_confirm_check), style = DshType.s14m)
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { overlay = SugarOverlay.Permission }) { Text(stringResource(R.string.cancel)) }
                                TextButton(enabled = checked, onClick = {
                                    onPreset(if (fullFollowsDefault) null else PermissionPreset.Full)
                                    closeOverlay()
                                }) {
                                    Text(stringResource(R.string.full_confirm_ok))
                                }
                            }
                        }
                    }
                    null -> Unit
                }
            }
        }
    }
}

private val compactModelPattern = Regex(
    """^(deepseek|gpt|gemini|claude|qwen)[ _-]*(v?\d+(?:\.\d+)*)(?:[ _-]*(flash|mini|nano|pro|lite|sonnet|haiku|opus|turbo|f))?(?=$|[-_: ])(.*)$""",
    RegexOption.IGNORE_CASE,
)

internal fun compactModelLabel(displayName: String, modelId: String): String {
    val id = modelId.substringAfterLast('/')
    val match = compactModelPattern.matchEntire(displayName) ?: compactModelPattern.matchEntire(id) ?: return displayName
    val (family, version, edition, suffix) = match.destructured
    val short = when (family.lowercase()) {
        "deepseek" -> "ds"
        "gemini" -> "gem"
        "claude" -> "cl"
        "qwen" -> "qw"
        else -> "gpt"
    }
    val tier = when (edition.lowercase()) {
        "flash" -> "f"
        "mini" -> "m"
        "nano" -> "n"
        "pro" -> "p"
        "lite" -> "l"
        "sonnet" -> "s"
        "haiku" -> "h"
        "opus" -> "o"
        "turbo" -> "t"
        else -> edition.lowercase()
    }
    return short + version.lowercase().removePrefix("v") + tier + suffix
}

@Composable
private fun SugarPermissionHeader(showPrivacy: Boolean, onHelp: () -> Unit) {
    val colors = Dsh.colors
    Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.sugar_permission_menu_title), Modifier.weight(1f), style = DshType.s14m,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (showPrivacy) {
            val vm: PrivacySettingsViewModel = hiltViewModel()
            val state by vm.state.collectAsStateWithLifecycle()
            LaunchedEffect(vm) { vm.refresh() }
            val enabled = state.config?.enabled
            val label = when {
                state.failure != null -> R.string.privacy_status_unknown
                enabled == null -> R.string.privacy_loading
                enabled -> R.string.privacy_permission_on
                else -> R.string.privacy_permission_off
            }
            Text(stringResource(label), Modifier.weight(1.4f), style = DshType.xxs12m,
                color = if (enabled == true && state.failure == null) colors.success else colors.labelSecondary,
                textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = onHelp) {
            Text(stringResource(R.string.sugar_learn_more), style = DshType.xxs12m,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SugarAttachment(label: String, icon: Int, onRemove: () -> Unit) {
    val colors = Dsh.colors
    Row(Modifier.widthIn(max = 180.dp).clip(CircleShape).background(colors.floating).padding(start = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        DIcon(icon, size = 16.dp, tint = colors.labelSecondary)
        Text(label, Modifier.weight(1f, fill = false), style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconButton(onRemove, Modifier.size(44.dp)) {
            DIcon(R.drawable.dsw_close_outline, size = 14.dp, contentDescription = stringResource(R.string.remove_attachment))
        }
    }
}

@Composable
private fun SugarSlashGroupRow(title: String, icon: Int, count: Int, expanded: Boolean, onClick: () -> Unit) {
    val colors = Dsh.colors
    Row(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DIcon(icon, size = 24.dp, tint = colors.labelSecondary)
        Text(title, style = DshType.s14m, color = colors.labelPrimary)
        Text(count.toString(), style = DshType.xxs12, color = colors.labelSecondary)
        Spacer(Modifier.weight(1f))
        Text(stringResource(R.string.inspect), style = DshType.xxs12m, color = colors.link)
        DIcon(if (expanded) R.drawable.dsw_chevron_down_outline else R.drawable.dsw_chevron_right_outline,
            size = 16.dp, tint = colors.labelTertiary)
    }
}

@Composable
private fun SugarMenuLine(icon: Int, title: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        DIcon(icon, size = 22.dp)
        Text(title, style = DshType.s14m)
    }
}

private fun sugarPermissionLabel(preset: PermissionPreset) = when (preset) {
    PermissionPreset.ReadOnly -> R.string.sugar_read_only
    PermissionPreset.Ask -> R.string.sugar_ask
    PermissionPreset.Full -> R.string.sugar_full
}

private fun sugarPermissionCandy(preset: PermissionPreset) = when (preset) {
    PermissionPreset.ReadOnly -> SugarCandy.Done
    PermissionPreset.Ask -> SugarCandy.Context
    PermissionPreset.Full -> SugarCandy.Confirm
}

@Composable
private fun SugarShield(preset: PermissionPreset, description: String? = null, iconSize: Dp = 22.dp) {
    val palette = sugarPermissionCandy(preset)
    Canvas(Modifier.size(iconSize).then(if (description == null) Modifier else Modifier.semantics { contentDescription = description })) {
        val scale = size.width / 24f
        fun point(x: Float, y: Float) = Offset(x * scale, y * scale)
        val shield = Path().apply {
            moveTo(12 * scale, 2.8f * scale)
            lineTo(18.7f * scale, 5.5f * scale)
            cubicTo(19.2f * scale, 5.7f * scale, 19.4f * scale, 6.2f * scale, 19.4f * scale, 6.8f * scale)
            lineTo(19.4f * scale, 11 * scale)
            cubicTo(19.4f * scale, 15.8f * scale, 16.6f * scale, 19.4f * scale, 12 * scale, 21.5f * scale)
            cubicTo(7.4f * scale, 19.4f * scale, 4.6f * scale, 15.8f * scale, 4.6f * scale, 11 * scale)
            lineTo(4.6f * scale, 6.8f * scale)
            cubicTo(4.6f * scale, 6.2f * scale, 4.8f * scale, 5.7f * scale, 5.3f * scale, 5.5f * scale)
            close()
        }
        drawPath(shield, Brush.linearGradient(
            0f to lerp(palette.end, palette.ink, .48f),
            .5f to lerp(palette.end, palette.ink, .82f),
            1f to palette.ink,
            start = point(6f, 3f), end = point(18f, 21f),
        ))
        drawPath(shield, lerp(palette.ink, palette.start, .23f), style = Stroke(.7f * scale, join = StrokeJoin.Round))
        val highlight = Path().apply {
            moveTo(6.5f * scale, 8.8f * scale)
            lineTo(6.5f * scale, 7.2f * scale)
            lineTo(12f * scale, 5f * scale)
            lineTo(17.5f * scale, 7.2f * scale)
        }
        drawPath(highlight, palette.start.copy(alpha = .6f), style = Stroke(.7f * scale, cap = StrokeCap.Round, join = StrokeJoin.Round))

        val mark = Path()
        val white = Color.White.copy(alpha = .95f)
        when (preset) {
            PermissionPreset.ReadOnly -> {
                mark.moveTo(8.2f * scale, 12f * scale)
                mark.cubicTo(10.3f * scale, 9.3f * scale, 13.7f * scale, 9.3f * scale, 15.8f * scale, 12f * scale)
                mark.cubicTo(13.7f * scale, 14.7f * scale, 10.3f * scale, 14.7f * scale, 8.2f * scale, 12f * scale)
                mark.close()
                drawPath(mark, white, style = Stroke(.95f * scale, join = StrokeJoin.Round))
                drawCircle(white, radius = .95f * scale, center = point(12f, 12f))
            }
            PermissionPreset.Ask -> {
                drawLine(white, point(9f, 12.1f), point(11.2f, 14.3f), 1.4f * scale, StrokeCap.Round)
                drawLine(white, point(11.2f, 14.3f), point(15.2f, 10.1f), 1.4f * scale, StrokeCap.Round)
            }
            PermissionPreset.Full -> {
                mark.moveTo(13.3f * scale, 8.1f * scale)
                mark.lineTo(9f * scale, 12.8f * scale)
                mark.lineTo(11.5f * scale, 12.8f * scale)
                mark.lineTo(10.8f * scale, 16.1f * scale)
                mark.lineTo(15.1f * scale, 11.2f * scale)
                mark.lineTo(12.6f * scale, 11.2f * scale)
                mark.close()
                drawPath(mark, white)
            }
        }
    }
}

@Composable
internal fun SugarContextRing(fraction: Float, usedPercent: Int, iconSize: Dp = 26.dp) {
    val colors = Dsh.colors
    val status = when {
        fraction < .5f -> colors.success
        fraction < .8f -> colors.warn
        else -> colors.error
    }
    val numberSize = with(LocalDensity.current) { (iconSize * .34f).toSp() }
    Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = 3.5.dp.toPx()
            val topLeft = Offset(stroke / 2, stroke / 2)
            val ringSize = Size(size.width - stroke, size.height - stroke)
            drawArc(colors.idle, 0f, 360f, false, topLeft, ringSize, style = Stroke(stroke))
            if (fraction > 0f) drawArc(status, -90f, 360f * fraction, false, topLeft, ringSize, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Text(usedPercent.toString(), Modifier.clearAndSetSemantics {}, color = colors.labelPrimary,
            style = DshType.xxs12m.copy(fontSize = numberSize, lineHeight = numberSize), maxLines = 1)
    }
}

@Composable
private fun SugarPopup(width: Dp, maxHeight: Dp, alignRight: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val colors = Dsh.colors
    val gap = with(LocalDensity.current) { 10.dp.roundToPx() }
    val position = remember(alignRight, gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                popupContentSize: IntSize): IntOffset {
                val left = if (alignRight) anchorBounds.right - popupContentSize.width + gap / 2 else anchorBounds.left - gap / 2
                return IntOffset(left.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
                    (anchorBounds.top - popupContentSize.height - gap).coerceAtLeast(0))
            }
        }
    }
    // Keep the editor's input connection and composing text when a popup item is tapped.
    Popup(position, onDismissRequest = onDismiss, properties = PopupProperties(focusable = false)) {
        Surface(Modifier.width(width), shape = RoundedCornerShape(24.dp), color = colors.floating,
            contentColor = colors.labelPrimary, shadowElevation = 12.dp) {
            Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(8.dp)) { content() }
        }
    }
}

