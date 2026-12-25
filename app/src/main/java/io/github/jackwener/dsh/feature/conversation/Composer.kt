package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import kotlinx.coroutines.CancellationException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS
import io.github.jackwener.dsh.core.provider.ModelChoice
import io.github.jackwener.dsh.core.provider.ModelSearch
import io.github.jackwener.dsh.core.session.TodoDockMode
import io.github.jackwener.dsh.core.session.todoDockMode
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.MenuDivider
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.MenuSectionTitle
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.elevated
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.session.QueuedMessage
import io.github.jackwener.dsh.core.session.TodoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

data class ImageAttachment(val mime: String, val base64: String, val thumb: Bitmap, val privacyChecked: Boolean = false)

/** A document copied into the agent's home (`home/attachments`); referenced by path when sent. */
data class FileAttachment(val name: String, val path: String, val size: Long)

const val MAX_IMAGES = 50
internal const val LARGE_TEXT_NOTICE_THRESHOLD = 32 * 1024
internal const val COMPOSER_IMAGE_MAX_EDGE = 1600

/**
 * 编辑 (#2): the message being edited, by its dsh id; its text is the draft. [attachments]: the original's
 * images and files (dsh's content blocks), sent again unless the user drops them.
 */
data class EditTarget(val messageId: String, val attachments: List<kotlinx.serialization.json.JsonObject>)

@Stable
class ComposerState(val sessionId: String = "") {
    var resolveWorkspace: (suspend () -> File)? = null
    private var mutableEditorValue by mutableStateOf(TextFieldValue())
    internal var draftRevision = 0L
        private set
    var editorValue: TextFieldValue
        get() = mutableEditorValue
        set(value) { mutableEditorValue = value; draftRevision++ }
    var text: String
        get() = editorValue.text
        set(value) { if (editorValue.text != value) editorValue = TextFieldValue(value, TextRange(value.length)) }
    val images = mutableStateListOf<ImageAttachment>()
    val files = mutableStateListOf<FileAttachment>()
    /** Picked attachments still decoding / copying; Send waits for them. */
    var pending by mutableStateOf(0)
    /** Editing a sent message: resending replaces its turn and the replies after it. */
    var editing by mutableStateOf<EditTarget?>(null)
    /** Bumped to put the cursor in the editor with the keyboard up (编辑). */
    var focusRequest by mutableStateOf(0)
    var quote by mutableStateOf<String?>(null)
    fun askAbout(selection: String) {
        quote = selection
        focusRequest++
    }
    val isEmpty get() = text.isBlank() && images.isEmpty() && files.isEmpty() && editing?.attachments.isNullOrEmpty()
    fun clear() { quote = null; text = ""; images.clear(); files.clear(); editing = null; draftRevision++ }

    /** 编辑 on a sent message: its text in the editor, its attachments kept. */
    fun edit(target: EditTarget, text: String) {
        this.text = text
        quote = null
        editing = target
        focusRequest++
    }

    /** The text to send: the draft plus a reference line per attached file. */
    fun outgoingText(context: Context): String = buildString {
        append(text.trim())
        quote?.let { selected ->
            append("\n\n引用内容\n")
            append(selected.lineSequence().joinToString("\n") { "> $it" })
        }
        files.forEach { f -> if (isNotEmpty()) append('\n'); append(context.getString(R.string.attached_file, f.path)) }
    }
}

/** Drafts per session for the life of the process (session switch, rotation, theme/locale change, panel → app). */
private object Drafts {
    private val map = HashMap<String, ComposerState>()
    fun of(key: String) = map.getOrPut(key) { ComposerState(key) }
}

/** The composer draft for [key] (a session id); the text also survives process death via saved state. */
@Composable
fun rememberComposerState(key: String): ComposerState {
    val state = remember(key) { Drafts.of(key) }
    val context = LocalContext.current.applicationContext
    var saved by androidx.compose.runtime.saveable.rememberSaveable(key) { mutableStateOf(state.text) }
    androidx.compose.runtime.LaunchedEffect(state) {
        if (state.text.isEmpty() && saved.isNotEmpty()) state.text = saved
        val revision = state.draftRevision
        val restored = ComposerDraftJournal.read(context, key)
        if (state.draftRevision == revision && state.isEmpty && state.editing == null && restored != null) {
            state.text = restored.text
            state.images.addAll(restored.images)
            state.files.addAll(restored.files)
        }
        androidx.compose.runtime.snapshotFlow { Triple(state.text, state.images.toList(), state.files.toList()) }.collect {
            saved = it.first
            ComposerDraftJournal.capture(context, state)
        }
    }
    return state
}

/**
 * True once [ms] have passed since this composable appeared. The composer slot swaps cards for
 * the composer in place, so a tap aimed at a card button (允许一次 …) can land on whatever moved
 * under the finger; controls ignore taps until the slot has settled.
 */
@Composable
fun rememberSettled(ms: Long = 600): () -> Boolean {
    val since = remember { android.os.SystemClock.uptimeMillis() }
    return { android.os.SystemClock.uptimeMillis() - since >= ms }
}

/** DeepSeek models shown by the model chip (dsh ui-model-selection); third-party ones come from Settings.providers. */
val Models = DEEPSEEK_MODELS
fun modelLabel(id: String) = Models.firstOrNull { it.first == id }?.second ?: id

