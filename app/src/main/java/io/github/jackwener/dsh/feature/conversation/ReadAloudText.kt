package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.Turn
import org.intellij.markdown.MarkdownElementTypes as Element
import org.intellij.markdown.MarkdownTokenTypes as Token
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.html.entities.EntityConverter
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser
import java.text.BreakIterator
import java.util.Locale

private val hiddenSpeechElements = setOf(Element.CODE_FENCE, Element.CODE_BLOCK, Element.HTML_BLOCK,
    Element.LINK_DESTINATION, Element.LINK_TITLE, Element.LINK_DEFINITION, Element.AUTOLINK, GFMTokenTypes.GFM_AUTOLINK)
private val hiddenSpeechTokens = setOf(Token.ATX_HEADER, Token.SETEXT_1, Token.SETEXT_2, Token.HORIZONTAL_RULE,
    Token.BLOCK_QUOTE, Token.LIST_BULLET, Token.HTML_TAG, Token.AUTOLINK, Token.EMAIL_AUTOLINK,
    GFMTokenTypes.CHECK_BOX, GFMTokenTypes.TABLE_SEPARATOR)
private val speechSpace = Regex("[^\\S\n]+")
private val speechLines = Regex(" *\n+(?: *\n+)* *")

// Remove inline reasoning before Markdown discards the tags or classifies the answer as HTML.
// Some gateways omit the opening marker, e.g. "…</think>answer".
private val thoughtMarker = Regex(
    """<(/?)(?:think|thinking|reasoning|analysis|thought)\s*>|<\|(begin|end)_of_thought\|>|<\|channel\|>(analysis|final)<\|message\|>""",
    RegexOption.IGNORE_CASE,
)

private fun withoutThoughts(source: String): String {
    if ('<' !in source || !thoughtMarker.containsMatchIn(source)) return source
    val code = ArrayDeque<IntRange>()
    if ('`' in source || "~~~" in source) {
        val root = MarkdownParser(GFMFlavourDescriptor(), cancellationToken = CancellationToken.NonCancellable)
            .buildMarkdownTreeFromString(source as CharSequence)
        val pending = ArrayDeque(listOf(root))
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            if (node.type == Element.CODE_FENCE || node.type == Element.CODE_BLOCK || node.type == Element.CODE_SPAN) {
                code.addLast(node.startOffset until node.endOffset)
            } else for (i in node.children.indices.reversed()) pending.addLast(node.children[i])
        }
    }
    return buildString {
        var start = 0
        var depth = 0
        for (match in thoughtMarker.findAll(source)) {
            val at = match.range.first
            while (code.isNotEmpty() && code.first().last < at) code.removeFirst()
            if (code.firstOrNull()?.contains(at) == true || source.getOrNull(at - 1) == '\\') continue
            val (_, slash, boundary, channel) = match.groupValues
            if (slash == "/" || boundary.equals("end", true) || channel.equals("final", true)) {
                if (depth == 0) setLength(0) else depth--
                start = match.range.last + 1
            } else {
                if (depth == 0) append(source, start, at)
                depth++
            }
        }
        if (depth == 0) append(source, start, source.length)
    }
}

internal fun replySpeech(turn: Turn): String = speechPlainText(
    finalReplyBlocks(turn).filterNot { it.streaming }.joinToString("\n\n") { it.text },
)

private fun ReplyPart.forSpeech(): String = when (this) {
    is ReplyPart.Deferred -> resolveVisual(payload).forSpeech()
    is ReplyPart.Unrendered -> description.orEmpty()
    else -> readableText()
}

internal fun speechPlainText(source: String): String = runCatching {
    val body = withoutThoughts(source)
    val markdown = if ("sugardot-visual" in body || "sugardot-html" in body) withoutThoughts(replyParts(body).joinToString("\n") { it.forSpeech() }) else body
    val root = MarkdownParser(GFMFlavourDescriptor(), cancellationToken = CancellationToken.NonCancellable)
        .buildMarkdownTreeFromString(markdown as CharSequence)
    val nodes = ArrayDeque(listOf(root))
    val plain = buildString {
        while (nodes.isNotEmpty()) {
            val node = nodes.removeLast()
            val type = node.type
            when {
                type in hiddenSpeechElements -> append(' ')
                type in hiddenSpeechTokens -> Unit
                type == Element.LINK_LABEL && node.parent?.type == Element.FULL_REFERENCE_LINK -> Unit
                type == Token.HARD_LINE_BREAK -> append('\n')
                type == Token.BACKTICK && node.parent?.type == Element.CODE_SPAN -> Unit
                type == Token.EMPH && (node.parent?.type == Element.EMPH || node.parent?.type == Element.STRONG) -> Unit
                type == GFMTokenTypes.TILDE && node.parent?.type == GFMElementTypes.STRIKETHROUGH -> Unit
                node.children.isNotEmpty() -> for (index in node.children.indices.reversed()) nodes.addLast(node.children[index])
                else -> append(markdown, node.startOffset, node.endOffset)
            }
        }
    }
    EntityConverter.replaceEntities(plain, processEntities = true, processEscapes = true)
        .replace(speechSpace, " ").replace(speechLines, "\n").trim()
}.getOrDefault("")

internal fun speechLocale(text: String): Locale {
    val sample = text.take(1200)
    val han = sample.count { it in '\u3400'..'\u9fff' }
    val kana = sample.count { it in '\u3040'..'\u30ff' }
    val hangul = sample.count { it in '\uac00'..'\ud7a3' }
    val cyrillic = sample.count { it in '\u0400'..'\u052f' }
    val latin = sample.count { it in 'a'..'z' || it in 'A'..'Z' }
    val device = Locale.getDefault()
    return when {
        kana > 0 && kana + han > latin / 3 -> Locale.JAPANESE
        hangul > 0 && hangul > latin / 3 -> Locale.KOREAN
        han > 0 && han >= latin / 3 && han >= cyrillic -> Locale.SIMPLIFIED_CHINESE
        cyrillic > 0 && cyrillic >= latin -> Locale.forLanguageTag("ru")
        latin > 0 && device.script !in setOf("Cyrl", "Hans", "Hant") && device.language !in setOf("zh", "ja", "ko", "ru") -> device
        latin > 0 -> Locale.ENGLISH
        else -> device
    }
}

internal fun speechChunks(text: String, limit: Int): List<String> {
    require(limit >= 2)
    val sentences = BreakIterator.getSentenceInstance(speechLocale(text)).apply { setText(text) }
    return buildList {
        var start = 0
        while (start < text.length) {
            val ceiling = (start + limit).coerceAtMost(text.length)
            var end = if (ceiling == text.length || sentences.isBoundary(ceiling)) ceiling else sentences.preceding(ceiling)
            if (end <= start) {
                end = ceiling
                if (Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) end--
                val space = text.lastIndexOf(' ', end - 1)
                if (space > start + (end - start) / 2) end = space + 1
            }
            text.substring(start, end).trim().takeIf { it.isNotEmpty() }?.let(::add)
            start = end
        }
    }
}
