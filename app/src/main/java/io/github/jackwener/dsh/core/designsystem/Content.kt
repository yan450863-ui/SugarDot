package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.appendMarkdownLink
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.MarkdownSuccess
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.elements.MarkdownCheckBox
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import com.mikepenz.markdown.model.ImageTransformer
import com.mikepenz.markdown.model.NoOpImageTransformerImpl
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownAnnotatorConfig
import com.mikepenz.markdown.model.markdownPadding
import com.mikepenz.markdown.model.rememberMarkdownState
import io.github.jackwener.dsh.R
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import org.intellij.markdown.MarkdownElementTypes

fun copyText(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("dsh", text))
    // Android 13+ shows its own clipboard confirmation; a Toast on top would double it.
    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
}

internal fun copyWithFeedback(context: Context, text: String): Boolean = try {
    copyText(context, text)
    true
} catch (_: RuntimeException) {
    Toast.makeText(context, R.string.turn_copy_failed, Toast.LENGTH_SHORT).show()
    false
}

private data class MarkdownHeightKey(
    val fingerprint: Long,
    val reading: Int,
    val textLength: Int,
    val constraints: Constraints,
    val density: Float,
    val fontScale: Float,
    val direction: LayoutDirection,
    val compact: Boolean,
    val breaks: Boolean,
    val chat: Boolean,
)

// Reuse measurements after the entire conversation view is disposed. Keep no Markdown text here.
private val markdownHeights = LruCache<MarkdownHeightKey, Int>(1024)

/** A reply can load images through its checked workspace without enabling remote image requests. */
val LocalDshMarkdownImages = androidx.compose.runtime.staticCompositionLocalOf<ImageTransformer> { NoOpImageTransformerImpl() }

private fun markdownFingerprint(text: String): Long {
    var hash = 0xcbf29ce484222325UL.toLong()
    for (char in text) hash = (hash xor char.code.toLong()) * 0x100000001b3L
    return hash
}

/**
 * dsh MarkdownText: 16/26 body, h1 21/30 … h4 14/24, R16 code blocks on the code-block fill,
 * inline code on the inline-code fill. [compact] is the thinking style (13/20 tertiary).
 * [breaks]: every line break is kept (what people type, e.g. a user's message), not only paragraph breaks.
 */