object PresetUi {
    @DrawableRes fun icon(p: PermissionPreset) = when (p) {
        PermissionPreset.ReadOnly -> R.drawable.dsw_perm_read_only
        PermissionPreset.Ask -> R.drawable.dsw_perm_workspace_write
        PermissionPreset.Full -> R.drawable.dsw_perm_full_access
    }
    fun label(p: PermissionPreset) = when (p) {
        PermissionPreset.ReadOnly -> R.string.preset_read_only
        PermissionPreset.Ask -> R.string.preset_ask
        PermissionPreset.Full -> R.string.preset_full
    }
    fun desc(p: PermissionPreset) = when (p) {
        PermissionPreset.ReadOnly -> R.string.preset_read_only_desc
        PermissionPreset.Ask -> R.string.preset_ask_desc
        PermissionPreset.Full -> R.string.preset_full_desc
    }
}

/** One entry of the "+" menu / "/" commands; [add]: attaches something (the menu's first section). */
data class ComposerCommand(val id: String, val label: String, @DrawableRes val icon: Int, val description: String? = null, val add: Boolean = false, val run: () -> Unit)

/** "/" commands in the composer: the draft is "/" plus at most one word; any other text is just text. */
object SlashCommands {
    /** The word after a leading "/", or null when the draft is not a command being typed. */
    fun query(text: String): String? = if (text.startsWith("/") && text.drop(1).none { it.isWhitespace() || it == '/' }) text.drop(1) else null

    /** [id] (English) starts with [query], or the shown [label] contains it. */
    fun matches(query: String, id: String, label: String): Boolean =
        query.isEmpty() || id.startsWith(query, ignoreCase = true) || label.contains(query, ignoreCase = true)
}

/** Actions reachable from the "+" button (the same menu as "/"). */
data class ComposerActions(
    val onNewSession: (() -> Unit)? = null,
    val onTrajectory: (() -> Unit)? = null,
    val onAutomation: (() -> Unit)? = null,
    val onPlan: (() -> Unit)? = null,
    val onGoal: (() -> Unit)? = null,
    /** 工作目录 (#76): picks the conversation's folder; [workingDirectory] is the current one as shown. */
    val onWorkingDirectory: (() -> Unit)? = null,
    val workingDirectory: String? = null,
)

/**
 * dsh InputBar: R28 card on the input-major fill with the soft elevation; editor on top,
 * toolbar below: [+] [action policy] … [context ring] [model chip] [send/stop 34].
 */
