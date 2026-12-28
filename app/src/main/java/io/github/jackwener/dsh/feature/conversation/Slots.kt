package io.github.jackwener.dsh.feature.conversation

import android.content.Intent
import io.github.jackwener.dsh.core.ecosystem.JianSpace
import io.github.jackwener.dsh.core.ecosystem.explicitJianSpace
import io.github.jackwener.dsh.core.ecosystem.cancelJianSpace
import io.github.jackwener.dsh.core.designsystem.DIcon
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.IconBtn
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
import io.github.jackwener.dsh.feature.settings.localAdbStateLabel
import io.github.jackwener.dsh.feature.settings.wirelessDebuggingIntent
import io.github.jackwener.dsh.core.platform.ShellState
import io.github.jackwener.dsh.core.platform.adb.LocalAdbState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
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
    Column(Modifier.fillMaxWidth().ignoreTapsUntil(settled).elevated(Radius.xl, candy.edge, 6.dp).border(1.5.dp, candy.edge, Radius.xl).clip(Radius.xl).background(c.inputMajor)) {
        Row(Modifier.fillMaxWidth().background(candy.softBrush).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (answered) Spinner(10.dp, candy.ink) else io.github.jackwener.dsh.core.designsystem.SugarCandyMark(candy, 14.dp)
            Spacer(Modifier.width(8.dp))
            Text(strip, style = DshType.xs13.copy(lineHeight = DshType.xxs12.lineHeight, fontWeight = androidx.compose.ui.text.font.FontWeight(600)), color = candy.ink)
        }
        Column(Modifier.weight(1f, fill = false).heightIn(max = 336.dp).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = body)
        CardActions(requestKey, answered, onMessage, actions)
    }
}

/** dsh ApprovalCard — replaces the composer: 拒绝 / 允许一次 / 始终允许. */
@Composable
fun ApprovalCard(a: PendingApproval, onMessage: ((String) -> Boolean)? = null, onAnswer: (ApprovalOutcome) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    var answered by remember(a.requestKey) { mutableStateOf(false) }
    var details by remember(a.requestKey) { mutableStateOf(false) }
    ReenableAfter(answered) { answered = false }
    var forSession by remember(a.requestKey) { mutableStateOf(false) }
    val info = ToolPresentation.info(a.toolName)
    val args = remember(a.toolName, a.arguments, a.reason) { approvalDisplayArgs(a.toolName, a.arguments, a.reason) }
    val files = remember(a.toolName, args) { approvalFileSummary(a.toolName, args) }
    val shell = a.toolName in shellApprovalTools
    val reason = a.reason?.trim()?.takeIf { it.isNotEmpty() }
    val technicalReason = reason?.takeIf { it.startsWith("${a.toolName}:") }
    val plainReason = reason?.takeUnless { it == technicalReason || it.startsWith('{') || it.startsWith('[') }
    val raw = a.arguments?.trim()?.takeUnless { it.isEmpty() || it == "{}" } ?: reason?.takeUnless { it == plainReason }
    val pseudo = Block.Tool("", a.callId ?: "", a.toolName, a.arguments.orEmpty(), args, ToolState.Running, null, null, null, 0, null)
    val summary = if (!shell && files == null && args != null) ToolPresentation.summary(context, pseudo) else null
    AttentionCard(stringResource(R.string.waiting_approval), answered, a.requestKey, onMessage, body = {
        Text(when {
            files != null -> stringResource(files.action) + " · ${files.paths.size} 项"
            shell -> stringResource(R.string.approval_run_command)
            plainReason != null -> plainReason
            else -> stringResource(info.title)
        },
            style = DshType.s14m.copy(fontSize = DshType.base16.fontSize * 0.94f, lineHeight = DshType.base16.lineHeight), color = c.labelPrimary)
        if (a.risk == Risk.dangerous) Tag(stringResource(R.string.risk_dangerous), Tone.Error)
        else if (a.risk == Risk.sensitive) Tag(stringResource(R.string.risk_sensitive), Tone.Warn)
        if (a.toolName in setOf("file_write", "write") && files != null) {
            Text(if (args?.get("append").toString() == "true") "在文件末尾追加" else "若文件已存在，将覆盖原内容",
                style = DshType.xs13m, color = c.warnLabel)
        }
        if (files != null) SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                files.paths.take(if (details) files.paths.size else 3).forEach { (from, to) ->
                    if (to == null) Text(from, style = DshType.mono13, color = c.labelSecondary)
                    else Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringResource(R.string.approval_from_path, from), style = DshType.mono13, color = c.labelSecondary)
                        Text(stringResource(R.string.approval_to_path, to), style = DshType.mono13, color = c.labelPrimary)
                    }
                }
                if (!details && files.paths.size > 3) Text("另有 ${files.paths.size - 3} 项，展开详情查看",
                    style = DshType.xs13, color = c.warnLabel)
            }
        }
        if (plainReason != null && files != null) Text(plainReason, style = DshType.xs13, color = c.labelSecondary)
        if (!summary.isNullOrBlank()) Text(summary, style = DshType.xs13, color = c.labelSecondary)
        if (a.risk == Risk.dangerous) Text(stringResource(R.string.approval_dangerous_note), style = DshType.xs13, color = c.labelSecondary)
        if (raw != null) {
            DButton(stringResource(if (details) R.string.approval_hide_details else R.string.approval_show_details),
                { details = !details }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
            if (details) SelectionContainer {
                Text("${a.toolName}\n\n${if (shell) args?.approvalString("command") ?: raw else prettyJson(raw)}",
                    style = DshType.mono13, color = c.labelSecondary)
            }
        }
        if (a.canAlwaysAllow) Row(Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .pressable({ if (!answered) forSession = !forSession }, Radius.md),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DCheckbox(forSession, null)
            Text(stringResource(R.string.approval_allow_session), style = DshType.xs13, color = c.labelSecondary)
        }
    }) {
        DButton(stringResource(R.string.skip), { answered = true; onAnswer(ApprovalOutcome.Reject) },
            variant = BtnVariant.Outline, enabled = !answered)
        DButton(stringResource(if (forSession) R.string.approval_allow_session else R.string.card_confirm), {
            answered = true
            onAnswer(if (forSession && a.canAlwaysAllow) ApprovalOutcome.AllowSession else ApprovalOutcome.AllowOnce)
        }, enabled = !answered)
    }
}

