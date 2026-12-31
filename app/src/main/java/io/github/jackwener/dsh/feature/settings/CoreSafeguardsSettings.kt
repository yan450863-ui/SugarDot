package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.settingSearchTarget
import io.github.jackwener.dsh.core.ecosystem.ConnectedApp
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.RiskConfirmDialog
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.diagnostics.Redactor
import io.github.jackwener.dsh.core.ecosystem.LinkState
import kotlinx.coroutines.launch

@Composable
internal fun MultiAppSettings(vm: SettingsViewModel, open: (SettingsSection) -> Unit) {
    val enabled by vm.multiApp.enabled.collectAsStateWithLifecycle()
    val modelSharing by vm.multiApp.modelSharing.collectAsStateWithLifecycle()
    val checks by vm.peerChecks.collectAsStateWithLifecycle()
    val checking by vm.checkingPeers.collectAsStateWithLifecycle()
    val authorizing by vm.authorizingDownloads.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val feedback = rememberFeedback()
    val scope = rememberCoroutineScope()
    fun checkConnection() {
        val request = feedback.begin()
        scope.launch {
            vm.checkPeers().join()
            if (!vm.multiApp.enabled.value) return@launch
            val issue = vm.peerChecks.value.values.firstNotNullOfOrNull { result ->
                val name = result.app.name
                when (result.state) {
                    LinkState.PeerDisabled -> "${name}已关闭联通"
                    LinkState.SignatureMismatch -> "${name}签名不一致"
                    LinkState.Denied -> "${name}联通受限"
                    LinkState.Unsupported -> "请更新${name}"
                    LinkState.Stopped, LinkState.Unreachable, LinkState.ProviderUnavailable -> "${name}未响应"
                    LinkState.GrantUnavailable -> "无法读取下载授权"
                    else -> null
                }
            }
            feedback.show(issue ?: "已检查连接", error = issue != null, request = request)
        }
    }
    fun authorize() {
        val request = feedback.begin()
        vm.authorizeDownloads { granted ->
            feedback.show(context.getString(if (granted) R.string.settings_download_granted else R.string.settings_download_denied),
                error = !granted, request = request)
        }
    }
    fun openPeer(app: ConnectedApp) {
        val intent = context.packageManager.getLaunchIntentForPackage(app.packageName)
        if (intent?.component?.packageName != app.packageName || !vm.multiApp.enabled.value ||
            vm.multiApp.apps().none { it.sameInstallation(app) && it.trusted }) {
            feedback.show("无法打开${app.name}", error = true)
            return
        }
        try { context.startActivity(intent) }
        catch (_: android.content.ActivityNotFoundException) { feedback.show("找不到${app.name}", error = true) }
        catch (_: SecurityException) { feedback.show("系统限制打开${app.name}", error = true) }
    }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val panel = io.github.jackwener.dsh.core.designsystem.LocalSearchPanel.current
    var managing by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(panel == "管理授权") }
    var confirmSharing by remember { mutableStateOf(false) }
    LifecycleResumeEffect(enabled) {
        if (!vm.authorizingDownloads.value) vm.checkPeers()
        onPauseOrDispose { }
    }
    val apps = vm.multiApp.apps()
    val local = apps.first()
    val download = apps.first { it.packageName == "cn.jianapp.offline" }
    fun stateOf(app: ConnectedApp) = checks[app.packageName]?.takeIf { enabled && it.app.sameInstallation(app) }?.state
    val downloadState = stateOf(download)
    val showGrant = enabled && (downloadState == LinkState.AuthorizeDownload || authorizing)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard(Modifier.settingSearchTarget(stringResource(R.string.multi_app_enable))) {
            SettingsRow(local.name, stringResource(if (enabled) R.string.conn_connected else R.string.conn_missing), divider = false,
                leading = { ExperienceIcon(local.packageName) },
                trailing = { DSwitch(enabled, vm.multiApp::setEnabled) })
            apps.drop(1).forEach { app ->
                val state = stateOf(app)
                // Only the settings label survives sleep. Permissions always come from the live response.
                val connected = when (state) {
                    LinkState.DownloadReady, LinkState.BrowserReady, LinkState.AuthorizeDownload, LinkState.GrantUnavailable -> true
                    LinkState.Dormant, null -> enabled && vm.multiApp.previouslyVerified(app)
                    else -> false
                }
                val canOpen = app.trusted && when (state) {
                    LinkState.Stopped, LinkState.Dormant, LinkState.ProviderUnavailable,
                    LinkState.Unreachable, LinkState.PeerDisabled, LinkState.Denied, LinkState.GrantUnavailable -> true
                    else -> false
                }
                PeerAppRow(app, connected, if (canOpen) ({ openPeer(app) }) else null)
            }
        }
        SettingsCard {
            if (showGrant) {
                SettingsRow("公开附件下载", divider = false, trailing = {
                    DButton(if (authorizing) "授权中…" else "授权下载", ::authorize,
                        variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !authorizing && !checking)
                })
            }
            SettingsRow("管理授权", divider = showGrant,
                onClick = { managing = !managing }, trailing = { Chevron(open = managing) })
            if (managing) {
                DefaultApprovalRow(settings.defaultPreset, vm::setDefaultPreset)
                SettingsRow("允许简应用调用默认模型",
                    trailing = { DSwitch(modelSharing, { if (it) confirmSharing = true else vm.multiApp.setModelSharing(false) }, enabled = enabled) })
                if (!showGrant) {
                    SettingsRow("公开附件下载", when {
                        downloadState != LinkState.DownloadReady -> "未确认"
                        checks[download.packageName]?.confirmationRequired == false -> "已授权"
                        else -> "已授权 · 逐次确认"
                    })
                }
                SettingsRow("Android 权限", onClick = { open(SettingsSection.Phone) })
            }
        }
        if (enabled) DButton(if (checking) "检查中…" else stringResource(R.string.conn_verify), ::checkConnection,
            Modifier.fillMaxWidth(), variant = BtnVariant.Outline, enabled = !checking && !authorizing)
    }
    if (confirmSharing) RiskConfirmDialog("允许简应用使用默认模型", "简应用提交的内容将发送给 SugarDot 当前配置的默认模型服务。此授权会保存，之后可在这里撤销。",
        "我同意共享所选内容并承担模型用量", "开启", "取消",
        onConfirm = { confirmSharing = false; vm.multiApp.setModelSharing(true) }, onDismiss = { confirmSharing = false })
}