@Composable
fun Composer(
    state: ComposerState,
    running: Boolean,
    preset: PermissionPreset,
    onPreset: (PermissionPreset) -> Unit,
    model: ModelChoice,
    /** Third-party providers; their enabled models are listed under the provider's name. */
    providers: List<ProviderConfig>,
    /** (provider route id or "" for DeepSeek, model id). */
    onModel: (String, String) -> Unit,
    contextTokens: Long,
    onSend: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    hero: Boolean = false,
    actions: ComposerActions = ComposerActions(),
    placeholder: String = stringResource(if (hero) R.string.composer_hint_hero else R.string.composer_hint),
    showChips: Boolean = true,
    /** Send is allowed with an empty draft (e.g. the quick panel carries shared content). */
    canSendEmpty: Boolean = false,
    /** The conversation runs: a model change applies from its next step. */
    modelChangePending: Boolean = running,
    /** A line about the conversation's model shown above the editor (its own model is gone, #53); null = none. */
    modelNotice: String? = null,
    /**
     * Remote mode (#51): the conversation runs on a computer's dsh, named by this label (host · model). Its model
     * is the host's, so the chip only shows it; files on the phone cannot be referenced there (images are sent).
     */
    phonePicker: (@Composable () -> Unit)? = null,
    remoteLabel: String? = null,
    nativeDeepSeekAvailable: Boolean,
    honorDraftFocusRequests: Boolean = true,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var plusOpen by remember { mutableStateOf(false) }
    var modelOpen by remember { mutableStateOf(false) }
    var modelQuery by remember { mutableStateOf("") }
    var largeTextRequestPending by remember(state) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(modelOpen) { if (!modelOpen) modelQuery = "" }
    androidx.compose.runtime.LaunchedEffect(running, largeTextRequestPending) {
        if (!running && largeTextRequestPending) {
            delay(1_500)
            if (!running) largeTextRequestPending = false
        }
    }
    var approvalOpen by remember(state) { mutableStateOf(false) }
    val settled = rememberSettled()
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    androidx.compose.runtime.LaunchedEffect(state.focusRequest, honorDraftFocusRequests) {
        if (honorDraftFocusRequests && state.focusRequest > 0) {
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
    }

    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGES)) { uris ->
        scope.launch { addImages(context, state, uris) }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { addFile(context, state, uri) }
    }

    val commands = buildList {
        add(ComposerCommand("image", stringResource(R.string.menu_image), R.drawable.dsw_fullscreen_outline, add = true) {
            pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        })
        if (remoteLabel == null) add(ComposerCommand("file", stringResource(R.string.menu_file), R.drawable.dsw_paperclip_outline, add = true) { pickFile.launch(arrayOf("*/*")) })
        if (showChips) {
            if (remoteLabel == null) add(ComposerCommand("model", stringResource(R.string.cmd_model), R.drawable.dsw_data_outline, stringResource(R.string.cmd_model_desc)) { modelOpen = true })
        }
        actions.onNewSession?.let { add(ComposerCommand("new", stringResource(R.string.new_session), R.drawable.dsw_new_chat_outline, run = it)) }
        actions.onTrajectory?.let { add(ComposerCommand("trajectory", stringResource(R.string.view_trajectory), R.drawable.dsw_inspect_outline, stringResource(R.string.cmd_trajectory_desc), run = it)) }
        actions.onWorkingDirectory?.let { add(ComposerCommand("cwd", stringResource(R.string.workdir_cmd), R.drawable.dsw_folder_open_outline,
            stringResource(R.string.workdir_cmd_desc, actions.workingDirectory ?: "~"), run = it)) }
        actions.onAutomation?.let { add(ComposerCommand("automation", stringResource(R.string.automation), R.drawable.dsw_clock_outline, run = it)) }
        actions.onPlan?.let { add(ComposerCommand("plan", stringResource(R.string.chat_plan), R.drawable.dsw_plan_outline, run = it)) }
        actions.onGoal?.let { add(ComposerCommand("goal", stringResource(R.string.chat_goal), R.drawable.dsw_goal_outline, run = it)) }
    }

    Column(
        modifier.fillMaxWidth().elevated(Radius.panel, c.borderL2, 8.dp).clip(Radius.panel).background(c.inputMajor).padding(top = 8.dp),
    ) {
        QuoteChip(state)
        state.editing?.let { e -> EditStrip(e, onCancel = { state.editing = null; state.text = "" }, onDropAttachments = { state.editing = e.copy(attachments = emptyList()) }) }
        if (state.images.isNotEmpty() || state.files.isNotEmpty() || state.pending > 0) Row(Modifier.padding(horizontal = 10.dp, vertical = 2.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val removeLabel = stringResource(R.string.remove_attachment)
            state.images.forEach { img ->
                Box(Modifier.size(64.dp)) {
                    androidx.compose.foundation.Image(img.thumb.asImageBitmap(), null, Modifier.size(64.dp).clip(Radius.xl), contentScale = ContentScale.Crop)
                    Box(Modifier.align(Alignment.TopEnd).padding(2.dp).size(18.dp).clip(CircleShape).background(Color(0x99000000)).pressable({ state.images.remove(img) }, CircleShape),
                        contentAlignment = Alignment.Center) { DIcon(R.drawable.dsw_close_outline, size = 10.dp, tint = Color.White, contentDescription = removeLabel) }
                }
            }
            repeat(state.pending) {
                Box(Modifier.size(64.dp).clip(Radius.xl).background(c.selector), contentAlignment = Alignment.Center) { io.github.jackwener.dsh.core.designsystem.Spinner(16.dp) }
            }
            // dsh file chip: name + size, removable.
            state.files.forEach { f ->
                Row(Modifier.height(40.dp).widthIn(max = 220.dp).clip(Radius.md).background(c.selector).padding(start = 10.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    DIcon(R.drawable.dsw_paperclip_outline, size = 14.dp, tint = c.labelSecondary)
                    Spacer(Modifier.width(6.dp))
                    Column(Modifier.weight(1f, fill = false)) {
                        Text(f.name, style = DshType.xxs12m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        Text(android.text.format.Formatter.formatShortFileSize(context, f.size), style = DshType.tiny10, color = c.labelTertiary, maxLines = 1)
                    }
                    IconBtn(R.drawable.dsw_close_outline, { state.files.remove(f) }, size = 32.dp, iconSize = 12.dp, contentDescription = removeLabel)
                }
            }
        }
        if (modelNotice != null) Text(modelNotice, Modifier.padding(horizontal = 14.dp, vertical = 4.dp), style = DshType.xxs12, color = c.amber)
        if (running && largeTextRequestPending) Text(stringResource(R.string.privacy_large_text_processing),
            Modifier.padding(horizontal = 14.dp, vertical = 4.dp), style = DshType.xxs12, color = c.labelSecondary)
        // #39: a text-only model gets "[image omitted …]" instead of the picture; say so before it is sent.
        if ((state.images.isNotEmpty() || state.pending > 0) && !model.acceptsImages) Text(
            stringResource(if (model.isDeepSeek) R.string.images_text_only_deepseek else R.string.images_text_only, modelLabel(model.model)),
            Modifier.padding(horizontal = 14.dp, vertical = 4.dp), style = DshType.xxs12, color = c.amber)
        BasicTextField(
            state.text,
            { state.text = it },
            Modifier.fillMaxWidth().heightIn(min = if (hero) 52.dp else 36.dp, max = 216.dp).padding(start = 14.dp, end = 8.dp, top = 4.dp).focusRequester(focus),
            textStyle = DshType.base16.copy(color = c.labelPrimary),
            cursorBrush = SolidColor(c.business),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            decorationBox = { inner ->
                Box {
                    if (state.text.isEmpty()) Text(placeholder, style = DshType.base16, color = c.labelCaption, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            },
        )
        Spacer(Modifier.height(10.dp))
        val imagesReady = draftImagesReady(state)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        // dsh control-row layout: below ~460 px the permission chip drops its label.
        val narrow = maxWidth < 400.dp
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box {
                Box(Modifier.size(28.dp).clip(CircleShape).background(c.selector).pressable({ if (settled()) plusOpen = true }, CircleShape), contentAlignment = Alignment.Center) {
                    DIcon(R.drawable.dsw_plus_outline, size = 14.dp, tint = c.labelPrimary, contentDescription = stringResource(R.string.plus_hint))
                }
                DMenu(plusOpen, { plusOpen = false }) {
                    commands.forEachIndexed { i, cmd ->
                        if (i == 0) MenuSectionTitle(stringResource(R.string.menu_add))
                        if (i > 0 && commands[i - 1].add && !cmd.add) { MenuDivider(); MenuSectionTitle(stringResource(R.string.menu_commands)) }
                        MenuItem(cmd.label, { plusOpen = false; cmd.run() }, cmd.icon, cmd.description)
                    }
                }
            }
            if (showChips) androidx.compose.runtime.key(state) {
                ApprovalChip(preset, narrow, onPreset, approvalOpen, { approvalOpen = it }, settled)
            }
            // The context ring and model chip take only the space left, so Send always stays on screen.
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
            if (showChips && remoteLabel != null) if (phonePicker != null) Box(Modifier.weight(1f)) { phonePicker() } else Text(remoteLabel, Modifier.weight(1f, fill = false).padding(horizontal = 6.dp), style = DshType.xs13m,
                color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showChips && remoteLabel == null && contextTokens > 0) ContextRing(contextTokens, model.contextWindow, model.contextSource)
            if (showChips && remoteLabel == null && io.github.jackwener.dsh.BuildConfig.HAS_MAGPIE) PrivacyImageControl(compact = true)
            if (showChips && remoteLabel == null) Box(Modifier.weight(1f, fill = false)) {
                val modelUnavailable = model.isDeepSeek && !nativeDeepSeekAvailable
                val chipModel = if (modelUnavailable) stringResource(R.string.sugar_select_model) else modelLabel(model.model).removePrefix("DeepSeek-")
                Row(Modifier.heightIn(min = 28.dp).widthIn(max = 200.dp).clip(Radius.sm).pressable({ if (settled()) modelOpen = true }, Radius.sm)
                    .semantics(mergeDescendants = true) { contentDescription = chipModel }.padding(start = 6.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(chipModel, Modifier.weight(1f, fill = false), style = DshType.xs13m, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Chevron(Modifier.padding(start = 2.dp), size = 12.dp)
                }
                DMenu(modelOpen, { modelOpen = false }) {
                    val listed = providers.filter { it.enabled && it.models.isNotEmpty() }
                    val nativeModels = Models.takeIf { nativeDeepSeekAvailable }.orEmpty()
                    // A long list (many third-party models) gets a search field: model id, display name or provider.
                    val searchable = ModelSearch.shown(nativeModels.size + listed.sumOf { it.models.size })
                    if (searchable) DInput(modelQuery, { modelQuery = it }, Modifier.padding(horizontal = 8.dp, vertical = 4.dp).width(232.dp),
                        placeholder = stringResource(R.string.search_models), minHeight = 34.dp)
                    val q = if (searchable) modelQuery else ""
                    val deepseek = nativeModels.filter { (id, label) -> ModelSearch.matches(q, id, label, "DeepSeek") }
                    val shown = listed.map { p -> p to p.models.filter { m -> ModelSearch.matches(q, m, p.name) } }.filter { it.second.isNotEmpty() }
                    shown.forEachIndexed { i, (p, models) ->
                        if (i > 0) MenuDivider()
                        MenuSectionTitle(p.name)
                        models.forEach { m -> MenuItem(m, { modelOpen = false; onModel(p.id, m) }, R.drawable.dsw_data_outline, selected = model.provider?.id == p.id && model.model == m) }
                    }
                    if (deepseek.isNotEmpty()) {
                        if (shown.isNotEmpty()) MenuDivider()
                        MenuSectionTitle(stringResource(R.string.deepseek_official_title))
                        deepseek.forEach { (id, label) -> MenuItem(label, { modelOpen = false; onModel("", id) }, R.drawable.dsw_data_outline, selected = model.isDeepSeek && id == model.model) }
                    }
                    if (deepseek.isEmpty() && shown.isEmpty()) MenuItem(stringResource(R.string.search_models_none), {}, enabled = false)
                    // #53: the chip is this conversation's; the default lives in 设置 → 模型服务.
                    Text(stringResource(if (modelChangePending) R.string.model_applies_next else R.string.model_this_session), Modifier.padding(8.dp).widthIn(max = 240.dp),
                        style = DshType.xxs12, color = c.labelCaption)
                }
            }
            }
            SendButton(running, state.isEmpty && !canSendEmpty, {
                if (!imagesReady || state.pending > 0) android.widget.Toast.makeText(context, R.string.attachments_loading, android.widget.Toast.LENGTH_SHORT).show()
                else {
                    if (state.text.length >= LARGE_TEXT_NOTICE_THRESHOLD) largeTextRequestPending = true
                    onSend()
                }
            }, onStop, editingMessage = state.editing != null)
        }
        }
    }
}

@Composable
internal fun PrivacyImageControl(refresh: Boolean = true, compact: Boolean = false) {
    val viewModel: io.github.jackwener.dsh.feature.settings.PrivacySettingsViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val config = state.config?.takeIf { state.failure == null }
    val colors = Dsh.colors
    if (refresh) androidx.compose.runtime.LaunchedEffect(viewModel) {
        if (viewModel.state.value.config == null || viewModel.state.value.failure != null) viewModel.refresh()
    }
    val enabled = config?.enabled == true && config.imageEnabled
    val toggleLabel = stringResource(R.string.privacy_image_toggle)
    val context = LocalContext.current.applicationContext
    val toggle = Modifier.toggleable(enabled, enabled = config != null && !state.busy, role = Role.Switch) { requested ->
        if (config?.enabled != true) {
            android.widget.Toast.makeText(context, R.string.privacy_master_required, android.widget.Toast.LENGTH_SHORT).show()
        } else viewModel.setImageEnabled(requested) { saved ->
            val message = when {
                !saved -> R.string.privacy_write_error
                requested -> R.string.privacy_image_turned_on
                else -> R.string.privacy_image_turned_off
            }
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
        }
    }.semantics(mergeDescendants = true) { contentDescription = toggleLabel }
    if (compact) {
        Box(Modifier.size(48.dp).clip(CircleShape).then(toggle), contentAlignment = Alignment.Center) {
            DIcon(R.drawable.dsw_shield_outline, Modifier.clip(CircleShape)
                .background(if (enabled) colors.selectionAccent.copy(alpha = .12f) else Color.Transparent).padding(6.dp),
                size = 20.dp, tint = if (enabled) colors.selectionAccent else colors.labelSecondary)
        }
        return
    }
    var open by remember { mutableStateOf(false) }
    var brushSize by remember(config?.imageMaskCellSize) { mutableStateOf(config?.imageMaskCellSize?.toFloat() ?: 4f) }
    Box {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.heightIn(min = 28.dp).clip(Radius.sm).then(toggle).padding(start = 7.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(toggleLabel, style = DshType.xs13m,
                    color = if (enabled) colors.selectionAccent else colors.labelSecondary, maxLines = 1)
                Canvas(Modifier.size(width = 28.dp, height = 16.dp)) {
                    val track = if (enabled) colors.selectionAccent else colors.labelTertiary
                    drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
                    drawCircle(Color.White, radius = size.height * .38f,
                        center = Offset(if (enabled) size.width - size.height / 2 else size.height / 2, size.height / 2))
                }
            }
            DIcon(R.drawable.dsw_settings_outline, Modifier.size(24.dp).clip(CircleShape)
                .pressable({ open = true }, CircleShape), size = 14.dp, tint = colors.labelSecondary,
                contentDescription = stringResource(R.string.privacy_image_settings))
        }
        DMenu(open, { open = false }) {
            MenuSectionTitle(stringResource(R.string.privacy_image_models))
            MenuItem(stringResource(R.string.privacy_image_model_guard),
                { viewModel.setImageModel("astrlink-guard") }, selected = config?.imageModel == "astrlink-guard",
                enabled = config?.enabled == true && !state.busy)
            if (viewModel.filterInstalled) MenuItem(stringResource(R.string.privacy_image_model_filter),
                { viewModel.setImageModel("privacy-filter") }, selected = config?.imageModel == "privacy-filter",
                enabled = config?.enabled == true && !state.busy)
            MenuDivider()
            MenuSectionTitle(stringResource(R.string.privacy_image_brush))
            Slider(
                value = brushSize,
                onValueChange = { brushSize = it },
                onValueChangeFinished = { viewModel.setImageMaskCellSize(brushSize.toInt()) },
                valueRange = 4f..16f,
                steps = 2,
                modifier = Modifier.padding(horizontal = 8.dp).width(220.dp),
                enabled = config?.enabled == true && !state.busy,
            )
            Text(stringResource(R.string.privacy_image_brush_size, brushSize.toInt()),
                Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = DshType.xxs12, color = colors.labelSecondary)
            Text(stringResource(R.string.privacy_image_local_note),
                Modifier.padding(horizontal = 8.dp, vertical = 6.dp).widthIn(max = 240.dp), style = DshType.xxs12, color = colors.labelCaption)
        }
    }
}

/** The editing label, cancel action and removable attachments. */
@Composable
internal fun EditStrip(e: EditTarget, onCancel: () -> Unit, onDropAttachments: () -> Unit) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(R.drawable.dsw_edit_outline, size = 14.dp, tint = c.labelSecondary)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.edit_banner), Modifier.weight(1f),
            style = DshType.xs13m, color = c.labelPrimary, maxLines = 1)
        IconBtn(R.drawable.dsw_close_outline, onCancel, size = 36.dp, iconSize = 12.dp, contentDescription = stringResource(R.string.edit_cancel))
    }
    if (e.attachments.isNotEmpty()) Row(Modifier.padding(start = 10.dp, top = 4.dp, bottom = 2.dp).height(32.dp).clip(Radius.md).background(c.selector).padding(start = 10.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        DIcon(R.drawable.dsw_paperclip_outline, size = 14.dp, tint = c.labelSecondary)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.edit_attachments, e.attachments.size), style = DshType.xxs12m, color = c.labelPrimary, maxLines = 1)
        IconBtn(R.drawable.dsw_close_outline, onDropAttachments, size = 28.dp, iconSize = 10.dp, contentDescription = stringResource(R.string.remove_attachment))
    }
}


