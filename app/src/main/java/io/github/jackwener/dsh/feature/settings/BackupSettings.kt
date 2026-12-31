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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.core.backup.AppBackups
import io.github.jackwener.dsh.core.designsystem.ChoiceStrip
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
internal class BackupViewModel @Inject constructor(private val backups: AppBackups) : ViewModel() {
    val busy = MutableStateFlow(false)
    class Outcome(val message: String, val failed: Boolean)
    val result = MutableStateFlow<Outcome?>(null)
    fun run(uri: Uri, password: String, exporting: Boolean, includeSecrets: Boolean, restoreSettings: Boolean) {
        if (busy.value) return
        busy.value = true
        result.value = null
        viewModelScope.launch {
            val chars = password.toCharArray()
            try {
                val message = if (exporting) backups.export(uri, chars, includeSecrets) else backups.restore(uri, chars, restoreSettings)
                result.value = Outcome(message, failed = false)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { result.value = Outcome(failure.message ?: "备份操作未完成，请检查文件与存储空间。", failed = true) }
            finally { chars.fill('\u0000'); busy.value = false }
        }
    }
}

@Composable
internal fun BackupSettings(vm: BackupViewModel = hiltViewModel()) {
    val language = LocalConfiguration.current.locales[0].language
    fun label(zh: String, en: String, ru: String) = when (language) {
        "zh" -> zh
        "ru" -> ru
        else -> en
    }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val result by vm.result.collectAsStateWithLifecycle()
    var exporting by rememberSaveable { mutableStateOf(true) }
    var lastExport by rememberSaveable { mutableStateOf(true) }
    var password by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    var includeSecrets by remember { mutableStateOf(false) }
    var restoreSettings by remember { mutableStateOf(false) }
    val feedback = rememberFeedback()
    var handled by remember { mutableStateOf(result) }
    androidx.compose.runtime.LaunchedEffect(result) {
        val outcome = result ?: return@LaunchedEffect
        if (outcome === handled) return@LaunchedEffect
        handled = outcome
        if (!outcome.failed) { password = ""; repeated = "" }
        val message = when {
            outcome.failed -> label("操作失败，请检查备份详情", "Operation failed. Check backup details.", "Ошибка. Проверьте сведения о копии.")
            lastExport -> label("已创建备份", "Backup created", "Копия создана")
            else -> label("已恢复备份", "Backup restored", "Копия восстановлена")
        }
        feedback.show(message, error = outcome.failed)
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) { lastExport = true; vm.run(uri, password, true, includeSecrets, false) }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { lastExport = false; vm.run(uri, password, false, false, restoreSettings) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ChoiceStrip(listOf(label("创建备份", "Back up", "Создать копию"), label("恢复备份", "Restore", "Восстановить")), if (exporting) 0 else 1, Modifier.fillMaxWidth(), enabled = { !busy }) {
            exporting = it == 0
        }
        if (exporting) {
            Text(label("备份对话、草稿、私有项目、附件、项目进度、界面和自定义供应商设置。对话记录上限 32 MiB，文件上限 2 GiB。",
                "Includes chats, drafts, private projects, attachments, progress, appearance and custom provider settings. Limits are 32 MiB for chat history and 2 GiB for files.",
                "Включает чаты, черновики, личные проекты, вложения, прогресс, оформление и настройки своих провайдеров. До 32 МиБ истории и 2 ГиБ файлов."),
                style = DshType.xs13, color = Dsh.colors.labelSecondary)
            Text(label("请另存外部目录、Magpie 供应商配置与插件、登录状态、全局和项目记忆、Android 授权及下载历史。",
                "Excludes external folders, Magpie providers and plugins, sign-ins, global and project memory, Android permissions and download history.",
                "Не входят внешние папки, провайдеры и плагины Magpie, сеансы входа, общая память и память проектов, разрешения Android и история загрузок."),
                style = DshType.xs13, color = Dsh.colors.labelSecondary)
        } else {
            Text(label("文件放入新的“恢复”目录，保留现有文件和同编号对话。导入后请打开核对，操作不会自动继续或重放。",
                "Files go into a new folder. Existing files and chats with matching IDs are kept. Review imported chats before continuing. Actions will not resume or replay automatically.",
                "Файлы попадут в новую папку. Текущие файлы и чаты с теми же ID сохранятся. Проверьте чаты после импорта. Действия не возобновятся и не повторятся автоматически."),
                style = DshType.xs13, color = Dsh.colors.labelSecondary)
        }
        SettingsField(password, { password = it }, label("备份密码（至少 8 个字符）", "Backup password (at least 8 characters)", "Пароль копии (минимум 8 символов)"), secret = true,
            keyboardType = KeyboardType.Password, enabled = !busy)
        if (exporting) {
            val mismatch = repeated.isNotEmpty() && password != repeated
            SettingsField(repeated, { repeated = it }, label("再次输入密码", "Confirm password", "Повторите пароль"), secret = true, keyboardType = KeyboardType.Password,
                enabled = !busy, isError = mismatch)
            Text(if (mismatch) label("两次输入的密码不一致", "Passwords do not match", "Пароли не совпадают") else label("请妥善保管密码，遗失后无法找回。", "Keep this password safe. It cannot be recovered.", "Сохраните пароль. Его нельзя восстановить."),
                style = DshType.xs13, color = if (mismatch) Dsh.colors.error else Dsh.colors.labelSecondary)
            SettingsCard {
                SettingsRow(label("包含已保存的密钥", "Include saved keys", "Включить сохранённые ключи"), label("密钥只写入加密备份，恢复后由本机安全存储重新加密。",
                "Keys are included only in the encrypted backup. The device encrypts them again on restore.",
                "Ключи сохраняются только в зашифрованной копии. При восстановлении устройство зашифрует их заново."), divider = false,
                    trailing = { DSwitch(includeSecrets, { includeSecrets = it }, !busy) })
            }
        } else {
            SettingsCard {
                SettingsRow(label("恢复模型与界面设置", "Restore model and appearance settings", "Восстановить настройки модели и интерфейса"), label("开启后替换当前设置，优先保留已有密钥。关闭时只导入对话与文件。",
                "Replaces settings and keeps existing keys. Leave off to import only chats and files.",
                "Заменяет настройки, сохраняя текущие ключи. Если выключено, импортируются только чаты и файлы."), divider = false,
                    trailing = { DSwitch(restoreSettings, { restoreSettings = it }, !busy) })
            }
        }
        val action = when {
            busy -> label("处理中…", "Working…", "Обработка…")
            exporting -> label("创建加密备份", "Create encrypted backup", "Создать зашифрованную копию")
            else -> label("选择备份并恢复", "Choose backup and restore", "Выбрать копию и восстановить")
        }
        DButton(action, {
            if (exporting) create.launch("SugarDot-${System.currentTimeMillis()}.sugarbackup")
            else open.launch(arrayOf("application/octet-stream", "application/zip", "*/*"))
        }, Modifier.fillMaxWidth(), enabled = !busy && password.length >= 8 && (!exporting || password == repeated))
        if (lastExport == exporting) result?.let {
            Text(it.message, Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = DshType.s14, color = if (it.failed) Dsh.colors.error else Dsh.colors.labelPrimary)
        }
    }
}
