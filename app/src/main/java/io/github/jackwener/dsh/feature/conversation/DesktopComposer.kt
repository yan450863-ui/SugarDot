package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.DesktopMessage
import io.github.jackwener.dsh.core.remote.DesktopModel

@Composable
internal fun DesktopBubble(item: DesktopMessage, speaker: ReadAloud) {
    if (item.role == "user" || item.role == "command") {
        Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.CenterEnd) {
            UserBubble(item.text, Modifier.widthIn(max = (LocalConfiguration.current.screenWidthDp * .82f).dp),
                offline = true, onDisclosure = {})
        }
    } else {
        Column(Modifier.fillMaxWidth().padding(top = 5.dp, bottom = 4.dp)) {
            ChatSelection { DshMarkdown(item.text, chat = true, offlinePreview = true) }
            item.stats?.let { ReplyUsage("desktop:" + item.seq, it.metrics()) }
            Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                ReplyTextActions(item.seq.toString(), speaker, copy = { item.text }, speech = { speechPlainText(item.text) })
                item.stats?.end?.let { end ->
                    Text(Fmt.stamp(androidx.compose.ui.platform.LocalContext.current, end), Modifier.padding(start = 11.dp),
                        style = DshType.xxs12, color = ChatPalette.mutedInk, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
internal fun DesktopComposer(draft: String, edit: (String) -> Unit, model: DesktopModel?, enabled: Boolean,
                             busy: Boolean, codex: Boolean, onModel: () -> Unit, onCommands: () -> Unit,
                             commands: List<String>, dismiss: () -> Unit, focusRequest: Int, onEdit: () -> Unit,
                             send: () -> Unit) {
    // Keep IME selection/composition in memory. Desktop drafts never enter the phone draft journal.
    var field by remember { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
    val value = if (field.text == draft) field else TextFieldValue(draft, TextRange(draft.length))
    SideEffect { if (field.text != draft) field = value }
    val dock = LocalModelPickerDock.current
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 6.dp, bottom = 8.dp)) {
        SugarComposerFrame(
            value = value, onChange = { next ->
                if (!busy && next.text.length <= 32_000) {
                    field = next
                    if (next.text != draft) edit(next.text)
                }
            }, focusRequest = focusRequest, readOnly = busy, menuOpen = commands.isNotEmpty(),
            placeholder = stringResource(if (codex) R.string.desktop_codex_hint else R.string.desktop_placeholder),
            canSend = enabled && draft.isNotBlank() && !(codex && draft.trimStart().startsWith('/')),
            onSend = send,
            leading = {
                if (!codex) Box {
                    IconBtn(R.drawable.sugar_command_symbol, onCommands, enabled = enabled,
                        size = 48.dp, iconSize = 21.dp, tint = Dsh.colors.labelSecondary,
                        contentDescription = stringResource(R.string.desktop_command))
                    DMenu(commands.isNotEmpty(), dismiss) {
                        commands.forEach { command ->
                            MenuItem("/$command", {
                                edit("/$command $draft")
                                dismiss()
                                onEdit()
                            })
                        }
                    }
                }
            },
            controls = {
                val label = model?.let { compactModelLabel(it.name.ifBlank { it.model }.removePrefix("auto/"), it.model) }
                SugarModelChip(label ?: stringResource(R.string.desktop_model),
                    model?.let { it.provider + " · " + it.model } ?: stringResource(R.string.desktop_model),
                    dock?.open == true, enabled, onModel)
            },
            trailing = {
                if (!model?.effort.isNullOrBlank()) {
                    Text(desktopEffortLabel(model.effort), Modifier.widthIn(max = 84.dp).pressable(onModel, Radius.md, enabled)
                        .padding(horizontal = 7.dp, vertical = 12.dp), style = DshType.xxs12m, color = ChatPalette.mutedInk,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
        )
    }
}

@Composable
internal fun desktopEffortLabel(id: String, fallback: String = id): String = when (id.lowercase()) {
    "low" -> stringResource(R.string.sugar_effort_low)
    "medium" -> stringResource(R.string.sugar_effort_medium)
    "high" -> stringResource(R.string.sugar_effort_high)
    "max" -> stringResource(R.string.sugar_effort_max)
    "off" -> stringResource(R.string.sugar_effort_off)
    else -> fallback
}
