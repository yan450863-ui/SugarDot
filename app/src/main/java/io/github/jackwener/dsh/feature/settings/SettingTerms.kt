package io.github.jackwener.dsh.feature.settings

import java.text.Normalizer

internal const val EXTENSION_SEARCH_ALIASES = "DSH DSH市场 插件市场 插件管理 已安装 旧版插件"

private val separators = Regex("[^\\p{L}\\p{N}]+")
private fun normalize(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)
    .lowercase().replace(separators, " ").trim()

/** A local index of visible labels. No preferences, credentials or conversation text are persisted. */
internal class SettingTerms(title: String, path: String, aliases: String = "", phonetic: String = "") {
    private val label = normalize(title).replace(" ", "")
    private val parent = normalize(path).replace(" ", "")
    private val alternatives = normalize(aliases).split(' ').filter(String::isNotEmpty)
    private val sounds = normalize(phonetic).split(' ').filter(String::isNotEmpty)

    fun score(words: List<String>): Int {
        if (words.isEmpty()) return 0
        var result = 0
        for (word in words) {
            val rank = when {
                word == label -> 120
                label.startsWith(word) -> 105
                word in label -> 95
                word in alternatives -> 90
                alternatives.any { word in it } -> 78
                word.length >= 2 && sounds.any { it.startsWith(word) } -> 74
                word.length >= 3 && sounds.any { word in it } -> 66
                word in parent -> 35
                word in parent + label -> 70
                word.length >= 2 && scattered(word, label) -> 58
                word.length >= 3 && (near(word, label) || alternatives.any { near(word, it) }) -> 48
                word.length >= 5 && sounds.any { near(word, it) } -> 43
                else -> return 0
            }
            result += rank
        }
        return result
    }

    companion object {
        fun words(query: String): List<String> = normalize(query.take(160)).split(' ').filter(String::isNotEmpty).distinct()

        private fun scattered(word: String, label: String): Boolean {
            var from = 0
            for (ch in word) {
                val at = label.indexOf(ch, from)
                if (at < 0 || (from > 0 && at - from > 3)) return false
                from = at + 1
            }
            return true
        }

        // One insertion, deletion, replacement or adjacent swap. Short queries stay precise.
        private fun near(a: String, b: String): Boolean {
            if (kotlin.math.abs(a.length - b.length) > 1) return false
            val shorter = if (a.length <= b.length) a else b
            val longer = if (a.length <= b.length) b else a
            val index = shorter.indices.firstOrNull { shorter[it] != longer[it] } ?: return true
            if (a.length != b.length) return longer.regionMatches(index + 1, shorter, index, shorter.length - index)
            return a.regionMatches(index + 1, b, index + 1, a.length - index - 1) ||
                (index + 1 < a.length && a[index] == b[index + 1] && a[index + 1] == b[index] &&
                    a.regionMatches(index + 2, b, index + 2, a.length - index - 2))
        }
    }
}