/** The composer slot's permission wait: the Shizuku guide for shell steps, else the Android permission card. */
@Composable
fun PermissionCard(p: PendingPermission, onMessage: ((String) -> Boolean)? = null, onAnswer: (Boolean) -> Unit) {
    if (p.what == SHIZUKU_WHAT) ShizukuCard(p, onMessage, onAnswer) else SystemPermissionCard(p, onMessage, onAnswer)
}

/**
 * Just-in-time shell card: the Shizuku guide for the current state (install / open / authorize), or,
 * when DSH's own ADB channel is set up but cannot connect right now (#71), how to bring that back.
 * The waiting call resumes on its own once either is ready (ShellGate watches both); 不用了 lets
 * the tool take its non-shell path or tell the model, and is remembered for the session.
 */
@Composable
private fun ShizukuCard(p: PendingPermission, onMessage: ((String) -> Boolean)? = null, onAnswer: (Boolean) -> Unit) {
    val (access, s) = rememberShellState()
    val flow = rememberShellGuideFlow(access, s)
    val context = LocalContext.current
    val adb = remember { localAdbOf(context) }
    val a by adb.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var answered by remember(p.requestKey) { mutableStateOf(false) }
    // Someone who chose the ADB channel over Shizuku gets its guide, not "install Shizuku".
    val viaAdb = a.pairedOn && !a.ready && !s.ready && s == ShellState.NotInstalled
    AttentionCard(stringResource(R.string.shz_strip), answered || s.ready || a.ready, p.requestKey, onMessage, body = {
        if (viaAdb) {
            Text(stringResource(R.string.adb_jit_title), style = DshType.s14m.copy(lineHeight = DshType.base16.lineHeight), color = Dsh.colors.labelPrimary)
            Text(stringResource(R.string.adb_jit_body, stringResource(ToolPresentation.info(p.toolName).title)), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            Text(localAdbStateLabel(context, a), style = DshType.xxs12, color = Dsh.colors.labelTertiary)
        } else {
            ShellGuideBody(s, stringResource(ToolPresentation.info(p.toolName).title))
            if (adb.supported && a == LocalAdbState.NotPaired && !s.ready) Text(stringResource(R.string.adb_jit_alt), style = DshType.xxs12, color = Dsh.colors.labelTertiary)
        }
    }) {
        if (viaAdb) {
            DButton(stringResource(R.string.shz_decline), { answered = true; onAnswer(false) }, variant = BtnVariant.Outline, enabled = !answered)
            DButton(stringResource(R.string.shz_dev_options), { runCatching { context.startActivity(wirelessDebuggingIntent()) } }, variant = BtnVariant.Outline, enabled = !answered)
            DButton(stringResource(R.string.adb_retry), { scope.launch { adb.connect(userInitiated = true) } }, enabled = !answered && a != LocalAdbState.Connecting)
        } else ShellGuideActions(s, flow, onDecline = { answered = true; onAnswer(false) }, enabled = !answered)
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
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.any { it }) { answered = true; onAnswer(true) }
        else { launched = true; blocked = PermissionCatalog.permanentlyDenied(context, res.keys) }
    }
    val screen = if (item?.id == "accessibility") io.github.jackwener.dsh.feature.settings.rememberScreenAccess() else null
    LaunchedEffect(p.requestKey, launched, screen?.connected) {
        if (launched && !answered && screen?.connected == true) { answered = true; onAnswer(true) }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, item, launched) {
        val obs = LifecycleEventObserver { _, e ->
            if (screen == null && e == Lifecycle.Event.ON_RESUME && launched && !answered && item?.check?.invoke(context) == true) { answered = true; onAnswer(true) }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    AttentionCard(stringResource(R.string.perm_card_strip), answered, p.requestKey, onMessage, body = {
        Text(item?.title(zh) ?: p.what, style = DshType.s14m.copy(lineHeight = DshType.base16.lineHeight), color = c.labelPrimary)
        Text(stringResource(R.string.perm_card_body, stringResource(ToolPresentation.info(p.toolName).title)), style = DshType.xs13, color = c.labelSecondary)
        (screen?.state?.hint?.let { stringResource(it) } ?: item?.why(zh))?.let { Text(it, style = DshType.xs13, color = c.labelTertiary) }
        if (blocked) Text(stringResource(R.string.perm_denied_forever), style = DshType.xxs12, color = c.labelSecondary)
        if (item?.restrictedSetting == true && screen?.state?.hint == null) Text(stringResource(R.string.restricted_hint), style = DshType.xxs12, color = c.labelSecondary)
        if (item == null) Text(stringResource(R.string.perm_card_manual), style = DshType.xxs12, color = c.labelSecondary)
    }) {
        DButton(stringResource(R.string.skip), { answered = true; onAnswer(false) }, variant = BtnVariant.Outline, enabled = !answered)
        if (screen != null) {
            if (screen.connected) DButton(stringResource(R.string.continue_), { answered = true; onAnswer(true) }, enabled = !answered)
            else if (screen.canOpen) DButton(stringResource(R.string.screen_settings), {
                launched = true
                screen.open()
            }, enabled = !answered)
        } else if (item != null) DButton(stringResource(if (blocked) R.string.open_system_settings else R.string.go_grant), {
            val rt = item.runtime
            if (rt != null && !blocked) runtime.launch(rt.toTypedArray())
            else if (rt != null) runCatching { context.startActivity(PermissionCatalog.appDetails(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            else (item.intent(context) ?: PermissionCatalog.appDetails(context)).let { i ->
                runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { context.startActivity(PermissionCatalog.appDetails(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                launched = true
            }
        }, variant = if (launched) BtnVariant.Outline else BtnVariant.Primary, enabled = !answered)
        if (screen == null && (launched || item == null)) DButton(stringResource(R.string.continue_), { answered = true; onAnswer(true) }, enabled = !answered)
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
@Composable
fun QuestionCard(q: PendingQuestion, onMessage: ((String) -> Boolean)? = null, onSubmit: (Map<String, Pair<List<String>, String?>>) -> Unit, onSkip: () -> Unit) {
    if (q.jianSpaceCard) {
        JianSpaceCard(q, { onSubmit(mapOf("space" to (listOf(it.label) to null))) }, onSkip)
        return
    }
    val c = Dsh.colors
    var page by remember(q.requestKey) { mutableStateOf(0) }
    val selected = remember(q.requestKey) { mutableStateMapOf<String, Set<String>>() }
    val custom = remember(q.requestKey) { mutableStateMapOf<String, String>() }
    var submitting by remember(q.requestKey) { mutableStateOf(false) }
    var invalid by remember(q.requestKey) { mutableStateOf(false) }
    val question = q.questions.getOrNull(page) ?: return
    val settled = rememberSettled(400)
    LaunchedEffect(submitting) { if (submitting) { delay(15_000); submitting = false } }
    Column(Modifier.fillMaxWidth().ignoreTapsUntil(settled).elevated(Radius.xl, c.borderL2, 6.dp).clip(Radius.xl).background(c.inputMajor)) {
        Column(Modifier.weight(1f, fill = false).heightIn(max = 460.dp).verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 12.dp, top = 12.dp)) {
            q.localPreview?.let { image ->
                var open by remember(q.requestKey) { mutableStateOf(false) }
                if (open) io.github.jackwener.dsh.feature.sessiondetails.PreviewBitmapLightbox(image.asImageBitmap()) { open=false }
                androidx.compose.foundation.Image(image.asImageBitmap(), "A / B 网页选项", Modifier.fillMaxWidth().heightIn(max=170.dp).clickable { open=true })
                q.showPage?.let { DButton("查看原网页",it,variant=BtnVariant.Outline) }
            }
            question.header?.let { Text(it, style = DshType.xxxs11, color = c.labelTertiary) }
            Text(question.text, style = DshType.base16m.copy(fontSize = DshType.base16.fontSize * 0.94f, lineHeight = DshType.base16.lineHeight), color = c.labelPrimary)
            question.detail?.let { Text(it, Modifier.padding(top = 4.dp), style = DshType.xs13, color = c.labelSecondary) }
            Spacer(Modifier.size(8.dp))
            question.options.forEachIndexed { i, opt ->
                val on = opt.label in (selected[question.id] ?: emptySet())
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(Radius.md)
                    .then(if (on) Modifier.background(c.hover).border(Hairline, c.borderL2, Radius.md) else Modifier)
                    .pressable({
                        invalid = false
                        val cur = selected[question.id] ?: emptySet()
                        selected[question.id] = if (question.multi) (if (on) cur - opt.label else cur + opt.label) else setOf(opt.label)
                    }, Radius.md).padding(6.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (question.multi) Box(Modifier.padding(top = 4.dp)) { DCheckbox(on, null) }
                    else Box(Modifier.padding(top = 2.dp).size(20.dp).clip(Radius.xs).background(if (on) c.brandPrimary else c.selector), contentAlignment = Alignment.Center) {
                        Text("${i + 1}", style = DshType.xxs12m, color = if (on) c.labelOnPrimary else c.labelSecondary)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(opt.label, style = DshType.s14m.copy(lineHeight = DshType.body.lineHeight), color = c.labelPrimary)
                        opt.description?.let { Text(it, style = DshType.xs13, color = c.labelTertiary, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
                    }
                }
            }
            if (question.allowCustom) Box(Modifier.padding(vertical = 6.dp)) {
                DInput(custom[question.id] ?: "", { custom[question.id] = it; invalid = false }, placeholder = stringResource(R.string.q_custom), singleLine = false)
            }
            if (invalid) Text(stringResource(R.string.q_invalid), style = DshType.xxs12, color = c.error)
        }
        if (q.questions.size > 1) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            IconBtn(R.drawable.dsw_chevron_left_outline, { invalid = false; page-- },
                enabled = page > 0 && !submitting, contentDescription = stringResource(R.string.prev_question))
            Text("${page + 1} / ${q.questions.size}", style = DshType.xxs12, color = c.labelTertiary)
            IconBtn(R.drawable.dsw_chevron_right_outline, { invalid = false; page++ },
                enabled = page < q.questions.lastIndex && !submitting, contentDescription = stringResource(R.string.next))
        }
        CardActions(q.requestKey, submitting, onMessage) {
            DButton(stringResource(R.string.skip), { submitting = true; onSkip() },
                variant = BtnVariant.Outline, enabled = !submitting)
            val last = page == q.questions.lastIndex
            DButton(stringResource(if (submitting) R.string.submitting else if (last) R.string.card_confirm else R.string.next), {
                val has = !selected[question.id].isNullOrEmpty() || !custom[question.id].isNullOrBlank()
                if (!has) { invalid = true; return@DButton }
                if (!last) { page++; return@DButton }
                val missing = q.questions.indexOfFirst { selected[it.id].isNullOrEmpty() && custom[it.id].isNullOrBlank() }
                if (missing >= 0) { page = missing; invalid = true; return@DButton }
                submitting = true
                onSubmit(q.questions.associate { it.id to ((selected[it.id]?.toList() ?: emptyList()) to custom[it.id]) })
            }, enabled = !submitting)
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
