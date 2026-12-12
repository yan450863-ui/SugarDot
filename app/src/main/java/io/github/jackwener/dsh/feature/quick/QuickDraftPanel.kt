package io.github.jackwener.dsh.feature.quick

import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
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
internal fun ScreenDraftActions(onClick: (String?) -> Unit) {
    val translate = stringResource(R.string.quick_draft_translate_image)
    val extract = stringResource(R.string.quick_draft_extract_text)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DButton(stringResource(R.string.quick_draft_translate), { onClick(translate) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
        DButton(stringResource(R.string.quick_draft_extract), { onClick(extract) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
        DButton(stringResource(R.string.quick_draft_ask_screen), { onClick(null) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
    }
}

@Composable
internal fun QuickDraftPanel(draft: QuickDraft, model: String, acceptsImages: Boolean, sendEnabled: Boolean,
                             onSend: () -> Unit, onCancel: () -> Unit, onCapture: () -> Unit) {
    val colors = Dsh.colors
    var preview by remember(draft) { mutableStateOf<ImageAttachment?>(null) }
    val presets = when (draft.kind) {
        QuickDraftKind.Image -> listOf(R.string.quick_draft_translate to R.string.quick_draft_translate_image, R.string.quick_draft_extract to R.string.quick_draft_extract_text)
        QuickDraftKind.Pdf -> listOf(R.string.quick_draft_summary to R.string.quick_draft_summary_pdf, R.string.quick_draft_translate to R.string.quick_draft_translate_pdf)
        QuickDraftKind.Link -> listOf(R.string.quick_draft_summary to R.string.quick_draft_summary_link)
        null -> emptyList()
    }
    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.heightIn(max = 245.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (draft.composer.images.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                draft.composer.images.forEach { image ->
                    Image(image.thumb.asImageBitmap(), stringResource(R.string.quick_draft_image_preview),
                        Modifier.size(44.dp).pressable({ preview = image }, Radius.sm))
                    IconBtn(R.drawable.dsw_close_outline, { if (!draft.busy) draft.composer.images.remove(image) },
                        size = 36.dp, contentDescription = stringResource(R.string.remove_attachment))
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
                    DButton(stringResource(labelId), {
                        val previous = draft.preset
                        val existing = draft.composer.text
                        draft.composer.text = if (previous != null && existing.startsWith(previous)) text + existing.removePrefix(previous)
                            else if (existing.isNotBlank()) "$text\n\n$existing" else text
                        draft.preset = text
                    }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !draft.busy)
                }
                if (draft.isScreen) DButton(stringResource(R.string.quick_draft_reshoot), onCapture,
                    variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !draft.busy)
            }
            DInput(draft.composer.text, { if (!draft.busy) draft.composer.text = it }, Modifier.heightIn(max = 115.dp),
                placeholder = stringResource(R.string.quick_draft_question), singleLine = false)
            draft.error?.let { Text(stringResource(it), style = DshType.xxs12, color = colors.error) }
            if (draft.composer.images.isNotEmpty() && !acceptsImages) Text(stringResource(R.string.quick_draft_vision_required), style = DshType.xxs12, color = colors.error)
        }
        Text(stringResource(R.string.quick_draft_upload_model, modelLabel(model)), style = DshType.xxs12,
            color = colors.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            DButton(stringResource(R.string.cancel), onCancel, variant = BtnVariant.Ghost, enabled = !draft.busy)
            DButton(stringResource(if (draft.busy) R.string.quick_draft_preparing else R.string.quick_draft_send), onSend,
                enabled = !draft.busy && sendEnabled && draft.hasContent && (draft.composer.images.isEmpty() || acceptsImages))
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
