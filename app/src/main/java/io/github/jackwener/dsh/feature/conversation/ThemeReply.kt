package io.github.jackwener.dsh.feature.conversation

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.UUID

internal const val THEME_TAG = "[sugardot-theme]"

internal data class ThemeOffer(val skin: Skin, val image: JsonObject?, val copyId: String = skin.id)

// Reconstruct from prior successful replies in this session only, including uninstalled drafts.
internal fun themeOffer(session: String, turns: List<Turn>, target: Turn, book: ThemeLibrary): ThemeOffer? {
    if (session.isBlank() || book.recovered) return null
    var previous: ThemeOffer? = null
    for (turn in turns) {
        val reply = turn.reply
        val user = turn.user
        val isTarget = turn.key == target.key
        if (user != null && reply != null && !reply.interrupted && !reply.streaming && turn.status == TurnStatus.Completed) {
            val line = reply.text.takeLast(2049).trimEnd().substringAfterLast('\n')
            if (line.startsWith(THEME_TAG) && line.length <= 2048) {
                val offer = runCatching {
                    val patch = Json.parseToJsonElement(line.removePrefix(THEME_TAG)).jsonObject
                    val fresh = patch["fresh"]?.jsonPrimitive?.also { require(!it.isString) }?.boolean ?: false
                    val prior = previous.takeUnless { fresh }
                    val source = listOf(session, turn.key, user.seq, user.time).joinToString("\u0000")
                    val copyId = "chat-" + UUID.nameUUIDFromBytes(source.toByteArray())
                    val id = if (copyId in book.personal || prior == null) copyId else prior.skin.id
                    val saved = book.personal[id]
                    val base = when {
                        saved != null && saved.revision >= (prior?.skin?.revision ?: -1) -> saved
                        prior != null -> prior.skin
                        fresh -> Skin(id = id)
                        else -> book.current.copy(id = id, revision = -1)
                    }
                    if (saved != null && saved.revision == user.seq) ThemeOffer(saved, null)
                    else {
                        val skin = base.mergeStyle(patch, user.seq)
                        require(book.hasFace(skin.face))
                        val incoming = if (patch["wall"] == JsonPrimitive("photo")) user.attachments.firstOrNull {
                            it["type"] == JsonPrimitive("image")
                        } else null
                        val image = if (skin.wall == "photo") incoming ?: prior?.image?.takeIf { skin.photo.isEmpty() } else null
                        require(skin.wall != "photo" || image != null || skin.photo.isNotEmpty())
                        // A new attachment supersedes the installed photo even before first applying this revision.
                        ThemeOffer(if (image != null) skin.copy(photo = "") else skin, image, copyId)
                    }
                }.getOrNull()
                if (isTarget) return offer
                if (offer != null) previous = offer
            }
        }
        if (isTarget) break
    }
    return null
}

@Composable
internal fun ThemeTrialBar() {
    val trial = LocalSkinTrial.current
    val feedback = rememberFeedback()
    val undone = stringResource(R.string.settings_undo_ok)
    DisposableEffect(trial) { onDispose { trial.value = null } }
    androidx.compose.animation.AnimatedVisibility(trial.value != null) {
        val preview = trial.value ?: return@AnimatedVisibility
        Surface(Modifier.padding(horizontal = 12.dp), shape = LocalSkin.current.cardShape, color = Dsh.colors.bgLayer1) {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.skin_trying, preview.skin.name), Modifier.weight(1f),
                    style = DshType.s14m, maxLines = 1, overflow = TextOverflow.Ellipsis)
                DButton(stringResource(R.string.skin_undo), {
                    trial.value = null
                    feedback.show(undone)
                }, variant = BtnVariant.Ghost)
                ApplySkinButton(preview, if (preview.saved != null && preview.saved != preview.skin)
                    R.string.skin_update else R.string.skin_apply)
            }
        }
    }
}

@Composable
private fun ApplySkinButton(preview: SkinTrial, label: Int, enabled: Boolean = true, variant: BtnVariant = BtnVariant.Primary) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = rememberFeedback()
    val trial = LocalSkinTrial.current
    var busy by remember(preview) { mutableStateOf(false) }
    DButton(stringResource(label), {
        busy = true
        scope.launch {
            if (context.saveSkin(preview.skin, preview.saved, preview.image, feedback)) {
                trial.value = null
                feedback.show(context.getString(R.string.skin_saved))
            }
            busy = false
        }
    }, variant = variant, enabled = enabled && !busy)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemeReplyCard(offer: ThemeOffer, saved: Skin?) {
    val context = LocalContext.current
    val trial = LocalSkinTrial.current
    val skin = offer.skin
    val applied = saved == skin && LocalThemeLibrary.current?.current == skin
    val trying = trial.value?.skin == skin
    val stale = saved != null && saved.revision > skin.revision
    var failed by remember(offer) { mutableStateOf(false) }
    var bitmap by remember(offer) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(offer, stale) {
        if (!stale) offer.image?.let { block ->
            bitmap = withContext(Dispatchers.IO) { runCatching { sentImage(context.filesDir, block, true, 1800) }.getOrNull() }
            failed = bitmap == null
        }
    }
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp), shape = LocalSkin.current.cardShape,
        colors = CardDefaults.cardColors(containerColor = Dsh.colors.bgLayer1, contentColor = Dsh.colors.labelPrimary)) {
        if (stale) Text(stringResource(R.string.skin_stale), Modifier.padding(12.dp)) else {
            SkinPreview(skin, bitmap, Modifier.fillMaxWidth().heightIn(min = 195.dp))
            if (failed) Text(stringResource(R.string.skin_failed), Modifier.padding(12.dp))
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(skin.name, Modifier.weight(1f), style = DshType.base16m, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    listOf(skin.accent, skin.bubble, skin.base).forEach { Box(Modifier.size(15.dp).background(it.skinColor(), CircleShape)) }
                }
                val ready = offer.image == null || bitmap != null
                val preview = SkinTrial(skin, saved, bitmap)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (saved != null && saved != skin && offer.copyId != skin.id) {
                        val name = if (skin.name == saved.name) stringResource(R.string.skin_copy, skin.name).take(48) else skin.name
                        ApplySkinButton(SkinTrial(skin.copy(id = offer.copyId, name = name), null, bitmap),
                            R.string.skin_save_as, ready, BtnVariant.Ghost)
                    }
                    if (!applied && !trying) DButton(stringResource(R.string.skin_try), {
                        trial.value = preview
                    }, variant = BtnVariant.Outline, enabled = ready)
                    if (!trying) ApplySkinButton(preview, when {
                        applied -> R.string.skin_saved
                        saved == null -> R.string.skin_add
                        saved == skin -> R.string.skin_apply
                        else -> R.string.skin_update
                    }, ready && !applied)
                }
            }
        }
    }
}
