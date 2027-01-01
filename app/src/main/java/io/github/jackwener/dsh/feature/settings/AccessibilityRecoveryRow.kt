package io.github.jackwener.dsh.feature.settings

import android.Manifest
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.service.AccessibilityRecovery
import io.github.jackwener.dsh.service.DshAccessibilityService
import kotlinx.coroutines.launch

@Composable
internal fun AccessibilityRecoveryRow(connected: Boolean) {
    val context = LocalContext.current
    val tick = resumeTick()
    val title = stringResource(R.string.screen_restore)
    var enabled by remember(connected, tick) { mutableStateOf(AccessibilityRecovery.enabled(context) && AccessibilityRecovery.granted(context)) }
    var confirm by remember(connected) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun update(value: Boolean) {
        AccessibilityRecovery.setEnabled(context, value)
        enabled = value
    }
    SettingsRow(title, trailing = {
        NamedSwitch(title, enabled, enabled = !busy && (connected || enabled)) { value ->
            if (value && !AccessibilityRecovery.granted(context)) confirm = true else update(value)
        }
    })
    val feedback = rememberFeedback()
    val scope = rememberCoroutineScope()
    if (!confirm) return
    val adb = remember(context) { localAdbOf(context) }
    val state by adb.state.collectAsStateWithLifecycle()
    val command = "pm grant ${context.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}"
    DDialog({ confirm = false }, title, buttons = {
        DButton(stringResource(R.string.cancel), { confirm = false }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
        if (state.ready) {
            DButton(stringResource(R.string.screen_restore_grant), {
                confirm = false
                busy = true
                scope.launch {
                    try {
                        runCatching { adb.exec(command, 8000) }
                        if (AccessibilityRecovery.granted(context) && DshAccessibilityService.connected.value) update(true)
                        else feedback.show(context.getString(R.string.screen_restore_grant_failed), error = true)
                    } finally { busy = false }
                }
            }, size = BtnSize.Sm)
        } else {
            DButton(stringResource(R.string.screen_restore_copy), {
                copyText(context, "adb shell $command")
                confirm = false
            }, size = BtnSize.Sm)
        }
    }) {
        Text(stringResource(R.string.screen_restore_consent))
        if (!state.ready) Text(stringResource(R.string.screen_restore_usb))
    }
}
