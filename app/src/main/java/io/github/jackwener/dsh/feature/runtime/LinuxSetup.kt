package io.github.jackwener.dsh.feature.runtime

import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.DTopBar
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.RiskConfirmDialog
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.engine.LinuxDependencyDownload
import io.github.jackwener.dsh.core.engine.LinuxExtension
import io.github.jackwener.dsh.core.engine.ProgrammingKit
import io.github.jackwener.dsh.core.engine.ProgrammingKit.State as KitState
import io.github.jackwener.dsh.core.engine.ProgrammingKit.Version as KitVersion
import io.github.jackwener.dsh.core.engine.LinuxV2Manifest
import io.github.jackwener.dsh.core.engine.LinuxRuntimeInstaller
import io.github.jackwener.dsh.core.engine.LinuxToolsLifecycle
import io.github.jackwener.dsh.feature.settings.BuiltinSearchCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

internal data class LinuxSetupState(
    val checked: Boolean = false,
    val ready: Boolean = false,
    val kit: ProgrammingKit.Versions = ProgrammingKit.Versions(),
    val busy: Boolean = false,
    val status: String = "",
    val canDownload: Boolean = false,
    val downloading: Boolean = false,
    val cached: Boolean = false,
    val repair: Boolean = false,
    val bytes: Long = 0,
    val error: String? = null,
    val updateAvailable: LinuxV2Manifest? = null,
    val release: String? = null,
)

@HiltViewModel
internal class LinuxSetupViewModel @Inject constructor(@ApplicationContext private val context: Context) : ViewModel() {
    private val mutableState = MutableStateFlow(LinuxSetupState())
    val state = mutableState.asStateFlow()

    private var operation: Job? = null

    suspend fun refresh() {
        if (mutableState.value.busy) return
        mutableState.value = LinuxSetupState()
        mutableState.value = inspect()
    }

    private suspend fun inspect() = withContext(Dispatchers.IO) {
        val root = LinuxRuntimeInstaller.installedRoot(context)
        val installed = root != null
        LinuxSetupState(checked = true, ready = installed,
            kit = ProgrammingKit.versions(root),
            release = if (installed) LinuxV2Manifest.active(context).release else null,
            cached = !installed && LinuxRuntimeInstaller.isPackageAvailable(context),
            canDownload = LinuxDependencyDownload.isAvailable(context),
            repair = runCatching { LinuxExtension.needsRepair(context) }.getOrDefault(false),
            bytes = runCatching { LinuxExtension.storage(context) }.getOrDefault(0L))
    }

