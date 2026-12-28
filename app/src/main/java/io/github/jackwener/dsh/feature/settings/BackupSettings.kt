package io.github.jackwener.dsh.feature.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.core.backup.AppBackups
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
internal class BackupViewModel @Inject constructor(private val backups: AppBackups) : ViewModel() {
    val busy = MutableStateFlow(false)
    val result = MutableStateFlow<String?>(null)
    fun run(uri: Uri, password: String, exporting: Boolean, includeSecrets: Boolean, restoreSettings: Boolean) {
        if (busy.value) return
        busy.value = true
        result.value = null
        viewModelScope.launch {
            val chars = password.toCharArray()
            try {
                result.value = if (exporting) backups.export(uri, chars, includeSecrets) else backups.restore(uri, chars, restoreSettings)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { result.value = failure.message ?: "备份操作未完成，请检查文件与存储空间。" }
            finally { chars.fill('\u0000'); busy.value = false }
        }
    }
}

@Composable
internal fun BackupSettings(vm: BackupViewModel = hiltViewModel()) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    val result by vm.result.collectAsStateWithLifecycle()
    var password by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    var includeSecrets by remember { mutableStateOf(false) }
    var restoreSettings by remember { mutableStateOf(false) }
    var pickerPassword by remember { mutableStateOf("") }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) vm.run(uri, pickerPassword, true, includeSecrets, false)
        pickerPassword = ""; password = ""; repeated = ""
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.run(uri, pickerPassword, false, false, restoreSettings)
        pickerPassword = ""; password = ""; repeated = ""
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("备份对话记录、草稿、私有项目与附件、界面与自定义供应商设置、项目进度。使用密码加密，可选择包含安全存储的密钥。内置 Magpie 的供应商配置与插件、外部目录、账号登录态、全局与项目记忆条目、Android 授权和下载历史需另行保留。对话记录上限 32 MiB，文件上限 2 GiB。请保管密码，软件无法找回。",
            style = DshType.xs13, color = Dsh.colors.labelSecondary)
        SettingsField(password, { password = it }, "备份密码", secret = true, enabled = !busy)
        SettingsField(repeated, { repeated = it }, "再次输入密码（创建备份时）", secret = true, enabled = !busy)
        SettingsCard {
            SettingsRow("包含已保存的密钥", "密钥只写入密码加密的备份，恢复后会重新使用本机安全存储加密。", divider = false,
                trailing = { DSwitch(includeSecrets, { includeSecrets = it }, !busy) })
            SettingsRow("恢复模型与界面设置", "开启后用备份替换当前设置，已有密钥优先保留。关闭时只导入对话与文件。",
                trailing = { DSwitch(restoreSettings, { restoreSettings = it }, !busy) })
        }
        DButton(if (busy) "处理中…" else "创建加密备份", {
            pickerPassword = password
            create.launch("SugarDot-${System.currentTimeMillis()}.sugarbackup")
        }, Modifier.fillMaxWidth(), enabled = !busy && password.length >= 8 && password == repeated)
        DButton("选择备份并恢复", {
            pickerPassword = password
            open.launch(arrayOf("application/octet-stream", "application/zip", "*/*"))
        }, Modifier.fillMaxWidth(), variant = BtnVariant.Outline, enabled = !busy && password.length >= 8)
        Text("恢复文件放入新的“恢复”目录，已有同编号对话和现有文件保留。导入后的记录需打开核对，不会自动继续或重放操作。",
            style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        result?.let { Text(it, Modifier.padding(vertical = 8.dp), style = DshType.s14, color = Dsh.colors.labelPrimary) }
    }
}
