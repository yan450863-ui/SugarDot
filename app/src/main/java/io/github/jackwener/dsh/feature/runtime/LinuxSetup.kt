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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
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
import io.github.jackwener.dsh.core.engine.LegacyLinux
import io.github.jackwener.dsh.core.engine.LegacyLinuxInfo
import io.github.jackwener.dsh.core.engine.LinuxDependencyDownload
import io.github.jackwener.dsh.core.engine.LinuxExtension
import io.github.jackwener.dsh.core.engine.LinuxV2Manifest
import io.github.jackwener.dsh.core.engine.LinuxRuntimeInstaller
import io.github.jackwener.dsh.core.engine.LinuxToolsLifecycle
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
    val busy: Boolean = false,
    val status: String = "",
    val canDownload: Boolean = false,
    val downloading: Boolean = false,
    val cached: Boolean = false,
    val repair: Boolean = false,
    val bytes: Long = 0,
    val legacy: LegacyLinuxInfo? = null,
    val legacyError: String? = null,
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
        val installed = LinuxRuntimeInstaller.isRuntimeInstalled(context)
        val legacy = if (LinuxExtension.request.value == LinuxExtension.Request.Manage) {
            runCatching { LegacyLinux.inspect(context) }
        } else null
        LinuxSetupState(checked = true, ready = installed,
            release = if (installed) LinuxV2Manifest.active(context).release else null,
            cached = !installed && LinuxRuntimeInstaller.isPackageAvailable(context),
            canDownload = LinuxDependencyDownload.isAvailable(context),
            repair = runCatching { LinuxExtension.needsRepair(context) }.getOrDefault(false),
            bytes = runCatching { LinuxExtension.storage(context) }.getOrDefault(0L),
            legacy = legacy?.getOrNull(), legacyError = legacy?.exceptionOrNull()?.let { error ->
                listOfNotNull(error.message, error.cause?.message).joinToString(": ")
            })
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

    fun exportLegacy(uri: Uri?) {
        if (uri != null) maintain("正在导出旧环境…", "已导出 Linux v1") { LegacyLinux.export(context, uri) }
    }

    fun clearLegacy() = maintain("正在清理旧环境…", "已清理 Linux v1") { LegacyLinux.clear(context, confirmed = true) }
    fun remove() = maintain("正在移除扩展…", "已移除 Linux v2") { LinuxExtension.remove(context, confirmed = true) }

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
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip"), viewModel::exportLegacy)
    var confirm by remember(mode) { mutableStateOf<String?>(null) }
    val dismiss = { LinuxExtension.dismiss() }
    confirm?.let { action ->
        val warning = when (action) {
            "清理旧环境" -> "将永久删除 Linux v1 系统内的个人文件和软件。建议先导出。"
            "移除扩展" -> "将移除 Linux v2 及其中安装的软件和文件。会话、工作区和原生引擎将保留。"
            else -> "这会替换 Linux 系统内的软件和文件。请先将需要的文件保存到工作区。会话和工作区将保留。"
        }
        RiskConfirmDialog(action, warning,
            "我已保存需要的文件", "确认操作", "取消", {
                confirm = null
                when (action) {
                    "清理旧环境" -> viewModel.clearLegacy()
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
            DTopBar("Linux 扩展", dismiss) {
                if (state.downloading) DButton("取消下载", viewModel::cancelDownload, size = BtnSize.Sm, variant = BtnVariant.Outline)
                DButton(if (state.busy) "收起" else "关闭", dismiss, size = BtnSize.Sm, variant = BtnVariant.Ghost)
            }
            if (!state.checked || state.busy) {
                Column(Modifier.weight(1f).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Dsh.colors.brandPrimary)
                    Text(if (state.busy) state.status.ifBlank { "正在处理…" } else "检查环境…",
                        style = DshType.s14, color = Dsh.colors.labelSecondary)
                }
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
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    Text("Linux v2", Modifier.padding(start = 5.dp, top = 16.dp, bottom = 8.dp),
                        style = DshType.xs13m, color = Dsh.colors.labelSecondary)
                    SettingsCard {
                        SettingsRow(summary, details,
                            divider = false,
                            leading = { StateDot(if (state.ready) DotKind.Done else if (state.repair) DotKind.Error else DotKind.Idle) })
                        if (!state.ready) Text("Python、Shell 和 Git 需要此扩展。普通对话可直接使用。Linux v1 无法导入 v2。",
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
                    state.error?.let { detail ->
                        var expanded by remember(detail) { mutableStateOf(false) }
                        SettingsCard(Modifier.padding(top = 10.dp)) {
                            Text(if ("v1" in detail || "导出" in detail || "正在运行" in detail || "v2" in detail)
                                detail else setupFailure(detail, state.cached),
                                Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = DshType.s14, color = Dsh.colors.labelPrimary)
                            DButton(if (expanded) "收起详情" else "查看错误详情", { expanded = !expanded },
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp), variant = BtnVariant.Ghost)
                            if (expanded) SelectionContainer {
                                Text(detail.takeLast(8192), Modifier.padding(16.dp), style = DshType.xs13, color = Dsh.colors.error)
                            }
                        }
                    }
                    if (mode == LinuxExtension.Request.Manage) {
                        Text("旧版环境", Modifier.padding(start = 5.dp, top = 18.dp, bottom = 8.dp),
                            style = DshType.xs13m, color = Dsh.colors.labelSecondary)
                        when {
                            state.legacy?.present == true -> {
                                val legacy = requireNotNull(state.legacy)
                                SettingsCard {
                                    SettingsRow("Linux v1 · 已停用", Formatter.formatFileSize(context, legacy.bytes), divider = false,
                                        leading = { StateDot(DotKind.Idle) })
                                    Text("旧文件独立于 Linux v2。可先导出个人文件，再清理旧环境。", Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                        style = DshType.xs13, color = Dsh.colors.labelSecondary)
                                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        DButton("导出文件", { exporter.launch("SugarDot-Linux-v1.zip") },
                                            Modifier.weight(1f), variant = BtnVariant.Outline)
                                        DButton("清理旧环境", { confirm = "清理旧环境" }, Modifier.weight(1f), variant = BtnVariant.Ghost)
                                    }
                                }
                            }
                            state.legacyError != null -> {
                                var expanded by remember(state.legacyError) { mutableStateOf(false) }
                                SettingsCard {
                                    SettingsRow("Linux v1", "状态无法检查", divider = false,
                                        leading = { StateDot(DotKind.Error) })
                                    Text("这不表示 4.0 覆盖安装失败。Linux v2 与原生引擎状态独立。为保护旧文件，检查完成前暂不提供导出或清理。",
                                        Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                                    DButton(if (expanded) "收起详情" else "查看详情", { expanded = !expanded },
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp), variant = BtnVariant.Ghost)
                                    if (expanded) SelectionContainer {
                                        Text(state.legacyError.orEmpty().takeLast(4096), Modifier.padding(16.dp),
                                            style = DshType.xs13, color = Dsh.colors.error)
                                    }
                                }
                            }
                            state.legacy?.present == false -> SettingsCard {
                                SettingsRow("Linux v1", "未发现旧环境文件", divider = false,
                                    leading = { StateDot(DotKind.Idle) })
                            }
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                }
                HDivider()
                Row(Modifier.fillMaxWidth().background(Dsh.colors.bgBase).padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DButton("本地导入", {
                        if (state.repair) confirm = "本地导入" else picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    }, Modifier.weight(1f), enabled = active == 0, variant = BtnVariant.Outline)
                    if (!state.ready && (state.canDownload || state.cached)) DButton(when {
                        state.repair -> "修复环境"
                        state.cached -> "继续安装"
                        else -> "下载安装"
                    }, {
                        if (state.repair) confirm = "修复环境" else viewModel.downloadPackage()
                    }, Modifier.weight(1f), enabled = active == 0)
                }
            }
        }
    }
}
