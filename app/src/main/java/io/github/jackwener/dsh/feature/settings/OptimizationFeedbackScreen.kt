package io.github.jackwener.dsh.feature.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.feedback.GitHubFeedback
import io.github.jackwener.dsh.core.feedback.GitHubFeedbackApi
import io.github.jackwener.dsh.core.feedback.GitHubIssueReceipt
import io.github.jackwener.dsh.core.feedback.OptimizationDraft
import io.github.jackwener.dsh.core.platform.Browser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OptimizationFeedbackSection(
    openGitHubLogin: () -> Unit,
    onTop: Boolean,
    vm: OptimizationFeedbackViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = Dsh.colors
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf<OptimizationDraft?>(null) }
    var replace by remember { mutableStateOf<OptimizationDraft?>(null) }
    var storeError by remember { mutableStateOf(false) }
    var openError by rememberSaveable { mutableStateOf(false) }
    var copyError by rememberSaveable { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    var publish by remember { mutableStateOf<OptimizationDraft?>(null) }
    var track by remember { mutableStateOf(false) }
    var issueInput by rememberSaveable { mutableStateOf("") }
    var unlock by remember { mutableStateOf(false) }
    val github = vm.snapshot
    val blocked = github?.attemptUnconfirmed != false || vm.githubBusy

    val draft = remember(title, body) { OptimizationDraft.from(title, body) }
    val handoff = remember(draft) { draft?.handoff() }

    suspend fun refresh() {
        try {
            pending = vm.drafts.read()
            storeError = false
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            storeError = true
        }
    }

    fun useSuggestion(value: OptimizationDraft) {
        title = value.title
        body = value.body
        openError = false
        copyError = false
    }
    LaunchedEffect(vm, onTop) { if (onTop) { refresh(); vm.reload() } }
    LaunchedEffect(vm.sentDraft) {
        val sent = vm.sentDraft ?: return@LaunchedEffect
        if (draft == sent) { title = ""; body = "" }
        vm.acknowledgeSentDraft()
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        pending?.let { suggestion ->
            SettingsCard {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(stringResource(R.string.optimization_model_draft), style = DshType.xs13m, color = colors.labelSecondary)
                    Text(suggestion.title, style = DshType.s14m)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DButton(stringResource(R.string.optimization_use_draft), {
                            if (title.isBlank() && body.isBlank()) useSuggestion(suggestion) else replace = suggestion
                        }, size = BtnSize.Sm, enabled = !discarding)
                        DButton(stringResource(R.string.optimization_discard_draft), {
                            discarding = true
                            scope.launch {
                                try {
                                    vm.drafts.discard(suggestion)
                                    refresh()
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    storeError = true
                                } finally {
                                    discarding = false
                                }
                            }
                        }, size = BtnSize.Sm, variant = BtnVariant.Ghost, enabled = !discarding)
                    }
                }
            }
        }
        if (storeError) {
            Text(stringResource(R.string.optimization_draft_error), style = DshType.xs13, color = colors.error)
            DButton(stringResource(R.string.privacy_reload), { scope.launch { refresh() } },
                size = BtnSize.Sm, variant = BtnVariant.Outline)
        }
        SettingsCard {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val login = github?.login
                if (login != null) {
                    Text(stringResource(R.string.optimization_github_signed_in, login), style = DshType.s14m)
                } else if (vm.githubConfigured) {
                    DButton(stringResource(R.string.settings_github_login), openGitHubLogin,
                        size = BtnSize.Sm, variant = BtnVariant.Outline)
                } else {
                    Text(stringResource(R.string.optimization_github_browser_only), style = DshType.xs13, color = colors.labelSecondary)
                }
                vm.errorText?.let { Text(stringResource(it), style = DshType.xs13, color = colors.error) }
                if (github == null && !vm.githubBusy) {
                    DButton(stringResource(R.string.privacy_reload), vm::reload, size = BtnSize.Sm, variant = BtnVariant.Outline)
                }
                if (github?.attemptUnconfirmed == true) {
                    Text(stringResource(R.string.optimization_github_uncertain), style = DshType.xs13, color = colors.error)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DButton(stringResource(R.string.optimization_github_check), {
                            openError = !Browser.openExternal(context,
                                "https://github.com/yan450863-ui/SugarDot/issues?q=is%3Aissue+author%3A%40me")
                        }, size = BtnSize.Sm)
                        DButton(stringResource(R.string.optimization_github_unlock), { unlock = true }, size = BtnSize.Sm,
                            variant = BtnVariant.Outline, enabled = !vm.githubBusy)
                    }
                }
                github?.receipt?.let { receipt ->
                    val label = if (github.directlySubmitted) R.string.optimization_github_receipt else R.string.optimization_github_tracked
                    val state = if (receipt.state == GitHubIssueReceipt.State.CLOSED) R.string.optimization_github_closed
                        else R.string.optimization_github_open
                    Text(stringResource(label, receipt.number, stringResource(state)), style = DshType.s14m)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DButton(stringResource(R.string.optimization_github_view), {
                            openError = !Browser.openExternal(context, receipt.url)
                        }, size = BtnSize.Sm)
                        DButton(stringResource(R.string.privacy_reload), vm::refreshReceipt, size = BtnSize.Sm,
                            variant = BtnVariant.Outline, enabled = !vm.githubBusy)
                    }
                }
                DButton(stringResource(R.string.optimization_github_track), {
                    issueInput = ""; track = true
                }, size = BtnSize.Sm, variant = BtnVariant.Outline, enabled = !vm.githubBusy)
            }
        }
        SettingsCard {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val titleLength = title.trim().let { it.codePointCount(0, it.length) }
                SettingsField(title, { title = it }, stringResource(R.string.optimization_title), Modifier.fillMaxWidth(),
                    isError = titleLength > OptimizationDraft.MAX_TITLE)
                val bodyLength = body.trim().let { it.codePointCount(0, it.length) }
                SettingsField(body, { body = it }, stringResource(R.string.optimization_body), Modifier.fillMaxWidth(),
                    minLines = 4, maxLines = 8, isError = bodyLength > OptimizationDraft.MAX_BODY_CHARS,
                    placeholder = stringResource(R.string.optimization_body_hint))
                Text(stringResource(R.string.optimization_body_count, bodyLength, OptimizationDraft.MAX_BODY_CHARS),
                    Modifier.align(Alignment.End), style = DshType.xs13, color = colors.labelSecondary)
                if (draft == null && title.isNotBlank() && body.isNotBlank()) {
                    Text(stringResource(R.string.optimization_invalid), style = DshType.xs13, color = colors.error)
                }
                Text(stringResource(R.string.optimization_public_notice), style = DshType.xs13, color = colors.labelSecondary)
                if (handoff?.copyBody == true) Text(stringResource(R.string.optimization_paste_notice),
                    style = DshType.xs13, color = colors.labelSecondary)
                if (copyError) Text(stringResource(R.string.optimization_copy_error), style = DshType.xs13, color = colors.error)
                if (openError) Text(stringResource(R.string.optimization_open_error), style = DshType.xs13, color = colors.error)
                github?.login?.let { login ->
                    DButton(stringResource(R.string.optimization_github_publish_as, login), {
                        publish = draft
                    }, Modifier.align(Alignment.End), enabled = draft != null && !blocked)
                }
                DButton(stringResource(if (handoff?.copyBody == true) R.string.optimization_copy_open else R.string.optimization_open_github), {
                    val target = handoff ?: return@DButton
                    val ready = draft ?: return@DButton
                    openError = false
                    copyError = target.copyBody && runCatching {
                        val clip = ClipData.newPlainText("SugarDot feedback", ready.body)
                        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                        checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
                    }.isFailure
                    if (!copyError) openError = !Browser.openSignIn(context, target.url, colors.isDark, colors.bgBase.toArgb())
                }, Modifier.align(Alignment.End), enabled = draft != null && !blocked)
            }
        }
    }
    publish?.let { toSend ->
        DDialog({ publish = null }, stringResource(R.string.optimization_github_publish_title), buttons = {
            DButton(stringResource(R.string.cancel), { publish = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.optimization_github_publish), {
                publish = null
                vm.publish(toSend)
            }, enabled = !blocked)
        }) {
            Text(stringResource(R.string.optimization_github_confirm_public, github?.login.orEmpty()), style = DshType.s14)
            Text(toSend.title, style = DshType.s14m)
            Text(toSend.body, style = DshType.xs13)
        }
    }
    if (track) {
        DDialog({ track = false }, stringResource(R.string.optimization_github_track), buttons = {
            DButton(stringResource(R.string.cancel), { track = false }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.optimization_github_track_save), {
                track = false
                vm.trackIssue(issueInput)
            }, enabled = !vm.githubBusy && GitHubFeedback.parseIssue(issueInput) != null)
        }) {
            SettingsField(issueInput, { issueInput = it.take(140) }, stringResource(R.string.optimization_github_issue_link))
        }
    }
    if (unlock) {
        DDialog({ unlock = false }, stringResource(R.string.optimization_github_unlock), buttons = {
            DButton(stringResource(R.string.cancel), { unlock = false }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.optimization_github_unlock_confirm), {
                unlock = false
                vm.unlockAfterCheckingGitHub()
            }, enabled = !vm.githubBusy)
        }) {
            Text(stringResource(R.string.optimization_github_unlock_hint), style = DshType.s14)
        }
    }
    replace?.let { suggestion ->
        DDialog({ replace = null }, stringResource(R.string.optimization_replace_title), buttons = {
            DButton(stringResource(R.string.cancel), { replace = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.optimization_use_draft), { useSuggestion(suggestion); replace = null })
        }) {
            Text(stringResource(R.string.optimization_replace_body), style = DshType.s14)
        }
    }
}


