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
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.util.UUID

internal const val THEME_TAG = "[sugardot-theme]"

/** Only presentation fields. The engine never supplies identities, filenames or attachment references. */
@Serializable
private data class StylePatch(
    val name: String? = null, val fresh: Boolean = false, val mode: String? = null,
    val wall: String? = null, val accent: String? = null, val bubble: String? = null, val base: String? = null,
    val opacity: Int? = null, val blur: Int? = null, val position: Int? = null, val radius: Int? = null,
    val boxed: Boolean? = null, val face: String? = null, val size: Int? = null, val leading: Int? = null,
    val corner: Int? = null,
) {
    fun merge(s: Skin, seq: Long): Skin = s.copy(
        name = (name ?: s.name).trim().also { require(it.isNotEmpty()) }, revision = seq,
        mode = when (mode) {
            null -> s.mode
            "auto" -> ThemeMode.System
            "dark" -> ThemeMode.Dark
            "light" -> ThemeMode.Light
            else -> error("mode")
        },
        wall = wall ?: s.wall, accent = accent ?: s.accent, bubble = bubble ?: s.bubble, base = base ?: s.base,
        opacity = opacity ?: s.opacity, blur = blur ?: s.blur, position = position ?: s.position,
        radius = radius ?: s.radius, boxed = boxed ?: s.boxed, face = face ?: s.face, size = size ?: s.size,
        leading = leading ?: s.leading, corner = corner ?: s.corner,
        photo = if (wall != null && wall != "photo") "" else s.photo,
    )
}

internal data class ThemeOffer(val skin: Skin, val image: JsonObject?)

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
                    val patch = Json.decodeFromString<StylePatch>(line.removePrefix(THEME_TAG).trim())
                    val prior = previous.takeUnless { patch.fresh }
                    val source = listOf(session, turn.key, user.seq, user.time).joinToString("\u0000")
                    val id = prior?.skin?.id ?: "chat-" + UUID.nameUUIDFromBytes(source.toByteArray())
                    val saved = book.personal[id]
                    val base = when {
                        saved != null && saved.revision >= (prior?.skin?.revision ?: -1) -> saved
                        else -> prior?.skin ?: Skin(id = id)
                    }
                    if (saved != null && saved.revision == user.seq) ThemeOffer(saved, null)
                    else {
                        val skin = patch.merge(base, user.seq)
                        val incoming = if (patch.wall == "photo") user.attachments.firstOrNull {
                            it["type"] == JsonPrimitive("image")
                        } else null
                        val image = if (skin.wall == "photo") incoming ?: prior?.image?.takeIf { skin.photo.isEmpty() } else null
                        require(skin.wall != "photo" || image != null || skin.photo.isNotEmpty())
                        // A new attachment supersedes the installed photo even before first applying this revision.
                        ThemeOffer(if (image != null) skin.copy(photo = "") else skin, image)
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
internal fun ThemeReplyCard(offer: ThemeOffer, saved: Skin?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val skin = offer.skin
    val stale = saved != null && saved.revision > skin.revision
    var busy by remember(offer) { mutableStateOf(false) }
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
            SkinPreview(skin, bitmap, Modifier.fillMaxWidth().heightIn(min = 195.dp, max = 280.dp))
            if (failed) Text(stringResource(R.string.skin_failed), Modifier.padding(12.dp))
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(skin.name, style = DshType.base16m)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        listOf(skin.accent, skin.bubble, skin.base).forEach { Box(Modifier.size(15.dp).background(it.skinColor(), CircleShape)) }
                        Text("  " + skin.size + " · " + stringResource(if (skin.boxed) R.string.skin_boxed else R.string.skin_single),
                            color = Dsh.colors.labelSecondary, style = DshType.xs13)
                    }
                }
                val applied = saved == skin && LocalSkin.current == skin
                Button({
                    busy = true
                    scope.launch {
                        context.saveSkin(skin, saved, bitmap)
                        busy = false
                    }
                }, enabled = !busy && !applied && (offer.image == null || bitmap != null)) {
                    Text(stringResource(when {
                        applied -> R.string.skin_saved
                        saved == null -> R.string.skin_add
                        saved == skin -> R.string.skin_apply
                        else -> R.string.skin_update
                    }))
                }
            }
        }
    }
}
