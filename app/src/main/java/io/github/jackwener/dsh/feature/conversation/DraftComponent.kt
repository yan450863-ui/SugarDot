package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.extensions.MarketCard

/** A local draft attachment. Its payload is included only when the user sends. */
internal data class DraftComponent(val label: String, val body: String, val boardId: String? = null, val request: String = "")

internal fun MarketCard.attachment() = DraftComponent(title.ifBlank { name }.take(100), text(), request = "DSH · " + version)

internal fun splitMarketCards(text: String): Pair<String, List<DraftComponent>> {
    if (MarketCard.PREFIX !in text) return text to emptyList()
    val cards = mutableListOf<DraftComponent>()
    val body = text.split("\n\n").filter { paragraph ->
        val card = MarketCard.parse(paragraph) ?: return@filter true
        cards.add(card.attachment())
        false
    }
    return body.joinToString("\n\n") to cards
}

@Composable
internal fun DraftComponentTile(part: DraftComponent, onLongPress: (() -> Unit)? = null, remove: (() -> Unit)? = null) {
    var preview by remember(part) { mutableStateOf(false) }
    val open = LocalBoard.current
    val c = Dsh.colors
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.size(width = 112.dp, height = 98.dp).clip(shape)
        .background(c.selectionAccent.copy(alpha = if (c.isDark) .18f else .085f))
        .pressable({ if (part.boardId != null && open != null) open(part.boardId) else preview = true }, shape, onLongClick = onLongPress)
        .padding(start = 10.dp, end = 4.dp)) {
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            DIcon(if (part.boardId != null) R.drawable.sugar_board else R.drawable.dsw_enhance_outline, size = 19.dp, tint = c.selectionAccent)
            Spacer(Modifier.weight(1f))
            if (remove != null) IconBtn(R.drawable.dsw_close_outline, remove, size = 40.dp, iconSize = 14.dp,
                contentDescription = stringResource(R.string.remove_attachment))
        }
        Text(if (part.boardId != null) stringResource(R.string.software_skill_canvas) else part.label,
            Modifier.padding(end = 4.dp), style = DshType.xs13m, color = c.labelPrimary,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (part.request.isNotBlank()) Text(part.request, style = DshType.xs13, color = c.labelSecondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (preview) DDialog({ preview = false }, part.label, buttons = {
        DButton(stringResource(R.string.close), { preview = false })
    }) {
        val card = MarketCard.parse(part.body)
        val info = if (card == null) part.body else listOf(card.name + " · " + card.version,
            card.requires.takeIf { it.isNotBlank() }?.let { "DSH " + it }, card.source).filterNotNull().joinToString("\n\n")
        SelectionContainer { Text(info, style = DshType.s14, color = c.labelPrimary) }
    }
}
