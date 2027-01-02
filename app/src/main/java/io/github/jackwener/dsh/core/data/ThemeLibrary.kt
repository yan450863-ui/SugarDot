package io.github.jackwener.dsh.core.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.util.UUID

internal val themeWalls = listOf("glow", "plain", "meadow", "lake", "dusk", "night", "coast", "photo")
internal val themeFaces = listOf("system", "serif", "mono")
internal val installedFace = Regex("font-[a-f0-9]{32}")
internal val chatLayouts = listOf("chat", "reading", "reverse")
internal val barStyles = listOf("capsule", "plain", "wide")
internal val inputStyles = listOf("standard", "floating", "docked")
internal val iconSlots = listOf("model", "usage", "extensions", "permissions", "theme", "add", "send")
internal val fillSlots = setOf("user", "reply", "card")
internal fun imageEdge(slot: String) = if (slot in fillSlots) 960 else 144
internal val themeHex = Regex("#[a-fA-F0-9]{6}")
@Serializable
internal data class SkinFrame(
    val corners: List<Int>? = null,
    val stroke: Int? = null,
    val strokeColor: String = "",
    val padding: Int? = null,
    val imageAlpha: Int = 35,
) {
    init {
        require(corners == null || corners.size == 4 && corners.all { it in 0..28 })
        require(stroke == null || stroke in 0..4)
        require(strokeColor.isEmpty() || themeHex.matches(strokeColor))
        require(padding == null || padding in 0..24)
        require(imageAlpha in 0..100)
    }

    fun strokeWidth(hasBorder: Boolean) = stroke ?: if (hasBorder || strokeColor.isNotEmpty()) 1 else 0
}

private val frameFields = mapOf("userFrame" to "radius", "replyFrame" to "replyRadius", "cardFrame" to "corner")
private val styleFields = frameFields.keys + setOf(
    "wall", "accent", "bubble", "base", "opacity", "blur", "position", "radius", "boxed", "face", "size",
    "leading", "corner", "layout", "header", "input", "timeline", "userBox", "margin", "gap", "userWidth",
    "replyWidth", "replyFill", "userInk", "replyInk", "userAlpha", "replyAlpha", "replyRadius", "weight",
    "tracking", "paragraph", "inputAlpha", "inputRadius", "controlRadius", "headerFill", "inputFill", "gradientEnd", "wallFill",
    "settingsFill", "cardFill", "iconTint", "iconStyle",
)

// Only visual values cross the model boundary. In particular, never expose the name or private photo key.
internal fun Skin.promptStyle() = buildJsonObject {
    Json.encodeToJsonElement(this@promptStyle).jsonObject.forEach { (k, v) ->
        if (k in styleFields && (k != "face" || face in themeFaces)) put(k, v)
    }
    if (mode != ThemeMode.System) put("mode", mode.name.lowercase())
}

internal fun Skin.mergeStyle(patch: JsonObject, seq: Long): Skin {
    val changes = patch - setOf("name", "mode", "fresh")
    require(changes.keys.all { it in styleFields })
    val title = (patch["name"]?.jsonPrimitive?.also { require(it.isString) }?.content ?: name).trim()
    require(title.isNotEmpty())
    val nextMode = when (patch["mode"]?.jsonPrimitive?.content) {
        null -> mode
        "auto" -> ThemeMode.System
        "light" -> ThemeMode.Light
        "dark" -> ThemeMode.Dark
        else -> error("mode")
    }
    val current = Json.encodeToJsonElement(this).jsonObject
    val merged = (current + changes).toMutableMap().apply {
        for ((field, radius) in frameFields) {
            if (field !in changes && radius !in changes) continue
            val frame = current[field]?.jsonObject.orEmpty().toMutableMap()
            if (radius in changes) frame.remove("corners")
            frame.putAll(changes[field]?.jsonObject.orEmpty())
            put(field, JsonObject(frame))
        }
    }
    val next = Json.decodeFromJsonElement<Skin>(JsonObject(merged))
    return next.copy(name = title, revision = seq, mode = nextMode, photo = if (next.wall == "photo") photo else "")
}

