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

internal data class ThemeOffer(val skin: Skin, val image: JsonObject?, val copyId: String = skin.id, val file: String? = null)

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
                        val requested = patch["imageFile"]?.jsonPrimitive?.content
                        if (requested != null) require(patch["wall"] == JsonPrimitive("photo") && requested.isNotBlank())
                        val skin = base.mergeStyle(JsonObject(patch - "imageFile"), user.seq)
                        require(book.hasFace(skin.face))
                        val incoming = if (patch["wall"] == JsonPrimitive("photo")) user.attachments.firstOrNull {
                            it["type"] == JsonPrimitive("image")
                        } else null
                        val file = if (skin.wall == "photo") requested ?: prior?.file?.takeIf { incoming == null && skin.photo.isEmpty() } else null
                        val image = if (skin.wall == "photo" && file == null) incoming ?: prior?.image?.takeIf { skin.photo.isEmpty() } else null
                        require(skin.wall != "photo" || image != null || file != null || skin.photo.isNotEmpty())
                        // A new attachment supersedes the installed photo even before first applying this revision.
                        ThemeOffer(if (image != null || file != null) skin.copy(photo = "") else skin, image, copyId, file)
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
private fun Skin.replyName() = name.ifBlank {
    stringResource(when (id) {
        "dusk" -> R.string.skin_dusk
        "night" -> R.string.skin_night
        "meadow" -> R.string.skin_meadow
        "lake" -> R.string.skin_lake
        else -> R.string.skin_glow
    })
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
                Text(stringResource(R.string.skin_trying, preview.skin.replyName()), Modifier.weight(1f),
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
private fun ApplySkinButton(preview: SkinTrial, label: Int, enabled: Boolean = true, variant: BtnVariant = BtnVariant.Primary, beforeApply: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feedback = rememberFeedback()
    val trial = LocalSkinTrial.current
    var busy by remember(preview) { mutableStateOf(false) }
    DButton(stringResource(label), {
        beforeApply()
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
internal fun ThemeReplyCard(offer: ThemeOffer, saved: Skin?, artifacts: WorkspaceArtifacts? = null) {
    val context = LocalContext.current
    val trial = LocalSkinTrial.current
    val book = LocalThemeLibrary.current
    val alternatives = listOf("dusk", "night", "meadow").filterNot { it == offer.skin.wall }.take(2)
    val designs = listOf(offer.skin) + alternatives.map { book?.get(it) ?: themePresets.getValue(it) }
    var index by remember(offer.skin.id, offer.skin.revision) { mutableIntStateOf(0) }
    val skin = designs[index]
    val expected = if (index == 0) saved else skin
    val applied = book?.current == skin
    var previous by remember(offer.skin.id) { mutableStateOf<Skin?>(null) }
    val trying = trial.value?.skin == skin
    val stale = saved != null && saved.revision > offer.skin.revision
    var failed by remember(offer) { mutableStateOf(false) }
    var bitmap by remember(offer) { mutableStateOf<Bitmap?>(null) }
    val needsImage = offer.image != null || offer.file != null
    LaunchedEffect(offer, stale, artifacts, artifacts?.fileRevision) {
        if (!stale && offer.file != null) {
            bitmap = withContext(Dispatchers.IO) {
                runCatching { workspacePreviewBitmap(checkNotNull(artifacts), offer.file) }.getOrNull()
            }
            failed = bitmap == null
        }
        if (!stale) offer.image?.let { block ->
            bitmap = withContext(Dispatchers.IO) { runCatching { sentImage(context.filesDir, block, true, 1800) }.getOrNull() }
            failed = bitmap == null
        }
    }
    CardSurface(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (stale) {
            Text(stringResource(R.string.skin_stale), color = Dsh.colors.labelSecondary)
            return@CardSurface
        }
        fun preview(i: Int) = if (i == 0) SkinTrial(offer.skin, saved, bitmap) else SkinTrial(designs[i], designs[i], null)
        val ready = index != 0 || !needsImage || bitmap != null
        val target = preview(index)
        SkinPreview(skin, target.image, Modifier.fillMaxWidth().heightIn(min = 195.dp))
        if (index == 0 && failed) Text(stringResource(R.string.skin_failed), color = Dsh.colors.error)
        ChoiceStrip(designs.map { it.replyName() }, index, Modifier.fillMaxWidth(), compact = true,
            showLabels = true, icon = { i, _ ->
                Box(Modifier.size(10.dp).background(designs[i].accent.skinColor(), CircleShape))
            }) { i ->
            if (trying) trial.value = if (i == 0 && needsImage && bitmap == null) null else preview(i)
            index = i
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (index == 0 && saved != null && saved != skin && offer.copyId != skin.id) {
                val name = if (skin.name == saved.name) stringResource(R.string.skin_copy, skin.name).take(48) else skin.name
                ApplySkinButton(SkinTrial(skin.copy(id = offer.copyId, name = name), null, bitmap),
                    R.string.skin_save_as, ready, BtnVariant.Ghost)
            }
            when {
                trying -> Text(stringResource(R.string.skin_trying, skin.replyName()), style = DshType.s14m, color = Dsh.colors.labelSecondary)
                applied -> {
                    Text(stringResource(R.string.skin_saved), Modifier.align(Alignment.CenterVertically),
                        style = DshType.s14m, color = Dsh.colors.positiveInk)
                    previous?.takeIf { it.id != skin.id && (it.id in themePresets || book.personal[it.id] == it) }?.let {
                        ApplySkinButton(SkinTrial(it, it, null), R.string.skin_restore_previous, variant = BtnVariant.Ghost)
                    }
                }
                else -> {
                    PromptButton(stringResource(R.string.skin_try), ready) {
                        previous = book?.current
                        trial.value = target
                    }
                    ApplySkinButton(target, when {
                        expected == null -> R.string.skin_add
                        expected == skin -> R.string.skin_apply
                        else -> R.string.skin_update
                    }, ready, BtnVariant.Info) { previous = book?.current }
                }
            }
        }
    }
}