@Composable
fun DshMarkdown(text: String, modifier: Modifier = Modifier, compact: Boolean = false, color: Color = if (compact) Dsh.colors.labelTertiary else Dsh.colors.labelPrimary,
                breaks: Boolean = false, offlinePreview: Boolean = false, chat: Boolean = false) {
    val c = Dsh.colors
    val reading = if (chat) LocalReading.current else 1
    val body = when {
        compact -> DshType.xs13
        chat -> LocalSkin.current.chatStyle(readingStyle(reading))
        else -> DshType.body
    }.copy(color = color)
    fun h(size: Int, line: Int, w: Int) = body.copy(fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(w))
    val code = DshType.mono12.copy(fontSize = if (chat) 14.sp else 11.sp, lineHeight = 21.sp, color = c.labelPrimary)
    val reply = chat && !breaks && !compact
    val inlineCode = body.copy(fontFamily = FontFamily.Monospace, fontSize = body.fontSize * 0.875f,
        color = body.color)
    val links = TextLinkStyles(SpanStyle(color = c.link, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline, fontWeight = FontWeight.Medium))
    val colors = markdownColor(text = color, codeBackground = c.codeBlock, inlineCodeBackground = if (chat && !compact) Color.Transparent else c.inlineCode,
        dividerColor = c.borderL2, tableBackground = c.bgModule)
    val references = remember(text) { ReferenceLinkHandlerImpl() }
    val config = markdownAnnotatorConfig(eolAsNewLine = breaks)
    val defaultAnnotator = markdownAnnotator(config)
    val annotator = if (!compact) {
        val strongStyle = SpanStyle(fontWeight = FontWeight.SemiBold)
        val settings = annotatorSettings(
            linkTextSpanStyle = links,
            codeSpanStyle = inlineCode.copy(background = if (chat) Color.Transparent else c.inlineCode, fontWeight = FontWeight.Medium).toSpanStyle(),
            annotator = defaultAnnotator,
            referenceLinkHandler = references,
            highlightSpanStyle = if (c.isDark) SpanStyle(color = c.labelPrimary, background = Color(0xFF53442E))
                else SpanStyle(color = colors.highlightText, background = colors.highlightBackground),
        )
        // Markdown provides its typography and colors only inside its content below.
        val citation = annotatorSettings(
            linkTextSpanStyle = TextLinkStyles(SpanStyle(color = c.labelSecondary, fontSize = body.fontSize * .84f)),
            codeSpanStyle = settings.codeSpanStyle,
            highlightSpanStyle = settings.highlightSpanStyle,
            annotator = defaultAnnotator, referenceLinkHandler = references,
        )
        markdownAnnotator(config) { content, node ->
            if (reply && node.type == MarkdownElementTypes.INLINE_LINK &&
                isSourceLink(content.substring(node.startOffset, node.endOffset))) {
                val start = length
                appendMarkdownLink(content, node, citation)
                addStringAnnotation(SourceTag, "", start, length)
                true
            } else if (node.type != MarkdownElementTypes.STRONG) false
            else {
                pushStyle(strongStyle)
                buildMarkdownAnnotatedString(content, node, settings)
                pop()
                true
            }
        }
    } else defaultAnnotator
    val markdownState = rememberMarkdownState(
        content = text,
        retainState = true,
        // The previous render can still resolve its links while a new version is parsed.
        referenceLinkHandler = references,
    )
    val density = LocalDensity.current
    val fingerprint = remember(text) { markdownFingerprint(text) }
    fun MeasureScope.heightKey(constraints: Constraints) = MarkdownHeightKey(
        fingerprint, reading, text.length, constraints, this.density, fontScale, layoutDirection, compact, breaks, chat,
    )
    // A lazy row can be disposed while offscreen. Keep its height until Markdown is parsed again.
    var lastHeight by rememberSaveable(reading, compact, breaks, chat, density.density, density.fontScale) { mutableIntStateOf(0) }
    Markdown(
        markdownState = markdownState,
        imageTransformer = LocalDshMarkdownImages.current,
        colors = colors,
        typography = markdownTypography(
            h1 = if (compact) body.copy(fontWeight = FontWeight.Bold) else if (chat) h(23, 32, 700) else h(21, 29, 800),
            h2 = if (compact) body.copy(fontWeight = FontWeight.Bold) else if (chat) h(20, 29, 600) else h(18, 26, 750),
            h3 = if (compact) body.copy(fontWeight = FontWeight.Bold) else h(18, 26, 600),
            h4 = if (chat && !compact) h(17, 25, 600) else body.copy(fontSize = body.fontSize, fontWeight = FontWeight.Bold, color = c.labelSecondary),
            h5 = body.copy(fontSize = if (chat) 15.sp else body.fontSize, fontWeight = FontWeight.Bold, color = c.labelSecondary),
            h6 = body.copy(fontSize = if (chat) 14.sp else body.fontSize, fontWeight = FontWeight.Bold, color = c.labelSecondary),
            text = body, code = code, inlineCode = inlineCode,
            quote = if (chat) h(15, 23, 400).copy(color = c.labelSecondary) else body.copy(color = c.labelSecondary), paragraph = body, ordered = if (reply) body.copy(color = c.labelSecondary, fontWeight = FontWeight.Medium) else body,
            bullet = if (reply) body.copy(color = c.labelSecondary) else body, list = body,
            textLink = links,
            table = body.copy(fontSize = if (chat) 14.sp else 13.sp, lineHeight = 21.sp),
        ),
        padding = markdownPadding(block = when {
            compact -> 2.dp
            reply -> replyGap
            chat -> 10.dp
            else -> 6.dp
        }, listIndent = 8.dp, listItemTop = 4.dp,
            codeBlock = androidx.compose.foundation.layout.PaddingValues(14.dp, 10.dp)),
        annotator = annotator,
        components = if (offlinePreview) markdownComponents(
            paragraph = { TechnicalParagraph(it.content, it.node, it.typography.paragraph, reply) },
            codeFence = { MarkdownCodeFence(it.content, it.node) { code, language, _ -> SourceBlock(code, language) } },
            codeBlock = { MarkdownCodeBlock(it.content, it.node) { code, language, _ -> SourceBlock(code, language) } },
            checkbox = { MarkdownCheckBox(it.content, it.node, it.typography.text) },
            table = { DshTable(it.content, it.node, it.typography.table, inline = chat && !breaks) },
            image = { Text(stringResource(R.string.file_preview_markdown_image), style = DshType.xs13, color = c.labelSecondary) },
            inlineImage = { Text(stringResource(R.string.file_preview_markdown_image), style = DshType.xs13, color = c.labelSecondary) },
        ) else markdownComponents(
            codeFence = { MarkdownCodeFence(it.content, it.node) { code, language, _ -> SourceBlock(code, language) } },
            codeBlock = { MarkdownCodeBlock(it.content, it.node) { code, language, _ -> SourceBlock(code, language) } },
            paragraph = { TechnicalParagraph(it.content, it.node, it.typography.paragraph, reply) },
            checkbox = { MarkdownCheckBox(it.content, it.node, it.typography.text) },
            table = { DshTable(it.content, it.node, it.typography.table, inline = chat && !breaks) },
        ),
        modifier = modifier,
        loading = { loadingModifier ->
            Layout(content = {}, modifier = loadingModifier) { _, constraints ->
                val height = markdownHeights.get(heightKey(constraints)) ?: lastHeight
                layout(constraints.minWidth, constraints.constrainHeight(height)) {}
            }
        },
        success = { state, components, successModifier ->
            val measureHeight = if (state.content == text) Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                markdownHeights.put(heightKey(constraints), placeable.height)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            } else Modifier
            val measured = successModifier.onSizeChanged { lastHeight = it.height }.then(measureHeight)
            // Chat containers handle outer spacing. Add padding only between Markdown blocks.
            if (chat) Column(measured) {
                var afterHeading = false
                state.node.children.forEachIndexed { index, node ->
                    if (index > 0) {
                        val extra = when (node.type) {
                            MarkdownElementTypes.ATX_1 -> if (reply) headingExtra(1) else 14.dp
                            MarkdownElementTypes.ATX_2 -> if (reply) headingExtra(2) else 10.dp
                            MarkdownElementTypes.ATX_3 -> if (reply) headingExtra(3) else 8.dp
                            MarkdownElementTypes.ATX_4 -> if (reply) headingExtra(4) else 4.dp
                            else -> 0.dp
                        }
                        if (extra > 0.dp) Spacer(Modifier.height(extra))
                    }
                    val heading = node.type == MarkdownElementTypes.ATX_1 || node.type == MarkdownElementTypes.ATX_2 ||
                        node.type == MarkdownElementTypes.ATX_3 || node.type == MarkdownElementTypes.ATX_4
                    val tight = afterHeading && node.type == MarkdownElementTypes.PARAGRAPH
                    if (tight) Spacer(Modifier.height(6.dp))
                    MarkdownElement(node, components, state.content, includeSpacer = index > 0 && !tight)
                    if (node.type != org.intellij.markdown.MarkdownTokenTypes.EOL)
                        afterHeading = heading
                }
            } else MarkdownSuccess(state, components, measured)
        },
    )
}