/** Composer chip: height 28, R8, 13/20 weight 500 secondary, 14 dp icon + chevron. */
@Composable
private fun Chip(@DrawableRes icon: Int, label: String?, onClick: () -> Unit, description: String, tint: Color, background: Color) {
    Row(Modifier.heightIn(min = 28.dp).clip(Radius.sm).background(background).pressable(onClick, Radius.sm)
        .semantics(mergeDescendants = true) { contentDescription = description }.padding(start = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(icon, size = 14.dp, tint = tint)
        if (label != null) {
            Spacer(Modifier.width(4.dp))
            Text(label, style = DshType.xs13m, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Chevron(Modifier.padding(start = 2.dp), size = 12.dp)
    }
}

/** 34 dp blue circle for sending, resending an edit or stopping. */
@Composable
fun SendButton(running: Boolean, empty: Boolean, onSend: () -> Unit, onStop: () -> Unit, editingMessage: Boolean = false) {
    val c = Dsh.colors
    val stop = running && empty && !editingMessage
    val enabled = stop || !empty && !(running && editingMessage)
    val label = stringResource(when {
        stop -> R.string.stop_generating
        editingMessage -> R.string.edit_resend
        else -> R.string.send_message
    })
    Box(Modifier.size(34.dp).alpha(if (enabled) 1f else 0.4f).clip(CircleShape).background(c.info)
        .pressable({ if (stop) onStop() else if (!empty) onSend() }, CircleShape, enabled)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        if (editingMessage) DIcon(R.drawable.sugar_resend, size = 20.dp, tint = Color.White)
        else Canvas(Modifier.size(16.dp)) {
            if (stop) {
                drawRoundRect(Color.White, topLeft = Offset(3.dp.toPx(), 3.dp.toPx()), size = Size(10.dp.toPx(), 10.dp.toPx()), cornerRadius = CornerRadius(3.dp.toPx()))
            } else {
                val w = 1.6.dp.toPx(); val cx = size.width / 2; val top = 1.5.dp.toPx(); val bottom = size.height - 1.5.dp.toPx()
                drawLine(Color.White, Offset(cx, top + w / 2), Offset(cx, bottom), w, StrokeCap.Round)
                drawLine(Color.White, Offset(cx, top), Offset(cx - 5.dp.toPx(), top + 5.dp.toPx()), w, StrokeCap.Round)
                drawLine(Color.White, Offset(cx, top), Offset(cx + 5.dp.toPx(), top + 5.dp.toPx()), w, StrokeCap.Round)
            }
        }
    }
}

/** dsh ContextMeter: 14 dp ring + percentage; tap for the occupancy panel. */
@Composable
fun ContextRing(tokens: Long, window: Long, source: io.github.jackwener.dsh.core.provider.LimitSource? = null) {
    val c = Dsh.colors
    var open by remember { mutableStateOf(false) }
    val frac = (tokens.toFloat() / window.coerceAtLeast(1)).coerceIn(0f, 1f)
    val pct = (frac * 100).toInt().coerceAtLeast(if (tokens > 0) 1 else 0)
    val description = stringResource(R.string.sugar_context_percent, pct)
    Box {
        Box(Modifier.size(36.dp).pressable({ open = true }, CircleShape).semantics { contentDescription = description },
            contentAlignment = Alignment.Center) {
            SugarContextRing(frac, pct)
        }
        DMenu(open, { open = false }) {
            Column(Modifier.width(240.dp).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.context_used), style = DshType.xs13, color = c.labelSecondary)
                    Text(" $pct%", style = DshType.xs13.copy(fontWeight = FontWeight(600)), color = c.labelPrimary)
                    Spacer(Modifier.weight(1f))
                    Text("~${Fmt.tokens(tokens)} / ${Fmt.tokens(window)}", style = DshType.xxs12, color = c.labelTertiary)
                }
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(c.borderL2)) {
                    Box(Modifier.fillMaxWidth(frac).height(4.dp).clip(CircleShape).background(c.kindMessages))
                }
                // Third-party windows come from /models, the user, or the default: say which.
                if (source != null) Text(stringResource(R.string.context_window_src, Fmt.tokens(window),
                    stringResource(io.github.jackwener.dsh.feature.settings.limitSourceLabel(source))), style = DshType.xxs12, color = c.labelTertiary)
            }
        }
    }
}

