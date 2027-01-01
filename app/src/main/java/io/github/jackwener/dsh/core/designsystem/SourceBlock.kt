package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxThemes
import io.github.jackwener.dsh.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal fun sourceLanguage(info: String?): SyntaxLanguage {
    val tag = info?.trim()?.substringBefore(' ')?.lowercase().orEmpty()
    return when (tag) {
        "kt", "kts" -> SyntaxLanguage.KOTLIN
        "py", "py3" -> SyntaxLanguage.PYTHON
        "jsx", "js", "mjs", "json", "jsonl" -> SyntaxLanguage.JAVASCRIPT
        "tsx", "ts" -> SyntaxLanguage.TYPESCRIPT
        "sh", "bash", "zsh", "console" -> SyntaxLanguage.SHELL
        "c++", "hpp" -> SyntaxLanguage.CPP
        "cs", "c#" -> SyntaxLanguage.CSHARP
        "rs" -> SyntaxLanguage.RUST
        "rb" -> SyntaxLanguage.RUBY
        else -> SyntaxLanguage.getByName(tag) ?: SyntaxLanguage.DEFAULT
    }
}

internal fun highlightedCode(text: String, language: String?, dark: Boolean): AnnotatedString {
    if (text.isBlank() || text.length > 24_576 || sourceLanguage(language) == SyntaxLanguage.SHELL) return AnnotatedString(text)
    val ranges = try {
        Highlights.Builder(text, sourceLanguage(language), SyntaxThemes.atom(dark)).build().getHighlights()
    } catch (_: RuntimeException) {
        return AnnotatedString(text)
    } catch (_: StackOverflowError) {
        return AnnotatedString(text)
    }
    return buildAnnotatedString {
        append(text)
        for (highlight in ranges) if (highlight is ColorHighlight) {
            val (start, end) = highlight.location
            if (start >= 0 && end > start && end <= text.length) {
                addStyle(SpanStyle(color = Color(highlight.rgb or 0xff000000.toInt())), start, end)
            }
        }
    }
}

internal fun isChangeBlock(text: String, language: String?): Boolean {
    val tag = language?.trim()?.substringBefore(' ')?.lowercase()
    if (tag in setOf("diff", "patch", "udiff", "git-diff")) return true
    val lines = text.lineSequence().take(60).toList()
    return lines.any { it.startsWith("diff --git ") || it.startsWith("@@ -") ||
        ("file" in it && "changed" in it && ("insertion" in it || "deletion" in it)) } ||
        (lines.any { it.startsWith("--- ") } && lines.any { it.startsWith("+++ ") }) ||
        (tag in setOf(null, "", "text", "plain", "plaintext") &&
            lines.any { it.startsWith("+ ") } && lines.any { it.startsWith("- ") })
}

@Composable
internal fun SourceBlock(text: String, language: String?) {
    val context = LocalContext.current
    val c = Dsh.colors
    val name = language?.trim()?.substringBefore(' ')?.take(30)?.ifBlank { null } ?: stringResource(R.string.source_code_label)
    var wrap by rememberSaveable(name) { mutableStateOf(true) }
    val changes = remember(text, language) { isChangeBlock(text, language) }
    var folded by rememberSaveable(name, changes) { mutableStateOf(changes) }
    var full by rememberSaveable(name) { mutableStateOf(false) }
    var copied by remember(text) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) { delay(1500); copied = false }
    }
    @Composable fun toolbar(expanded: Boolean) {
        DisableSelection {
            Row(Modifier.fillMaxWidth().background(c.codeBanner).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 44.dp)
                    .then(if (expanded) Modifier else Modifier.pressable({ folded = !folded }))
                    .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (changes) stringResource(R.string.source_diff) else name, Modifier.weight(1f, fill = false),
                        style = DshType.xs13m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!expanded) Chevron(Modifier.padding(start = 4.dp), open = !folded)
                }
                if (expanded || !folded) Box(Modifier.heightIn(min = 44.dp).pressable({ wrap = !wrap }).padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center) {
                    Text(stringResource(if (wrap) R.string.source_horizontal else R.string.file_preview_wrap),
                        style = DshType.xs13m, color = c.labelSecondary)
                }
                IconBtn(if (expanded) R.drawable.dsw_close_outline else R.drawable.dsw_fullscreen_outline,
                    { full = !expanded }, size = 44.dp, contentDescription = stringResource(if (expanded) R.string.close else R.string.source_full))
                val ink by animateColorAsState(if (copied) c.positiveInk else c.actionInk, label = "copy")
                val label = stringResource(if (copied) R.string.copied else R.string.source_copy)
                Row(Modifier.heightIn(min = 44.dp).pressable({ copied = copyWithFeedback(context, text) })
                    .semantics { contentDescription = label }.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    DIcon(if (copied) R.drawable.dsw_check_outline else R.drawable.dsw_copy_outline, size = 16.dp, tint = ink)
                    Text(stringResource(if (copied) R.string.copied else R.string.copy), style = DshType.xs13m, color = ink)
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.codeBlock)) {
        toolbar(false)
        if (!folded) SourceViewport(text, language, wrap, Modifier.heightIn(max = 320.dp))
    }
    if (full) Dialog({ full = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(c.codeBlock).safeDrawingPadding()) {
            toolbar(true)
            SourceViewport(text, language, wrap, Modifier.weight(1f))
        }
    }
}

@Composable
private fun SourceViewport(text: String, language: String?, wrap: Boolean, modifier: Modifier) {
    val dark = Dsh.colors.isDark
    val chunks = remember(text) { textChunks(text, maxLines = 64, maxCharacters = 8192) }
    SelectionContainer(modifier.fillMaxWidth()) {
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
            itemsIndexed(chunks, key = { i, _ -> i }) { _, chunk ->
                val source = chunk.removeSuffix("\n").removeSuffix("\r")
                val colored by produceState<AnnotatedString?>(null, source, language, dark) {
                    // Skip repeated parsing of a code block while its last line is streaming in.
                    delay(90)
                    value = withContext(Dispatchers.Default) { highlightedCode(source, language, dark) }
                }
                Text(colored?.takeIf { it.text == source } ?: AnnotatedString(source),
                    modifier = if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState()), softWrap = wrap,
                    style = DshType.mono13.copy(fontSize = 14.sp, lineHeight = 21.sp), color = Dsh.colors.labelPrimary)
            }
        }
    }
}
