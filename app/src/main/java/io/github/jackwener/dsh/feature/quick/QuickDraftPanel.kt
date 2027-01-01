package io.github.jackwener.dsh.feature.quick

import androidx.compose.foundation.Image
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import io.github.jackwener.dsh.feature.conversation.loadImage
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.feature.conversation.ImageAttachment
import io.github.jackwener.dsh.feature.conversation.modelLabel

@Composable
internal fun ScreenDraftActions(onAsk: (() -> Unit)? = null, onClick: (String?) -> Unit) {
    val translate = stringResource(R.string.quick_draft_translate_image)
    val extract = stringResource(R.string.quick_draft_extract_text)
    val layout = if (onAsk != null) Modifier.wrapContentWidth().widthIn(max = 242.dp).fillMaxWidth().padding(top = 3.dp)
        else Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)
    Row(Modifier.fillMaxWidth().then(layout).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(if (onAsk != null) 8.dp else 6.dp)) {
        @Composable
        fun Action(label: Int, click: () -> Unit) {
            if (onAsk == null) {
                DButton(stringResource(label), click, variant = BtnVariant.Outline, size = BtnSize.Sm)
            } else {
                Text(stringResource(label), Modifier.weight(1f).pressable(click, CircleShape)
                    .background(Dsh.colors.bgModule, CircleShape).padding(horizontal = 4.dp, vertical = 6.dp),
                    color = Dsh.colors.labelSecondary, style = DshType.xxs12, textAlign = TextAlign.Center,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Action(R.string.quick_draft_translate) { onClick(translate) }
        if (onAsk != null) Action(R.string.float_ask, onAsk) else Action(R.string.quick_draft_extract) { onClick(extract) }
        Action(if (onAsk != null) R.string.screenshot else R.string.quick_draft_ask_screen) { onClick(null) }
    }
}

@Composable
internal fun QuickDraftPanel(draft: QuickDraft, model: String, acceptsImages: Boolean, sendEnabled: Boolean,
                             onSend: () -> Unit, onCancel: () -> Unit, onCapture: () -> Unit) {
    val colors = Dsh.colors
    val context = LocalContext.current
    val screen = if (draft.captureError == R.string.ball_screen_needs_a11y)
        io.github.jackwener.dsh.feature.settings.rememberScreenAccess() else null
    val scope = rememberCoroutineScope()
    val album = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && draft.isScreen && !draft.busy) scope.launch {
            draft.busy = true
            try {
                val image = loadImage(context, uri)
                if (image == null) draft.captureFailed(R.string.file_import_failed) else draft.replaceScreen(image)
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: io.github.jackwener.dsh.feature.conversation.PrivacyScanException) { draft.captureFailed(R.string.privacy_image_scan_failed) }
            catch (_: Exception) { draft.captureFailed(R.string.file_import_failed) }
            finally { draft.busy = false }
        }
    }
    var preview by remember(draft) { mutableStateOf<ImageAttachment?>(null) }
    val presets = when (draft.kind.takeUnless { draft.isScreen && draft.composer.images.isEmpty() }) {
        QuickDraftKind.Image -> listOf(R.string.quick_draft_translate to R.string.quick_draft_translate_image, R.string.quick_draft_extract to R.string.quick_draft_extract_text)
        QuickDraftKind.Pdf -> listOf(R.string.quick_draft_summary to R.string.quick_draft_summary_pdf, R.string.quick_draft_translate to R.string.quick_draft_translate_pdf)
        QuickDraftKind.Link -> listOf(R.string.quick_draft_summary to R.string.quick_draft_summary_link)
        null -> emptyList()
    }
    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f, fill = false).heightIn(max = 270.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (draft.composer.images.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                draft.composer.images.forEach { image ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(image.thumb.asImageBitmap(), stringResource(R.string.quick_draft_image_preview),
                            Modifier.size(80.dp).clip(Radius.md).background(colors.bgModule)
                                .pressable({ preview = image }, Radius.md, !draft.busy))
                        IconBtn(R.drawable.dsw_close_outline, { draft.removeImage(image) },
                            enabled = !draft.busy, size = 44.dp, contentDescription = stringResource(R.string.remove_attachment))
                    }
                }
            }
            draft.staged.forEach { file ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(file.name, Modifier.weight(1f), style = DshType.xs13, color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    IconBtn(R.drawable.dsw_close_outline, { if (!draft.busy) { file.discard(); draft.staged.remove(file) } },
                        size = 36.dp, contentDescription = stringResource(R.string.remove_attachment))
                }
            }
            if (presets.isNotEmpty() || draft.isScreen) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                presets.forEach { (labelId, textId) ->
                    val text = stringResource(textId)
                    DButton(stringResource(labelId), { draft.applyPreset(text) },
                        variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !draft.busy)
                }
                if (draft.isScreen) {
                    if (screen != null && screen.canOpen && !screen.connected) DButton(stringResource(R.string.screen_settings),
                        screen.open, size = BtnSize.Sm, enabled = !draft.busy)
                    DButton(stringResource(R.string.quick_draft_reshoot), onCapture,
                        variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !draft.busy)
                    if (draft.captureError != null || draft.composer.images.isEmpty()) DButton("从相册选择", {
                        runCatching { album.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                            .onFailure { draft.captureFailed(R.string.file_import_failed) }
                    }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !draft.busy)
                }
            }
            DInput(draft.composer.text, { if (!draft.busy) draft.composer.text = it }, Modifier.heightIn(max = 115.dp),
                placeholder = stringResource(R.string.quick_draft_question), singleLine = false, enabled = !draft.busy)
        }
        val error = draft.error
        val warning = when {
            draft.sendFailed -> "发送失败，草稿已保留。请检查目标会话后重试。"
            error != null -> stringResource(error)
            !draft.busy && !sendEnabled -> "请切换到空闲的本机会话。"
            else -> null
        }
        val captureError = draft.captureError
        val visionRequired = draft.composer.images.isNotEmpty() && !acceptsImages && error != R.string.quick_draft_vision_required
        if (warning != null || captureError != null || visionRequired) {
            Column(Modifier.heightIn(max = 112.dp).verticalScroll(rememberScrollState())
                .semantics { liveRegion = LiveRegionMode.Polite }) {
                if (warning != null) Text(warning, style = DshType.xxs12, color = colors.error)
                if (captureError != null) {
                    val message = when (captureError) {
                        R.string.ball_screen_needs_a11y -> screen?.state?.hint?.let { stringResource(it) }
                            ?: if (screen?.connected == true) "已连接，请重新截图。" else "请开启无障碍服务后重新截图，或从相册选择图片。"
                        else -> stringResource(captureError)
                    }
                    Text(if (draft.composer.images.isEmpty()) message else stringResource(R.string.quick_capture_previous, message),
                        style = DshType.xxs12, color = colors.error)
                }
                if (visionRequired) Text(stringResource(R.string.quick_draft_vision_required), style = DshType.xxs12, color = colors.error)
            }
        }
        val imagesReady = io.github.jackwener.dsh.feature.conversation.draftImagesReady(draft.composer)
        Text(stringResource(R.string.quick_draft_upload_model, modelLabel(model)), style = DshType.xxs12,
            color = colors.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            DButton(stringResource(R.string.cancel), onCancel, variant = BtnVariant.Ghost, enabled = !draft.busy)
            DButton(stringResource(if (draft.busy) R.string.quick_draft_preparing else R.string.quick_draft_send), onSend,
                enabled = imagesReady && sendEnabled && draft.canSend(acceptsImages))
        }
    }
    preview?.let { image ->
        DDialog({ preview = null }, stringResource(R.string.quick_draft_image_preview), {
            DButton(stringResource(R.string.close), { preview = null }, variant = BtnVariant.Ghost)
        }) {
            val full = remember(image) {
                runCatching {
                    val bytes = android.util.Base64.decode(image.base64, android.util.Base64.NO_WRAP)
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }.getOrNull() ?: image.thumb
            }
            Image(full.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 430.dp))
        }
    }
}
