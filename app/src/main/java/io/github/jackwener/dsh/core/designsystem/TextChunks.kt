package io.github.jackwener.dsh.core.designsystem

internal fun textChunks(text: String, maxLines: Int = 24, maxCharacters: Int = 2048): List<String> {
    require(maxLines > 0 && maxCharacters > 1)
    if (text.isEmpty()) return listOf("")
    return buildList {
        var start = 0
        while (start < text.length) {
            val limit = start + minOf(maxCharacters, text.length - start)
            var end = start
            var lastLineEnd = start
            var lines = 0
            while (end < limit && lines < maxLines) {
                if (text[end++] == '\n') {
                    lastLineEnd = end
                    lines++
                }
            }
            if (end < text.length) {
                if (lastLineEnd > start) end = lastLineEnd
                else if ((text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) ||
                    (text[end - 1] == '\r' && text[end] == '\n')) end--
            }
            add(text.substring(start, end))
            start = end
        }
    }
}
