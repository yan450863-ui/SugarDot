package io.github.jackwener.dsh.core.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

internal val themeWalls = listOf("glow", "plain", "meadow", "lake", "dusk", "night", "coast", "photo")
internal val themeFaces = listOf("system", "serif", "mono")
internal val themeHex = Regex("#[a-fA-F0-9]{6}")

@Serializable
internal data class Skin(
    val revision: Long = -1,
    val id: String = "glow", val name: String = "", val mode: ThemeMode = ThemeMode.System,
    val wall: String = "glow", val accent: String = "#425edd", val bubble: String = "#303e57",
    val base: String = "#e9e3fb", val opacity: Int = 62, val blur: Int = 0, val position: Int = 50,
    val radius: Int = 20, val boxed: Boolean = false, val face: String = "system",
    val size: Int = 16, val leading: Int = 165, val corner: Int = 26, val photo: String = "",
) {
    init {
        require(name.length <= 48 && name.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' })
        require(wall in themeWalls && face in themeFaces && listOf(accent, bubble, base).all(themeHex::matches))
        require(opacity in 0..100 && blur in 0..24 && position in 0..100 && radius in 0..28)
        require(size in 13..22 && leading in 130..210 && corner in 0..28)
        require(photo.isEmpty() || UUID.fromString(photo).toString() == photo)
    }
}

internal val themePresets = listOf(
    Skin(),
    Skin(id = "meadow", wall = "meadow", accent = "#29704b", bubble = "#2a6146", base = "#deefd7", opacity = 82, boxed = true),
    Skin(id = "lake", wall = "lake", accent = "#226099", bubble = "#244b70", base = "#d9edfa", opacity = 76, boxed = true, radius = 16),
    Skin(id = "dusk", wall = "dusk", accent = "#b44669", bubble = "#9c4867", base = "#ffe5db", opacity = 73, boxed = true, radius = 25),
    Skin(id = "night", mode = ThemeMode.Dark, wall = "night", accent = "#bca9ff", bubble = "#544699", base = "#211944", opacity = 83, boxed = true, radius = 17),
).associateBy { it.id }

@Serializable
internal data class ThemeLibrary(
    @kotlinx.serialization.Transient val recovered: Boolean = false,
    val active: String = "glow",
    val modes: Map<String, ThemeMode> = emptyMap(),
    val personal: Map<String, Skin> = emptyMap(),
) {
    fun get(id: String): Skin = personal[id] ?: themePresets.getValue(id).let { it.copy(mode = modes[id] ?: it.mode) }
    val current get() = get(active)

    fun applied(skin: Skin): ThemeLibrary {
        check(!recovered)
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
