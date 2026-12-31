package io.github.jackwener.dsh.feature.conversation

internal data class MessageFiles(val body: String, val files: List<FileAttachment>) {
    val summary get() = (files.map { it.name } + listOfNotNull(body.takeIf { it.isNotBlank() })).joinToString(" · ")
}

// Only the trailing lines produced by attached_file are references. History can outlive a locale change.
private val reference = Regex("""\[(?:附件已保存到|Attachment saved to|Вложение сохранено в) (/[^\r\n]+/attachments/([^/\\\r\n]+))]""")

internal fun messageFiles(text: String): MessageFiles {
    if (!text.endsWith(']')) return MessageFiles(text, emptyList())
    val files = mutableListOf<FileAttachment>()
    var end = text.length
    while (end > 0) {
        val start = text.lastIndexOf('\n', end - 1) + 1
        val match = reference.matchEntire(text.substring(start, end)) ?: break
        val (path, name) = match.destructured
        if (name.isBlank() || name == "." || name == "..") break
        files += FileAttachment(name, path, -1L)
        end = (start - 1).coerceAtLeast(0)
        if (end > 0 && text[end - 1] == '\r') end--
    }
    return MessageFiles(text.substring(0, end), files.asReversed())
}
