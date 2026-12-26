package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.RiskConfirmDialog
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.diagnostics.Redactor
import io.github.jackwener.dsh.core.ecosystem.LinkState

@Composable
internal fun MultiAppSettings(vm: SettingsViewModel, open: (SettingsSection) -> Unit) {
    val enabled by vm.multiApp.enabled.collectAsStateWithLifecycle()
    val modelSharing by vm.multiApp.modelSharing.collectAsStateWithLifecycle()
    val checks by vm.peerChecks.collectAsStateWithLifecycle()
    val checking by vm.checkingPeers.collectAsStateWithLifecycle()
    val authorization by vm.authorizationMessage.collectAsStateWithLifecycle()
    val authorizing by vm.authorizingDownloads.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val autoStart = remember(context) {
        android.content.Intent("miui.intent.action.OP_AUTO_START").setPackage("com.miui.securitycenter")
            .takeIf { it.resolveActivity(context.packageManager)?.packageName == "com.miui.securitycenter" }
    }
    var openError by remember { mutableStateOf<String?>(null) }
    fun launch(intent: android.content.Intent) {
        openError = try { context.startActivity(intent); null }
        catch (_: android.content.ActivityNotFoundException) { "系统找不到此入口，请手动打开配套应用。" }
        catch (_: SecurityException) { "系统拒绝打开此入口，请手动检查后台启动限制。" }
    }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val panel = io.github.jackwener.dsh.core.designsystem.LocalSearchPanel.current
    var managing by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(panel == "管理授权") }
    var confirmSharing by remember { mutableStateOf(false) }
    LifecycleResumeEffect(enabled) {
        vm.checkPeers()
        onPauseOrDispose { }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard {
            SettingsRow(stringResource(R.string.multi_app_enable), stringResource(R.string.multi_app_description), divider = false,
                trailing = { DSwitch(enabled, vm.multiApp::setEnabled) })
        }
        vm.multiApp.apps().forEach { app ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Dsh.colors.bgLayer1)
                .padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(app.name, Modifier.semantics { heading() }, style = DshType.base16m.copy(fontSize = 18.sp), color = Dsh.colors.labelPrimary)
                Text("版本 ${app.version ?: "未安装"}", style = DshType.s14, color = Dsh.colors.labelSecondary)
                Text("签名 " + if (app.version == null) "未核对" else if (app.trusted) "一致" else "不一致", style = DshType.s14, color = Dsh.colors.labelSecondary)
                val result = checks[app.packageName]?.takeIf { it.app == app && enabled }
                val state = result?.state
                Text(if (!enabled) "本机已关闭" else state?.label ?: "正在检查…", style = DshType.s14, color = Dsh.colors.labelPrimary)
                when (state) {
                    LinkState.Stopped, LinkState.ProviderUnavailable, LinkState.Unreachable, LinkState.PeerDisabled -> {
                        if (app.trusted) context.packageManager.getLaunchIntentForPackage(app.packageName)?.let { intent ->
                            DButton("打开" + app.name, { launch(intent) }, variant = BtnVariant.Outline)
                        }
                        Text(if (state == LinkState.PeerDisabled) "请在对方应用中开启多应用联通，返回后自动复查。"
                            else "手动打开后返回此页会自动复查。若系统询问是否允许启动，可选择本次允许。",
                            style = DshType.xs13, color = Dsh.colors.labelSecondary)
                        if (autoStart != null && state != LinkState.PeerDisabled) {
                            DButton("查看后台自启动设置", { launch(autoStart) }, variant = BtnVariant.Outline)
                        }
                    }
                    LinkState.AuthorizeDownload -> DButton("授权下载", { vm.authorizeDownloads() },
                        variant = BtnVariant.Outline, enabled = !authorizing && !checking)
                    LinkState.DownloadReady -> Text(if (result.confirmationRequired != false) "每次下载仍需确认。"
                        else "仅在当前对话也有完全访问权限时免逐次确认。", style = DshType.xs13, color = Dsh.colors.labelSecondary)
                    else -> Unit
                }
                if (enabled && app.packageName == "cn.jianapp.offline") authorization?.let {
                    Text(it, style = DshType.xs13, color = Dsh.colors.labelSecondary)
                }
            }
        }
        openError?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
        DButton(if (checking) "正在检查…" else "检查连接", { vm.checkPeers() }, Modifier.fillMaxWidth(), enabled = !checking)
        DButton("管理授权", { managing = !managing }, Modifier.fillMaxWidth(), variant = BtnVariant.Outline)
        if (managing) SettingsCard {
            DefaultApprovalRow(settings.defaultPreset, vm::setDefaultPreset)
            SettingsRow("允许简应用调用默认模型", "开启后，同签名简应用提交的文档选区可直接交给当前默认模型，可能产生模型用量。可随时关闭。",
                trailing = { DSwitch(modelSharing, { if (it) confirmSharing = true else vm.multiApp.setModelSharing(false) }, enabled = enabled) })
            SettingsRow("公开附件下载", "首次或授权过期时在简应用授予能力权限。免逐次确认需同时开启本对话完全访问，以及简应用 → 多应用联通 → 管理授权中的公开附件完全访问。",
                onClick = if (enabled && !authorizing && !checking &&
                    checks["cn.jianapp.offline"]?.state == LinkState.AuthorizeDownload) ({ vm.authorizeDownloads() }) else null)
            SettingsRow("Android 权限", "查看系统权限，按实际使用需要开启", onClick = { open(SettingsSection.Phone) })
        }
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