@Composable
internal fun CapabilityChecks(vm: SettingsViewModel, open: (SettingsSection) -> Unit, modelOnly: Boolean = false) {
    val checks by vm.doctor.collectAsStateWithLifecycle()
    val modelCheck by vm.modelCheck.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(Unit) { if (!modelOnly) vm.runDoctor() }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard {
            val choice = settings.choice
            SettingsRow("当前模型", listOfNotNull(choice.provider?.name, choice.model).joinToString(" / "), divider = false)
            SettingsRow("上下文预算", "总窗口 ${choice.contextWindow}" + (choice.limits?.maxTokens?.let { " · 输出上限 $it" } ?: ""))
            SettingsRow("检查模型连接", "发送一条合成工具请求，可能产生少量用量。失败会显示原因及下一步。",
                onClick = if (modelCheck?.busy == true) null else ({ vm.checkCurrentModel() }))
            modelCheck?.let { result ->
                Text(if (result.busy) "正在检查 ${result.model}…" else Redactor.redact(result.message.orEmpty()),
                    Modifier.padding(14.dp), style = DshType.xs13, color = if (result.ok) Dsh.colors.success else Dsh.colors.labelSecondary)
            }
            SettingsRow("模型服务设置", "调整地址、密钥、协议与模型", onClick = { open(SettingsSection.Model) })
            SettingsRow(stringResource(R.string.multi_app_title), "检查配套应用开关、安装、签名和能力授权", onClick = { open(SettingsSection.MultiApp) })
        }
        if (!modelOnly) SettingsCard {
            checks.forEachIndexed { index, check ->
                SettingsRow(check.title, (when (check.ok) { true -> "正常 · "; false -> "需要处理 · "; null -> "未检查 · " }) + Redactor.redact(check.detail),
                    divider = index > 0,
                    onClick = check.fix?.let { intent -> { runCatching { context.startActivity(intent) }; } })
            }
        }
        if (!modelOnly) DButton("重新检查本机状态", { vm.runDoctor() }, Modifier.fillMaxWidth(), variant = BtnVariant.Outline)
    }
}