@Composable
internal fun GitHubLoginSection() {
    SettingsCard { GitHubLoginContent() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GitHubLoginContent(vm: OptimizationFeedbackViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val colors = Dsh.colors
    var openError by rememberSaveable { mutableStateOf(false) }
    val login = vm.snapshot?.login
    val code = vm.deviceCode
    fun launchSignIn(url: String) {
        openError = !Browser.openSignIn(context, url, colors.isDark, colors.bgBase.toArgb())
    }
    LaunchedEffect(vm) { if (vm.githubConfigured) vm.reload() }
    LaunchedEffect(vm, code) {
        if (code != null && vm.takeAutomaticDevicePage()) launchSignIn(GitHubFeedbackApi.DEVICE_PAGE)
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DIcon(R.drawable.dsw_globe_outline, size = 22.dp, tint = colors.labelSecondary)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_github_login), style = DshType.base16m, color = colors.labelPrimary)
                if (login != null) Text("@$login", style = DshType.xs13, color = colors.labelSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (code == null) {
                TextButton(enabled = !vm.githubBusy, onClick = {
                    openError = false
                    when {
                        login != null -> vm.signOut()
                        vm.githubConfigured -> vm.signIn()
                        else -> launchSignIn(GitHubFeedbackApi.SIGN_IN_PAGE)
                    }
                }) {
                    Text(stringResource(if (login == null) R.string.optimization_github_login_action
                        else R.string.optimization_github_logout_action), style = DshType.xs13m,
                        color = when {
                            vm.githubBusy -> colors.labelSecondary
                            login != null -> colors.error
                            else -> colors.info
                        })
                }
            }
        }
        if (!vm.githubConfigured) Text(stringResource(R.string.optimization_github_browser_only),
            Modifier.padding(bottom = 8.dp), style = DshType.xs13, color = colors.labelSecondary)
        if (code != null) {
            SelectionContainer { Text(code, style = DshType.l20) }
            Text(stringResource(R.string.optimization_github_device_hint), style = DshType.xs13)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DButton(stringResource(R.string.optimization_github_device_open), {
                    launchSignIn(GitHubFeedbackApi.DEVICE_PAGE)
                }, size = BtnSize.Sm)
                DButton(stringResource(R.string.cancel), vm::cancelSignIn, size = BtnSize.Sm, variant = BtnVariant.Outline)
            }
        }
        vm.errorText?.let { Text(stringResource(it), style = DshType.xs13, color = colors.error) }
        if (openError) Text(stringResource(R.string.optimization_open_error), style = DshType.xs13, color = colors.error)
    }
}
