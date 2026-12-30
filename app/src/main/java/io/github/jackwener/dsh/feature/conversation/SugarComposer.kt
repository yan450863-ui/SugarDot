package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.designsystem.*

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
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
import androidx.compose.ui.text.input.TextFieldValue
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
import androidx.compose.ui.semantics.stateDescription
import io.github.jackwener.dsh.core.designsystem.Spinner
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
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.DCheckbox
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.provider.ModelChoice
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.feature.settings.PrivacySettingsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal enum class HeaderPage { Menu, Agents, Files, Route, Controls, Permission, Context, PermissionHelp, ConfirmFull, Reasoning, Usage, Tasks, Notes, Memory, Plans }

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
    model: ModelChoice,
    onSend: () -> Unit,
    onStop: () -> Unit,
    running: Boolean,
    onTakePicture: () -> Unit,
    actions: ComposerActions,
    modelNotice: String?,
    phonePicker: (@Composable () -> Unit)? = null,
    remoteLabel: String?,
    nativeDeepSeekAvailable: Boolean,
) {
    val colors = Dsh.colors
    var attachmentsOpen by remember(state) { mutableStateOf(false) }
    var stickersOpen by remember(state) { mutableStateOf(false) }
    var largeTextRequestPending by remember(state) { mutableStateOf(false) }
    LaunchedEffect(running, largeTextRequestPending) {
        if (!running && largeTextRequestPending) {
            delay(1_500)
            if (!running) largeTextRequestPending = false
        }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val modelPicker = LocalModelPickerDock.current
    fun closeEditor() {
        focusManager.clearFocus()
        keyboard?.hide()
        modelPicker?.finishReturn()
    }
    val closeOverlay = { attachmentsOpen = false }
    BackHandler(attachmentsOpen) { closeOverlay() }
    val placeholder = stringResource(R.string.sugar_composer_hint)
    val modelUnavailable = model.retiredRoute || model.isDeepSeek && !nativeDeepSeekAvailable
    val providerName = model.provider?.name ?: "DeepSeek"
    val modelName = if (modelUnavailable) stringResource(R.string.sugar_select_model) else model.provider?.modelNames?.get(model.model) ?: modelLabel(model.model)
    val compactModelName = if (modelUnavailable) modelName else remember(modelName, model.model) {
        compactModelLabel(modelName, model.model)
    }
    val modelSummary = if (modelUnavailable) modelName else stringResource(R.string.sugar_model_with_provider, providerName, modelName)
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val navBars = WindowInsets.navigationBars
    val openModelPicker = {
        val keyboardHeight = (ime.getBottom(density) - navBars.getBottom(density)).coerceAtLeast(0)
        modelPicker?.show(keyboardHeight, with(density) { 320.dp.roundToPx() })
        closeEditor()
    }
    val attachmentPreview = when {
        state.pending > 0 -> "正在准备附件…"
        state.components.isNotEmpty() -> state.components.first().label
        state.files.isNotEmpty() -> state.files.first().name
        state.images.isNotEmpty() -> "${state.images.size} 张图片"
        else -> null
    }
    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGES)) { uris ->
        scope.launch { addImages(context, state, uris); if (uris.isNotEmpty()) state.focusRequest++ }
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { addFile(context, state, uri) }
    }
    val openImages = { images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    if (stickersOpen) StickerSheet(state) { stickersOpen = false }
    val openFile = { file.launch(arrayOf("*/*")) }
    val board = LocalBoard.current
    val commands = buildList {
        add(ComposerCommand("camera", stringResource(R.string.sugar_camera), R.drawable.sugar_camera) {
            keyboard?.hide()
            focusManager.clearFocus()
            onTakePicture()
        })
        add(ComposerCommand("image", stringResource(R.string.menu_image), R.drawable.sugar_gallery, run = openImages))
        add(ComposerCommand("stickers", stringResource(R.string.stickers), R.drawable.sticker_face) {
            closeEditor()
            stickersOpen = true
        })
        if (remoteLabel == null) add(ComposerCommand("file", stringResource(R.string.menu_file), R.drawable.dsw_paperclip_outline, run = openFile))
        if (board != null) add(ComposerCommand("board", "画布", R.drawable.sugar_board) { closeEditor(); board("") })
        actions.onPlan?.let { add(ComposerCommand("plan", stringResource(R.string.chat_plan), R.drawable.dsw_plan_outline, run = it)) }
        actions.onGoal?.let { add(ComposerCommand("goal", stringResource(R.string.chat_goal), R.drawable.dsw_goal_outline, run = it)) }
    }
    val editingMessage = state.editing != null
    val stop = running && state.isEmpty && !editingMessage && state.pending == 0
    SugarComposerFrame(
        value = state.editorValue, onChange = { state.editorValue = it }, focusRequest = state.focusRequest,
        placeholder = placeholder, attachmentPreview = attachmentPreview, menuOpen = attachmentsOpen,
        editingMessage = editingMessage, stop = stop, pending = state.pending > 0,
        canSend = !state.isEmpty && !(running && editingMessage) && (remoteLabel != null || !model.retiredRoute),
        onSend = {
            if (state.text.length >= LARGE_TEXT_NOTICE_THRESHOLD) largeTextRequestPending = true
            onSend()
        }, onStop = onStop,
        header = {
            QuoteChip(state)
            if (running && largeTextRequestPending) Text(stringResource(R.string.privacy_large_text_processing),
                Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = DshType.xxs12, color = colors.labelSecondary)
        },
        attachments = {
            state.editing?.let { target ->
                EditStrip(target, onCancel = { state.editing = null; state.text = "" },
                    onDropAttachments = { state.editing = target.copy(attachments = emptyList()) })
            }
            if (state.images.isNotEmpty() || state.files.isNotEmpty() || state.components.isNotEmpty()) Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                state.images.forEachIndexed { index, image ->
                    Box(Modifier.size(98.dp).clip(RoundedCornerShape(14.dp))) {
                        Image(image.thumb.asImageBitmap(), "${stringResource(R.string.menu_image)} ${index + 1}",
                            Modifier.fillMaxWidth().height(98.dp), contentScale = ContentScale.Crop)
                        Box(Modifier.padding(4.dp).size(28.dp).clip(CircleShape).background(Color.Black.copy(alpha = .58f))
                            .clickable { state.images.remove(image) }, contentAlignment = Alignment.Center) {
                            DIcon(R.drawable.dsw_close_outline, size = 13.dp, tint = Color.White,
                                contentDescription = stringResource(R.string.remove_attachment))
                        }
                    }
                }
                state.components.forEach { part ->
                    DraftComponentTile(part) { state.removeComponent(part) }
                }
                state.files.forEach { attachment ->
                    SugarAttachment(attachment.name, R.drawable.sugar_doc_outline) { state.files.remove(attachment) }
                }
            }
            if (!model.retiredRoute && (state.images.isNotEmpty() || state.pending > 0) && !model.acceptsImages) Text(
                stringResource(if (model.isDeepSeek) R.string.images_text_only_deepseek else R.string.images_text_only, modelName),
                Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = DshType.xxs12, color = colors.warn,
            )
            modelNotice?.let { Text(it, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = DshType.xxs12, color = colors.warn) }
        },
        imagesReady = { compact -> draftImagesReady(state, showProgress = !compact) },
        leading = { ComposerPlusButton { attachmentsOpen = true } },
        controls = {
            if (remoteLabel == null && modelPicker != null) {
                SugarModelChip(compactModelName, modelSummary, modelPicker.open, true, openModelPicker)
            } else if (remoteLabel != null) {
                if (phonePicker != null) phonePicker() else Text(remoteLabel, Modifier.padding(horizontal = 8.dp), style = DshType.xs13m,
                    color = colors.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        trailing = {
            if (remoteLabel == null && BuildConfig.HAS_MAGPIE) PrivacyImageControl(compact = true)
        },
        popup = { actionsTop ->
            if (attachmentsOpen) ComposerActionMenu(actionsTop, commands, closeOverlay)
        },
    )
}

@Composable
internal fun ComposerPlusButton(enabled: Boolean = true, onClick: () -> Unit) {
    val motion = rememberHomeMotion()
    val scope = rememberCoroutineScope()
    val scale = remember(motion) { Animatable(1f) }
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button) {
        onClick()
        if (motion) scope.launch { scale.buttonPulse(.82f) }
    }, contentAlignment = Alignment.Center) {
        DIcon(R.drawable.dsw_plus_outline, modifier = Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scaleX
            rotationZ = (1f - scaleX) * 80f
        }, size = 22.dp, tint = if (enabled) Dsh.colors.labelPrimary else Dsh.colors.labelTertiary,
            contentDescription = stringResource(R.string.plus_hint))
    }
}