/** Queue dock (dsh QueueDock): tucked above the composer; edit pulls a message back into the draft. */
@Composable
fun QueueDock(queue: List<QueuedMessage>, onEdit: (QueuedMessage) -> Unit, onDelete: (QueuedMessage) -> Unit, onSendNow: (QueuedMessage) -> Unit) {
    if (queue.isEmpty()) return
    val c = Dsh.colors
    var open by remember { mutableStateOf(queue.size == 1) }
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(Radius.lg).background(c.menuFill)
        .then(Modifier.padding(bottom = 4.dp))) {
        if (queue.size > 1) Row(Modifier.fillMaxWidth().height(36.dp).pressable({ open = !open }, Radius.md).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            DIcon(R.drawable.dsw_queue_outline, size = 14.dp, tint = c.labelTertiary)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.queued_n, queue.size), Modifier.weight(1f), style = DshType.xs13m, color = c.labelSecondary)
            Chevron(open = open)
        }
        if (open || queue.size == 1) queue.forEach { q ->
            Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (queue.size == 1) { DIcon(R.drawable.dsw_queue_outline, size = 14.dp, tint = c.labelTertiary); Spacer(Modifier.width(6.dp)) }
                Text(q.text, Modifier.weight(1f), style = DshType.xs13, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconBtn(R.drawable.dsw_edit_outline, { onEdit(q) }, size = 40.dp, iconSize = 14.dp, contentDescription = stringResource(R.string.queue_edit))
                IconBtn(R.drawable.dsw_trash_outline, { onDelete(q) }, size = 40.dp, iconSize = 14.dp, contentDescription = stringResource(R.string.queue_delete))
                IconBtn(R.drawable.dsw_paper_plane_outline, { onSendNow(q) }, size = 40.dp, iconSize = 14.dp, contentDescription = stringResource(R.string.queue_steer))
            }
        }
    }
}

