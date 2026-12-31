package io.github.jackwener.dsh.core.designsystem

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import ui.feice.mochi.basic.MochiToastDefaults
import ui.feice.mochi.basic.MochiToastHost
import ui.feice.mochi.basic.rememberMochiToastState
import kotlinx.coroutines.delay

/** One host per window, above scrolling content. New feedback replaces the previous message. */
@Stable
internal class FeedbackState {
    class Notice(val text: String, val error: Boolean)
    var current by mutableStateOf<Notice?>(null)
        private set
    private var latest = 0L
    fun begin() = ++latest
    fun show(message: String, error: Boolean = false, request: Long = begin()) {
        if (latest == request) current = Notice(message, error)
    }
    fun clear(notice: Notice) { if (notice === current) current = null }
}

internal val LocalFeedback = staticCompositionLocalOf<FeedbackState?> { null }
internal val LocalSwitchTitle = compositionLocalOf { "" }

@Composable
internal fun FeedbackHost(newWindow: Boolean = false, content: @Composable () -> Unit) {
    if (!newWindow && LocalFeedback.current != null) {
        content()
        return
    }
    val host = remember { FeedbackState() }
    CompositionLocalProvider(LocalFeedback provides host) { content() }
    FeedbackPopup(host)
}

@Composable
internal fun FeedbackPopup(host: FeedbackState) {
    val toast = rememberMochiToastState()
    val accessibility = LocalAccessibilityManager.current
    val notice = host.current
    LaunchedEffect(notice) {
        if (notice == null) return@LaunchedEffect
        val duration = if (notice.error) 2800L else 2200L
        toast.show(notice.text, icon = { tint ->
            DIcon(if (notice.error) R.drawable.dsw_warning_triangle_outline else R.drawable.dsw_check_outline,
                size = 20.dp, tint = tint)
        }, durationMillis = accessibility?.calculateRecommendedTimeoutMillis(duration, containsText = true) ?: duration)
        host.clear(notice)
    }
    MochiToastHost(toast, colors = MochiToastDefaults.colors(container = Dsh.colors.toastBg,
        content = Color.White, glow = Color.Transparent))
}

@Composable
internal fun rememberFeedback(): FeedbackState {
    LocalFeedback.current?.let { return it }
    val host = remember { FeedbackState() }
    FeedbackPopup(host)
    return host
}

/** Report a tap only after its requested value is reflected in the source of truth. */
@Composable
internal fun switchChange(checked: Boolean, onChange: (Boolean) -> Unit, title: String = LocalSwitchTitle.current): (Boolean) -> Unit {
    val compact = LocalSugarSettings.current
    val host = LocalFeedback.current ?: return onChange
    val value = stringResource(if (checked) R.string.switch_feedback_on else R.string.switch_feedback_off)
    var requested by remember(host, title) { mutableStateOf<Pair<Boolean, Long>?>(null) }
    LaunchedEffect(checked, requested) {
        val (expected, id) = requested ?: return@LaunchedEffect
        if (expected == checked) host.show(if (compact) value else listOf(title, value).filter { it.isNotBlank() }.joinToString(" · "), request = id)
        else delay(5000)
        requested = null
    }
    return { requested = it to host.begin(); onChange(it) }
}
