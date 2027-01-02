package io.github.jackwener.dsh.feature.conversation

import android.content.Intent
import io.github.jackwener.dsh.core.ecosystem.JianSpace
import io.github.jackwener.dsh.core.ecosystem.explicitJianSpace
import io.github.jackwener.dsh.core.ecosystem.cancelJianSpace
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DRadioButton
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.choiceTile
import androidx.compose.ui.semantics.Role
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DCheckbox
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.elevated
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.session.ApprovalOutcome
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.PendingApproval
import io.github.jackwener.dsh.core.session.PendingPermission
import io.github.jackwener.dsh.core.session.PendingTakeover
import io.github.jackwener.dsh.core.session.TakeoverAnswer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.clickable
import io.github.jackwener.dsh.core.session.PendingQuestion
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.platform.SHIZUKU_WHAT
import io.github.jackwener.dsh.feature.settings.PermissionCatalog
import io.github.jackwener.dsh.feature.settings.ShellGuideActions
import io.github.jackwener.dsh.feature.settings.ShellGuideBody
import io.github.jackwener.dsh.feature.settings.rememberShellGuideFlow
import io.github.jackwener.dsh.feature.settings.rememberShellState
import io.github.jackwener.dsh.feature.settings.localAdbOf
import io.github.jackwener.dsh.feature.settings.LocalAdbControls
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.feature.settings.isZh