/** dsh CodeBlock / TerminalBlock: R16 card on the code-block fill with a banner and copy button. */
@Composable
fun CodeCard(
    text: String, modifier: Modifier = Modifier, label: String? = null, maxHeight: Dp = 260.dp,
    header: String? = null, scrollHorizontally: Boolean = false, copyValue: String = text,
    footer: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    Column(modifier.fillMaxWidth().clip(Radius.lg).background(c.codeBlock).border(Hairline, c.borderL1, Radius.lg)) {
        Row(Modifier.fillMaxWidth().background(c.codeBanner).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label ?: "", Modifier.weight(1f), style = DshType.mono11, color = c.labelTertiary, maxLines = 1)
            IconBtn(R.drawable.dsw_copy_outline, { copyText(context, copyValue) }, size = 32.dp, iconSize = 14.dp, tint = c.labelTertiary, contentDescription = stringResource(R.string.copy))
        }
        if (header != null) Text(header, Modifier.padding(horizontal = 14.dp, vertical = 2.dp), style = DshType.mono11, color = c.labelPrimary)
        PlainTextViewport(text, maxHeight, scrollHorizontally = scrollHorizontally)
        if (footer != null) Box(Modifier.align(Alignment.End).padding(horizontal = 12.dp, vertical = 4.dp)) { footer() }
    }
}

