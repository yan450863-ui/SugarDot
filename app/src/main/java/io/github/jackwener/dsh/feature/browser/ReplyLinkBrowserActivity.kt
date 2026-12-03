package io.github.jackwener.dsh.feature.browser

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.browser.BrowserController
import io.github.jackwener.dsh.core.browser.normalizeBrowserUrl
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.data.ThemeMode
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshTheme
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.platform.AppLanguage
import java.util.UUID
import javax.inject.Inject

internal data class ReplyWebLink(val url: String, val id: String)

private class ReplyPopupDragTarget {
    var viewport: LayoutCoordinates? = null
    var handle: LayoutCoordinates? = null
}

@AndroidEntryPoint
class ReplyLinkBrowserActivity : ComponentActivity() {
    @Inject lateinit var browsers: BrowserController
    @Inject lateinit var settings: SettingsRepository
    private var target by mutableStateOf<BrowserTarget?>(null)

    private data class BrowserTarget(val sessionId: String, val link: ReplyWebLink? = null)

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        accept(intent)
        if (target == null) { finish(); return }
        enableEdgeToEdge()
        setContent {
            val preferences by settings.settings.collectAsStateWithLifecycle(null)
            val browser = target ?: return@setContent
            DshTheme(preferences?.theme ?: ThemeMode.System) {
                var heightFraction by rememberSaveable { mutableFloatStateOf(.46f) }
                val colors = Dsh.colors
                val handleLabel = stringResource(R.string.sugar_link_resize)
                BoxWithConstraints(
                    Modifier.fillMaxSize().background(colors.scrim).statusBarsPadding().navigationBarsPadding().imePadding(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    // Keep a visible margin at both ends of the window, including at maximum height.
                    val maxPanelHeight = minOf((maxHeight - 36.dp).coerceAtLeast(0.dp), maxHeight * .86f, 720.dp)
                    val windowWidth = minOf((maxWidth - 28.dp).coerceAtLeast(0.dp), maxPanelHeight, 560.dp)
                    val extraHeight = maxPanelHeight - windowWidth
                    val extraHeightPx = with(LocalDensity.current) { extraHeight.toPx() }
                    val windowHeight = windowWidth + extraHeight * heightFraction
                    val dragTarget = remember { ReplyPopupDragTarget() }
                    Box(Modifier.fillMaxSize().onGloballyPositioned { dragTarget.viewport = it }
                        .pointerInput(extraHeightPx) {
                            if (extraHeightPx <= 0f) return@pointerInput
                            fun resize(delta: Float) {
                                heightFraction = (heightFraction - delta / extraHeightPx).coerceIn(0f, 1f)
                            }
                            // Measure from the stationary viewport, not from the handle that moves with the panel.
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val viewport = dragTarget.viewport?.takeIf { it.isAttached } ?: return@awaitEachGesture
                                val handle = dragTarget.handle?.takeIf { it.isAttached } ?: return@awaitEachGesture
                                if (!handle.boundsInRoot().contains(viewport.localToRoot(down.position))) return@awaitEachGesture
                                val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, overslop ->
                                    change.consume()
                                    resize(overslop)
                                } ?: return@awaitEachGesture
                                verticalDrag(start.id) { change ->
                                    resize(change.positionChange().y)
                                    change.consume()
                                }
                            }
                        }, contentAlignment = Alignment.BottomCenter) {
                        Box(Modifier.matchParentSize().clickable(interactionSource = null, indication = null,
                            onClickLabel = stringResource(R.string.browser_close), onClick = ::finish))
                        Column(Modifier.padding(bottom = 12.dp).width(windowWidth).height(windowHeight)
                            .clip(Radius.panel).background(colors.bgBase)
                            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
                            Box(
                                Modifier.fillMaxWidth().height(28.dp)
                                    .onGloballyPositioned { dragTarget.handle = it }
                                    .semantics {
                                        contentDescription = handleLabel
                                        progressBarRangeInfo = ProgressBarRangeInfo(heightFraction, 0f..1f)
                                        setProgress { target ->
                                            heightFraction = target.coerceIn(0f, 1f)
                                            true
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(Modifier.size(width = 34.dp, height = 4.dp).clip(CircleShape).background(colors.borderL4))
                            }
                            androidx.compose.runtime.key(browser.sessionId) {
                                BrowserScreen(
                                    if (browser.link != null) browsers.replyLinks else browsers,
                                    browser.sessionId, lifecycleScope, ::finish,
                                    Modifier.weight(1f).fillMaxWidth(), expanded = heightFraction >= .99f, request = browser.link,
                                ) { heightFraction = if (heightFraction >= .99f) 0f else 1f }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        accept(intent)
        if (target == null) finish()
    }

    private fun accept(intent: Intent) {
        val url = intent.getStringExtra(EXTRA_URL)?.let(::replyLinkUrl)
        val id = intent.getStringExtra(EXTRA_REQUEST)
        val sessionId = intent.getStringExtra(EXTRA_SESSION)?.takeIf(String::isNotBlank)
        target = when {
            url != null && id != null -> BrowserTarget(REPLY_SESSION, ReplyWebLink(url, id))
            sessionId != null -> BrowserTarget(sessionId)
            else -> null
        }
    }

    companion object {
        private const val REPLY_SESSION = "model-reply-link-viewer"
        private const val EXTRA_URL = "reply_link_url"
        private const val EXTRA_REQUEST = "reply_link_request"
        private const val EXTRA_SESSION = "ai_browser_session"

        internal fun intent(context: Context, url: String) = Intent(context, ReplyLinkBrowserActivity::class.java)
            .putExtra(EXTRA_URL, url).putExtra(EXTRA_REQUEST, UUID.randomUUID().toString())

        internal fun sessionIntent(context: Context, sessionId: String) =
            Intent(context, ReplyLinkBrowserActivity::class.java).putExtra(EXTRA_SESSION, sessionId)
    }
}

internal fun replyLinkUrl(raw: String): String? {
    val trimmed = raw.trim()
    val prefix = trimmed.substringBefore("://", missingDelimiterValue = "").lowercase()
    if (prefix != "http" && prefix != "https") return null
    return runCatching { normalizeBrowserUrl(prefix + trimmed.substring(prefix.length)) }.getOrNull()
}
