package io.github.jackwener.dsh.feature.settings

import android.speech.tts.Voice
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.feature.conversation.rememberReadAloud

@Composable
internal fun ReadAloudVoiceSetting() {
    var open by remember { mutableStateOf(false) }
    SettingsRow(stringResource(R.string.read_aloud_voice), onClick = { open = true }, trailing = {
        DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
    })
    if (!open) return
    val speaker = rememberReadAloud("voices")
    var loaded by remember { mutableStateOf(false) }
    var voices by remember { mutableStateOf<List<Voice>?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(speaker) {
        speaker.loadVoices { list, name ->
            voices = list
            selected = name?.takeIf { value -> list.orEmpty().any { it.name == value } }
            loaded = true
        }
    }
    val dismiss = { open = false }
    DDialog(dismiss, stringResource(R.string.read_aloud_voice), buttons = {
        DButton(stringResource(R.string.close), dismiss, variant = BtnVariant.Outline)
    }) {
        val available = voices
        when {
            !loaded -> Text(stringResource(R.string.read_aloud_loading))
            available == null -> Text(stringResource(R.string.read_aloud_engine_unavailable))
            available.isEmpty() -> Text(stringResource(R.string.read_aloud_voice_unavailable))
            else -> Column {
                VoiceRow(stringResource(R.string.read_aloud_voice_auto), null, selected == null) { speaker.selectVoice(null); dismiss() }
                LazyColumn(Modifier.heightIn(max = 320.dp).padding(top = 4.dp)) {
                    items(available, key = { it.name }) { voice ->
                        VoiceRow(voice.locale.displayName, voice.name, voice.name == selected) { speaker.selectVoice(voice); dismiss() }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceRow(title: String, detail: String?, selected: Boolean, choose: () -> Unit) {
    SettingsRow(title, detail, onClick = choose, divider = detail != null,
        trailing = { if (selected) Text("✓", style = DshType.s14m, color = Dsh.colors.selectionAccent) })
}