/** Message sends a normal user turn. It cannot answer Yes, grant access or choose an option. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CardActions(requestKey: String, busy: Boolean, onMessage: ((String) -> Boolean)?,
                        actions: @Composable () -> Unit) {
    var typing by remember(requestKey) { mutableStateOf(false) }
    var draft by remember(requestKey) { mutableStateOf("") }
    var sent by remember(requestKey) { mutableStateOf(false) }
    var expired by remember(requestKey) { mutableStateOf(false) }
    val canSend = !busy && !sent
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (typing && onMessage != null) {
            Text(stringResource(if (expired) R.string.card_expired else R.string.card_message_skips),
                style = DshType.xs13, color = Dsh.colors.labelSecondary)
            val focus = remember { androidx.compose.ui.focus.FocusRequester() }
            DInput(draft, { draft = it }, Modifier.fillMaxWidth().focusRequester(focus),
                placeholder = stringResource(R.string.card_input), singleLine = false, maxLines = 3, enabled = canSend)
            LaunchedEffect(requestKey) { focus.requestFocus() }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                DButton(stringResource(R.string.cancel), { typing = false }, variant = BtnVariant.Ghost, enabled = canSend)
                DButton(stringResource(R.string.card_message_send), {
                    if (canSend && draft.isNotBlank()) {
                        sent = onMessage(draft)
                        expired = !sent
                    }
                }, enabled = canSend && draft.isNotBlank() && !expired)
            }
        } else {
            androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onMessage != null) DButton(stringResource(R.string.card_say), { typing = true },
                    variant = BtnVariant.Ghost, enabled = canSend)
                actions()
            }
        }
    }
}


@Composable
private fun AttentionCard(strip: String, answered: Boolean, requestKey: String, onMessage: ((String) -> Boolean)?, body: @Composable ColumnScope.() -> Unit, actions: @Composable () -> Unit) {
    val c = Dsh.colors
    val settled = rememberSettled(400)
    // 对照稿 v1: whatever waits on the user reads in the coral 待确认 candy.
    val candy = io.github.jackwener.dsh.core.designsystem.SugarCandy.Confirm
    val edge = if (c.isDark) candy.end.copy(alpha = .4f) else candy.edge
    val ink = if (c.isDark) candy.start else candy.ink
    val stripFill = if (c.isDark) Modifier.background(candy.end.copy(alpha = .13f)) else Modifier.background(candy.softBrush)
    Column(Modifier.fillMaxWidth().ignoreTapsUntil(settled).elevated(Radius.xl, edge, 6.dp).border(1.5.dp, edge, Radius.xl).clip(Radius.xl).background(c.inputMajor)) {
        Row(Modifier.fillMaxWidth().then(stripFill).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (answered) Spinner(10.dp, ink) else io.github.jackwener.dsh.core.designsystem.SugarCandyMark(candy, 14.dp)
            Spacer(Modifier.width(8.dp))
            Text(strip, style = DshType.xs13.copy(lineHeight = DshType.xxs12.lineHeight, fontWeight = androidx.compose.ui.text.font.FontWeight(600)), color = ink)
        }
        Column(Modifier.weight(1f, fill = false).heightIn(max = 336.dp).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = body)
        CardActions(requestKey, answered, onMessage, actions)
    }
}

@Composable
private fun PromptFrame(icon: Int, category: String?, title: String, busy: Boolean,
                        body: @Composable ColumnScope.() -> Unit, footer: @Composable ColumnScope.() -> Unit) {
    val c = Dsh.colors
    val settled = rememberSettled(400)
    CardSurface(modifier = Modifier.fillMaxWidth().ignoreTapsUntil(settled)) {
        Column(Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(max = 340.dp)
            .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val tint = if (icon == R.drawable.dsw_question_outline) c.selectionAccent else c.warnLabel
                Box(Modifier.size(40.dp).background(tint.copy(alpha = .1f), Radius.md), contentAlignment = Alignment.Center) {
                    if (busy) Spinner(16.dp, tint) else DIcon(icon, size = 20.dp, tint = tint)
                }
                Column(Modifier.weight(1f)) {
                    if (!category.isNullOrBlank()) Text(category, style = DshType.xxs12, color = c.labelSecondary)
                    Text(title, style = DshType.base16m, color = c.labelPrimary)
                }
            }
            body()
        }
        footer()
    }
}

/** Sending a comment skips the request. A draft must never double as consent. */
@Composable
private fun DecisionActions(requestKey: String, busy: Boolean, onMessage: ((String) -> Boolean)?,
                            cancel: String, onCancel: () -> Unit, actions: @Composable (Boolean) -> Unit) {
    val c = Dsh.colors
    var draft by remember(requestKey) { mutableStateOf("") }
    var expired by remember(requestKey) { mutableStateOf(false) }
    var sent by remember(requestKey) { mutableStateOf(false) }
    val enabled = !busy && !expired && !sent
    val decide = enabled && draft.isBlank()
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.weight(1f).widthIn(min = 52.dp)) {
            DButton(cancel, onCancel, Modifier.heightIn(min = 44.dp), variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = decide)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) { actions(decide) }
    }
    if (onMessage != null) {
        if (expired || draft.isNotBlank()) Text(stringResource(if (expired) R.string.card_expired else R.string.card_message_skips),
            style = DshType.xxs12, color = if (expired) c.error else c.labelSecondary)
        DInput(draft, { draft = it }, Modifier.fillMaxWidth(), placeholder = stringResource(R.string.card_input),
            singleLine = false, maxLines = 3, enabled = enabled, trailing = {
                ComposerSendAction(enabled && draft.isNotBlank(), sendLabel = R.string.card_send_skip) {
                    sent = onMessage(draft.trim())
                    expired = !sent
                }
            })
    }
}