@Serializable
internal data class Skin(
    val revision: Long = -1,
    val id: String = "glow", val name: String = "", val mode: ThemeMode = ThemeMode.System,
    val wall: String = "glow", val accent: String = "#425edd", val bubble: String = "#303e57",
    val base: String = "#e9e3fb", val opacity: Int = 62, val blur: Int = 0, val position: Int = 50,
    val radius: Int = 20, val boxed: Boolean = false, val face: String = "system",
    val size: Int = 16, val leading: Int = 165, val corner: Int? = null, val photo: String = "",
    val layout: String = "chat", val header: String = "capsule", val input: String = "standard",
    val timeline: Boolean = false, val userBox: Boolean = true,
    val margin: Int = 16, val gap: Int = 8, val userWidth: Int = 82, val replyWidth: Int = 100,
    val replyFill: String = "", val userInk: String = "", val replyInk: String = "",
    val userAlpha: Int = 100, val replyAlpha: Int = 94, val replyRadius: Int? = null,
    val weight: Int = 400, val tracking: Int = 0, val paragraph: Int = 5,
    val inputAlpha: Int = 100, val inputRadius: Int? = null, val controlRadius: Int? = null,
    val headerFill: String = "", val inputFill: String = "", val gradientEnd: String = "", val wallFill: String = "",
    val settingsFill: String = "", val cardFill: String = "", val iconTint: String = "", val iconStyle: String = "original",
    val userFrame: SkinFrame = SkinFrame(), val replyFrame: SkinFrame = SkinFrame(), val cardFrame: SkinFrame = SkinFrame(),
    @kotlinx.serialization.SerialName("iconImages") val images: Map<String, String> = emptyMap(),
) {
    init {
        require(name.length <= 48 && name.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' })
        require(wall in themeWalls && (face in themeFaces || installedFace.matches(face)))
        require(listOf(accent, bubble, base).all(themeHex::matches))
        require(opacity in 0..100 && blur in 0..24 && position in 0..100 && radius in 0..28)
        require(size in 13..22 && leading in 130..210 && (corner == null || corner in 0..28))
        require(layout in chatLayouts && header in barStyles && input in inputStyles)
        require(margin in 4..32 && gap in 0..28 && userWidth in 50..100 && replyWidth in 50..100)
        require(listOf(replyFill, userInk, replyInk, headerFill, inputFill, gradientEnd, wallFill, settingsFill, cardFill, iconTint)
            .all { it.isEmpty() || themeHex.matches(it) })
        require(iconStyle == "original" || iconStyle == "outline")
        require(images.all { (slot, id) -> (slot in iconSlots || slot in fillSlots) && UUID.fromString(id).toString() == id })
        require(userAlpha in 0..100 && replyAlpha in 0..100 && inputAlpha in 55..100)
        require((replyRadius ?: radius) in 0..28 && (inputRadius == null || inputRadius in 0..28) && (controlRadius ?: 16) in 0..28)
        require(weight in 300..800 && tracking in -1..4 && paragraph in 0..24)
        require(photo.isEmpty() || UUID.fromString(photo).toString() == photo)
    }

    val reading get() = layout == "reading"
    val imageWall get() = wall != "glow" && wall != "plain"
    val showUserBox get() = userBox && !reading
    val showReplyBox get() = boxed && !reading
}

internal val themePresets = listOf(
    Skin(),
    Skin(id = "meadow", wall = "meadow", accent = "#29704b", bubble = "#2a6146", base = "#deefd7", opacity = 82, boxed = true),
    Skin(id = "lake", wall = "lake", accent = "#226099", bubble = "#244b70", base = "#d9edfa", opacity = 76, boxed = true, radius = 16),
    Skin(id = "dusk", wall = "dusk", accent = "#b44669", bubble = "#9c4867", base = "#ffe5db", opacity = 73, boxed = true, radius = 25),
    Skin(id = "night", wall = "night", accent = "#bca9ff", bubble = "#544699", base = "#211944", opacity = 83, boxed = true, radius = 17),
).associateBy { it.id }

@Serializable
internal data class ThemeLibrary(
    @kotlinx.serialization.Transient val recovered: Boolean = false,
    val active: String = "glow",
    val modes: Map<String, ThemeMode> = emptyMap(),
    val personal: Map<String, Skin> = emptyMap(),
    val fonts: Map<String, String> = emptyMap(),
) {
    fun hasFace(face: String) = face in themeFaces || face in fonts
    fun get(id: String): Skin = personal[id] ?: themePresets.getValue(id).let { it.copy(mode = modes[id] ?: it.mode) }
    val current get() = get(active)

    fun applied(skin: Skin): ThemeLibrary {
        check(!recovered)
        require(hasFace(skin.face))
        require(skin.revision >= (personal[skin.id]?.revision ?: -1))
        if (skin.id in themePresets) {
            require(skin.copy(mode = get(skin.id).mode) == get(skin.id))
            return copy(active = skin.id, modes = modes + (skin.id to skin.mode))
        }
        require(skin.photo.isEmpty() || personal.values.none { it.id != skin.id && it.photo == skin.photo })
        require(skin.name.isNotBlank() && (skin.wall != "photo" || skin.photo.isNotEmpty()))
        return copy(active = skin.id, personal = personal + (skin.id to skin))
    }

    companion object {
        fun load(raw: String?, legacy: ThemeMode): ThemeLibrary {
            if (raw == null) return ThemeLibrary(modes = mapOf("glow" to legacy))
            // Recovery is display-only. Never commit the fallback over the original preferences.
            return runCatching {
                Json.decodeFromString<ThemeLibrary>(raw).also { book ->
                    require(book.personal.all { (id, draft) ->
                        id == draft.id && id !in themePresets && draft.name.isNotBlank() &&
                            (draft.wall != "photo" || draft.photo.isNotEmpty())
                    })
                    val photos = book.personal.values.map { it.photo }.filter { it.isNotEmpty() }
                    require(photos.distinct().size == photos.size)
                    require(book.modes.keys.all { it in themePresets })
                    book.current
                }
            }.getOrElse { ThemeLibrary(recovered = true, modes = mapOf("glow" to legacy)) }
        }
    }
}
