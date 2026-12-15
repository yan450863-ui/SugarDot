package io.github.jackwener.dsh.feature.conversation

import android.content.SharedPreferences
import io.github.jackwener.dsh.R
import kotlin.random.Random

internal enum class BuddyRole(val label: Int, val palette: SugarMascotPalette) {
    Violet(R.string.buddy_violet, SugarMascotPalette.Amethyst),
    Mint(R.string.buddy_mint, SugarMascotPalette.MintJade),
    Mango(R.string.buddy_mango, SugarMascotPalette.HoneyAmber),
    Peach(R.string.buddy_peach, SugarMascotPalette.CoralPeach),
    Lime(R.string.buddy_lime, SugarMascotPalette.LimeCyan),
    Mist(R.string.buddy_mist, SugarMascotPalette.FrostSlate),
    Berry(R.string.buddy_berry, SugarMascotPalette.Raspberry),
    Ocean(R.string.buddy_ocean, SugarMascotPalette.OceanBlue),
}

internal enum class BuddyHat(val label: Int) {
    None(R.string.buddy_none), Sprout(R.string.buddy_sprout), Bow(R.string.buddy_bow),
    Crown(R.string.buddy_crown), Ears(R.string.buddy_ears), Flower(R.string.buddy_flower),
}

internal enum class BuddyFace(val label: Int) {
    Plain(R.string.buddy_none), Glasses(R.string.buddy_glasses), Blush(R.string.buddy_blush),
    Stars(R.string.buddy_stars), Shades(R.string.buddy_shades),
}

internal data class BuddyStyle(val role: BuddyRole, val hat: BuddyHat, val face: BuddyFace) {
    fun encode() = "v1/${role.name}/${hat.name}/${face.name}"

    companion object {
        const val PREFERENCES = "sugardot-buddies"
        const val FAVORITE = "favorite"

        fun decode(value: String?): BuddyStyle? {
            val fields = value?.split('/') ?: return null
            if (fields.size != 4 || fields[0] != "v1") return null
            return BuddyStyle(
                BuddyRole.entries.find { it.name == fields[1] } ?: return null,
                BuddyHat.entries.find { it.name == fields[2] } ?: return null,
                BuddyFace.entries.find { it.name == fields[3] } ?: return null,
            )
        }

        fun random(random: Random, used: Collection<BuddyStyle>): BuddyStyle {
            val available = BuddyRole.entries - used.map { it.role }.toSet()
            val role = available.ifEmpty { BuddyRole.entries }.random(random)
            val options = BuddyHat.entries.flatMap { hat -> BuddyFace.entries.map { face -> BuddyStyle(role, hat, face) } }
            return (options - used.toSet()).ifEmpty { options }.random(random)
        }
    }
}

internal fun SharedPreferences.buddyStyle(key: String) = BuddyStyle.decode(getString(key, null))

internal fun assignBuddies(ids: List<String>, favorite: BuddyStyle?, saved: (String) -> BuddyStyle?): Map<String, BuddyStyle> {
    val result = mutableMapOf<String, BuddyStyle>()
    for (id in ids) saved(id)?.let { result[id] = it }
    for (id in ids) {
        if (id in result) continue
        result[id] = favorite?.takeIf { id == ids.first() && it !in result.values }
            ?: BuddyStyle.random(Random(id.hashCode()), result.values)
    }
    return result
}
