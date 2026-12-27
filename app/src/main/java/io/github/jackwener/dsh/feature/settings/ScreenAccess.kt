package io.github.jackwener.dsh.feature.settings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.service.DshAccessibilityService

internal enum class ScreenAccessState(val label: Int?, val hint: Int?) {
    Connected(R.string.granted, null),
    Waiting(R.string.screen_waiting, R.string.screen_waiting_hint),
    Unavailable(R.string.screen_unavailable, R.string.screen_unavailable_hint),
    Unlisted(R.string.screen_unlisted, R.string.screen_unlisted_hint),
    NotGranted(R.string.screen_not_granted, R.string.screen_return_hint),
    Off(null, null),
}

// A working service wins over package visibility or stale settings. An empty service list
// alone is inconclusive on Android compatibility hosts. Never blacklist by brand/version.
internal fun screenAccessState(connected: Boolean, enabled: Boolean, settings: Boolean?,
    listed: Boolean?, attempted: Boolean): ScreenAccessState = when {
    connected -> ScreenAccessState.Connected
    enabled -> ScreenAccessState.Waiting
    settings == false -> ScreenAccessState.Unavailable
    listed == false -> ScreenAccessState.Unlisted
    attempted -> ScreenAccessState.NotGranted
    else -> ScreenAccessState.Off
}

private fun destination() = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

private fun Context.listsScreenService(): Boolean? = runCatching {
    val manager = getSystemService(AccessibilityManager::class.java) ?: return null
    val own = ComponentName(this, DshAccessibilityService::class.java)
    manager.installedAccessibilityServiceList.any { entry ->
        val service = entry.resolveInfo?.serviceInfo ?: return@any false
        ComponentName(service.packageName, service.name) == own
    }
}.getOrNull()

internal class ScreenAccess(val state: ScreenAccessState, val canOpen: Boolean, val open: () -> Unit) {
    val connected get() = state == ScreenAccessState.Connected
}

@Composable
internal fun rememberScreenAccess(): ScreenAccess {
    val context = LocalContext.current
    val tick = resumeTick()
    val connected by DshAccessibilityService.connected.collectAsStateWithLifecycle()
    var tried by remember(context) { mutableStateOf(false) }
    var failed by remember(context, tick) { mutableStateOf(false) }
    val settings = remember(context, tick) {
        runCatching { destination().resolveActivity(context.packageManager) != null }.getOrNull()
    }
    val canOpen = !failed && settings != false
    val state = remember(context, tick, connected, tried, canOpen) {
        val enabled = !connected && runCatching { PermissionCatalog.a11yEnabled(context) }.getOrDefault(false)
        val listed = if (!enabled && !connected && canOpen) context.listsScreenService() else null
        screenAccessState(connected, enabled, canOpen, listed, tried)
    }
    return ScreenAccess(state, canOpen) {
        tried = true
        if (canOpen) runCatching { context.startActivity(destination().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { failed = true }
    }
}