@Composable
internal fun ComposerActionMenu(actionsTop: Int, commands: List<ComposerCommand>, dismiss: () -> Unit) {
    val density = LocalDensity.current
    val height = with(density) {
        (actionsTop - WindowInsets.statusBars.getTop(density)).toDp().minus(18.dp).coerceIn(64.dp, 340.dp)
    }
    SugarPopup(168.dp, height + 42.dp, false, dismiss, coverActions = true) {
        commands.forEach { command ->
            SugarMenuLine(command.icon, command.label) { dismiss(); command.run() }
        }
    }
}

/** The same dock for local conversations and original desktop threads. Only supported actions are supplied. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SugarComposerFrame(
    value: TextFieldValue, onChange: (TextFieldValue) -> Unit, focusRequest: Int,
    placeholder: String, canSend: Boolean, onSend: () -> Unit,
    leading: @Composable () -> Unit, controls: @Composable () -> Unit,
    readOnly: Boolean = false, menuOpen: Boolean = false,
    attachmentPreview: String? = null, editingMessage: Boolean = false, stop: Boolean = false,
    pending: Boolean = false, onStop: () -> Unit = {},
    header: @Composable () -> Unit = {}, attachments: @Composable () -> Unit = {},
    imagesReady: @Composable (Boolean) -> Boolean = { true },
    trailing: @Composable () -> Unit = {}, popup: @Composable (Int) -> Unit = {},
) {
    val colors = Dsh.colors
    val motion = rememberHomeMotion()
    val scope = rememberCoroutineScope()
    val launchScale = remember(motion) { Animatable(1f) }
    var focused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var keyboardWasVisible by remember { mutableStateOf(false) }
    var handledFocusRequest by remember { mutableIntStateOf(focusRequest) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val imeTo = WindowInsets.imeAnimationTarget
    val ime = WindowInsets.ime
    val keyboardVisible by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    val focusManager = LocalFocusManager.current
    val modelPicker = LocalModelPickerDock.current
    val closeEditor = remember(focusManager, keyboard, modelPicker) {
        {
            editing = false
            focusManager.clearFocus()
            keyboard?.hide()
            modelPicker?.finishReturn()
            Unit
        }
    }
    val outsideTap = LocalComposerOutsideTap.current
    SideEffect { outsideTap?.dismiss = closeEditor.takeIf { (editing || focused) && !menuOpen && modelPicker?.open != true } }
    DisposableEffect(outsideTap) {
        onDispose { outsideTap?.dismiss = null; outsideTap?.bounds = null }
    }
    // Settle the editor panel against the action row while the IME opens.
    val progress = animateFloatAsState(
        if (editing || focused || modelPicker?.open == true || modelPicker?.returningToEditor == true) 1f else 0f,
        animationSpec = if (motion) spring(dampingRatio = .9f, stiffness = 440f) else snap(),
        label = "composer-height",
    )
    // The compact preview should leave only after the expanded editor is almost in
    // place. Switching at the midpoint made the placeholder visibly jump.
    val compact by remember(progress) { derivedStateOf { progress.value < 0.88f } }

    val preview = remember(value.text, attachmentPreview) {
        value.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: attachmentPreview
    }
    LaunchedEffect(focusRequest) {
        if (focusRequest != handledFocusRequest) {
            handledFocusRequest = focusRequest
            editing = true
        }
    }
    LaunchedEffect(editing) {
        if (editing && modelPicker?.open != true) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    val pickerOwnsIme = modelPicker?.open == true || modelPicker?.returningToEditor == true
    LaunchedEffect(keyboardVisible, pickerOwnsIme) {
        if (pickerOwnsIme) keyboardWasVisible = false
        else if (keyboardVisible && (editing || focused)) keyboardWasVisible = true
        else if (!keyboardVisible && keyboardWasVisible) {
            keyboardWasVisible = false
            if ((editing || focused) && !menuOpen && imeTo.getBottom(density) == 0) closeEditor()
        }
    }

    Surface(
        modifier = Modifier.onGloballyPositioned { outsideTap?.bounds = it.boundsInRoot() }
            .editorFlash(editing || focused, motion),
        shape = LocalSkin.current.cardShape,
        color = ChatPalette.composer,
        contentColor = colors.labelPrimary,
        shadowElevation = 2.dp,
        border = androidx.compose.foundation.BorderStroke(Hairline, if (editing || focused) colors.info.copy(alpha = .4f) else colors.borderL1),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
            header()
            Layout(modifier = Modifier.fillMaxWidth().clipToBounds(), content = {
                Column(Modifier.graphicsLayer {
                    val settled = progress.value.coerceIn(0f, 1f)
                    alpha = if (motion) .92f + .08f * settled else 1f
                    scaleX = if (motion) .985f + .015f * settled else 1f
                    scaleY = if (motion) .985f + .015f * settled else 1f
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(.5f, 1f)
                }) {
                    attachments()
                    BasicTextField(
                        value = value, onValueChange = onChange, readOnly = readOnly,
                        textStyle = LocalSkin.current.chatStyle(DshType.chatInput).copy(color = colors.labelPrimary),
                        cursorBrush = SolidColor(colors.info),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp, max = 160.dp).padding(horizontal = 10.dp, vertical = 6.dp)
                            .focusRequester(focus).onFocusChanged { next ->
                                if (focused && !next.isFocused && !menuOpen) editing = false
                                focused = next.isFocused
                            },
                        decorationBox = { inner ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (value.text.isEmpty()) Text(placeholder, style = LocalSkin.current.chatStyle(DshType.chatInput), color = colors.labelSecondary)
                                inner()
                            }
                        },
                    )
                }
            }) { measurables, constraints ->
                val panel = measurables.single().measure(constraints)
                val height = constraints.constrainHeight((panel.height * progress.value).roundToInt())
                layout(panel.width, height) {
                    if (height > 0) panel.placeRelative(0, height - panel.height)
                    else if (editing || focused) panel.placeRelative(0, -panel.height)
                }
            }
            val attachmentsReady = imagesReady(compact)
            var actionsTop by remember { mutableIntStateOf(0) }
            Box(Modifier.fillMaxWidth().onGloballyPositioned { actionsTop = it.boundsInRoot().top.roundToInt() }) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    leading()
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (!compact) controls()
                        else Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md)
                            .pressable({ editing = true }, Radius.md, onClickLabel = placeholder).padding(horizontal = 10.dp),
                            contentAlignment = Alignment.CenterStart) {
                            Text(preview ?: placeholder, style = LocalSkin.current.chatStyle(DshType.chatInput),
                                color = if (preview == null) colors.labelSecondary else colors.labelPrimary,
                                maxLines = 1, overflow = if (attachmentPreview != null && value.text.isBlank())
                                    TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis)
                        }
                    }
                    if (!compact) trailing()
                    val sendEnabled = stop || (attachmentsReady && canSend && !pending && !readOnly)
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
                    val ready = sendEnabled && !stop
                    val readyScale = remember(motion) { Animatable(1f) }
                    LaunchedEffect(ready, motion) {
                        if (ready && motion) readyScale.buttonPulse(.8f) else readyScale.snapTo(1f)
                    }
                    val targetFill = when {
                        stop -> colors.labelPrimary
                        ready -> colors.brandPrimary
                        else -> colors.buttonPrimaryDimmed
                    }
                    val fill = animateColorAsState(targetFill, tween(if (motion && !stop) 220 else 0), label = "send-fill")
                    IconButton(onClick = {
                        if (stop) onStop() else {
                            if (motion) scope.launch { launchScale.buttonPulse(.88f) }
                            closeEditor()
                            onSend()
                        }
                    }, enabled = sendEnabled, modifier = Modifier.size(48.dp)) {
                        Box(Modifier.size(38.dp).graphicsLayer {
                            scaleX = if (stop) 1f else launchScale.value
                            scaleY = scaleX
                        }.clip(CircleShape).drawBehind { drawCircle(if (stop) targetFill else fill.value) },
                            contentAlignment = Alignment.Center) {
                            if (pending) Box(Modifier.semantics { contentDescription = "正在准备附件" }) {
                                Spinner(20.dp, colors.info)
                            } else DIcon(sendIcon, modifier = Modifier.graphicsLayer {
                                scaleX = if (ready) readyScale.value else 1f
                                scaleY = scaleX
                            }, size = 21.dp, tint = if (sendEnabled) colors.labelOnPrimary else colors.labelTertiary,
                                contentDescription = stringResource(sendLabel))
                        }
                    }
                }

                popup(actionsTop)
            }
        }
    }
}

@Composable
internal fun SessionControlCard(
    page: HeaderPage, preset: PermissionPreset?, onPreset: (PermissionPreset) -> Unit,
    local: Boolean, model: ModelChoice?, meter: ContextMeter, modelSummary: String,
    onPage: (HeaderPage) -> Unit, closeOverlay: () -> Unit,
    choices: List<PermissionPreset> = PermissionPreset.entries, writable: Boolean = true,
    approximate: Boolean = false, desktop: Boolean = false,
    codex: Boolean = false, requestAccess: Boolean = false, directPolicy: Boolean = false,
    permissionDefault: PermissionPreset? = null, followsDefault: Boolean = false,
    onFollow: () -> Unit = {},
) {
    val colors = Dsh.colors
    fun description(candidate: PermissionPreset) = if (!desktop) PresetUi.desc(candidate) else when (candidate) {
        PermissionPreset.ReadOnly -> R.string.desktop_readonly_desc
        PermissionPreset.Ask -> R.string.desktop_ask_desc
        PermissionPreset.Full -> R.string.desktop_full_desc
    }
    when (page) {
        HeaderPage.Permission -> {
            SugarPermissionHeader(showPrivacy = local, codex = codex, onHelp = { onPage(HeaderPage.PermissionHelp) })
            if (local && BuildConfig.HAS_MAGPIE) {
                Box(Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) { PrivacyImageControl(refresh = false) }
            }
            Column(Modifier.selectableGroup()) {
                if (local && permissionDefault != null && preset != null)
                    DefaultPermissionChoice(preset, permissionDefault, followsDefault) { onFollow(); closeOverlay() }
                (if (codex) PermissionPreset.entries else choices).forEach { candidate ->
                    val selected = !followsDefault && preset == candidate
                    val available = candidate in choices
                    val requestable = requestAccess && !available && !selected && candidate != PermissionPreset.ReadOnly
                    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(18.dp))
                        .graphicsLayer { alpha = if (available || selected) 1f else .55f }
                        .background(if (selected) colors.selector else colors.floating)
                        .selectable(selected, enabled = writable && (available || requestable), role = Role.RadioButton) {
                            if (requestable) {
                                onPreset(candidate)
                                closeOverlay()
                            } else if (!(codex && directPolicy) && candidate == PermissionPreset.Full && preset != PermissionPreset.Full) {
                                onPage(HeaderPage.ConfirmFull)
                            } else {
                                if (!selected) onPreset(candidate)
                                closeOverlay()
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SugarShield(candidate)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(if (codex && candidate == PermissionPreset.Ask) R.string.desktop_project_write else sugarPermissionLabel(candidate)), style = DshType.s14m)
                            val detail = when {
                                requestable -> R.string.desktop_request_access
                                codex && !available && candidate == PermissionPreset.Full -> R.string.desktop_full_locked
                                codex && !available && candidate == PermissionPreset.Ask -> R.string.desktop_grant_help
                                codex && candidate == PermissionPreset.Ask -> R.string.desktop_codex_write
                                else -> description(candidate)
                            }
                            Text(stringResource(detail), style = DshType.xs13, color = colors.labelSecondary)
                        }
                        if (selected) DIcon(R.drawable.dsw_check_outline, size = 16.dp, tint = colors.labelPrimary)
                    }
                }
            }
        }
        HeaderPage.Context -> {
            val prefix = if (approximate) "≈" else ""
            val contextDescription = prefix + stringResource(R.string.sugar_context_percent, meter.percent)
            Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(contextDescription, Modifier.weight(1f), style = DshType.base16m)
                    Text(stringResource(R.string.sugar_context_counts, prefix + Fmt.tokens(meter.tokens), Fmt.tokens(meter.window)),
                        color = colors.labelSecondary, style = DshType.xxs12)
                }
                Text(modelSummary,
                    Modifier.clip(CircleShape).background(colors.selector).padding(horizontal = 10.dp, vertical = 4.dp),
                    color = colors.labelPrimary, style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(6.dp).clip(CircleShape).background(colors.selector)) {
                    Box(Modifier.fillMaxWidth(meter.fraction).height(6.dp).clip(CircleShape).background(colors.info))
                }
                model?.contextSource?.let { source ->
                    Text(stringResource(R.string.context_window_src, Fmt.tokens(meter.window),
                        stringResource(io.github.jackwener.dsh.feature.settings.limitSourceLabel(source))),
                        color = colors.labelSecondary, style = DshType.xxs12)
                }
            }
        }
        HeaderPage.PermissionHelp -> {
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.sugar_permission_title), style = DshType.base16m)
                choices.forEach { candidate ->
                    Text(stringResource(sugarPermissionLabel(candidate)), style = DshType.s14m)
                    Text(stringResource(description(candidate)), style = DshType.xs13)
                }
                if (local) {
                    Text(stringResource(R.string.privacy_enabled), style = DshType.s14m)
                    Text(stringResource(R.string.privacy_permission_help), style = DshType.xs13)
                }
                TextButton(onClick = { onPage(HeaderPage.Permission) }) { Text(stringResource(android.R.string.ok)) }
            }
        }
        HeaderPage.ConfirmFull -> {
            var checked by remember { mutableStateOf(false) }
            val openedAt = remember { android.os.SystemClock.uptimeMillis() }
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.full_confirm_title), style = DshType.base16m)
                Text(stringResource(if (desktop) R.string.desktop_full_desc else R.string.full_confirm_body), style = DshType.xs13, color = colors.labelSecondary)
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(checked, role = Role.Checkbox) {
                    if (android.os.SystemClock.uptimeMillis() - openedAt >= 500) checked = it
                }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    DCheckbox(checked, null)
                    Text(stringResource(R.string.full_confirm_check), style = DshType.s14m)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { onPage(HeaderPage.Permission) }) { Text(stringResource(R.string.cancel)) }
                    TextButton(enabled = checked && writable && PermissionPreset.Full in choices, onClick = {
                        onPreset(PermissionPreset.Full)
                        closeOverlay()
                    }) {
                        Text(stringResource(R.string.full_confirm_ok))
                    }
                }
            }
        }
        else -> error("Unsupported session control $page")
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
private fun SugarPermissionHeader(showPrivacy: Boolean, codex: Boolean, onHelp: () -> Unit) {
    val colors = Dsh.colors
    Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(if (codex) R.string.desktop_phone_access_title else R.string.sugar_permission_menu_title), Modifier.weight(1f), style = DshType.s14m,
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
        Text(label, Modifier.weight(1f, fill = false), style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        IconButton(onRemove, Modifier.size(44.dp)) {
            DIcon(R.drawable.dsw_close_outline, size = 14.dp, contentDescription = stringResource(R.string.remove_attachment))
        }
    }
}

@Composable
private fun SugarMenuLine(icon: Int, title: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp).pressable(onClick, RoundedCornerShape(16.dp), onClickLabel = title)
        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        DIcon(icon, size = 22.dp)
        Text(title, style = DshType.s14m)
    }
}

internal fun sugarPermissionLabel(preset: PermissionPreset) = when (preset) {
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
internal fun SugarShield(preset: PermissionPreset, description: String? = null, iconSize: Dp = 22.dp) {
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
    val numberSize = with(LocalDensity.current) { (iconSize * (if (usedPercent >= 100) .32f else .39f)).toSp() }
    Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = (iconSize * .13f).toPx()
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
private fun SugarPopup(width: Dp, maxHeight: Dp, alignRight: Boolean, onDismiss: () -> Unit, coverActions: Boolean = false, content: @Composable () -> Unit) {
    val colors = Dsh.colors
    val gap = with(LocalDensity.current) { 10.dp.roundToPx() }
    val position = remember(alignRight, gap, coverActions) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                popupContentSize: IntSize): IntOffset {
                val left = if (alignRight) anchorBounds.right - popupContentSize.width + gap / 2 else if (coverActions) anchorBounds.left + gap * 5 else anchorBounds.left - gap / 2
                return IntOffset(left.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
                    ((if (coverActions) anchorBounds.bottom else anchorBounds.top - gap) - popupContentSize.height).coerceAtLeast(0))
            }
        }
    }
    // Keep the editor's input connection and composing text when a popup item is tapped.
    Popup(position, onDismissRequest = onDismiss, properties = PopupProperties(focusable = false)) {
        val animate = rememberHomeMotion()
        val enter = remember(animate) { Animatable(if (animate) 0f else 1f) }
        LaunchedEffect(enter) { if (animate) enter.animateTo(1f, tween(190)) }
        Surface(Modifier.width(width).graphicsLayer {
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 1f)
            alpha = enter.value
            scaleX = .94f + .06f * enter.value
            scaleY = scaleX
        }, shape = RoundedCornerShape(24.dp), color = colors.floating,
            contentColor = colors.labelPrimary, shadowElevation = 12.dp) {
            Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(8.dp)) { content() }
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun SugarModelChip(compactModelName: String, modelSummary: String, expanded: Boolean,
                            enabled: Boolean, onClick: () -> Unit) {
    val colors = Dsh.colors
    val motion = rememberHomeMotion()
    val label = stringResource(R.string.sugar_select_model)
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(modelSummary) } }, state = rememberTooltipState(),
    ) {
        Box(Modifier.widthIn(max = 200.dp).heightIn(min = 48.dp)
            .pressable(onClick, Radius.md, enabled = enabled, onClickLabel = label)
            .semantics { stateDescription = modelSummary }, contentAlignment = Alignment.CenterStart) {
            val opened by animateFloatAsState(if (expanded) 1f else 0f,
                if (motion) tween(250) else snap(), label = "model chip")
            val accent = if (colors.isDark) colors.link else Color(0xFF4E70A4)
            Row(Modifier.clip(CircleShape).background(lerp(colors.selector, workBlue.copy(.14f), opened))
                .padding(horizontal = 9.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(10.dp).background(accent.copy(.18f), CircleShape).padding(2.dp)
                    .background(accent.copy(.68f), CircleShape))
                androidx.compose.animation.Crossfade(compactModelName, Modifier.weight(1f, fill = false),
                    animationSpec = if (motion) tween(210) else snap(), label = "model label") { name ->
                    Text(name, style = DshType.xxs12m, color = accent, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                }
                DIcon(R.drawable.dsw_chevron_down_outline, Modifier.graphicsLayer { rotationZ = 180f * opened },
                    size = 12.dp, tint = accent.copy(.72f))
            }
        }
    }
}
