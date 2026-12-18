@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package io.github.jackwener.dsh.feature.conversation

import android.app.SearchManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType

private enum class SelectionAction { Ask, Copy, All, Search }

@Composable
internal fun ChatSelection(content: @Composable () -> Unit) {
    val draft = LocalImageDraft.current
    if (draft == null) { SelectionContainer { content() }; return }
    val context = LocalContext.current
    val state = rememberSelectionState()
    fun selected() = state.selectedTexts.joinToString("\n") { it.text }
    SelectionContainer(state, Modifier.filterTextContextMenuComponents { it.key is SelectionAction }
        .appendTextContextMenuComponents {
            item(SelectionAction.Ask, "提问") {
                val text = selected()
                if (text.isNotBlank()) draft.askAbout(text)
                close()
                state.clear()
            }
            item(SelectionAction.Copy, "复制") {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", selected()))
                close()
                state.clear()
            }
            item(SelectionAction.All, "全选") { state.selectAll() }
            item(SelectionAction.Search, "搜索") {
                val text = selected()
                close()
                try {
                    context.startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, text))
                } catch (_: android.content.ActivityNotFoundException) {
                    android.widget.Toast.makeText(context, "未找到可用的搜索应用", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }) { content() }
}

@Composable
internal fun QuoteChip(state: ComposerState) {
    val quote = state.quote ?: return
    val colors = Dsh.colors
    Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        .border(1.dp, colors.borderL1, RoundedCornerShape(13.dp)).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        DIcon(R.drawable.dsw_context_injection_outline, size = 16.dp, tint = colors.labelSecondary)
        Text(quote.replace(Regex("\\s+"), " "), Modifier.weight(1f, fill = false).padding(start = 7.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = DshType.s14, color = colors.labelPrimary)
        Box(Modifier.size(44.dp).clip(CircleShape).clickable { state.quote = null }, contentAlignment = Alignment.Center) {
            DIcon(R.drawable.dsw_close_circle_fill, size = 18.dp, tint = colors.labelSecondary, contentDescription = "移除引用")
        }
    }
}