/** dsh IN/OUT fallback card: label column + monospace text, hairline divider between sections. */
@Composable
fun InOutCard(sections: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    val context = LocalContext.current
    Column(modifier.fillMaxWidth().clip(Radius.lg).background(c.codeBlock).border(Hairline, c.borderL1, Radius.lg)) {
        sections.forEachIndexed { i, (label, text) ->
            if (i > 0) HDivider()
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Column(Modifier.width(36.dp)) {
                    Text(label, style = DshType.mono11, color = c.labelCaption)
                    IconBtn(R.drawable.dsw_copy_outline, { copyText(context, text) }, size = 28.dp, iconSize = 14.dp,
                        tint = c.labelTertiary, contentDescription = stringResource(R.string.copy))
                }
                Spacer(Modifier.width(8.dp))
                PlainTextViewport(text.ifBlank { "—" }, 150.dp, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun PlainTextViewport(text: String, maxHeight: Dp, modifier: Modifier = Modifier, scrollHorizontally: Boolean = false) {
    val chunks = remember(text) { textChunks(text) }
    val style = DshType.mono11
    if (scrollHorizontally) {
        val x = rememberScrollState()
        val y = rememberScrollState()
        Box(modifier.fillMaxWidth().heightIn(max = maxHeight)) {
            SelectionContainer(Modifier.fillMaxWidth().verticalScroll(y).horizontalScroll(x)
                .padding(start = 12.dp, end = 16.dp, top = 6.dp, bottom = 12.dp)) {
                Column {
                    chunks.forEach {
                        Text(it.removeSuffix("\n").removeSuffix("\r"), style = style.copy(lineHeight = 16.sp),
                            color = Dsh.colors.labelPrimary, softWrap = false)
                    }
                }
            }
            Box(Modifier.matchParentSize()) {
                CodeScrollTrack(x, true, Modifier.align(Alignment.BottomStart).fillMaxWidth().height(12.dp))
                CodeScrollTrack(y, false, Modifier.align(Alignment.TopEnd).fillMaxHeight().width(12.dp))
            }
        }
        return
    }
    SelectionContainer(modifier.fillMaxWidth()) {
        // Tool output may contain an arbitrarily long line. Never size the viewport to its intrinsic width.
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = maxHeight),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 12.dp)) {
            itemsIndexed(chunks, key = { index, _ -> index }) { _, chunk ->
                Text(chunk.removeSuffix("\r\n").removeSuffix("\n"), style = style, color = Dsh.colors.labelSecondary)
            }
        }
    }
}

@Composable
private fun CodeScrollTrack(state: ScrollState, horizontal: Boolean, modifier: Modifier) {
    val range = state.maxValue
    val page = state.viewportSize
    if (range <= 0 || page <= 0 || range == Int.MAX_VALUE) return
    val color = Dsh.colors.labelSecondary
    val length = (page.toFloat() * page / (range + page)).coerceIn(page * .08f, page * .9f)
    val travel = page - length
    fun Offset.axis() = if (horizontal) x else y
    Canvas(modifier.pointerInput(state, page, range) {
        detectTapGestures { position ->
            val start = travel * state.value / range
            if (position.axis() < start) state.dispatchRawDelta(-page.toFloat())
            else if (position.axis() > start + length) state.dispatchRawDelta(page.toFloat())
        }
    }.pointerInput(state, page, range) {
        detectDragGestures { change, delta ->
            change.consume()
            state.dispatchRawDelta(delta.axis() * range / travel)
        }
    }) {
        val start = travel * state.value / range
        fun point(at: Float) = if (horizontal) Offset(at, center.y) else Offset(center.x, at)
        drawLine(color.copy(alpha = .16f), point(0f), point(page.toFloat()), 2.dp.toPx())
        drawLine(color, point(start), point(start + length), 3.dp.toPx(), StrokeCap.Round)
    }
}

/** dsh JsonTree: collapsible read-only JSON inspection. */
@Composable
fun JsonTree(element: JsonElement, modifier: Modifier = Modifier) {
    Column(modifier) { JsonNode(null, element, 0, true) }
}

@Composable
private fun JsonNode(key: String?, el: JsonElement, depth: Int, startOpen: Boolean) {
    val c = Dsh.colors
    val pad = Modifier.padding(start = (depth * 14).dp)
    val keyText = key?.let { "$it: " } ?: ""
    when (el) {
        is JsonObject, is JsonArray -> {
            var open by remember { mutableStateOf(startOpen && depth < 2) }
            val size = if (el is JsonObject) el.size else (el as JsonArray).size
            val brackets = if (el is JsonObject) "{…} $size" else "[…] $size"
            Row(pad.clickable { open = !open }.padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                Chevron(Modifier.size(12.dp), open = open, size = 12.dp)
                Text(keyText, style = DshType.mono12, color = c.labelSecondary)
                if (!open) Text(brackets, style = DshType.mono12, color = c.labelCaption)
            }
            if (open) {
                if (el is JsonObject) el.forEach { (k, v) -> JsonNode(k, v, depth + 1, false) }
                else (el as JsonArray).forEachIndexed { i, v -> JsonNode(i.toString(), v, depth + 1, false) }
            }
        }
        is JsonNull -> Text(keyText + "null", pad.padding(start = 12.dp), style = DshType.mono12, color = c.labelCaption)
        is JsonPrimitive -> SelectionContainer {
            Row(pad.padding(start = 12.dp)) {
                Text(keyText, style = DshType.mono12, color = c.labelSecondary)
                Text(if (el.isString) "\"${el.content.take(4000)}\"" else el.content, style = DshType.mono12,
                    color = if (el.isString) c.success else c.business)
            }
        }
    }
}

/** Inline screenshot thumbnail; tap opens the lightbox. */
@Composable
fun Screenshot(file: File, modifier: Modifier = Modifier, maxHeight: Dp = 240.dp) {
    var open by remember { mutableStateOf(false) }
    val c = Dsh.colors
    AsyncImage(file, stringResource(R.string.screenshot), modifier.heightIn(max = maxHeight).clip(Radius.lg).border(Hairline, c.borderL2, Radius.lg)
        .clickable { open = true }, contentScale = ContentScale.Fit)
    if (open) Lightbox(file) { open = false }
}

/** Image preview with the same bounded pinch/pan and double-tap gestures as file previews. */
@Composable
fun Lightbox(file: File, onDismiss: () -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        var ratio by remember(file) { mutableFloatStateOf(0f) }
        Box(Modifier.fillMaxSize().background(Color(0xE0000000)), contentAlignment = Alignment.Center) {
            AsyncImage(file, stringResource(R.string.file_preview_zoom), Modifier.fillMaxSize().imageZoom(file, ratio, onDismiss),
                contentScale = ContentScale.Fit, onSuccess = {
                    val size = it.painter.intrinsicSize
                    if (size.width > 0f && size.height > 0f) ratio = size.width / size.height
                })
            IconBtn(R.drawable.dsw_close_outline, onDismiss, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp), size = 40.dp, iconSize = 20.dp, tint = Color.White, contentDescription = stringResource(R.string.close))
        }
    }
}

@Composable
fun KeyValue(key: String, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(key, Modifier.width(96.dp), style = DshType.xs13, color = Dsh.colors.labelTertiary)
        SelectionContainer(Modifier.weight(1f)) { Text(value, style = if (mono) DshType.mono12 else DshType.xs13, color = Dsh.colors.labelPrimary) }
    }
}