/** A message skips the pending action. Only the two approval buttons can authorize it. */
@Composable
fun ApprovalCard(a: PendingApproval, onMessage: ((String) -> Boolean)? = null, onAnswer: (ApprovalOutcome) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    var answered by remember(a.requestKey) { mutableStateOf(false) }
    var details by remember(a.requestKey) { mutableStateOf(false) }
    ReenableAfter(answered) { answered = false }
    val info = ToolPresentation.info(a.toolName)
    val args = remember(a.toolName, a.arguments, a.reason) { approvalDisplayArgs(a.toolName, a.arguments, a.reason) }
    val files = remember(a.toolName, args) { approvalFileSummary(a.toolName, args) }
    val shell = a.toolName in shellApprovalTools
    val reason = a.reason?.trim()?.takeIf { it.isNotEmpty() }
    val deviceArgs = deviceApprovalPayload(a.toolName, reason)
    val plainReason = reason?.takeUnless { deviceArgs != null || it.startsWith("${a.toolName}:") || it.startsWith('{') || it.startsWith('[') }
        ?.substringBefore("\n{")
    val raw = a.arguments?.trim()?.takeUnless { it.isEmpty() || it == "{}" } ?: deviceArgs ?: reason?.takeUnless { it == plainReason }
    val pseudo = Block.Tool("", a.callId ?: "", a.toolName, a.arguments.orEmpty(), args, ToolState.Running, null, null, null, 0, null)
    val extensionAction = if (a.toolName == "extension_manage") extensionApprovalAction(args) else null
    val summary = when {
        extensionAction != null && args != null -> extensionApprovalTarget(args)
        !shell && files == null && args != null -> ToolPresentation.summary(context, pseudo)
        else -> null
    }
    val title = when {
        files != null -> if (files.paths.size == 1) stringResource(files.action) else stringResource(R.string.prompt_file_count, stringResource(files.action), files.paths.size)
        extensionAction != null -> stringResource(extensionAction) + " · " +
            when (args?.approvalString("kind")) {
                "magpie" -> "Magpie"
                "skill" -> stringResource(R.string.ext_skills)
                else -> stringResource(R.string.sugar_plugins)
            }
        shell -> stringResource(R.string.approval_run_command)
        a.toolName == "screen_tap" && args?.approvalString("kind") == "long" -> stringResource(R.string.approval_long_press)
        a.toolName == "screen_tap" && args?.approvalString("routeId") != null -> stringResource(R.string.approval_route)
        info.title == R.string.tool_generic -> stringResource(R.string.approval_invoke, a.toolName)
        else -> stringResource(info.title)
    }
    val action = if (a.toolName == "screen_type" && args != null) {
        val value = (args["text"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        when {
            value == null -> title
            value.isEmpty() -> stringResource(R.string.approval_clear_field)
            value.isBlank() -> stringResource(R.string.approval_whitespace)
            args["append"].toString() == "true" -> stringResource(R.string.approval_append_text, value)
            else -> stringResource(R.string.approval_type_text, value)
        } + if (args["submit"].toString() == "true") stringResource(R.string.approval_search_after) else ""
    } else listOfNotNull(title, summary?.takeIf { it.isNotBlank() && it != plainReason }).joinToString(" · ")
    val description = if (a.toolName.startsWith("screen_") && args != null)
        stringResource(if (args.approvalString("screen") == "main") R.string.run_main_screen else R.string.run_agent_screen, action)
    else action
    val write = a.toolName in setOf("file_write", "write") && files != null
    PromptFrame(info.icon, stringResource(R.string.sugar_ask),
        if (files != null) title else stringResource(R.string.approval_action, description), answered, body = {
        if (extensionAction != null && args?.approvalString("kind") == "magpie" &&
            args.approvalString("action") in setOf("install", "update", "enable")) {
            Text(stringResource(R.string.mp_trust), style = DshType.xs13, color = c.labelSecondary)
        }
        a.modelPurpose?.takeUnless { it == plainReason || it == description }?.let {
            Text(stringResource(R.string.approval_purpose, it), style = DshType.s14, color = c.labelSecondary,
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (files != null) SelectionContainer {
            Column(Modifier.fillMaxWidth().background(c.hover, Radius.md).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                files.paths.take(if (details) files.paths.size else 3).forEach { (from, to) ->
                    if (to == null) {
                        val name = from.substringAfterLast('/').substringAfterLast('\\')
                        Text(name.ifEmpty { from }, style = DshType.s14m, color = c.labelPrimary)
                        if (name.isNotEmpty() && name != from) Text(from.dropLast(name.length), style = DshType.mono13, color = c.labelSecondary)
                    } else {
                        Text(stringResource(R.string.approval_from_path, from), style = DshType.mono13, color = c.labelSecondary)
                        Text(stringResource(R.string.approval_to_path, to), style = DshType.mono13, color = c.labelPrimary)
                    }
                }
                if (!details && files.paths.size > 3) Text(stringResource(R.string.prompt_more_files, files.paths.size - 3),
                    style = DshType.xs13, color = c.warnLabel)
            }
        }
        if (plainReason != null) Text(plainReason, style = DshType.xs13, color = c.labelSecondary)
        if (a.risk == Risk.dangerous) Tag(stringResource(R.string.risk_dangerous), Tone.Error)
        else if (a.risk == Risk.sensitive) Tag(stringResource(R.string.risk_sensitive), Tone.Warn)
        if (write) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            DIcon(R.drawable.dsw_warning_triangle_outline, size = 16.dp, tint = c.warnLabel)
            Text(stringResource(if (args?.get("append").toString() == "true") R.string.prompt_append else R.string.prompt_overwrite),
                style = DshType.xs13m, color = c.warnLabel)
        }
        if (a.risk == Risk.dangerous) Text(stringResource(R.string.approval_dangerous_note), style = DshType.xs13, color = c.error)
        if (shell && files == null && !details) args?.approvalString("command")?.let {
            Text(it, style = DshType.mono13, color = c.labelPrimary, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (raw != null) {
            Row(Modifier.heightIn(min = 40.dp).pressable({ details = !details }), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (details) R.string.approval_hide_details else R.string.approval_show_details),
                    style = DshType.xs13m, color = c.labelSecondary)
                Chevron(Modifier.padding(start = 4.dp), open = details)
            }
            androidx.compose.animation.AnimatedVisibility(details) {
                SelectionContainer {
                    Text(a.toolName + "\n\n" + (if (shell) args?.approvalString("command") ?: raw else prettyJson(raw)),
                        style = DshType.mono13, color = c.labelSecondary)
                }
            }
        }
        if (a.screenGroup) Text(stringResource(R.string.approval_screen_scope), style = DshType.xxs12, color = c.labelSecondary)
        if (write && a.canAllowTurn) Text(stringResource(R.string.prompt_write_turn), style = DshType.xxs12, color = c.labelSecondary)
    }) {
        DecisionActions(a.requestKey, answered, onMessage, stringResource(R.string.reject), {
            answered = true
            onAnswer(ApprovalOutcome.Reject)
        }) { enabled ->
            if (a.canAllowTurn) PromptButton(stringResource(R.string.approval_allow_turn), enabled) {
                answered = true
                onAnswer(ApprovalOutcome.AllowTurn)
            }
            PromptButton(stringResource(R.string.approval_allow_once), enabled, primary = true) {
                answered = true
                onAnswer(ApprovalOutcome.AllowOnce)
            }
        }
    }
}

/** The composer slot's permission wait: the Shizuku guide for shell steps, else the Android permission card. */
@Composable
fun PermissionCard(p: PendingPermission, onMessage: ((String) -> Boolean)? = null, onAnswer: (Boolean) -> Unit) {
    if (p.what == SHIZUKU_WHAT) ShizukuCard(p, onMessage, onAnswer) else SystemPermissionCard(p, onMessage, onAnswer)
}

/** Share the wireless setup with Settings. ShellGate resumes when the selected route is ready. */
@Composable
private fun ShizukuCard(p: PendingPermission, onMessage: ((String) -> Boolean)? = null, onAnswer: (Boolean) -> Unit) {
    val (access, s) = rememberShellState()
    val context = LocalContext.current
    val adb = remember { localAdbOf(context) }
    val a by adb.state.collectAsStateWithLifecycle()
    var answered by remember(p.requestKey) { mutableStateOf(false) }
    val viaAdb = adb.supported && (a.pairedOn || !s.ready)
    AttentionCard(stringResource(R.string.shz_strip), answered || a.shellReady(s.ready), p.requestKey, onMessage, body = {
        val tool = stringResource(ToolPresentation.info(p.toolName).title)
        if (viaAdb) {
            Text(stringResource(R.string.adb_jit_body, tool), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            LocalAdbControls()
        } else ShellGuideBody(s, tool)
    }) {
        if (viaAdb) {
            DButton(stringResource(R.string.shz_decline), { answered = true; onAnswer(false) }, variant = BtnVariant.Outline, enabled = !answered)
        } else ShellGuideActions(s, rememberShellGuideFlow(access, s), onDecline = { answered = true; onAnswer(false) }, enabled = !answered)
    }
}

/**
 * Just-in-time Android permission card in the composer slot: 拒绝 / 去授权, then 继续 after the
 * user comes back from the system page (auto-continues when the permission is now granted).
 */
@Composable
private fun SystemPermissionCard(p: PendingPermission, onMessage: ((String) -> Boolean)? = null, onAnswer: (Boolean) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val zh = isZh()
    val item = remember(p.permissionId) { p.permissionId?.let { PermissionCatalog.byId(it) } }
    var launched by remember(p.requestKey) { mutableStateOf(false) }
    var answered by remember(p.requestKey) { mutableStateOf(false) }
    ReenableAfter(answered) { answered = false }
    /** "Don't ask again": the system dialog no longer shows, so 去授权 opens the app's settings page. */
    var blocked by remember(p.requestKey) { mutableStateOf(false) }
    fun systemBlocked() = item?.runtime?.singleOrNull()?.let { PermissionCatalog.systemBlocked(context, it) } == true
    var restricted by remember(p.requestKey) { mutableStateOf(systemBlocked()) }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        restricted = systemBlocked()
        if (!restricted && res.values.any { it }) { answered = true; onAnswer(true) }
        else { launched = true; blocked = PermissionCatalog.permanentlyDenied(context, res.keys) }
    }
    val screen = if (item?.id == "accessibility") io.github.jackwener.dsh.feature.settings.rememberScreenAccess() else null
    LaunchedEffect(p.requestKey, launched, screen?.connected) {
        if (launched && !answered && screen?.connected == true) { answered = true; onAnswer(true) }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, item, launched) {
        val obs = LifecycleEventObserver { _, e ->
            if (screen == null && e == Lifecycle.Event.ON_RESUME && launched && !answered) {
                restricted = systemBlocked()
                if (!restricted && item?.check?.invoke(context) == true) { answered = true; onAnswer(true) }
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    PromptFrame(R.drawable.dsw_shield_outline, stringResource(R.string.perm_card_strip), item?.title(zh) ?: p.what, answered, body = {
        Text(stringResource(R.string.perm_card_body, stringResource(ToolPresentation.info(p.toolName).title)), style = DshType.xs13, color = c.labelSecondary)
        (screen?.state?.hint?.let { stringResource(it) } ?: item?.why(zh))?.let { Text(it, style = DshType.xs13, color = c.labelTertiary) }
        if (restricted || blocked) Text(stringResource(if (restricted) R.string.permission_system_blocked else R.string.perm_denied_forever), style = DshType.xxs12, color = c.labelSecondary)
        if (item?.restrictedSetting == true && screen?.state?.hint == null) Text(stringResource(R.string.restricted_hint), style = DshType.xxs12, color = c.labelSecondary)
        if (item == null) Text(stringResource(R.string.perm_card_manual), style = DshType.xxs12, color = c.labelSecondary)
    }) {
        DecisionActions(p.requestKey, answered, onMessage, stringResource(R.string.skip), { answered = true; onAnswer(false) }) { enabled ->
            if (screen != null) {
                if (screen.connected) PromptButton(stringResource(R.string.continue_), enabled, primary = true) { answered = true; onAnswer(true) }
                else if (screen.canOpen) PromptButton(stringResource(R.string.screen_settings), enabled, primary = true) {
                    launched = true
                    screen.open()
                }
            } else if (item != null) PromptButton(stringResource(if (restricted || blocked) R.string.open_system_settings else R.string.go_grant), enabled, primary = !launched) {
                val rt = item.runtime
                if (rt != null && !blocked && !restricted) runtime.launch(rt.toTypedArray())
                else (item.intent(context) ?: PermissionCatalog.appDetails(context)).let { i ->
                    runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { context.startActivity(PermissionCatalog.appDetails(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    launched = true
                }
            }
            if (screen == null && (launched || item == null)) PromptButton(stringResource(R.string.continue_), enabled, primary = true) { answered = true; onAnswer(true) }
        }
    }
}

/**
 * Takeover card (docs/AGENT-SCREEN-V2.md §2): 跳过 / 我来处理, then — with the app on the user's
 * screen — 不做了 / 我自己做完了 / 处理好了.
 */
@Composable
fun TakeoverCard(t: PendingTakeover, onMessage: ((String) -> Boolean)? = null, onAnswer: (TakeoverAnswer) -> Unit) {
    val c = Dsh.colors
    var answered by remember(t.requestKey, t.stage) { mutableStateOf(false) }
    ReenableAfter(answered) { answered = false }
    fun answer(a: TakeoverAnswer) { answered = true; onAnswer(a) }
    AttentionCard(stringResource(R.string.takeover_title), answered, t.requestKey, onMessage.takeIf { t.stage == PendingTakeover.Stage.Asking }, body = {
        Text(t.reason, style = DshType.s14m.copy(lineHeight = DshType.base16.lineHeight), color = c.labelPrimary)
        Tag(stringResource(takeoverKind(t.kind)), Tone.Warn)
        if (t.stage == PendingTakeover.Stage.HandedOver)
            Text(stringResource(if (t.moved) R.string.takeover_moved else R.string.takeover_here), style = DshType.xs13, color = c.labelSecondary)
    }) {
        if (t.stage == PendingTakeover.Stage.Asking) {
            DButton(stringResource(R.string.takeover_skip), { answer(TakeoverAnswer.Skip) }, variant = BtnVariant.Outline, enabled = !answered)
            DButton(stringResource(R.string.takeover_start), { answer(TakeoverAnswer.Start) }, enabled = !answered)
        } else {
            DButton(stringResource(R.string.takeover_abort), { answer(TakeoverAnswer.Abort) }, variant = BtnVariant.Outline, enabled = !answered)
            DButton(stringResource(R.string.takeover_done_by_user), { answer(TakeoverAnswer.DoneByUser) }, variant = BtnVariant.Outline, enabled = !answered)
            DButton(stringResource(R.string.takeover_handled), { answer(TakeoverAnswer.Handled) }, enabled = !answered)
        }
    }
}

private fun takeoverKind(kind: String) = when (kind) {
    "login" -> R.string.takeover_kind_login
    "captcha" -> R.string.takeover_kind_captcha
    "payment" -> R.string.takeover_kind_payment
    "secure_page" -> R.string.takeover_kind_secure_page
    "choose" -> R.string.takeover_kind_choose
    else -> R.string.takeover_kind_other
}

/** Native request only. Model-authored questions cannot turn into browser authorization. */
@Composable
private fun JianSpaceCard(q: PendingQuestion, choose: (JianSpace) -> Unit, cancel: () -> Unit) {
    val c = Dsh.colors
    var input by remember(q.requestKey) { mutableStateOf("") }
    var sent by remember(q.requestKey) { mutableStateOf(false) }
    val settled = rememberSettled(400)
    fun finish(space: JianSpace?) {
        if (!settled() || sent) return
        sent = true
        if (space == null) cancel() else choose(space)
    }
    val parsed = explicitJianSpace(input)
    val cancelling = cancelJianSpace(input)
    Column(Modifier.fillMaxWidth().ignoreTapsUntil(settled).elevated(Radius.xl, c.borderL2, 6.dp)
        .clip(Radius.xl).background(c.inputMajor).heightIn(max = 400.dp).verticalScroll(rememberScrollState())
        .padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("选择简浏览器空间", style = DshType.base16m, color = c.labelPrimary)
                Text("仅用于本次任务", style = DshType.xs13, color = c.labelSecondary)
            }
            DButton("取消", { finish(null) }, variant = BtnVariant.Ghost, enabled = !sent)
        }
        JianSpace.entries.forEach { space ->
            Row(Modifier.fillMaxWidth().clip(Radius.md).background(c.bgModule)
                .pressable({ finish(space) }, Radius.md).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DIcon(if (space == JianSpace.AI) R.drawable.dsw_shield_outline else R.drawable.dsw_globe_outline,
                    size = 20.dp, tint = c.selectionAccent)
                Column(Modifier.weight(1f)) {
                    Text(space.label, style = DshType.s14m, color = c.labelPrimary)
                    Text(space.description, style = DshType.xs13, color = c.labelSecondary)
                }
                DIcon(R.drawable.dsw_chevron_right_outline, tint = c.labelSecondary)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DInput(input, { input = it.take(160) }, Modifier.weight(1f), "也可打字或语音输入空间名")
            DButton(if (cancelling) "取消" else "确定", { finish(parsed) }, enabled = !sent && (parsed != null || cancelling))
        }
        if (input.isNotBlank() && parsed == null && !cancelling) {
            Text("请明确选择一个空间，例如「用 AI 空间」", style = DshType.xs13, color = c.labelSecondary)
        }
    }
}

/** dsh QuestionComposer — replaces the composer: options with index badges, custom answer, pager. */
/** Empty selection and no custom text is the existing skipped-answer wire format. */
internal class QuestionAnswers(private val questions: List<PendingQuestion.Question>) {
    var page by mutableStateOf(0)
        private set
    private val answers = mutableStateMapOf<String, Pair<List<String>, String?>>()
    val current get() = questions[page]
    val selected get() = answers[current.id]?.first.orEmpty()
    val custom get() = answers[current.id]?.second.orEmpty()
    val answered get() = selected.isNotEmpty() || custom.isNotBlank()
    val last get() = page == questions.lastIndex

    fun choose(label: String) {
        val labels = when {
            !current.multi -> listOf(label)
            label in selected -> selected - label
            else -> selected + label
        }
        answers[current.id] = labels to null
    }

    fun type(text: String) {
        answers[current.id] = emptyList<String>() to text
    }

    fun back() { if (page > 0) page-- }

    fun advance(skip: Boolean, submit: (Map<String, Pair<List<String>, String?>>) -> Unit) {
        if (skip) answers.remove(current.id) else if (!answered) return
        if (!last) page++ else submit(questions.associate { it.id to (answers[it.id] ?: (emptyList<String>() to null)) })
    }
}

@Composable
internal fun PromptReceipt(text: String) {
    Text(text, Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
        style = DshType.xxs12m, color = Dsh.colors.labelSecondary)
}

@Composable
internal fun PromptButton(label: String, enabled: Boolean, primary: Boolean = false, onClick: () -> Unit) {
    DButton(label, onClick, Modifier.heightIn(min = 44.dp), variant = if (primary) BtnVariant.Info else BtnVariant.Outline,
        size = BtnSize.Sm, enabled = enabled)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun PromptHeader(title: String, context: String? = null, actions: @Composable () -> Unit) {
    val c = Dsh.colors
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
        Text(title, Modifier.weight(1f).widthIn(min = 96.dp).align(Alignment.CenterVertically), style = DshType.s14m, color = c.labelPrimary)
        // Keep question actions in one fixed reading order.  In particular, skip
        // must stay immediately to the left of next/submit on narrow screens.
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            actions()
            if (context != null) Text(context, Modifier.padding(start = 2.dp).align(Alignment.CenterVertically), style = DshType.xxs12, color = c.labelSecondary)
        }
    }
}

@Composable
fun QuestionCard(q: PendingQuestion, onSubmit: (Map<String, Pair<List<String>, String?>>) -> Unit, onSkip: () -> Unit) {
    if (q.jianSpaceCard) {
        JianSpaceCard(q, { onSubmit(mapOf("space" to (listOf(it.label) to null))) }, onSkip)
        return
    }
    if (q.questions.isEmpty()) return
    val answers = remember(q.requestKey) { QuestionAnswers(q.questions) }
    val c = Dsh.colors
    var submitting by remember(q.requestKey) { mutableStateOf(false) }
    val question = answers.current
    fun advance(skip: Boolean) {
        if (!submitting && answers.current.id == question.id) answers.advance(skip) {
            submitting = true
            onSubmit(it)
        }
    }
    ReenableAfter(submitting) { submitting = false }
    val page = if (q.questions.size > 1) "${answers.page + 1} / ${q.questions.size}" else null
    key(question.id) {
        PromptFrame(R.drawable.dsw_question_outline, listOfNotNull(question.header, page).joinToString(" · "),
            question.text, submitting, body = {
            q.localPreview?.let { image ->
                var open by remember(q.requestKey) { mutableStateOf(false) }
                if (open) io.github.jackwener.dsh.feature.sessiondetails.PreviewBitmapLightbox(image.asImageBitmap()) { open=false }
                androidx.compose.foundation.Image(image.asImageBitmap(), "A / B 网页选项", Modifier.fillMaxWidth().heightIn(max=170.dp).clickable { open=true })
                q.showPage?.let { DButton("查看原网页",it,variant=BtnVariant.Outline) }
            }
            question.detail?.let { Text(it, Modifier.padding(top = 4.dp), style = DshType.xs13, color = c.labelSecondary) }
            question.options.forEach { opt ->
                val on = opt.label in answers.selected
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).border(1.dp, c.borderL2, Radius.md)
                    .choiceTile(on, Radius.md, enabled = !submitting, role = if (question.multi) Role.Checkbox else Role.RadioButton) {
                        answers.choose(opt.label)
                    }.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (question.multi) DCheckbox(on, null) else DRadioButton(on, null)
                    Column(Modifier.weight(1f)) {
                        Text(opt.label, style = DshType.s14m.copy(lineHeight = DshType.body.lineHeight), color = c.labelPrimary)
                        opt.description?.let { Text(it, style = DshType.xs13, color = c.labelTertiary, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
                    }
                }
            }
            if (question.allowCustom) DInput(answers.custom, answers::type, Modifier.fillMaxWidth(),
                placeholder = stringResource(R.string.q_custom), singleLine = false, maxLines = 3, enabled = !submitting)
        }) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
                if (answers.page > 0) PromptButton(stringResource(R.string.card_previous), !submitting) { answers.back() }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
                    DButton(stringResource(R.string.skip), { advance(true) }, Modifier.heightIn(min = 44.dp),
                        variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = !submitting)
                    PromptButton(stringResource(if (answers.last) R.string.submit else R.string.next),
                        !submitting && answers.answered, primary = true) { advance(false) }
                }
            }
        }
    }
}

@Composable
fun FieldLabel(text: String) = Text(text, style = DshType.xs13.copy(fontWeight = FontWeight(500)), color = Dsh.colors.labelSecondary)

/** A card stays answered (buttons disabled) while the reply is in flight; re-enable if it is still here after a while. */
@Composable
private fun ReenableAfter(answered: Boolean, ms: Long = 15_000, reset: () -> Unit) {
    LaunchedEffect(answered) { if (answered) { delay(ms); reset() } }
}
