package io.github.jackwener.dsh.feature.runtime

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.engine.LinuxDependencyDownload
import io.github.jackwener.dsh.core.engine.LinuxRuntimeInstaller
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
    val error: String? = null,
)

@HiltViewModel
internal class LinuxSetupViewModel @Inject constructor(@ApplicationContext private val context: Context) : ViewModel() {
    private val mutableState = MutableStateFlow(LinuxSetupState())
    val state = mutableState.asStateFlow()

    private var operation: Job? = null

    init {
        viewModelScope.launch {
            val (ready, canDownload) = withContext(Dispatchers.IO) {
                LinuxRuntimeInstaller.isPackageAvailable(context) to LinuxDependencyDownload.isAvailable(context)
            }
            mutableState.value = LinuxSetupState(checked = true, ready = ready, canDownload = canDownload)
        }
    }

    fun importPackage(uri: Uri?) {
        if (uri != null) setup(localUri = uri)
    }

    fun downloadPackage() {
        if (mutableState.value.canDownload) setup(localUri = null)
    }

    fun cancelDownload() {
        if (mutableState.value.downloading) operation?.cancel()
    }

    private fun setup(localUri: Uri?) {
        val prior = mutableState.value
        if (!prior.checked || prior.ready || prior.busy) return
        val downloading = localUri == null
        mutableState.value = prior.copy(
            busy = true, downloading = downloading, error = null,
            status = if (downloading) "正在连接 GitHub…" else "正在校验并导入依赖包…",
        )
        operation = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val ctx = currentCoroutineContext()
                    if (localUri != null) {
                        LinuxRuntimeInstaller.importPackage(context, localUri, progress("正在导入依赖包"))
                    } else if (!LinuxRuntimeInstaller.isPackageAvailable(context)) {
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
                    LinuxRuntimeInstaller.install(context)
                }
                mutableState.value = prior.copy(ready = true, error = null)
            } catch (e: CancellationException) {
                mutableState.value = prior.copy(error = null)
                throw e
            } catch (e: Exception) {
                mutableState.value = prior.copy(error = e.message ?: "无法安装 Linux 依赖包")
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
internal fun LinuxSetupHost(viewModel: LinuxSetupViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), viewModel::importPackage)
    if (!state.checked || state.ready) return
    DDialog(onDismiss = {}, title = "安装 Linux 依赖包", buttons = {
        if (state.downloading) {
            DButton("取消下载", viewModel::cancelDownload, variant = BtnVariant.Outline)
        } else {
            DButton("本地导入", {
                picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            }, enabled = !state.busy, variant = if (state.canDownload) BtnVariant.Outline else BtnVariant.Primary)
            if (state.canDownload) {
                DButton("自动下载", viewModel::downloadPackage, enabled = !state.busy)
            }
        }
    }) {
        Text(
            if (state.canDownload) "可从官方 GitHub 发行页自动下载约 97 MB 的依赖包，或选择已下载的配套 ZIP。建议使用 Wi‑Fi 并预留至少 1.5 GB 空间。"
            else "选择与此 APK 配套的 DSH-Linux-Dependencies ZIP 文件。首次导入后，更新应用会继续使用本机环境。",
            style = DshType.s14,
        )
        if (state.busy) {
            LinearProgressIndicator(color = Dsh.colors.brandPrimary)
            Text(state.status, style = DshType.xs13)
        }
        state.error?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
    }
}