    private fun maintain(label: String, done: String, action: suspend () -> Unit) {
        val prior = mutableState.value
        if (!prior.checked || prior.busy) return
        mutableState.value = prior.copy(busy = true, status = label, error = null)
        operation = viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { action() } }
            mutableState.value = inspect().copy(status = if (result.isSuccess) done else "",
                error = result.exceptionOrNull()?.let { it.message ?: "未能完成操作" })
        }
    }

    fun remove() = maintain("正在移除扩展…", "已移除 Linux v2") { LinuxExtension.remove(context, confirmed = true) }

    fun importKit(uri: Uri?) {
        if (uri != null) maintain("正在校验并安装编程工具…", "编程工具已安装") { ProgrammingKit.install(context, uri) }
    }

    fun removeKit(version: KitVersion) = maintain("正在移除编程工具 $version…", "已移除编程工具 $version") {
        ProgrammingKit.remove(context, version)
    }

    fun importPackage(uri: Uri?) {
        if (uri != null) setup(localUri = uri)
    }

    fun downloadPackage() {
        if (mutableState.value.canDownload || mutableState.value.cached) setup(localUri = null)
    }

    fun cancelDownload() {
        if (mutableState.value.downloading) operation?.cancel()
    }

    fun checkUpdates() {
        val prior = mutableState.value
        if (!prior.checked || prior.busy || !prior.ready) return
        mutableState.value = prior.copy(busy = true, status = "正在检查 Linux v2 更新…", error = null)
        operation = viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { LinuxDependencyDownload.checkUpdate(context) } }
            mutableState.value = mutableState.value.copy(busy = false,
                status = if (result.isSuccess && result.getOrNull() == null) "Linux v2 已是最新版本" else "",
                updateAvailable = result.getOrNull(), error = result.exceptionOrNull()?.message)
        }
    }

    fun update() {
        val target = mutableState.value.updateAvailable ?: return
        setup(localUri = null, target = target)
    }

    private fun setup(localUri: Uri?, target: LinuxV2Manifest? = null) {
        val prior = mutableState.value
        if (!prior.checked || prior.busy) return
        val downloading = localUri == null && (!prior.cached || target != null)
        mutableState.value = prior.copy(
            busy = true, downloading = downloading, error = null,
            status = if (downloading) "正在连接 GitHub…" else if (localUri == null) "正在校验已导入的依赖包…" else "正在校验并导入依赖包…",
        )
        operation = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val ctx = currentCoroutineContext()
                    if (target != null) {
                        val archive = LinuxDependencyDownload.download(context, progress("正在下载更新"), target)
                        ctx.ensureActive()
                        mutableState.value = mutableState.value.copy(downloading = false, status = "正在校验 Linux v2 更新…")
                        LinuxToolsLifecycle.whileIdle {
                            LinuxRuntimeInstaller.update(context, target, archive, progress("正在安装更新"))
                        }
                        archive.delete()
                        return@withContext
                    }
                    if (localUri != null) {
                        LinuxRuntimeInstaller.importPackage(context, localUri, progress("正在导入依赖包"))
                    } else if (!prior.cached) {
                        val archive = LinuxDependencyDownload.download(context, progress("正在下载依赖包"))
                        ctx.ensureActive()
                        mutableState.value = mutableState.value.copy(downloading = false, status = "正在校验并导入依赖包…")
                        LinuxRuntimeInstaller.importPackage(context, Uri.fromFile(archive), progress("正在导入依赖包"))
                        archive.delete()
                    }
                    ctx.ensureActive()
                    mutableState.value = mutableState.value.copy(
                        downloading = false, status = "正在安装 Linux 环境，首次安装需要几分钟…",
                    )
                    LinuxToolsLifecycle.whileIdle {
                        if (prior.repair) LinuxRuntimeInstaller.repair(context) else LinuxRuntimeInstaller.install(context)
                    }
                }
                mutableState.value = inspect().copy(status = if (target == null) "Linux v2 已就绪" else "Linux v2 已更新至 ${target.release}")
            } catch (e: CancellationException) {
                mutableState.value = prior.copy(error = null)
                throw e
            } catch (e: Exception) {
                mutableState.value = inspect().copy(error = e.message ?: "无法安装 Linux v2")
            }
        }
    }

    private fun progress(label: String): (Long, Long) -> Unit {
        var lastPercent = -1
        return { done, total ->
            val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
            if (percent != lastPercent) {
                lastPercent = percent
                mutableState.value = mutableState.value.copy(status = "$label… $percent%")
            }
        }
    }
}

