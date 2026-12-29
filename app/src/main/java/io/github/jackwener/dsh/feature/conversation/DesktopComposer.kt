package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
internal fun DesktopBubble(row: DesktopReplyRow, speaker: ReadAloud, streaming: Boolean, open: Boolean, toggle: () -> Unit) {
    val item = row.message
    if (item.role == "user" || item.role == "command") {
        val prompt = remember(item.role, item.text) { item.desktopPrompt() }
        val body = prompt?.body ?: item.text
        val width = (LocalConfiguration.current.screenWidthDp * .82f).dp
        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            prompt?.files?.forEach { name -> DesktopAttachmentCard(name, Modifier.widthIn(max = width)) }
            if (body.isNotBlank()) UserBubble(body, Modifier.widthIn(max = width), offline = true, onDisclosure = {})
        }
    } else {
        Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = if (streaming) 2.dp else 16.dp)) {
            if (row.process.isNotEmpty()) {
                val colors = Dsh.colors
                Row(Modifier.fillMaxWidth().background(if (colors.isDark) colors.bgModule else ChatPalette.detail, Radius.lg)
                    .pressable(toggle, Radius.lg).heightIn(min = 44.dp).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    ProcessMark(if (streaming) SugarCandy.Think else SugarCandy.Done,
                        if (streaming) SugarActivity.Thinking.glyph else R.drawable.dsw_check_outline, streaming)
                    val tools = row.process.count { it.tool != null }
                    Text(if (tools > 0) stringResource(R.string.desktop_tool_count, tools) else stringResource(R.string.reply_process_label),
                        Modifier.weight(1f), style = DshType.xs13m, color = colors.labelSecondary)
                    Text(stringResource(if (open) R.string.magpie_collapse else R.string.magpie_expand),
                        style = DshType.xxs12, color = ChatPalette.mutedInk)
                    Chevron(open = open)
                }
                if (open) DesktopProcess(row.process)
            }
            if (row.processOnly) return@Column
            Box(Modifier.fillMaxWidth().padding(top = if (row.process.isEmpty()) 4.dp else 10.dp, bottom = 4.dp)) {
                ReplyLinkPreview { ChatSelection { ReplyMarkdown(item.text, streaming = streaming, offlinePreview = true) } }
            }
            if (streaming) return@Column
            item.stats?.let { ReplyUsage("desktop:" + item.seq, it.metrics()) }
            Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                ReplyTextActions(item.seq.toString(), speaker, copy = { replyTextForCopy(item.text) },
                    speech = { speechPlainText(replyTextForCopy(item.text)) })
                item.stats?.end?.let { end ->
                    Text(Fmt.stamp(androidx.compose.ui.platform.LocalContext.current, end), Modifier.padding(start = 11.dp),
                        style = DshType.xxs12, color = ChatPalette.mutedInk, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun DesktopAttachmentCard(name: String, modifier: Modifier) {
    val colors = Dsh.colors
    val ext = name.substringAfterLast('.', "").uppercase().takeIf { it.length in 1..10 && it.all(Char::isLetterOrDigit) }
    val icon = when (ext) {
        "ZIP", "TAR", "GZ", "7Z", "RAR" -> R.drawable.dsw_archive_outline
        "KT", "PY", "JS", "TS", "JSON", "CSS", "HTML", "XML", "SH" -> R.drawable.dsw_code_outline
        else -> R.drawable.sugar_doc_outline
    }
    Row(modifier.widthIn(min = 184.dp).background(colors.bgModule, Radius.lg)
        .border(1.dp, colors.borderL2, Radius.lg).padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).background(colors.link.copy(alpha = .09f), Radius.sm), contentAlignment = Alignment.Center) {
            DIcon(icon, size = 21.dp, tint = colors.link)
        }
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = DshType.s14m, color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            val label = stringResource(R.string.desktop_referenced_file)
            Text(if (ext == null) label else "$ext · $label", style = DshType.xxs12, color = colors.labelSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun DesktopComposer(draft: String, edit: (String) -> Unit, model: DesktopModel?, enabled: Boolean,
                             busy: Boolean, codex: Boolean, onModel: () -> Unit, onCommands: () -> Unit,
                             commands: List<String>, dismiss: () -> Unit, focusRequest: Int, onEdit: () -> Unit,
                             pickFile: (() -> Unit)?, hasFile: Boolean, web: Boolean = false, cleartext: Boolean = false,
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
            placeholder = stringResource(if (web) R.string.remote_web_send else if (codex) R.string.desktop_codex_hint else R.string.desktop_placeholder),
            canSend = enabled && (draft.isNotBlank() || hasFile) && !((codex || hasFile) && draft.trimStart().startsWith('/')),
            onSend = send,
            leading = {
                if (pickFile != null) IconBtn(R.drawable.dsw_paperclip_outline, pickFile, enabled = !busy,
                    size = 44.dp, iconSize = 21.dp, tint = Dsh.colors.labelSecondary,
                    contentDescription = stringResource(R.string.desktop_pick_upload))
                if (!web && !codex) Box {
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
                if (web) Text(if (cleartext) stringResource(R.string.remote_web_transport) else "DSH Web",
                    style = DshType.xxs12m, color = if (cleartext) Dsh.colors.error else ChatPalette.mutedInk)
                else SugarModelChip(label ?: stringResource(R.string.desktop_model),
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
