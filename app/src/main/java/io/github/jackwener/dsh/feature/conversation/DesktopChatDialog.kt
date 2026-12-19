package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.remote.DesktopChat
import io.github.jackwener.dsh.core.remote.DesktopFailure
import io.github.jackwener.dsh.core.remote.DesktopMessage
import io.github.jackwener.dsh.core.remote.DesktopModel
import io.github.jackwener.dsh.core.remote.DesktopReply
import io.github.jackwener.dsh.core.remote.DesktopRow
import io.github.jackwener.dsh.core.remote.phoneCatalog
import io.github.jackwener.dsh.core.remote.RemoteHost
import io.github.jackwener.dsh.core.remote.RemoteState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@Composable
internal fun DesktopEntry(open: () -> Unit) {
    DButton(stringResource(R.string.desktop_chats), open, Modifier.fillMaxWidth(), BtnVariant.Outline)
}

@Composable
internal fun DesktopChatDialog(vm: HomeViewModel, host: RemoteHost, state: RemoteState?, close: () -> Unit) {
    var row by remember(host.id, state) { mutableStateOf<DesktopRow?>(null) }
    val drafts = remember(host.id) { mutableStateMapOf<String, String>() }
    val back = { if (row == null) close() else row = null }
    val colors = Dsh.colors
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(colors.bgBase).safeDrawingPadding().imePadding().padding(horizontal = 14.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                DButton(stringResource(if (row == null) R.string.close else R.string.back), back, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text(row?.title?.takeIf(String::isNotBlank) ?: stringResource(R.string.desktop_chats), style = DshType.s14m,
                        color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(row?.project ?: host.displayName, style = DshType.xxs12, color = colors.labelSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            when {
                state is RemoteState.Connecting -> Text(stringResource(R.string.loading), color = colors.labelSecondary)
                state !is RemoteState.Connected -> DButton(stringResource(R.string.remote_reconnect), { vm.connectRemote(host.id) })
                !state.desktop -> DesktopWarning("unsupported")
                else -> key(host.id, state.generation) {
                    val chat = remember { vm.desktopChat(host.id, state) }
                    val selected = row
                    if (selected == null) DesktopList(chat, state.cwd) { row = it }
                    else key(selected.id) {
                        DesktopConversation(chat, selected.id, drafts[selected.id].orEmpty()) { drafts[selected.id] = it }
                    }
                }
            }
        }
    }
}

private suspend fun desktopError(error: Exception, writing: Boolean = false): String {
    currentCoroutineContext().ensureActive()
    return (error as? DesktopFailure)?.reason ?: if (writing) "uncertain" else "unavailable"
}

@Composable
private fun DesktopWarning(reason: String) {
    Text(stringResource(when (reason) {
        "locked" -> R.string.desktop_locked
        "unsupported" -> R.string.desktop_upgrade
        "hidden" -> R.string.desktop_hidden
        "busy" -> R.string.desktop_busy
        "command" -> R.string.desktop_command_error
        "model" -> R.string.desktop_model_error
        "uncertain" -> R.string.desktop_uncertain
        else -> R.string.desktop_failed
    }), Modifier.padding(vertical = 8.dp), style = DshType.xs13m, color = Dsh.colors.info)
}

@Composable
private fun DesktopList(chat: DesktopChat, cwd: String, open: (DesktopRow) -> Unit) {
    val colors = Dsh.colors
    val scope = rememberCoroutineScope()
    var caps by remember { mutableStateOf<DesktopReply?>(null) }
    var sessions by remember { mutableStateOf(emptyList<DesktopRow>()) }
    var next by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    fun load(offset: Int = 0, create: String? = null) {
        if (loading) return
        loading = true
        error = null
        scope.launch {
            try {
                if (create != null) {
                    val id = checkNotNull(chat.request("create") { if (chat.assistants) put("assistant", create) }.id)
                    open(DesktopRow(id, "", cwd, false, System.currentTimeMillis(), create))
                } else {
                    if (offset == 0 && chat.assistants) {
                        caps = chat.request("capabilities").also { if (it.version != 2) throw DesktopFailure("unsupported") }
                    }
                    val page = chat.request("list") { put("offset", offset) }
                    sessions = if (offset == 0) page.sessions else (sessions + page.sessions).distinctBy { it.id }
                    next = page.next
                }
            } catch (failure: Exception) {
                error = desktopError(failure, create != null)
                if (error == "locked") sessions = emptyList()
            } finally { loading = false }
        }
    }
    LaunchedEffect(chat) { load() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(cwd, Modifier.weight(1f), style = DshType.xxs12, color = colors.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        IconBtn(R.drawable.dsw_refresh_outline, { load() }, contentDescription = stringResource(R.string.desktop_refresh), enabled = !loading)
        if (!chat.assistants || caps?.dsh == true) DButton(if (caps?.codex == true) "+ DSH" else stringResource(R.string.new_session), { load(create = "dsh") }, variant = BtnVariant.Outline, size = BtnSize.Sm,
            enabled = !loading && error == null)
    }
    error?.let { DesktopWarning(it) }
    if (caps?.codex == true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.desktop_codex_scope), Modifier.weight(1f), style = DshType.xxs12, color = colors.labelSecondary)
            DButton("+ Codex", { load(create = "codex") }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !loading && error == null)
        }
    }
    if (sessions.isNotEmpty()) DInput(search, { search = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp),
        placeholder = stringResource(R.string.desktop_search))
    val groups = sessions.filterNot { it.id == "codex:new" && caps?.codex == true }.filter { it.title.contains(search, true) || it.project.contains(search, true) }.groupBy { if (it.assistant == "codex") "Codex · ${it.project}" else it.project }
    LazyColumn(Modifier.fillMaxSize()) {
        if (groups.isEmpty() && error == null && !loading) item {
            Text(stringResource(R.string.desktop_empty), Modifier.padding(vertical = 20.dp), color = colors.labelSecondary)
        }
        groups.forEach { (project, entries) ->
            item { Text(project, Modifier.padding(top = 14.dp, bottom = 6.dp), style = DshType.xs13m, color = colors.info) }
            items(entries, key = { it.id }) { entry ->
                Column(Modifier.fillMaxWidth().pressable({ if (!loading) open(entry) }, Radius.md).padding(10.dp)) {
                    Text(entry.title.ifBlank { stringResource(R.string.desktop_untitled) }, style = DshType.s14m,
                        color = colors.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(date.format(Date(entry.updated)) + if (entry.running) " · " + stringResource(R.string.desktop_running) else "",
                        color = colors.labelSecondary, style = DshType.xxs12)
                }
            }
        }
        if (loading) item { Text(stringResource(R.string.loading), color = colors.labelSecondary) }
        else next?.let { offset -> item { DButton(stringResource(R.string.desktop_more), { load(offset) }, variant = BtnVariant.Ghost) } }
    }
}

@Composable
private fun ColumnScope.DesktopConversation(chat: DesktopChat, id: String, draft: String, edit: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val colors = Dsh.colors
    val scroll = rememberLazyListState()
    var history by remember { mutableStateOf<DesktopReply?>(null) }
    var models by remember { mutableStateOf(emptyList<DesktopModel>()) }
    var commands by remember { mutableStateOf(emptyList<String>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }
    var menu by remember { mutableStateOf("") }
    val lifecycle = LocalLifecycleOwner.current

    suspend fun read(older: Boolean = false) {
        val current = history
        val page = chat.request("read", id) {
            if (older) put("before", current?.messages?.firstOrNull()?.seq ?: 0L)
        }
        history = when {
            current == null -> page
            older -> page.copy(messages = page.messages + current.messages, cursor = current.cursor)
            else -> {
                val prefix = current.messages.takeWhile { it.seq < (page.messages.firstOrNull()?.seq ?: 0L) }
                page.copy(messages = prefix + page.messages, more = if (prefix.isEmpty()) page.more else current.more)
            }
        }
    }

    fun action(write: Boolean = false, operation: suspend () -> Unit) {
        if (busy) return
        menu = ""
        busy = true
        error = null
        scope.launch {
            try { operation() }
            catch (failure: Exception) {
                error = desktopError(failure, write)
                if (error == "hidden" || error == "locked") history = null
            } finally { busy = false }
        }
    }

    LaunchedEffect(chat, refresh) {
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                if (!busy) read()
                while (true) {
                    delay(if (history?.running == true) 1500L else 4500L)
                    if (busy) continue
                    val status = chat.request("status", id)
                    if (!busy && (status.running != history?.running || status.cursor != null && status.cursor != history?.cursor)) read()
                }
            } catch (failure: Exception) {
                error = desktopError(failure)
                if (error == "hidden" || error == "locked") history = null
            }
        }
    }
    val page = history
    val route = page?.selected
    val enabled = page != null && !page.running && !busy
    fun select(model: DesktopModel, effort: String) = action(true) {
        chat.request("select", id) {
            put("provider", model.provider)
            put("model", model.model)
            put("effort", effort)
        }
        read()
    }
    fun choose(kind: String) = action {
        if (kind == "commands") {
            commands = chat.request("commands", id).commands
            if (commands.isEmpty()) throw DesktopFailure("command")
        } else {
            models = chat.request("models", id).models.filterNot { it.stale }
            if (models.isEmpty()) throw DesktopFailure("model")
        }
        menu = kind
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(when {
            busy || page == null && error == null -> R.string.loading
            page?.running == true -> R.string.desktop_running
            id.startsWith("codex:") -> R.string.desktop_codex_scope
            else -> R.string.desktop_approval
        }), Modifier.weight(1f), style = DshType.xxs12, color = colors.labelSecondary)
        IconBtn(R.drawable.dsw_refresh_outline, { error = null; refresh++ }, enabled = !busy,
            contentDescription = stringResource(R.string.desktop_refresh))
    }
    error?.let { DesktopWarning(it) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, reverseLayout = true) {
        items(page?.messages.orEmpty().asReversed(), key = { it.seq }) { DesktopBubble(it) }
        if (page?.more == true) item {
            DButton(stringResource(R.string.desktop_older), { action { read(true) } }, variant = BtnVariant.Ghost, enabled = !busy)
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.weight(1f)) {
            DesktopChoice(route?.model ?: stringResource(R.string.desktop_model), enabled) { choose("models") }
        }
        Box(Modifier.weight(.72f)) {
            DesktopChoice(route?.effort?.ifBlank { null } ?: stringResource(R.string.desktop_effort), enabled && route != null) { choose("models") }
        }
        if (!id.startsWith("codex:")) Box {
            DButton(stringResource(R.string.desktop_command), { choose("commands") }, variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = enabled)
            DMenu(menu == "commands", { menu = "" }) {
                commands.forEach { command -> MenuItem("/$command", { edit("/$command $draft"); menu = "" }) }
            }
        }
    }
    if (menu == "models") RemoteModelPicker(
        current = route,
        models = models,
        onDismiss = { menu = "" },
        onConfirm = { picked -> select(picked, picked.effort) },
    )
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DInput(draft, { if (it.length <= 32_000) edit(it) }, Modifier.weight(1f), placeholder = stringResource(R.string.desktop_placeholder),
            singleLine = false, maxLines = 5, enabled = !busy)
        DButton(stringResource(R.string.desktop_send), {
            val text = draft.trim()
            action(true) {
                val result = chat.request(if (text.startsWith('/')) "execute" else "send", id) {
                    put("text", text)
                    put("requestId", UUID.randomUUID().toString())
                }
                check(result.accepted)
                edit("")
                read()
                scroll.scrollToItem(0)
            }
        }, enabled = enabled && draft.isNotBlank() && !(id.startsWith("codex:") && draft.trimStart().startsWith("/")))
    }
}

