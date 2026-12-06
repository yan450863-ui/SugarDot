package io.github.jackwener.dsh.feature.conversation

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

internal fun speechPlainText(markdown: String): String = runCatching {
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
