package io.github.jackwener.dsh.feature.settings

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.SettingsRow

@Composable
internal fun ReadAloudVoiceSetting() {
    val context = LocalContext.current
    SettingsRow(stringResource(R.string.read_aloud_voice), divider = false, onClick = {
        runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            .onFailure {
                runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                Toast.makeText(context, R.string.read_aloud_settings_hint, Toast.LENGTH_LONG).show()
            }
    }, trailing = {
        DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
    })
}