@Composable
private fun DesktopChoice(label: String, enabled: Boolean, open: () -> Unit) {
    val colors = Dsh.colors
    Text("$label ▾", Modifier.fillMaxWidth().background(colors.bgLayer2, Radius.md).pressable({ if (enabled) open() }, Radius.md)
        .padding(horizontal = 10.dp, vertical = 12.dp), style = DshType.xs13m, maxLines = 1, overflow = TextOverflow.Ellipsis,
        color = if (enabled) colors.labelPrimary else colors.labelSecondary)
}

@Composable
private fun DesktopBubble(item: DesktopMessage) {
    val colors = Dsh.colors
    val user = item.role == "user" || item.role == "command"
    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
        Text(if (user) stringResource(R.string.desktop_you) else "DSH", style = DshType.xxs12, color = colors.labelSecondary)
        SelectionContainer {
            Text(item.text, Modifier.background(if (user) colors.info.copy(alpha = .1f) else colors.bgLayer1, Radius.lg).padding(12.dp),
                style = DshType.s14, color = colors.labelPrimary)
        }
    }
}

@Composable
private fun RemoteModelPicker(
    current: DesktopModel?,
    models: List<DesktopModel>,
    loading: Boolean = false,
    failed: Boolean = false,
    onDismiss: () -> Unit,
    onRetry: () -> Unit = {},
    onConfirm: (DesktopModel) -> Unit,
) {
    val colors = Dsh.colors
    val providers = remember(models) { models.map { it.provider }.distinct() }
    var provider by remember(models, current) { mutableStateOf(current?.provider ?: providers.firstOrNull().orEmpty()) }
    var modelId by remember(models, current) { mutableStateOf(current?.model.orEmpty()) }
    var effort by remember(models, current) { mutableStateOf(current?.effort.orEmpty()) }
    var query by remember(models) { mutableStateOf("") }
    val providerModels = models.filter { it.provider == provider }
    val selected = providerModels.firstOrNull { it.model == modelId }
    val shown = providerModels.filter { query.isBlank() || it.name.contains(query, true) || it.model.contains(query, true) }
    val effortOptions = selected?.efforts.orEmpty().map { it.id to it.name }.let(::reasoningSteps)

    LaunchedEffect(providers, provider) {
        if (provider !in providers) provider = providers.firstOrNull().orEmpty()
    }
    LaunchedEffect(providerModels, modelId) {
        if (selected == null && providerModels.isNotEmpty()) {
            val first = providerModels.first()
            modelId = first.model
            effort = ""
        } else if (selected != null && effort.isNotBlank() && selected.efforts.none { it.id == effort }) {
            effort = ""
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(colors.bgBase.copy(alpha = .68f))) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.92f)
                    .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .background(ChatPalette.composer).safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.desktop_model), style = DshType.base16m, color = colors.labelPrimary)
                        Text(
                            current?.name ?: stringResource(R.string.desktop_model),
                            style = DshType.xxs12, color = colors.labelSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DButton(stringResource(R.string.cancel), onDismiss, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                }
                when {
                    loading -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.loading), color = colors.labelSecondary)
                    }
                    failed || models.isEmpty() -> Column(
                        Modifier.fillMaxWidth().weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(stringResource(R.string.desktop_model_error), color = colors.labelSecondary)
                        DButton(stringResource(R.string.remote_reconnect), onRetry, variant = BtnVariant.Outline, size = BtnSize.Sm)
                    }
                    else -> {
                        if (effortOptions.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.desktop_effort), Modifier.padding(start = 4.dp, end = 8.dp),
                                    style = DshType.xxs12m, color = colors.labelSecondary)
                                DButton(stringResource(R.string.desktop_default), { effort = "" },
                                    variant = if (effort.isBlank()) BtnVariant.Primary else BtnVariant.Ghost,
                                    size = BtnSize.Sm)
                                ReasoningRail(effortOptions, effort.takeIf { it.isNotBlank() }, Modifier.weight(1f)) {
                                    effort = it.orEmpty()
                                }
                            }
                        }
                        DInput(query, { query = it }, Modifier.fillMaxWidth(),
                            placeholder = stringResource(R.string.desktop_search), minHeight = 38.dp)
                        Row(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(16.dp)).background(colors.bgLayer3).padding(3.dp)) {
                            LazyColumn(
                                Modifier.weight(.34f).fillMaxHeight(),
                                contentPadding = PaddingValues(vertical = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                items(providers, key = { it }) { candidate ->
                                    val active = candidate == provider
                                    Text(
                                        candidate,
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                            .background(if (active) colors.selectedFill else Color.Transparent)
                                            .pressable({ provider = candidate; query = "" }, Radius.md)
                                            .padding(horizontal = 9.dp, vertical = 11.dp),
                                        style = DshType.xs13m,
                                        color = if (active) colors.selectedInk else colors.labelSecondary,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            LazyColumn(
                                Modifier.weight(.66f).fillMaxHeight().clip(RoundedCornerShape(topEnd = 13.dp, bottomEnd = 13.dp))
                                    .background(colors.floating).padding(5.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (shown.isEmpty()) item {
                                    Text(stringResource(R.string.search_models_none), Modifier.padding(8.dp),
                                        style = DshType.s14, color = colors.labelSecondary)
                                }
                                items(shown, key = { "${it.provider}/${it.model}" }) { model ->
                                    val active = model.model == modelId && model.provider == provider
                                    Row(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                            .background(if (active) colors.selectedFill else colors.floating)
                                            .pressable({
                                                provider = model.provider
                                                modelId = model.model
                                                effort = if (current?.provider == model.provider && current.model == model.model) current.effort else ""
                                            }, Radius.md).padding(horizontal = 9.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(model.name, Modifier.weight(1f), style = DshType.xs13m,
                                            color = if (active) colors.selectedInk else colors.labelPrimary,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        if (active) DIcon(R.drawable.dsw_check_outline, size = 16.dp, tint = colors.selectedInk)
                                    }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DButton(stringResource(R.string.cancel), onDismiss, Modifier.weight(1f), BtnVariant.Ghost)
                            DButton(stringResource(R.string.apply),
                                { selected?.let { onConfirm(it.copy(effort = effort)) } },
                                Modifier.weight(1f), BtnVariant.Primary, enabled = selected != null)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PhonePicker(vm: ConversationController, host: String, id: String, connection: RemoteState.Connected, running: Boolean) = key(host, id, connection) {
    var chosen by remember { mutableStateOf(vm.phoneModels.choice(host, id)) }
    var menu by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf<DesktopReply?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(menu, reload) {
        if (!menu) return@LaunchedEffect
        failed = false
        catalog = null
        try {
            catalog = vm.phoneEngine(host).phoneCatalog(connection)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            failed = true
        }
    }
    fun save(model: DesktopModel) {
        if (running) return
        vm.phoneModels.save(host, id, model)
        chosen = model
        menu = false
    }
    val route = chosen ?: catalog?.selected
    Box(Modifier.fillMaxWidth()) {
        val label = route?.let { it.name + if (it.effort.isBlank()) "" else " · ${it.effort}" } ?: stringResource(R.string.desktop_model)
        DesktopChoice(label, !running) { menu = true }
        if (menu && !running) RemoteModelPicker(
            current = route,
            models = catalog?.models.orEmpty(),
            loading = catalog == null && !failed,
            failed = failed,
            onDismiss = { menu = false },
            onRetry = { reload++ },
            onConfirm = ::save,
        )
    }
}
