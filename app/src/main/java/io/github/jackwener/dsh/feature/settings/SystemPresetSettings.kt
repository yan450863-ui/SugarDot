package io.github.jackwener.dsh.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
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
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val kinds = listOf("project" to R.string.settings_preset_projects,
        "temporary" to R.string.temporary_chat_title)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Segmented(kinds.map { stringResource(it.second) }, selected, { selected = it },
            Modifier.align(Alignment.CenterHorizontally)
                .widthIn(max = 248.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)).fillMaxWidth(),
            compact = true)
        kinds.forEachIndexed { index, (kind, title) ->
            key(kind) { PresetEditor(kind, stringResource(title), selected == index) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresetEditor(kind: String, title: String, expanded: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val file = remember(context, kind) { File(context.filesDir, "dsh-home/android/system-presets/$kind.md") }
    val temporary = kind == "temporary"
    var builtIn by remember { mutableStateOf("") }
    var previewDefault by rememberSaveable { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf<String?>(null) }
    var restriction by remember { mutableStateOf<String?>(null) }
    var custom by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val feedback = rememberFeedback()
    LaunchedEffect(file, retry) {
        try {
            val (override, fallback, fixed) = withContext(Dispatchers.IO) {
                val defaults = defaultPresets(context)
                Triple(if (file.exists()) file.readText() else null, defaults.getString(kind),
                    if (temporary) defaults.getString("restriction") else null)
            }
            builtIn = fallback
            text = override ?: fallback
            saved = text
            custom = override != null
            restriction = fixed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = R.string.system_preset_read_failed
        }
    }
    // Keep each tab's draft and in-flight save alive while the other tab is visible.
    if (!expanded) return
    val dirty = saved != null && text != saved
    val tooLarge = remember(text) { text.toByteArray(Charsets.UTF_8).size > PresetByteLimit }
    fun persist(value: String?) {
        val request = feedback.begin()
        saving = true
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (value == null) Files.deleteIfExists(file.toPath()) else writePreset(file, value)
                }
                text = value ?: builtIn
                saved = text
                custom = value != null
                feedback.show("$title · " + context.getString(R.string.saved), request = request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = R.string.sugar_settings_save_failed
                feedback.show("$title · " + context.getString(R.string.sugar_settings_save_failed), error = true, request = request)
            } finally {
                saving = false
            }
        }
    }
    if (saved != null && previewDefault) DDialog(
        { previewDefault = false }, stringResource(R.string.system_preset_view_builtin), buttons = {
            DButton(stringResource(R.string.close), { previewDefault = false }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.system_preset_restore_builtin), {
                previewDefault = false
                persist(null)
            }, enabled = !saving)
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.system_preset_restore_hint), style = DshType.xs13)
            Text(builtIn, style = DshType.s14)
        }
    }
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (saved != null) {
                DInput(text, { text = it; error = null }, Modifier.semantics { contentDescription = title }, singleLine = false,
                    enabled = !saving, minLines = 4, maxLines = 8, isError = tooLarge)
            }
            val problem = if (tooLarge) R.string.system_preset_too_large else error
            problem?.let {
                Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = DshType.xs13, color = Dsh.colors.error)
            }
            when {
                saved == null && error == null -> Text(stringResource(R.string.loading), style = DshType.s14, color = Dsh.colors.labelSecondary)
                saved == null -> DButton(stringResource(R.string.retry), { error = null; retry++ })
                else -> FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (custom || dirty) DButton(stringResource(R.string.system_preset_view_builtin),
                        { previewDefault = true }, enabled = !saving, variant = BtnVariant.Outline)
                    DButton(stringResource(if (saving) R.string.system_preset_saving else R.string.save),
                        { persist(text) }, enabled = dirty && !tooLarge && !saving)
                }
            }
            restriction?.let { fixed ->
                Text(stringResource(R.string.system_preset_restriction), style = DshType.xxs12m, color = Dsh.colors.labelPrimary)
                Text(fixed, style = DshType.xs13, color = Dsh.colors.labelSecondary)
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
