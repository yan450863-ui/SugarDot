package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.graphics.Color

/** Glass colors for the mascot: crown tint, three body stops, and a reflected glint. */
internal enum class SugarMascotPalette(
    val top: Color,
    val light: Color,
    val middle: Color,
    val deep: Color,
    val glint: Color,
) {
    // Preserve the lime facet, cyan-blue body, and lilac reflection from sugar_mascot.xml.
    LimeCyan(
        top = Color(0xFFC9FFB9),
        light = Color(0xFF5BE6FF),
        middle = Color(0xFF2BB8FF),
        deep = Color(0xFF1366FF),
        glint = Color(0xFFC5B4FF),
    ),
    Amethyst(
        top = Color(0xFFF1E8FF),
        light = Color(0xFFD2B6FF),
        middle = Color(0xFFA178FF),
        deep = Color(0xFF633ADC),
        glint = Color(0xFFB7DDFF),
    ),
    HoneyAmber(
        top = Color(0xFFFFF7C4),
        light = Color(0xFFFFE68A),
        middle = Color(0xFFF9B742),
        deep = Color(0xFFC26A12),
        glint = Color(0xFFFFDAB8),
    ),
    CoralPeach(
        top = Color(0xFFFFE4CA),
        light = Color(0xFFFFC0A6),
        middle = Color(0xFFFF826D),
        deep = Color(0xFFD83F41),
        glint = Color(0xFFFFCCEB),
    ),
    MintJade(
        top = Color(0xFFDEFFE9),
        light = Color(0xFF9CF7C6),
        middle = Color(0xFF34CE92),
        deep = Color(0xFF078566),
        glint = Color(0xFFB9FFF4),
    ),
    FrostSlate(
        top = Color(0xFFF0F6FF),
        light = Color(0xFFC9D5E7),
        middle = Color(0xFF8C9BB6),
        deep = Color(0xFF4C5976),
        glint = Color(0xFFDBEBFF),
    ),
    Raspberry(
        top = Color(0xFFFFE4F4),
        light = Color(0xFFFFADE2),
        middle = Color(0xFFEB60B4),
        deep = Color(0xFFAA237A),
        glint = Color(0xFFE8CEFF),
    ),
    OceanBlue(
        top = Color(0xFFDBF3FF),
        light = Color(0xFF7BCEFF),
        middle = Color(0xFF2B8EF6),
        deep = Color(0xFF174BC8),
        glint = Color(0xFFADCCFF),
    ),
}