/**
 * Todo dock (dsh TodoPanel): collapsed header with progress, expands to the checklist. A finished
 * list is one 全部完成 line, and gone once a later turn runs ([todoDockMode]).
 */
@Composable
fun TodoDock(todos: List<TodoItem>?, writtenThisTurn: Boolean) {
    val mode = todoDockMode(todos, writtenThisTurn)
    if (todos == null || mode == TodoDockMode.Hidden) return
    val c = Dsh.colors
    if (mode == TodoDockMode.AllDone) {
        Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(Radius.lg).background(c.menuFill).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            DIcon(R.drawable.dsw_checklist_outline, size = 14.dp, tint = c.labelSecondary)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.todos), style = DshType.xs13m, color = c.labelPrimary)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.todos_all_done) + " · ${todos.size}/${todos.size}", Modifier.weight(1f), style = DshType.xxs12, color = c.labelTertiary, maxLines = 1)
        }
        return
    }
    var open by remember { mutableStateOf(false) }
    val done = todos.count { it.status == "completed" }
    val active = todos.count { it.status == "in_progress" }
    val pending = todos.size - done - active
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(Radius.lg).background(c.menuFill).border0().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().pressable({ open = !open }, Radius.sm).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            DIcon(R.drawable.dsw_checklist_outline, size = 14.dp, tint = c.labelSecondary)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.todos), style = DshType.xs13m.copy(lineHeight = 24.sp), color = c.labelPrimary)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.todo_progress, done, active, pending), Modifier.weight(1f), style = DshType.xxs12, color = c.labelTertiary, maxLines = 1)
            Chevron(open = open)
        }
        if (open) Box(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
            TodoList(todos.map { it.content to it.status })
        }
    }
}

