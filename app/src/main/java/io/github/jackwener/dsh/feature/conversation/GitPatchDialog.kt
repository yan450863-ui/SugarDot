package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.jackwener.dsh.core.designsystem.*

@Composable
internal fun GitPatchDialog(hash: String, base: String?, patch: String, close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(.95f).fillMaxHeight(.82f).background(Dsh.colors.floating, RoundedCornerShape(20.dp)).padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("文件差异", Modifier.weight(1f), style = DshType.base16m, color = workInk)
                Text("关闭", Modifier.pressable(close).padding(10.dp), style = DshType.s14m, color = workBlue)
            }
            Text((base?.take(7) ?: "上版或空树") + " → " + hash.take(7), Modifier.padding(bottom = 12.dp),
                style = DshType.xs13m, color = workMuted)
            val lines = remember(patch) { patch.lines() }
            LazyColumn(Modifier.weight(1f)) {
                items(lines) { line ->
                    val color = when {
                        line.startsWith("diff --git") || line.startsWith("@@") -> workBlue
                        line.startsWith('+') -> Dsh.colors.success
                        line.startsWith('-') -> Dsh.colors.error
                        else -> workInk
                    }
                    Text(line, Modifier.fillMaxWidth().background(if (color == workInk) workBase else color.copy(alpha = .09f))
                        .padding(horizontal = 6.dp, vertical = 2.dp), color = color,
                        style = DshType.xxs12.copy(fontFamily = FontFamily.Monospace))
                }
            }
        }
    }
}