@Composable
internal fun LinuxExtensionHost(viewModel: LinuxSetupViewModel = hiltViewModel()) {
    val request by LinuxExtension.request.collectAsStateWithLifecycle()
    val mode = request ?: return
    LaunchedEffect(mode) { viewModel.refresh() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val active by LinuxToolsLifecycle.active.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), viewModel::importPackage)
    val kitPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), viewModel::importKit)
    var confirm by remember(mode) { mutableStateOf<String?>(null) }
    val dismiss = { LinuxExtension.dismiss() }
    val kitCard = ProgrammingKitCardState(state.ready, state.kit)
    var removingKit by remember(mode, state.kit) { mutableStateOf(false) }
    if (removingKit && kitCard.remove != null) {
        RiskConfirmDialog("移除编程工具 ${kitCard.remove}", kitCard.removalWarning,
            "我已保存需要的文件", "确认移除", "取消", {
                removingKit = false
                viewModel.removeKit(kitCard.remove)
            }, { removingKit = false })
        return
    }
    confirm?.let { action ->
        val warning = when (action) {
            "移除扩展" -> "将移除 Linux v2、编程工具、调试签名和系统内文件。会话、工作区和原生引擎将保留。"
            else -> "这会替换 Linux 系统内的软件和文件，包括编程工具和调试签名。请先将需要的文件保存到工作区。会话和工作区将保留。"
        }
        RiskConfirmDialog(action, warning,
            "我已保存需要的文件", "确认操作", "取消", {
                confirm = null
                when (action) {
                    "移除扩展" -> viewModel.remove()
                    "更新扩展" -> viewModel.update()
                    "重新安装", "修复环境" -> viewModel.downloadPackage()
                    "本地导入" -> picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                }
            }, { confirm = null })
        return
    }
    BackHandler(onBack = dismiss)
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, dismissOnClickOutside = false)) {
        Column(Modifier.fillMaxSize().background(Dsh.colors.bgBase).statusBarsPadding().navigationBarsPadding()) {
            DTopBar(stringResource(R.string.overview_install), dismiss) {
                if (state.downloading) DButton("取消下载", viewModel::cancelDownload, size = BtnSize.Sm, variant = BtnVariant.Outline)
                DButton(if (state.busy) "收起" else "关闭", dismiss, size = BtnSize.Sm, variant = BtnVariant.Ghost)
            }
            val showLinuxActions = state.checked && !state.busy
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.install_search_features), Modifier.padding(start = 5.dp, top = 16.dp, bottom = 8.dp),
                    style = DshType.xs13m, color = Dsh.colors.labelSecondary)
                BuiltinSearchCard()
                Text("Linux v2", Modifier.padding(start = 5.dp, top = 16.dp, bottom = 8.dp),
                    style = DshType.xs13m, color = Dsh.colors.labelSecondary)
                if (!showLinuxActions) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Dsh.colors.brandPrimary)
                    Text(if (state.busy) state.status.ifBlank { "正在处理…" } else "检查环境…",
                        Modifier.padding(top = 12.dp), style = DshType.s14, color = Dsh.colors.labelSecondary)
                } else {
                    val summary = when {
                        state.ready -> "已安装"
                        state.repair -> "需要修复"
                        state.cached -> "已下载，等待安装"
                        else -> "未安装"
                    }
                    val details = listOfNotNull(state.release?.let { "版本 $it" },
                        state.bytes.takeIf { it > 0 }?.let { Formatter.formatFileSize(context, it) })
                        .joinToString(" · ").ifBlank { null }
                    SettingsCard {
                        SettingsRow(summary, details,
                            divider = false,
                            leading = { StateDot(if (state.ready) DotKind.Done else if (state.repair) DotKind.Error else DotKind.Idle) })
                        if (!state.ready) Text("Python、Shell 和 Git 需要此扩展。普通对话可直接使用。",
                            Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                        if (active > 0) SettingsRow("正在运行", "$active 个工具任务", divider = false)
                        if (state.status.isNotEmpty()) Text(state.status, Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            style = DshType.xs13, color = Dsh.colors.labelSecondary)
                        if (state.ready && state.canDownload && state.updateAvailable == null) {
                            DButton("检查更新", viewModel::checkUpdates, enabled = active == 0,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), variant = BtnVariant.Outline)
                        }
                        state.updateAvailable?.let { target ->
                            DButton("更新至 ${target.release}", { confirm = "更新扩展" }, enabled = active == 0,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                        }
                        if (state.ready && state.canDownload) DButton("重新安装", { confirm = "重新安装" },
                            enabled = active == 0, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), variant = BtnVariant.Outline)
                        if (state.repair || state.bytes > 0) DButton("移除扩展", { confirm = "移除扩展" },
                            enabled = active == 0, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), variant = BtnVariant.Ghost)
                    }
                    Text("编程工具 · 可选", Modifier.padding(start = 5.dp, top = 20.dp, bottom = 8.dp),
                        style = DshType.xs13m, color = Dsh.colors.labelSecondary)
                    ProgrammingKitCard(kitCard, enabled = active == 0, onImport = {
                        kitPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    }, onRemove = { removingKit = true })
                    ReleaseSigningEntry()
                    state.error?.let { detail ->
                        var expanded by remember(detail) { mutableStateOf(false) }
                        SettingsCard(Modifier.padding(top = 10.dp)) {
                            Text(if ("编程工具" in detail || "正在运行" in detail || "v2" in detail)
                                detail else setupFailure(detail, state.cached),
                                Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = DshType.s14, color = Dsh.colors.labelPrimary)
                            DButton(if (expanded) "收起详情" else "查看错误详情", { expanded = !expanded },
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp), variant = BtnVariant.Ghost)
                            if (expanded) SelectionContainer {
                                Text(detail.takeLast(8192), Modifier.padding(16.dp), style = DshType.xs13, color = Dsh.colors.error)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
            if (showLinuxActions) {
                HDivider()
                Row(Modifier.fillMaxWidth().background(Dsh.colors.bgBase).padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DButton("导入 Linux 包", {
                        if (state.repair) confirm = "本地导入" else picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    }, Modifier.weight(1f), enabled = active == 0, variant = BtnVariant.Outline)
                    if (!state.ready && (state.canDownload || state.cached)) DButton(when {
                        state.repair -> "修复环境"
                        state.cached -> "继续安装"
                        else -> "下载 Linux"
                    }, {
                        if (state.repair) confirm = "修复环境" else viewModel.downloadPackage()
                    }, Modifier.weight(1f), enabled = active == 0)
                }
            }
        }
    }
}

