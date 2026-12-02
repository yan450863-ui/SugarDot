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
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.engine.LinuxRuntimeInstaller
import kotlinx.coroutines.Dispatchers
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
    val error: String? = null,
)

@HiltViewModel
internal class LinuxSetupViewModel @Inject constructor(@ApplicationContext private val context: Context) : ViewModel() {
    private val mutableState = MutableStateFlow(LinuxSetupState())
    val state = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            val available = withContext(Dispatchers.IO) { runCatching { LinuxRuntimeInstaller.isPackageAvailable(context) } }
            mutableState.value = LinuxSetupState(checked = true, ready = available.getOrDefault(false),
                error = available.exceptionOrNull()?.message)
        }
    }

    fun importPackage(uri: Uri?) {
        if (uri == null || mutableState.value.busy) return
        mutableState.value = LinuxSetupState(checked = true, busy = true, status = "正在校验并导入依赖包…")
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    var lastPercent = -1
                    LinuxRuntimeInstaller.importPackage(context, uri) { done, total ->
                        val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                        if (percent != lastPercent) {
                            lastPercent = percent
                            mutableState.value = mutableState.value.copy(status = "正在导入依赖包… $percent%")
                        }
                    }
                    mutableState.value = mutableState.value.copy(status = "正在安装 Linux 环境，首次安装需要几分钟…")
                    LinuxRuntimeInstaller.install(context)
                }
            }
            mutableState.value = LinuxSetupState(checked = true, ready = result.isSuccess,
                error = result.exceptionOrNull()?.message)
        }
    }
}

@Composable
internal fun LinuxSetupHost(viewModel: LinuxSetupViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), viewModel::importPackage)
    if (!state.checked || state.ready) return
    DDialog(onDismiss = {}, title = "导入 Linux 依赖包", buttons = {
        DButton(if (state.error == null) "选择依赖包" else "重新选择", {
            picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        }, enabled = !state.busy)
    }) {
        Text("选择与此 APK 配套的 DSH-Linux-Dependencies ZIP 文件。首次导入后，更新应用会继续使用本机环境。", style = DshType.s14)
        if (state.busy) {
            LinearProgressIndicator(color = Dsh.colors.brandPrimary)
            Text(state.status, style = DshType.xs13)
        }
        state.error?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
    }
}
