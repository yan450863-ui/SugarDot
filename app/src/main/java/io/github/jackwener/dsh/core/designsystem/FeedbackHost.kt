package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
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

// The visible popup window may already exclude the keyboard. Intersect both limits.
internal data class FeedbackBounds(val left: Int, val top: Int, val right: Int, val bottom: Int,
                                   val reserved: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize): IntOffset {
        val w = minOf(windowSize.width, right)
        val h = minOf(windowSize.height, bottom)
        val x = left + (w - left - popupContentSize.width) / 2
        val y = top + (h - top) * 3 / 4 - popupContentSize.height / 2
        val end = (w - popupContentSize.width).coerceAtLeast(0)
        val low = (h - popupContentSize.height).coerceAtLeast(0)
        val high = minOf(top, low)
        return IntOffset(x.coerceIn(minOf(left, end), end), y.coerceIn(high, (low - reserved).coerceAtLeast(high)))
    }
}

internal val FeedbackPosition = FeedbackBounds(0, 0, Int.MAX_VALUE, Int.MAX_VALUE, 0)

internal val LocalFeedback = staticCompositionLocalOf<FeedbackState?> { null }
internal val LocalSwitchTitle = compositionLocalOf { "" }

@Composable
internal fun FeedbackHost(content: @Composable () -> Unit) {
    if (LocalFeedback.current != null) {
        content()
        return
    }
    val host = remember { FeedbackState() }
    CompositionLocalProvider(LocalFeedback provides host) { content() }
    FeedbackPopup(host)
}

@Composable
internal fun FeedbackPopup(host: FeedbackState) {
    val accessibility = LocalAccessibilityManager.current
    val notice = host.current
    var last by remember { mutableStateOf<FeedbackState.Notice?>(null) }
    LaunchedEffect(notice) {
        if (notice != null) {
            last = notice
            val duration = if (notice.error) 2800L else 1600L
            delay(accessibility?.calculateRecommendedTimeoutMillis(duration, containsText = true) ?: duration)
            host.clear(notice)
        }
    }
    if (notice == null && last == null) return
    val visible = remember { androidx.compose.animation.core.MutableTransitionState(false) }
    visible.targetState = notice != null
    LaunchedEffect(visible.isIdle, notice) { if (visible.isIdle && notice == null) last = null }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val size = LocalWindowInfo.current.containerSize
    val safe = WindowInsets.safeDrawing
    val left = safe.getLeft(density, direction)
    val top = safe.getTop(density)
    val right = size.width - safe.getRight(density, direction)
    val bottom = size.height - safe.getBottom(density)
    if (right <= left || bottom <= top) return
    val reserve = with(density) { 80.dp.roundToPx() }.coerceAtMost((bottom - top) / 4)
    val bounds = FeedbackBounds(left, top, right, bottom, reserve)
    val maxWidth = with(density) { (right - left).toDp() }
    val maxHeight = with(density) { (bottom - top - reserve).toDp() }
    Popup(bounds, properties = PopupProperties(focusable = false, dismissOnClickOutside = false)) {
        AnimatedVisibility(visible, Modifier.sizeIn(maxWidth = maxWidth, maxHeight = maxHeight)
            .padding(horizontal = minOf(20.dp, maxWidth / 12)).widthIn(max = 360.dp),
            enter = fadeIn(tween(115)) + slideInVertically(tween(150)) { it / 5 },
            exit = fadeOut(tween(115))) {
            (notice ?: last)?.let { message ->
                FeedbackBubble(message)
            }
        }
    }
}

@Composable
internal fun FeedbackBubble(message: FeedbackState.Notice) {
    Row(Modifier.background(Dsh.colors.toastBg.copy(alpha = .96f), RoundedCornerShape(22.dp))
        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
        .padding(horizontal = 17.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DIcon(if (message.error) R.drawable.dsw_warning_triangle_outline else R.drawable.dsw_check_circle_outline,
            size = 17.dp, tint = Color.White)
        Text(message.text, style = DshType.s14m, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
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
    val host = LocalFeedback.current ?: return onChange
    val value = stringResource(if (checked) R.string.switch_feedback_on else R.string.switch_feedback_off)
    var requested by remember(host, title) { mutableStateOf<Pair<Boolean, Long>?>(null) }
    LaunchedEffect(checked, requested) {
        val (expected, id) = requested ?: return@LaunchedEffect
        if (expected == checked) host.show(listOf(title, value).filter { it.isNotBlank() }.joinToString(" · "), request = id)
        else delay(5000)
        requested = null
    }
    return { requested = it to host.begin(); onChange(it) }
}
