package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.*
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.feature.settings.defaultPresets

internal class TemporaryChat {
    val messages = mutableStateListOf<Pair<String, String>>()
    var input by mutableStateOf(androidx.compose.ui.text.input.TextFieldValue())
    var instruction by mutableStateOf("")
    var busy by mutableStateOf(false)
    var error by mutableStateOf("")
}

@Composable
internal fun TemporaryPane(chat: TemporaryChat, send: () -> Unit, stop: () -> Unit, onMenu: () -> Unit) {
    val context = LocalContext.current
    val restriction = remember { defaultPresets(context).getString("restriction") }
    val messages = chat.messages
    val readAloud = rememberReadAloud(chat)
    var editing by remember { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.isScrollInProgress to scroll.canScrollForward }.collect { (moving, below) ->
            if (moving || !below) follow = !below
        }
    }
    LaunchedEffect(messages.size, chat.busy) {
        if (chat.busy || follow) scroll.scrollToItem(messages.size)
    }
    val prompt = stringResource(R.string.temporary_instruction)
    val skin = LocalSkin.current
    val bubbleWidth = skin.userMaxWidth
    Column(Modifier.fillMaxSize().chatBackground().statusBarsPadding().navigationBarsPadding().imePadding()) {
        ChatTopBar(stringResource(R.string.temporary_chat_title), onMenu, onTitle = { editing = !editing })
        Column(Modifier.fillMaxSize().padding(horizontal = skin.margin.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (messages.isEmpty() || editing) Text(restriction, style = DshType.xs13, color = Dsh.colors.labelSecondary)
            if (editing) DInput(chat.instruction, { chat.instruction = it }, placeholder = prompt, singleLine = false)
            Box(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), state = scroll, verticalArrangement = Arrangement.spacedBy((skin.gap + 4).dp)) {
                itemsIndexed(messages) { index, (role, text) ->
                    if (role == "user") Column(Modifier.fillMaxWidth(), horizontalAlignment = skin.userAlignment) {
                        UserBubble(text, Modifier.widthIn(max = bubbleWidth), onDisclosure = {})
                    } else Column {
                        ReplySurface { ReplyLinkPreview { SelectionContainer { ReplyMarkdown(text) } } }
                        ReadAloudButton(readAloud, index.toString()) { speechPlainText(text) }
                    }
                }
                item { if (chat.busy) WaitingCandies() else Spacer(Modifier.height(1.dp)) }
            }
            if (scroll.canScrollForward) Box(Modifier.align(Alignment.BottomCenter)) {
                BackToBottomButton(chat.busy, chat.error.isNotEmpty(), false) {
                    scope.launch { scroll.animateScrollToItem(messages.size) }
                }
            }
            }
            if (chat.error.isNotEmpty()) {
                val issue = diagnoseTurn(io.github.jackwener.dsh.core.session.TurnError("llm", chat.error, null, null))
                CardSurface(Dsh.colors.warnLabel, Modifier.fillMaxWidth(), compact = true) {
                    Text("${issue.label} · ${issue.code} · ${issue.title}", style = DshType.s14)
                    Text("${issue.cause} ${issue.advice}", style = DshType.xs13, color = Dsh.colors.labelSecondary)
                }
            }
            SugarComposerFrame(chat.input, { chat.input = it }, 0,
                stringResource(R.string.sugar_composer_hint), !chat.busy && chat.input.text.isNotBlank(), send,
                leading = {}, controls = {}, stop = chat.busy, onStop = stop)
        }
    }
}
