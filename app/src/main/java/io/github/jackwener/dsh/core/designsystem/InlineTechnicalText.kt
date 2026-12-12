package io.github.jackwener.dsh.core.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.elements.MarkdownText
import org.intellij.markdown.ast.ASTNode

private const val Technical = "dsh.technical"
private const val Segment = """[\p{L}\p{N}_.@+~-]+"""
private const val File = """(?:[a-z0-9_.+~-]*|(?<!\p{L})[\u3400-\u9fff0-9_-]+)\.(?:kt[s]?|java|py|sh|bat|ps1|tsx?|jsx?|mjs|css|html?|xml|ya?ml|toml|json|md|txt|log|sql|db|apk|aab|jar|zip|tar|gz|7z|pdf|docx?|xlsx?|pptx?|png|jpe?g|webp|svg|gif|mp[34]|wav|csv|env|gitignore|gradle|rs|go|cpp|hpp|c|h|dart|swift|exe|dll|so)"""
private const val Path = """(?:[a-z]:[\\/]|(?:\.{1,2}|~)?/|[a-z_.~-][a-z0-9_.~-]*[\\/])(?:(?!$File[\u3400-\u9fff])$Segment[\\/])*+(?:$File(?=[\u3400-\u9fff])|$Segment)"""
private const val Command = """(?:git|npm|pnpm|yarn|npx|python3?|pip3?|node|adb|gradle|(?:\./)?gradlew|docker|cargo|curl|cd|ls|cat|mkdir|bash|sh)(?:[ \t]+[a-z0-9_./~:@=+\\-]+)++"""
private val tokens = Regex("""(?:[a-z]+://|www\.)[^\s，。；]+|(?<![a-z0-9_@./\\-])(?:$Command|$Path|$File|pwd|ls|whoami)(?![a-z0-9_])""", RegexOption.IGNORE_CASE)

internal fun technicalText(source: AnnotatedString): AnnotatedString {
    val code = source.spanStyles.filter { it.item.fontFamily == FontFamily.Monospace }
    val ranges = code.map { it.start until it.end }.toMutableList()
    for (match in tokens.findAll(source.text)) {
        if (match.value.contains("://") || match.value.startsWith("www.", true)) continue
        val end = match.range.first + match.value.trimEnd('.').length
        if (code.none { it.start < end && it.end > match.range.first }) ranges.add(match.range.first until end)
    }
    if (ranges.isEmpty()) return source
    val mono = SpanStyle(fontFamily = FontFamily.Monospace, color = Color(0xff242932), background = Color.Transparent)
    return buildAnnotatedString {
        append(source)
        for (range in ranges) {
            val end = range.last + 1
            if (range.isEmpty() || source.getLinkAnnotations(range.first, end).isNotEmpty()) continue
            addStyle(mono, range.first, end)
            addStringAnnotation(Technical, "", range.first, end)
        }
    }
}

// Android selection paths can extend across the entire line at a soft wrap.
// Measure only the glyphs in this line, excluding Markdown's code padding.
internal inline fun technicalBounds(text: String, start: Int, end: Int, box: (Int) -> Rect): Rect? {
    var first = start
    var last = end
    while (first < last && text[first].isWhitespace()) first++
    while (last > first && text[last - 1].isWhitespace()) last--
    if (first == last) return null
    var left = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    var top = Float.POSITIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    for (offset in first until last) {
        val glyph = box(offset)
        if (glyph.isEmpty) continue
        left = minOf(left, glyph.left)
        right = maxOf(right, glyph.right)
        top = minOf(top, glyph.top)
        bottom = maxOf(bottom, glyph.bottom)
    }
    return if (right > left) Rect(left, top, right, bottom) else null
}

@Composable
internal fun TechnicalParagraph(content: String, node: ASTNode, style: TextStyle) {
    val source = remember(content, node) { content.substring(node.startOffset, node.endOffset) }
    val ranges = remember(source) { formulaRanges(source) }
    if (ranges.isNotEmpty() && "](" !in source && "][" !in source && "://" !in source) {
        FormulaParagraph(source, ranges, style) { FormattedParagraph(content, node, style) }
    } else FormattedParagraph(content, node, style)
}

@Composable
private fun FormattedParagraph(content: String, node: ASTNode, style: TextStyle) {
    val settings = annotatorSettings()
    val raw = buildAnnotatedString {
        pushStyle(style.toSpanStyle())
        buildMarkdownAnnotatedString(content, node, settings)
        pop()
    }
    val text = remember(raw) { technicalText(raw) }
    val layout = remember { mutableStateOf<TextLayoutResult?>(null) }
    val background = if (text === raw) Modifier else Modifier.drawBehind {
        val result = layout.value ?: return@drawBehind
        val rendered = result.layoutInput.text
        val radius = CornerRadius(4.dp.toPx())
        for (span in rendered.getStringAnnotations(Technical, 0, rendered.length)) {
            if (span.start >= span.end) continue
            for (line in result.getLineForOffset(span.start)..result.getLineForOffset(span.end - 1)) {
                val start = maxOf(span.start, result.getLineStart(line))
                val end = minOf(span.end, result.getLineEnd(line))
                if (start >= end) continue
                val bounds = technicalBounds(rendered.text, start, end, result::getBoundingBox) ?: continue
                val inset = bounds.height * .09f
                val origin = Offset(bounds.left - 1.dp.toPx(), bounds.top + inset)
                val box = Size(bounds.width + 2.dp.toPx(), bounds.height - 2 * inset)
                drawRoundRect(Color(0xfff3f4f6), origin, box, radius)
                drawRoundRect(Color(0xffb9bec7), origin, box, radius, style = Stroke(.5f))
            }
        }
    }
    MarkdownText(text, node, background, style, onTextLayout = { result, _ -> layout.value = result }, sourceContent = content)
}