internal class ProgrammingKitCardState(linuxReady: Boolean, versions: ProgrammingKit.Versions) {
    val dot = when {
        !linuxReady || versions.state == KitState.Missing -> DotKind.Idle
        versions.state == KitState.Broken || versions.v2 == KitState.Broken -> DotKind.Error
        else -> DotKind.Done
    }
    val remove = versions.removable.takeIf { linuxReady }
    val importLabel = when {
        !linuxReady || !versions.accepts(KitVersion.V2) -> null
        versions.active == KitVersion.V1 -> "升级至 V2"
        versions.v1 == KitState.Broken -> "导入 V2"
        else -> "导入编程工具包"
    }
    val status = when {
        !linuxReady -> "请先安装 Linux v2"
        versions.active == KitVersion.V2 -> "V2 使用中 · Gradle 9.8.2 · Kotlin 2.4.10 · SDK 36"
        versions.active == KitVersion.V1 -> "V1 使用中 · Java 8 · API 34"
        remove != null -> "$remove 文件不完整"
        else -> "未安装"
    }
    private val fallback = versions.v1 == KitState.Installed && remove == KitVersion.V2
    val detail = when {
        !linuxReady -> "用于在手机上编译 Android 项目。"
        versions.v2 == KitState.Broken -> if (fallback) "V2 文件不完整。移除 V2 后可重新升级。"
            else "请先移除不完整的 V2，再重新导入。"
        versions.v2 == KitState.Installed -> when {
            fallback -> "已保留 V1，移除 V2 后自动回到 V1。"
            versions.v1 == KitState.Broken -> "V1 文件不完整，移除 V2 后将无可用版本。"
            else -> "包含 V1 的 Java 编译工具，支持 Kotlin 和 Gradle 项目。"
        }
        versions.v1 == KitState.Installed -> "导入 ${KitVersion.V2.archive} 增加 Kotlin、Gradle 和 SDK 36，保留 V1。"
        versions.v1 == KitState.Broken -> "可直接导入 ${KitVersion.V2.archive}，或移除 V1 后重装。"
        else -> "V1 · Java 调试：${KitVersion.V1.archive}\nV2 · 含 V1、Kotlin、Gradle 和 SDK 36：${KitVersion.V2.archive}"
    }
    val removalWarning = when {
        fallback -> "仅移除 V2，继续使用 V1。保留 Linux、项目和调试签名。"
        else -> "移除 $remove 后将无可用的编程工具。保留 Linux、项目和调试签名。"
    }
}

@Composable
private fun ProgrammingKitCard(card: ProgrammingKitCardState, enabled: Boolean, onImport: () -> Unit, onRemove: () -> Unit) {
    SettingsCard {
        SettingsRow("Android 编译", card.status, divider = false,
            leading = { StateDot(card.dot) })
        Text(card.detail, Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            style = DshType.xs13, color = Dsh.colors.labelSecondary)
        if (card.importLabel != null || card.remove != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                card.importLabel?.let { DButton(it, onImport, enabled = enabled, variant = BtnVariant.Outline) }
                card.remove?.let { DButton("移除 $it", onRemove, enabled = enabled, variant = BtnVariant.Ghost) }
            }
        }
    }
}