private fun Modifier.border0() = this

/** Adds picked/shared images (up to [MAX_IMAGES]) with a placeholder while each decodes. */
suspend fun addImages(context: Context, state: ComposerState, uris: List<Uri>) {
    val room = MAX_IMAGES - state.images.size - state.pending
    if (uris.size > room) android.widget.Toast.makeText(context, context.getString(R.string.images_limit, MAX_IMAGES), android.widget.Toast.LENGTH_SHORT).show()
    val take = uris.take(room.coerceAtLeast(0))
    state.pending += take.size
    take.forEach { u ->
        val img = try {
            loadImage(context, u)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            val message = if (failure is PrivacyScanException) R.string.privacy_image_scan_failed else R.string.file_import_failed
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
            return@forEach
        } finally {
            state.pending -= 1
        }
        if (img != null) state.images += img
        else android.widget.Toast.makeText(context, R.string.file_import_failed, android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** Copies a picked/shared document into the agent's home and adds it as a file chip. */
suspend fun addFile(context: Context, state: ComposerState, uri: Uri) {
    if (context.contentResolver.getType(uri)?.startsWith("image/") == true &&
        withContext(Dispatchers.IO) { io.github.jackwener.dsh.core.privacy.PrivacyRepository.screenMaskingEnabled(context) }) {
        addImages(context, state, listOf(uri))
        return
    }
    state.pending += 1
    val f = try {
        withContext(Dispatchers.IO) {
            runCatching {
                val repository = dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext,
                    io.github.jackwener.dsh.core.workspace.WorkspaceEntryPoint::class.java).workspaces()
                require(state.sessionId.isNotBlank()) { "请选择一个对话后导入文件" }
                val directory = state.resolveWorkspace?.invoke() ?: File(repository.ensure(state.sessionId).rootPath)
                val imported = io.github.jackwener.dsh.core.workspace.WorkspaceFiles.importUri(context, directory, uri, "attachments")
                FileAttachment(imported.name, File(directory, imported.relativePath).path, imported.size)
            }.getOrNull()
        }
    } finally { state.pending -= 1 }
    if (f != null) state.files += f
    else android.widget.Toast.makeText(context, R.string.file_import_failed, android.widget.Toast.LENGTH_SHORT).show()
}

internal suspend fun loadImage(context: Context, uri: Uri): ImageAttachment? = withContext(Dispatchers.IO) {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    if (opts.outWidth <= 0 || opts.outHeight <= 0) return@withContext null
    var sample = 1
    while (maxOf(opts.outWidth, opts.outHeight) / sample > COMPOSER_IMAGE_MAX_EDGE) sample *= 2
    val bmp = context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return@withContext null
    protectImage(context, bmp)
}

internal class PrivacyScanException(cause: Throwable) : IOException("Local image privacy scan failed", cause)

internal suspend fun protectImage(context: Context, bitmap: Bitmap): ImageAttachment {
    val config = io.github.jackwener.dsh.core.privacy.PrivacyRepository.imageConfig(context)
        ?: return encodeImage(bitmap)
    val lines = try { io.github.jackwener.dsh.core.capability.ScreenOcr().read(bitmap) }
    catch (failure: CancellationException) { throw failure }
    catch (failure: Exception) { throw PrivacyScanException(failure) }
    return try {
        val protected = io.github.jackwener.dsh.core.privacy.PrivacyRepository.maskScreen(context, bitmap, lines, config)
        encodeImage(protected).copy(privacyChecked = true)
    }
    catch (failure: CancellationException) { throw failure }
    catch (failure: Exception) { throw PrivacyScanException(failure) }
}

/** Recheck restored or already attached photos before allowing a send. Never recover an original on toggle-off. */
@Composable
internal fun draftImagesReady(draft: ComposerState, showProgress: Boolean = true): Boolean {
    if (!io.github.jackwener.dsh.BuildConfig.HAS_MAGPIE || draft.images.isEmpty()) return true
    val vm: io.github.jackwener.dsh.feature.settings.PrivacySettingsViewModel = hiltViewModel()
    val privacy by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val config = privacy.config
    androidx.compose.runtime.LaunchedEffect(vm) { if (vm.state.value.config == null) vm.refresh() }
    if (config == null || privacy.failure != null || privacy.busy) return false
    if (!config.enabled || !config.imageEnabled) return true
    // Advance one attachment per effect. Removing or replacing it invalidates only this scan.
    val old = draft.images.firstOrNull { !it.privacyChecked } ?: return true
    var failed by remember(draft, old, config) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(draft, old, config) {
        try {
            val next = withContext(Dispatchers.Default) {
                val bytes = Base64.decode(old.base64, Base64.NO_WRAP)
                val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                protectImage(context, bitmap).also { check(it.privacyChecked) }
            }
            val index = draft.images.indexOfFirst { it === old }
            if (index >= 0) draft.images[index] = next
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    if (failed || showProgress) Text(stringResource(if (failed) R.string.privacy_image_blocked else R.string.privacy_image_processing),
        Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = DshType.xxs12,
        color = if (failed) Dsh.colors.error else Dsh.colors.labelSecondary)
    return false
}

private class JpegBuffer : ByteArrayOutputStream() {
    fun base64(): String = Base64.encodeToString(buf, 0, count, Base64.NO_WRAP)
}

internal fun encodeImage(bmp: Bitmap): ImageAttachment {
    val out = JpegBuffer()
    check(bmp.compress(Bitmap.CompressFormat.JPEG, 85, out))
    val thumbScale = 256f / maxOf(bmp.width, bmp.height)
    val thumb = if (thumbScale < 1f) Bitmap.createScaledBitmap(
        bmp, (bmp.width * thumbScale).toInt().coerceAtLeast(1), (bmp.height * thumbScale).toInt().coerceAtLeast(1), true,
    ) else bmp
    return ImageAttachment("image/jpeg", out.base64(), thumb)
}

/** Adds an in-memory image. [canAttach] is checked just before committing to the draft. */
suspend fun addBitmap(context: Context, state: ComposerState, bmp: Bitmap, canAttach: () -> Boolean = { true }): Boolean {
    if (state.images.size + state.pending >= MAX_IMAGES) return false
    state.pending += 1
    try {
        val img = withContext(Dispatchers.Default) {
            val scale = COMPOSER_IMAGE_MAX_EDGE.toFloat() / maxOf(bmp.width, bmp.height)
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
            protectImage(context, scaled)
        }
        if (!canAttach()) return false
        state.images += img
        return true
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: PrivacyScanException) {
        android.widget.Toast.makeText(context, R.string.privacy_image_scan_failed, android.widget.Toast.LENGTH_LONG).show()
        return false
    } catch (_: Exception) {
        return false
    } finally {
        state.pending -= 1
    }
}

/** Swallows taps until [settled] (see [rememberSettled]) so a card that just slid into place can't be hit by accident. */
fun Modifier.ignoreTapsUntil(settled: () -> Boolean): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            if (!settled()) e.changes.forEach { it.consume() }
        }
    }
}

/** The draft of [sessionId] outside composition (e.g. the quick panel filling in shared content). */
fun draftFor(sessionId: String): ComposerState = Drafts.of(sessionId)
