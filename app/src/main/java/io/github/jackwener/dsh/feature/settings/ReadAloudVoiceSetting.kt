package io.github.jackwener.dsh.feature.settings

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.rememberFeedback

@Composable
internal fun ReadAloudVoiceSetting() {
    val feedback = rememberFeedback()
    val context = LocalContext.current
    var unavailable by remember { mutableStateOf(false) }
    PreferenceRow(stringResource(R.string.read_aloud_voice),
        if (unavailable) stringResource(R.string.read_aloud_settings_hint) else null, icon = null) {
        unavailable = false
        runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            .onFailure {
                runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                    .onSuccess { Toast.makeText(context, R.string.read_aloud_settings_hint, Toast.LENGTH_LONG).show() }
                    .onFailure {
                        unavailable = true
                        feedback.show(context.getString(R.string.settings_open_failed), error = true)
                    }
            }
    }
}
