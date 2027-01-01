package io.github.jackwener.dsh.feature.browser

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.SurfaceControlViewHost.SurfacePackage
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import cn.jian.ecosystem.browser.IBrowserBridge
import io.github.jackwener.dsh.core.browser.BrowserFailure
import io.github.jackwener.dsh.core.browser.BrowserPageState
import io.github.jackwener.dsh.core.browser.normalizeBrowserUrl
import io.github.jackwener.dsh.core.ecosystem.JianBrowserClient
import io.github.jackwener.dsh.core.ecosystem.JianSpace
import io.github.jackwener.dsh.core.ecosystem.jianOrigin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The peer releases its manual page on last unbind. Keep one binding for the panel. */
internal class GeckoPanel(private val client: JianBrowserClient, private val preview: JianBrowserClient.Preview?,
                          start: String, private val unavailable: String) {
    var page by mutableStateOf(BrowserPageState(url = preview?.url ?: start, manualControl = preview == null,
        loading = preview == null && start.isNotBlank()))
        private set
    private data class Command(val action: String, val url: String? = null)
    private val commands = Channel<Command>(Channel.UNLIMITED)
    private var surface: SurfaceView? = null
    private var generation = 0

    fun navigate(action: String, url: String? = null) {
        if (page.manualControl && !page.loading) {
            val target = try {
                url?.let { normalizeBrowserUrl(it).also(::jianOrigin) }
            } catch (failure: BrowserFailure) {
                page = page.copy(error = failure.message)
                return
            }
            page = page.copy(loading = true, error = null)
            commands.trySend(Command(action, target))
        }
    }

    fun display(view: SurfaceView?) {
        if (view == null && surface == null) return
        if (surface !== view) generation++
        surface = view
        commands.trySend(Command("display"))
    }

    suspend fun run() {
        if (Build.VERSION.SDK_INT >= 30 && client.linked.value && (preview == null || preview.token != null)) {
            try {
                client.withBridge { bridge -> serve(bridge) }
            } catch (failure: BrowserFailure) {
                page = page.copy(loading = false, supported = false, error = failure.message)
                return
            }
        }
        page = page.copy(loading = false, supported = false, error = unavailable)
    }

    @RequiresApi(30)
    @Suppress("DEPRECATION")
    private suspend fun serve(bridge: IBrowserBridge) {
        var token = preview?.token
        var attached = -1
        try {
            if (token == null && page.url.isNotBlank()) {
                jianOrigin(page.url)
                commands.trySend(Command("load", page.url))
            }
            while (client.linked.value) {
                val command = if (token == null || surface == null) commands.receive()
                    else withTimeoutOrNull(1000) { commands.receive() } ?: Command("state")
                if (preview != null && !client.previewActive(preview)) return
                if (token == null) {
                    val url = command.url ?: continue
                    val opened = withContext(NonCancellable) {
                        withContext(Dispatchers.IO) { bridge.openView(url) }.also { token = it.getString("session") }
                    }
                    if (opened.getString("status") != "OK" || opened.getString("space") != JianSpace.AI.wire) return
                    if (token == null) return
                    page = page.copy(url = url, loading = false)
                } else if (command.action != "display" && preview == null) {
                    val state = withContext(Dispatchers.IO) { bridge.controlView(token, command.action, command.url) }
                    if (state.getString("status") != "OK") return
                    page = page.copy(url = command.url ?: state.getString("url").orEmpty(), title = state.getString("title").orEmpty(),
                        canGoBack = state.getBoolean("canGoBack"), canGoForward = state.getBoolean("canGoForward"),
                        loading = page.loading && command.action == "state")
                }
                if (attached != -1 && attached != generation) {
                    withContext(Dispatchers.IO) { bridge.detachView(token) }
                    attached = -1
                }
                val view = surface ?: continue
                val width = view.width
                val height = view.height
                if (attached != -1) {
                    if (command.action == "display" && withContext(Dispatchers.IO) {
                            bridge.resizeView(token, width, height).getString("status") != "OK"
                        }) return
                    continue
                }
                val host = Bundle().apply {
                    putInt("displayId", view.display.displayId)
                    putInt("width", width)
                    putInt("height", height)
                    if (Build.VERSION.SDK_INT >= 35) putParcelable("inputToken", view.rootSurfaceControl?.inputTransferToken)
                    else putBinder("hostToken", view.hostToken)
                }
                attached = generation
                val reply = withContext(NonCancellable) { withContext(Dispatchers.IO) { bridge.attachView(token, host) } }
                if (reply.getString("status") == "LOADING") { attached = -1; continue }
                val child = reply.getParcelable<SurfacePackage>("surface") ?: return
                if (generation == attached && view.isAttachedToWindow && view.holder.surface.isValid) {
                    view.setChildSurfacePackage(child)
                } else {
                    child.release()
                    withContext(Dispatchers.IO) { bridge.detachView(token) }
                    attached = -1
                }
            }
        } finally {
            val session = token
            if (session != null) withContext(NonCancellable + Dispatchers.IO) {
                if (preview == null) bridge.revoke(session) else if (attached != -1) bridge.detachView(session)
            }
        }
    }
}

@RequiresApi(30)
@Composable
internal fun GeckoSurface(panel: GeckoPanel) {
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { GeckoHost(it, panel) })
}

/** Keep the dialog host mounted even when its Compose lifecycle is stopped. */
@RequiresApi(30)
private class GeckoHost(context: Context, private val panel: GeckoPanel) : FrameLayout(context) {
    private var child: SurfaceView? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (windowVisibility == VISIBLE) showSurface()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) showSurface() else hideSurface()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && child?.holder?.surface?.isValid != true) post {
            if (hasWindowFocus() && windowVisibility == VISIBLE && child?.holder?.surface?.isValid != true) {
                hideSurface()
                showSurface()
            }
        }
    }

    override fun onDetachedFromWindow() {
        hideSurface()
        super.onDetachedFromWindow()
    }

    private fun hideSurface() {
        val view = child ?: return
        child = null
        panel.display(null)
        removeView(view)
    }

    private fun showSurface() {
        if (child != null || !isAttachedToWindow) return
        val view = SurfaceView(context)
        child = view
        view.setZOrderOnTop(panel.page.manualControl)
        if (!panel.page.manualControl) {
            view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            view.setOnTouchListener { _, _ -> true }
        }
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (child === view) panel.display(view)
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (child === view) panel.display(null)
            }
        })
        addView(view, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }
}
