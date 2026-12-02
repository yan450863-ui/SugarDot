package io.github.jackwener.dsh.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.jackwener.dsh.core.readPromptDefaults
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal fun defaultPresets(context: Context) = readPromptDefaults(context, "session-presets.json")

private const val PresetByteLimit = 65_536

@Composable
internal fun SystemPresetSettings() {
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((kind, title) in listOf("main" to R.string.system_preset_main, "project" to R.string.system_preset_project,
            "temporary" to R.string.temporary_chat_title)) {
            key(kind) {
                PresetEditor(kind, stringResource(title), expanded == kind) {
                    expanded = kind.takeUnless { expanded == it }
                }
            }
        }
    }
}

@Composable
private fun PresetEditor(kind: String, title: String, expanded: Boolean, onToggle: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val file = remember(context, kind) { File(context.filesDir, "dsh-home/android/system-presets/$kind.md") }
    val temporary = kind == "temporary"
    var retry by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf<String?>(null) }
    var restriction by remember { mutableStateOf<String?>(null) }
    var custom by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(file, retry) {
        try {
            val (value, hasCustom, fixed) = withContext(Dispatchers.IO) {
                val defaults = defaultPresets(context)
                val exists = file.exists()
                val fallback = defaults.getString(if (kind == "main") "main" else "project")
                Triple(if (exists) file.readText() else fallback, exists,
                    if (temporary) defaults.getString("restriction") else null)
            }
            text = value
            saved = value
            custom = hasCustom
            restriction = fixed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notice = R.string.system_preset_read_failed
        }
    }
    val dirty = saved != null && text != saved
    val tooLarge = remember(text) { text.toByteArray(Charsets.UTF_8).size > PresetByteLimit }
    val summary = when {
        saving -> R.string.system_preset_saving
        notice != null -> notice
        dirty -> R.string.system_preset_unsaved
        saved == null -> null
        custom -> R.string.system_preset_custom
        else -> R.string.effort_default
    }
    SettingsCard {
        SettingsDisclosureHeader(title, summary?.let { stringResource(it) }, expanded,
            icon = if (temporary) R.drawable.dsw_shield_outline else R.drawable.dsw_agent_preset_outline, onToggle = onToggle)
        if (expanded) Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                saved == null && notice == null -> Text(stringResource(R.string.loading), style = DshType.s14, color = Dsh.colors.labelSecondary)
                saved == null -> DButton(stringResource(R.string.retry), { notice = null; retry++ })
                else -> {
                    SettingsField(text, { text = it; notice = null }, stringResource(R.string.system_presets_title),
                        enabled = !saving, minLines = 4, maxLines = 8, isError = tooLarge)
                    restriction?.let { fixed ->
                        Text(stringResource(R.string.system_preset_restriction), style = DshType.xxs12m, color = Dsh.colors.labelPrimary)
                        Text(fixed, style = DshType.xs13, color = Dsh.colors.labelSecondary)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val status = if (tooLarge) R.string.system_preset_too_large else notice
                        Text(status?.let { stringResource(it) }.orEmpty(),
                            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = DshType.xxs12,
                            color = if (tooLarge || status == R.string.sugar_settings_save_failed) Dsh.colors.error else Dsh.colors.labelSecondary)
                        DButton(stringResource(if (saving) R.string.system_preset_saving else R.string.save), {
                            val value = text
                            saving = true
                            notice = null
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { writePreset(file, value) }
                                    saved = value
                                    custom = true
                                    notice = R.string.saved
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    notice = R.string.sugar_settings_save_failed
                                } finally {
                                    saving = false
                                }
                            }
                        }, enabled = dirty && !tooLarge && !saving)
                    }
                }
            }
        }
    }
}

private fun writePreset(file: File, value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    require(bytes.size <= PresetByteLimit)
    val dir = Files.createDirectories(file.parentFile!!.toPath())
    val temp = Files.createTempFile(dir, "preset-", ".tmp")
    try {
        Files.write(temp, bytes)
        Files.move(temp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temp)
    }
}
