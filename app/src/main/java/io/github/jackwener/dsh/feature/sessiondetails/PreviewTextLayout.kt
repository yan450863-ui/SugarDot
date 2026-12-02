package io.github.jackwener.dsh.feature.sessiondetails

import java.net.URI

private val treeBranch = Regex("^[\\s|│]*[├└┣┗+`]([─━-]{2,}|- )")
private val graphicLine = Regex("^[ |+_./\\\\=<>:;*#─━│┃┌┐└┘├┤┬┴┼╔╗╚╝═║]{3,}$")
private val graphicBorder = Regex("[+┌┐└┘╔╗╚╝][─━=-]{2,}[+┌┐└┘╔╗╚╝]")
private val spacedColumns = Regex("(?<=\\S)(?: {2,}| *\\t[ \\t]*)(?=\\S)")
private val indent = Regex("^(?: {4,}|\\t+)\\S")

internal fun prefersFixedPreviewLayout(text: String): Boolean {
    val lines = text.lineSequence().filter(String::isNotBlank).take(350).toList()
    if (lines.size < 2) return false
    if (lines.count { treeBranch.containsMatchIn(it) } >= 2) return true
    if (lines.count { graphicBorder.containsMatchIn(it) } >= 2) return true
    if (lines.size >= 3 && lines.count { line -> graphicLine.matches(line.trimEnd()) } >= 3) return true
    if (lines.count { it.count { c -> c == '|' } >= 2 } >= 2) return true
    val columns = lines.map { spacedColumns.findAll(it).map { gap -> gap.range.last + 1 }.toSet() }
    val aligned = columns.flatten().groupingBy { it }.eachCount().values.maxOrNull() ?: 0
    if (lines.size >= 3 && aligned >= maxOf(3, (lines.size + 1) / 2)) return true
    return lines.size >= 3 && lines.count { indent.containsMatchIn(it) } >= maxOf(2, (lines.size * 2 + 2) / 3)
}

/** Only a deliberate tap on an ordinary web link can leave the offline Markdown preview. */
internal fun previewWebLink(raw: String): String? {
    val url = runCatching { URI(raw) }.getOrNull() ?: return null
    return raw.takeIf { url.scheme.equals("https", ignoreCase = true) || url.scheme.equals("http", ignoreCase = true) }
        ?.takeIf { !url.host.isNullOrBlank() && url.userInfo == null }
}
