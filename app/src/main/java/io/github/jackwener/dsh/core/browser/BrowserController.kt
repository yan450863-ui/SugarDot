package io.github.jackwener.dsh.core.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.URLUtil
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.tools.Images
import io.github.jackwener.dsh.core.capability.OperationReceipts
import io.github.jackwener.dsh.core.capability.ReceiptStatus
import io.github.jackwener.dsh.core.workspace.WorkspaceBinding
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import org.json.JSONObject
import kotlin.coroutines.resume

data class BrowserPageState(
    val url: String = "",
    val title: String = "",
    val progress: Int = 0,
    val loading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val manualControl: Boolean = false,
    val sharedData: Boolean = false,
    val supported: Boolean = true,
    val error: String? = null,
    val revision: Int = 0,
)

internal data class BrowserPopupPage(val url: String = "", val loading: Boolean = true, val failed: Boolean = false)

internal data class BrowserTabLayout(val primary: String, val active: String = primary, val extra: List<String> = emptyList()) {
    val ids: List<String> get() = listOf(primary) + extra
    val canAdd: Boolean get() = extra.size < 3
}

internal class BrowserPopup(val web: WebView) {
    val page = MutableStateFlow(BrowserPopupPage())
}

internal data class BrowserAttachmentOffer(
    val id: String,
    val url: HttpUrl,
    val binding: WorkspaceBinding,
    val name: String,
    val mimeType: String?,
    val size: Long?,
    val offeredAt: Long,
)

internal class BrowserAttachmentApproval(
    val isCurrent: () -> Boolean,
    val turnKey: String,
    val backgroundOnly: Boolean,
    val record: suspend (String) -> Unit,
)

@Singleton
class BrowserController private constructor(
    private val context: Context,
    private val workspaces: WorkspaceRepository,
    private val replyViewer: Boolean,
) {
    @Inject constructor(@ApplicationContext context: Context, workspaces: WorkspaceRepository) : this(context, workspaces, false)

    internal val replyLinks: BrowserController by lazy { BrowserController(context, workspaces, true) }
    private val pendingPanels = MutableStateFlow<Set<String>>(emptySet())
    internal val panelRequests = pendingPanels.asStateFlow()

    internal fun requestPanel(owner: String) {
        if (!replyViewer && owner.isNotBlank()) pendingPanels.update { pending ->
            val next = pending + owner
            if (next.size > 16) next - next.first() else next
        }
    }

    internal fun acknowledgePanel(owner: String) {
        pendingPanels.update { it - owner }
    }

    private val receipts = OperationReceipts(context)
    private class Tab(val id: String, initial: BrowserPageState) {
        val state = MutableStateFlow(initial)
        val mutex = Mutex()
        var web: WebView? = null
        val popup = MutableStateFlow<BrowserPopup?>(null)
        var visible = false
        var used = 0L
        var operation: Job? = null
        var login: kotlinx.coroutines.CompletableDeferred<Boolean>? = null
        var controlEpoch = 0L
        var documentId: String? = null
        var navigationSequence = 0L
        var pendingNavigation: BrowserNavigation? = null
        var navigationError: String? = null
        val downloads = BrowserDownloadSignal()
        var visibleLinks = emptyMap<Int, String>()
        var explicitLink: String? = null
        var attachmentBinding: WorkspaceBinding? = null
        var attachmentRequestedAt = 0L
        var attachmentOffer: BrowserAttachmentOffer? = null
    }

    private val preferences = context.getSharedPreferences(if (replyViewer) "reply-link-browser" else "ai-browser", Context.MODE_PRIVATE)
    internal val bookmarks by lazy { BrowserBookmarks(preferences) }
    private val mutableShared = MutableStateFlow(!replyViewer && preferences.getBoolean("shared", BrowserDataPolicy.DEFAULT_SHARED))
    val sharedData = mutableShared.asStateFlow()
    private val tabs = LinkedHashMap<String, Tab>()
    private val releasedAgents = mutableSetOf<String>()
    private val tabLayouts = mutableMapOf<String, MutableStateFlow<BrowserTabLayout>>()
    private val manualTabOwners = mutableMapOf<String, String>()
    private val savedHistory = LinkedHashMap<String, Bundle>()
    private val settingsMutex = Mutex()
    private var changingData = false
    private var dataEpoch = 0L
    private val bridgeScript by lazy { context.assets.open("browser/bridge.js").bufferedReader().use { it.readText() } }
    private val attachmentClient by lazy { browserDownloadClient() }

    private fun tab(sessionId: String): Tab {
        check(Looper.myLooper() == Looper.getMainLooper())
        require(sessionId.isNotBlank())
        return tabs.getOrPut(sessionId) {
            Tab(sessionId, BrowserPageState(url = savedUrl(sessionId), sharedData = mutableShared.value,
                manualControl = replyViewer || sessionId in manualTabOwners,
                supported = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)))
        }
    }

    private fun pageKey(sessionId: String) = BrowserDataPolicy.pageKey(sessionId, mutableShared.value)
    private fun profileName(sessionId: String) = BrowserDataPolicy.profileName(manualTabOwners[sessionId] ?: sessionId, mutableShared.value)
    private fun savedUrl(sessionId: String) = preferences.getString(pageKey(sessionId), "").orEmpty()

    private fun tabLayoutState(owner: String) = tabLayouts.getOrPut(owner) { MutableStateFlow(BrowserTabLayout(owner)) }

    internal fun tabLayout(owner: String): StateFlow<BrowserTabLayout> = tabLayoutState(owner).asStateFlow()

    internal fun selectTab(owner: String, id: String) {
        val layout = tabLayoutState(owner)
        if (id in layout.value.ids) layout.value = layout.value.copy(active = id)
    }

    internal fun addTab(owner: String) {
        val layout = tabLayoutState(owner)
        val current = layout.value
        if (replyViewer || !current.canAdd) return
        val id = "manual-tab-${UUID.randomUUID()}"
        manualTabOwners[id] = owner
        layout.value = current.copy(active = id, extra = current.extra + id)
    }

    internal fun closeTab(owner: String, id: String) {
        val layout = tabLayoutState(owner)
        val current = layout.value
        if (id !in current.extra) return
        layout.value = current.copy(active = if (id == current.active) owner else current.active, extra = current.extra - id)
        tabs.remove(id)?.let { tab ->
            tab.operation?.cancel(CancellationException("Browser tab closed"))
            destroy(tab)
        }
        manualTabOwners.remove(id)
        val keys = listOf(false, true).map { BrowserDataPolicy.pageKey(id, it) }
        preferences.edit().apply { keys.forEach { remove(it) } }.apply()
        keys.forEach { savedHistory.remove(it) }
    }

    internal suspend fun restoreVisibleTab(sessionId: String) = withContext(Dispatchers.Main.immediate) {
        if (tab(sessionId).web == null && savedUrl(sessionId).isNotBlank()) view(sessionId, restorePage = true)
        Unit
    }

    fun state(sessionId: String): StateFlow<BrowserPageState> = tab(sessionId).state.asStateFlow()
    fun activeView(sessionId: String): WebView? = tab(sessionId).web
    internal fun popupState(sessionId: String): StateFlow<BrowserPopup?> = tab(sessionId).popup.asStateFlow()
    internal fun closePopup(sessionId: String, popup: BrowserPopup) {
        val tab = tab(sessionId)
        if (tab.popup.value === popup) destroyPopup(tab)
    }

    fun setVisible(sessionId: String, visible: Boolean) {
        if (visible) tab(sessionId).visible = true
        else tabs[sessionId]?.visible = false
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun view(sessionId: String, restorePage: Boolean): WebView {
        val tab = tab(sessionId)
        if (changingData) throw BrowserFailure("browser_busy", "浏览数据正在切换，请稍后重试")
        tab.used = SystemClock.elapsedRealtime()
        tab.web?.let { web ->
            if (restorePage && web.url.isNullOrBlank() && !tab.state.value.loading) restorePage(tab, web)
            return web
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            val message = "当前系统 WebView 不支持浏览数据隔离，请更新 Android System WebView 后重试"
            tab.state.value = tab.state.value.copy(supported = false, error = message)
            throw BrowserFailure("webview_update_required", message)
        }
        if (tabs.values.count { it.web != null } >= 4) {
            val idle = tabs.values.filter { it !== tab && !it.visible && it.operation == null }.minByOrNull { it.used }
                ?: throw BrowserFailure("browser_busy", "浏览器正在处理其他会话，请稍后重试")
            destroy(idle, preserveHistory = true)
        }
        val web = newWebView(tab, main = true)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.scheme in listOf("http", "https", "about")) {
                    if (tab.web === view && request.isForMainFrame) tab.navigationSequence++
                    return false
                }
                if (request.isForMainFrame) tab.state.value = tab.state.value.copy(error = "此浏览器仅打开 HTTP/HTTPS 网页")
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (tab.web !== view) return
                tab.navigationSequence++
                tab.navigationError = null
                tab.state.value = tab.state.value.copy(url = url.orEmpty(), loading = true, error = null)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (tab.web !== view || url != view.url) return
                refresh(tab, view)
                tab.state.value = tab.state.value.copy(loading = false, progress = 100)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) { refresh(tab, view) }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (tab.web === view && request.isForMainFrame) {
                    tab.navigationError = error.description.toString()
                    tab.state.value = tab.state.value.copy(loading = false, error = tab.navigationError)
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (tab.web !== view) return true
                tab.operation?.cancel(CancellationException("Browser renderer stopped"))
                destroyPopup(tab, rendererGone = true)
                destroy(tab)
                tab.state.value = tab.state.value.copy(error = "网页进程已退出，请重新打开页面", loading = false)
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (tab.web !== view || !tab.visible || !tab.state.value.manualControl ||
                    !isUserGesture || changingData || tab.popup.value != null) return false
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val popup = runCatching { createPopup(tab) }.getOrElse { return false }
                tab.popup.value = popup
                transport.webView = popup.web
                resultMsg.sendToTarget()
                return true
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (tab.web === view) tab.state.value = tab.state.value.copy(progress = newProgress)
            }
            override fun onReceivedTitle(view: WebView, title: String?) {
                if (tab.web === view) tab.state.value = tab.state.value.copy(title = title.orEmpty())
            }
        }
        web.setDownloadListener { url, _, disposition, mimeType, size ->
            if (tab.web !== web) return@setDownloadListener
            val failure = attachmentFailure(tab, url, disposition, mimeType, size)
            val previous = web.copyBackForwardList().currentItem
            tab.pendingNavigation = null
            tab.navigationError = null
            tab.state.value = tab.state.value.copy(
                url = previous?.url ?: savedUrl(tab.id), title = previous?.title.orEmpty(),
                loading = false, progress = 100, error = failure.message,
            )
            tab.downloads.post(failure)
        }
        web.setOnTouchListener { _, _ -> !tab.state.value.manualControl }
        val metrics = context.resources.displayMetrics
        web.measure(View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY))
        web.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
        tab.web = web
        if (restorePage) restorePage(tab, web)
        else savedHistory.remove(pageKey(tab.id))?.let(web::restoreState)
        tab.state.value = tab.state.value.copy(revision = tab.state.value.revision + 1)
        return web
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun newWebView(tab: Tab, main: Boolean): WebView {
        val web = WebView(MutableContextWrapper(context))
        try {
            WebViewCompat.setProfile(web, profileName(tab.id))
            web.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                // Keep the established single-window link behavior in AI mode. A child
                // reports nested window requests to its default client, which rejects them.
                setSupportMultipleWindows(!main || tab.state.value.manualControl)
                javaScriptCanOpenWindowsAutomatically = false
                setGeolocationEnabled(false)
                mediaPlaybackRequiresUserGesture = true
                if (replyViewer) {
                    setSupportZoom(true)
                    builtInZoomControls = true
                    displayZoomControls = false
                }
            }
            if (!main) web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            return web
        } catch (error: Exception) {
            web.destroy()
            throw error
        }
    }

    private fun createPopup(tab: Tab): BrowserPopup {
        val web = newWebView(tab, main = false)
        val popup = BrowserPopup(web)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (popupAddressAllowed(request.url.toString())) return false
                if (request.isForMainFrame) popup.page.value = popup.page.value.copy(loading = false, failed = true)
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                val address = url.orEmpty()
                if (!popupAddressAllowed(address)) {
                    view.stopLoading()
                    popup.page.value = popup.page.value.copy(loading = false, failed = true)
                } else {
                    popup.page.value = BrowserPopupPage(address)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                val address = url.orEmpty()
                if (popupAddressAllowed(address)) popup.page.value = popup.page.value.copy(url = address)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (url == view.url) popup.page.value = popup.page.value.copy(loading = false)
            }

            override fun onPageCommitVisible(view: WebView, url: String?) {
                if (url == popup.page.value.url) popup.page.value = popup.page.value.copy(loading = false)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) popup.page.value = popup.page.value.copy(loading = false, failed = true)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (tab.popup.value === popup) destroyPopup(tab, rendererGone = true)
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView) {
                if (window === web && tab.popup.value === popup) destroyPopup(tab)
            }
        }
        web.setDownloadListener { _, _, _, _, _ ->
            popup.page.value = popup.page.value.copy(loading = false, failed = true)
        }
        return popup
    }

    private fun destroyPopup(tab: Tab, rendererGone: Boolean = false) {
        val popup = tab.popup.value ?: return
        tab.popup.value = null
        tab.documentId = null
        tab.visibleLinks = emptyMap()
        if (!rendererGone) popup.web.stopLoading()
        (popup.web.parent as? ViewGroup)?.removeView(popup.web)
        (popup.web.context as? MutableContextWrapper)?.baseContext = context
        popup.web.destroy()
    }

    private fun restorePage(tab: Tab, web: WebView) {
        val url = savedUrl(tab.id)
        if (url.isBlank()) return
        tab.pendingNavigation = BrowserNavigation(null, null, tab.navigationSequence, expected = true)
        tab.navigationError = null
        tab.state.value = tab.state.value.copy(loading = true, error = null)
        val history = savedHistory.remove(pageKey(tab.id))
        if (history == null || web.restoreState(history) == null) web.loadUrl(url)
    }

    private fun refresh(tab: Tab, web: WebView) {
        if (tab.web !== web) return
        val url = web.url.orEmpty()
        tab.state.value = tab.state.value.copy(url = url, title = web.title.orEmpty(), canGoBack = web.canGoBack(), canGoForward = web.canGoForward())
        if (url.startsWith("https://") || url.startsWith("http://")) {
            preferences.edit().putString(pageKey(tab.id), url).apply()
        }
    }

    private fun destroy(tab: Tab, preserveHistory: Boolean = false) {
        tab.login?.complete(false)
        destroyPopup(tab)
        val current = tab.web
        tab.web = null
        current?.let { web ->
            if (preserveHistory && !tab.state.value.loading && !web.url.isNullOrBlank()) {
                val history = Bundle()
                if (web.saveState(history) != null) {
                    savedHistory[pageKey(tab.id)] = history
                    if (savedHistory.size > 8) savedHistory.remove(savedHistory.keys.first())
                }
            }
            web.stopLoading()
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        tab.documentId = null
        tab.pendingNavigation = null
        tab.navigationError = null
        tab.downloads.clear()
        tab.visibleLinks = emptyMap()
        resetAttachment(tab)
        tab.state.value = tab.state.value.copy(revision = tab.state.value.revision + 1, loading = false, progress = 0, canGoBack = false, canGoForward = false)
    }

    // The same WebView keeps its own session. No cookies or form fields cross the bridge.
    internal suspend fun loginHandoff(owner: String) = withContext(Dispatchers.Main.immediate) {
        val page = tabs[owner] ?: throw BrowserFailure("browser_not_open", "Open the site first.")
        val web = page.web ?: throw BrowserFailure("browser_not_open", "Open the site first.")
        fun origin() = runCatching {
            val uri = java.net.URI(web.url.orEmpty())
            check(uri.scheme.equals("https", true) && uri.host != null && uri.rawUserInfo == null)
            uri.host.lowercase() to (if (uri.port == -1) 443 else uri.port)
        }.getOrNull()
        val target = origin() ?: throw BrowserFailure("invalid_origin", "Sign-in requires HTTPS.")
        if (replyViewer || changingData || owner in releasedAgents || page.login != null ||
            page.operation != null || page.state.value.loading || page.state.value.manualControl ||
            tabLayout(owner).value.active != owner) throw BrowserFailure("browser_busy", "Wait for a stable active task page. Do not take control from the user.")
        val epoch = dataEpoch
        val returned = kotlinx.coroutines.CompletableDeferred<Boolean>()
        page.login = returned
        try {
            setManualControl(owner, true)
            val expected = page.controlEpoch + 1
            requestPanel(owner)
            val resumed = withTimeoutOrNull(150_000L) { returned.await() } == true
            if (!resumed || epoch != dataEpoch || page.web !== web || page.controlEpoch != expected ||
                page.state.value.manualControl || tabLayout(owner).value.active != owner || origin() != target) {
                if (page.web === web && !page.state.value.manualControl) setManualControl(owner, true)
                throw BrowserFailure("login_interrupted", "No confirmed return to the same site. Stop; do not switch browsers or replay actions.")
            }
            Unit
        } finally {
            if (page.login === returned) page.login = null
            acknowledgePanel(owner)
            // A timeout or cancellation must never grant control back to the agent.
        }
    }

    internal fun cancelLogin(owner: String) { tabs[owner]?.login?.complete(false) }

    suspend fun setManualControl(sessionId: String, enabled: Boolean) = withContext(Dispatchers.Main.immediate) {
        if (sessionId in manualTabOwners) return@withContext
        val tab = tab(sessionId)
        if (tab.state.value.manualControl == enabled) return@withContext
        if (!enabled) destroyPopup(tab)
        tab.web?.settings?.setSupportMultipleWindows(enabled)
        tab.controlEpoch++
        tab.documentId = null
        tab.visibleLinks = emptyMap()
        tab.state.value = tab.state.value.copy(manualControl = enabled, loading = if (enabled) false else tab.state.value.loading)
        if (!enabled) tab.login?.complete(true)
        if (enabled) {
            tab.operation?.cancel(CancellationException("Browser handed to user"))
            tab.web?.stopLoading()
            tab.pendingNavigation = null
            tab.downloads.clear()
            resetAttachment(tab)
        }
    }

    suspend fun setSharedData(shared: Boolean) = withContext(Dispatchers.Main.immediate) {
        settingsMutex.withLock {
            if (shared == mutableShared.value) return@withLock
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                throw BrowserFailure("webview_update_required", "请更新 Android System WebView 后切换浏览数据")
            }
            changingData = true
            dataEpoch++
            try {
                tabs.values.forEach { it.operation?.cancel(CancellationException("Browser data mode changed")); destroy(it, preserveHistory = true) }
                withContext(NonCancellable) {
                    val saved = withContext(Dispatchers.IO) { preferences.edit().putBoolean("shared", shared).commit() }
                    if (!saved) throw BrowserFailure("browser_settings_failed", "无法保存浏览数据设置，请重试")
                    mutableShared.value = shared
                    tabs.values.forEach { tab ->
                        tab.state.value = tab.state.value.copy(sharedData = shared, error = null,
                            url = savedUrl(tab.id), title = "")
                    }
                }
            } finally {
                changingData = false
                tabs.values.forEach { it.state.value = it.state.value.copy(revision = it.state.value.revision + 1) }
            }
        }
    }

    suspend fun clearData(sessionId: String) = withContext(Dispatchers.Main.immediate) {
        PageImages.clear(sessionId)
        settingsMutex.withLock {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) ||
                !WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                throw BrowserFailure("webview_update_required", "请更新 Android System WebView 后清理全部网站数据")
            }
            changingData = true
            dataEpoch++
            try {
                val targetProfile = profileName(sessionId)
                val profile = ProfileStore.getInstance().getOrCreateProfile(targetProfile)
                val affected = tabs.values.filter { profileName(it.id) == targetProfile }
                affected.forEach { it.operation?.cancel(CancellationException("Browser data cleared")); destroy(it) }
                withContext(NonCancellable) {
                    suspendCancellableCoroutine { continuation ->
                        WebStorageCompat.deleteBrowsingData(profile.webStorage, Runnable {
                            if (continuation.isActive) continuation.resume(Unit)
                        })
                    }
                    profile.geolocationPermissions.clearAll()
                    if (mutableShared.value) {
                        val keys = preferences.all.keys.filter { it.startsWith(BrowserDataPolicy.SHARED_PAGE_PREFIX) }
                        preferences.edit().apply {
                            keys.forEach { remove(it) }
                            remove("url/$targetProfile") // Legacy shared URL has no session owner.
                        }.apply()
                        savedHistory.keys.removeAll { it.startsWith(BrowserDataPolicy.SHARED_PAGE_PREFIX) }
                    } else {
                        val keys = (affected.map { it.id } + sessionId).map(::pageKey)
                        preferences.edit().apply { keys.forEach { remove(it) } }.apply()
                        keys.forEach { savedHistory.remove(it) }
                    }
                    affected.forEach { it.state.value = it.state.value.copy(url = "", title = "", error = null) }
                }
            } finally {
                changingData = false
                tabs.values.forEach { it.state.value = it.state.value.copy(revision = it.state.value.revision + 1) }
            }
        }
    }

    // A null session denotes the shared AI-browser profile, even if the current user
    // mode is isolated. Reply previews are never included.
    internal fun siteDataScope(sessionId: String?): String {
        check(!replyViewer)
        return if (sessionId == null) BrowserDataPolicy.SHARED_PROFILE else profileName(sessionId)
    }

    internal fun supportsSiteDataManagement(): Boolean = !replyViewer &&
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) &&
        WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)

    internal suspend fun listSiteData(targetProfile: String): List<String> = withContext(Dispatchers.Main.immediate) {
        settingsMutex.withLock {
            check(supportsSiteDataManagement())
            // Reuse existing resume URLs to make the list useful even where the legacy
            // WebStorage enumeration cannot see cookie-only sites. Do not add visit history.
            val pageKeys = tabs.values.filter { profileName(it.id) == targetProfile }.map { pageKey(it.id) }.toSet()
            val resumeHosts = preferences.all.entries.mapNotNull { (key, value) ->
                if (value is String && ownsBrowserPageKey(key, targetProfile, pageKeys)) browserSiteHost(value) else null
            }
            val profile = ProfileStore.getInstance().getProfile(targetProfile)
            val storageHosts = if (profile == null) emptyList() else withTimeoutOrNull(5_000L) {
                suspendCancellableCoroutine<List<String>> { continuation ->
                    profile.webStorage.getOrigins { origins ->
                        if (continuation.isActive) {
                            continuation.resume(origins?.keys.orEmpty().asSequence().filterIsInstance<String>()
                                .mapNotNull(::browserSiteHost).toList())
                        }
                    }
                }
            }.orEmpty()
            (resumeHosts + storageHosts).distinct().sorted().take(200)
        }
    }

    private fun ownsBrowserPageKey(key: String, targetProfile: String, currentPageKeys: Set<String>): Boolean =
        key in currentPageKeys || key == "url/$targetProfile" ||
            targetProfile == BrowserDataPolicy.SHARED_PROFILE && key.startsWith(BrowserDataPolicy.SHARED_PAGE_PREFIX)

    internal suspend fun clearSiteData(targetProfile: String, raw: String): String = withContext(Dispatchers.Main.immediate) {
        val host = requireNotNull(browserSiteHost(raw))
        settingsMutex.withLock {
            check(supportsSiteDataManagement())
            val profile = ProfileStore.getInstance().getProfile(targetProfile)
            changingData = true
            dataEpoch++
            try {
                val affected = tabs.values.filter { profileName(it.id) == targetProfile }
                val currentPageKeys = affected.map { pageKey(it.id) }.toSet()
                affected.forEach {
                    it.operation?.cancel(CancellationException("Browser site data cleared"))
                    destroy(it)
                }
                withContext(NonCancellable) {
                    var deletedSite = host
                    if (profile != null) withTimeout(15_000L) {
                        suspendCancellableCoroutine<Unit> { continuation ->
                            deletedSite = WebStorageCompat.deleteBrowsingDataForSite(profile.webStorage, host, Runnable {
                                if (continuation.isActive) continuation.resume(Unit)
                            })
                        }
                    }
                    val actualSite = browserSiteHost(deletedSite) ?: host
                    val keys = preferences.all.filter { (key, value) ->
                        ownsBrowserPageKey(key, targetProfile, currentPageKeys) && value is String && belongsToBrowserSite(value, actualSite)
                    }.keys
                    preferences.edit().apply { keys.forEach { remove(it) } }.apply()
                    // Discard in-memory history for this profile so a back-stack cannot restore a deleted session.
                    savedHistory.keys.removeAll { key -> ownsBrowserPageKey(key, targetProfile, currentPageKeys) }
                    affected.filter { belongsToBrowserSite(it.state.value.url, actualSite) }.forEach {
                        it.state.value = it.state.value.copy(url = "", title = "", error = null)
                    }
                    actualSite
                }
            } finally {
                changingData = false
                tabs.values.forEach { it.state.value = it.state.value.copy(revision = it.state.value.revision + 1) }
            }
        }
    }

    suspend fun open(sessionId: String, url: String) {
        val target = normalizeBrowserUrl(url)
        navigate(sessionId, false, restorePage = false, explicitLink = target) { it.loadUrl(target) }
    }
    suspend fun back(sessionId: String) { back(sessionId, false) }
    suspend fun forward(sessionId: String) { navigate(sessionId, false) { if (!it.canGoForward()) noHistory(); it.goForward() } }
    suspend fun reload(sessionId: String) { navigate(sessionId, false) { it.reload() } }

    private suspend fun navigate(sessionId: String, agent: Boolean, restorePage: Boolean = true,
        explicitLink: String? = null, action: (WebView) -> Unit): JSONObject =
        operation(sessionId, agent, restorePage) { tab, web ->
            // Capture the currently committed document before issuing loadUrl/back/reload.
            val previous = if (web.url.isNullOrBlank()) null else bridgeIfReady(web)
            val navigation = navigation(tab, previous, expected = true)
            tab.navigationError = null
            tab.state.value = tab.state.value.copy(error = null)
            resetAttachment(tab, explicitLink, if (agent && explicitLink != null) workspaces.binding(tab.id) else null)
            awaitDownloadOr(tab, fresh = true) {
                tab.pendingNavigation = navigation
                action(web)
                if (awaitPage(tab, web)) snapshot(tab, web, 8000, navigation) else throw navigationTimeout(tab)
            }
        }

    suspend fun agentOpen(sessionId: String, url: String): JSONObject {
        val target = normalizeBrowserUrl(url)
        withContext(Dispatchers.Main.immediate) { releasedAgents.remove(sessionId) }
        return navigate(sessionId, true, restorePage = false, explicitLink = target) { it.loadUrl(target) }
    }
    suspend fun agentBack(sessionId: String): JSONObject = back(sessionId, true)
    private suspend fun back(sessionId: String, agent: Boolean): JSONObject = navigate(sessionId, agent) {
        if (!it.canGoBack()) noHistory()
        it.goBack()
    }
    private fun noHistory(): Nothing = throw BrowserFailure("no_history", "There is no page in that direction")

    suspend fun agentRead(sessionId: String, maxChars: Int, viewport: Boolean = false, query: String? = null,
                          role: String? = null, maxElements: Int = 48, section: String? = null,
                          cursor: String? = null): JSONObject = operation(sessionId, true) { tab, web ->
        val options = JSONObject().put("scope", if (viewport) "viewport" else "page")
            .put("query", query.orEmpty().take(160)).put("role", role.orEmpty().take(32))
            .put("maxElements", maxElements.coerceIn(1, 200)).put("section", section ?: "overview").put("cursor", cursor.orEmpty())
        if (awaitPage(tab, web)) snapshot(tab, web, maxChars, options = options) else throw navigationTimeout(tab)
    }

    internal suspend fun agentDescribe(sessionId: String, id: Int?, snapshotId: String?): JSONObject = operation(sessionId, true) { tab, web ->
        if (!awaitPage(tab, web, timeoutMs = 2000)) throw BrowserFailure("browser_navigation_pending", "Wait for the page before acting.")
        val status = ensureBridge(web)
        if (id != null && tab.documentId != status.optString("documentId")) throw BrowserFailure("stale_snapshot", "Read the page again.")
        val detail = evaluate(web, "JSON.stringify(window.__dshBrowser.describeTarget(${id ?: "null"},${JSONObject.quote(snapshotId.orEmpty())}))")
        if (!detail.optBoolean("ok")) throw BrowserFailure(detail.optString("code"), detail.optString("error"))
        detail
    }

    suspend fun agentAction(sessionId: String, action: String, id: Int?, text: String?, submit: Boolean, snapshotId: String?): JSONObject =
        operation(sessionId, true) { tab, web ->
            awaitDownloadOr(tab) {
                if (!awaitPage(tab, web, timeoutMs = 2000)) return@awaitDownloadOr pendingResult(tab, dispatched = false)
                val status = ensureBridge(web)
                val current = status.optString("documentId")
                if (id != null && (snapshotId.isNullOrBlank() || tab.documentId != current)) {
                    throw BrowserFailure("stale_page", "The page changed. Call browser_read and use its current element IDs")
                }
                val reference = JSONObject.quote(snapshotId.orEmpty())
                if (action !in setOf("click", "type", "select", "check", "press", "scroll")) throw BrowserFailure("invalid_action", "Unknown browser action")
                val script = "window.__dshBrowser.act(${JSONObject.quote(action)},${id ?: "null"},$reference,${JSONObject.quote(text.orEmpty())},$submit)"
                val explicitLink = if (action == "click" && id != null) tab.visibleLinks[id] else null
                resetAttachment(tab, explicitLink, explicitLink?.let { workspaces.binding(tab.id) })
                val checkpoint = navigation(tab, status, expected = false)
                val result = evaluate(web, "JSON.stringify($script)")
                if (!result.optBoolean("ok")) throw BrowserFailure(result.optString("code", "browser_action_failed"), result.optString("error"))
                if (result.has("directAttachment")) {
                    throw attachmentFailure(tab, result.optString("directAttachment"), null, null, -1)
                }
                val dispatched = action != "click" || result.optBoolean("dispatched")
                val navigation = checkpoint.copy(expected = submit || result.optBoolean("expectsNavigation"))
                val observeFor = if (action == "click" || submit) 350L else 0L
                if (awaitPage(tab, web, navigation, observeFor = observeFor)) {
                    browserActionResult(snapshot(tab, web, 3000, navigation), result.put("dispatched", dispatched), action)
                } else browserActionTimeout(navigationTimeout(tab).message.orEmpty(), result.put("dispatched", dispatched), action, "built_in", tab.id)
            }
        }

    private fun resetAttachment(tab: Tab, link: String? = null, binding: WorkspaceBinding? = null) {
        tab.explicitLink = link
        tab.attachmentBinding = binding
        tab.attachmentRequestedAt = if (binding == null) 0 else SystemClock.elapsedRealtime()
        tab.attachmentOffer = null
    }

    private fun attachmentFailure(tab: Tab, eventUrl: String?, disposition: String?, mimeType: String?, size: Long): BrowserFailure {
        val handoff = browserDownloadHandoff(eventUrl, tab.explicitLink)
        val url = publicAttachmentUrl(handoff)
        val binding = tab.attachmentBinding
        tab.explicitLink = null
        tab.attachmentBinding = null
        if (url != null && binding != null && SystemClock.elapsedRealtime() - tab.attachmentRequestedAt <= ATTACHMENT_OFFER_MS &&
            workspaces.binding(tab.id) == binding &&
            !tab.state.value.manualControl && workspaces.isPrivateWorkspace(binding.rootPath)) {
            if (size > BROWSER_DOWNLOAD_MAX_BYTES) return downloadTooLarge()
            val guessedName = URLUtil.guessFileName(url.toString(), disposition?.take(4096), mimeType?.take(128))
            val offer = BrowserAttachmentOffer(UUID.randomUUID().toString(), url, binding, browserDownloadFileName(guessedName),
                mimeType?.takeIf { it.length <= 128 && it.none(Char::isISOControl) }, size.takeIf { it >= 0 }, SystemClock.elapsedRealtime())
            tab.attachmentOffer = offer
            return BrowserFailure("download_available", context.getString(R.string.browser_download_available), downloadId = offer.id)
        }
        return BrowserFailure("download_unsupported", context.getString(
            if (handoff == null) R.string.browser_download_unsupported else R.string.browser_download_handoff), handoff)
    }

    internal fun publicAttachmentOffer(sessionId: String, id: String, rawUrl: String): BrowserAttachmentOffer {
        val url = publicAttachmentUrl(rawUrl)?.takeIf { it.isHttps }
            ?: throw BrowserFailure("invalid_attachment_url", "Use a direct public HTTPS file URL without credentials or query parameters.")
        val binding = workspaces.binding(sessionId)?.takeIf { workspaces.isPrivateWorkspace(it.rootPath) }
            ?: throw BrowserFailure("download_workspace_unavailable", "Open a local conversation with a private workspace to save this file.")
        val name = browserDownloadFileName(url.pathSegments.last())
        return BrowserAttachmentOffer(id, url, binding, name, null, null, SystemClock.elapsedRealtime())
    }

    internal suspend fun agentDownload(
        sessionId: String,
        downloadId: String,
        enqueue: suspend (BrowserAttachmentOffer, String) -> JSONObject?,
        directOffer: BrowserAttachmentOffer? = null,
        prior: suspend () -> JSONObject?,
        approve: suspend (BrowserAttachmentOffer) -> BrowserAttachmentApproval?,
    ): JSONObject = withContext(Dispatchers.Main.immediate) {
        val tab = tab(sessionId)
        val requestedControl = tab.controlEpoch
        val requestedData = dataEpoch
        tab.mutex.withLock {
            prior()?.let { return@withLock it }
            val previous = receipts.read("download", sessionId, downloadId)
            when (previous?.status) {
                ReceiptStatus.Completed -> return@withLock JSONObject(checkNotNull(previous.detail))
                ReceiptStatus.Unknown -> throw BrowserFailure("result_unknown", "Check the private downloads folder before starting another download.")
                else -> Unit
            }
            val offer = directOffer ?: tab.attachmentOffer?.takeIf {
                it.id == downloadId && SystemClock.elapsedRealtime() - it.offeredAt <= ATTACHMENT_OFFER_MS
            }
            if (offer == null || tab.state.value.manualControl || changingData ||
                requestedControl != tab.controlEpoch || requestedData != dataEpoch) {
                throw BrowserFailure("download_not_available", "This attachment is no longer offered. No file was saved.")
            }
            if (directOffer == null) tab.attachmentOffer = null
            val job = requireNotNull(currentCoroutineContext()[Job])
            tab.operation = job
            try {
                val target = BrowserDownloadTarget(sessionId, offer.binding.rootPath)
                fun checkBinding() {
                    job.ensureActive()
                    if (workspaces.binding(target.sessionId) != offer.binding || !workspaces.isPrivateWorkspace(target.rootPath)) {
                        throw BrowserFailure("download_workspace_changed", "The private workspace changed. No file was saved.")
                    }
                }
                checkBinding()
                receipts.write("download", sessionId, downloadId, ReceiptStatus.WaitingForUser, "session_approval")
                val approval = approve(offer) ?: run {
                    receipts.write("download", sessionId, downloadId, ReceiptStatus.Failed, "session_approval")
                    throw BrowserFailure("not_authorized", "The attachment was not approved. No file was saved.")
                }
                withContext(Dispatchers.IO) {
                    fun checkActive() {
                        checkBinding()
                        if (!approval.isCurrent()) throw BrowserFailure("not_authorized", "The attachment approval expired. No file was saved.")
                    }
                    checkActive()
                    enqueue(offer, approval.turnKey)?.let { return@withContext it }
                    if (directOffer != null || approval.backgroundOnly) {
                        throw BrowserFailure("jian_download_unavailable", "The paired Jian Downloader is unavailable.")
                    }
                    var bytes = 0L
                    val source = "built_in"
                    receipts.write("download", sessionId, downloadId, ReceiptStatus.Unknown)
                    val file = publishBrowserDownload(target, offer.name, ::checkActive, write = { staged ->
                        Files.newOutputStream(staged.toPath(), WRITE, NOFOLLOW_LINKS).use { output ->
                            bytes = attachmentClient.downloadAttachment(offer.url, output)
                        }
                    }, record = { saved ->
                        // The complete file is already published. Keep the local receipt consistent if Stop races this commit.
                        withContext(NonCancellable) {
                            val path = "$DOWNLOAD_DIRECTORY/${saved.name}"
                            receipts.write("download", sessionId, downloadId, ReceiptStatus.Completed,
                                JSONObject().put("path", path).put("bytes", bytes).put("source", source).toString())
                            approval.record(path)
                        }
                    })
                    JSONObject().put("path", "$DOWNLOAD_DIRECTORY/${file.name}").put("bytes", bytes).put("source", source)
                        .put("sourceNotice", "Jian App's background download capability was unavailable. SugarDot saved the attachment locally.")
                }
            } catch (_: IOException) {
                job.ensureActive()
                if (receipts.read("download", sessionId, downloadId)?.status == ReceiptStatus.Unknown) {
                    throw BrowserFailure("result_unknown", "Check the private downloads folder before starting another download.")
                }
                throw BrowserFailure("download_failed", "The attachment could not be completely saved to the private workspace.")
            } finally {
                if (tab.operation === job) tab.operation = null
            }
        }
    }

    suspend fun agentWait(sessionId: String, text: String?, timeoutMs: Long, elementId: Int? = null,
                          state: String = "visible"): JSONObject = operation(sessionId, true) { tab, web ->
        awaitDownloadOr(tab) {
            val expectedDocument = if (elementId == null) null else tab.documentId
            val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceIn(100, 20_000)
            do {
                val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)
                if (!awaitPage(tab, web, timeoutMs = remaining)) break
                ensureBridge(web)
                val observed = evaluate(web, "JSON.stringify(window.__dshBrowser.condition(${JSONObject.quote(text.orEmpty())},${elementId ?: "null"},${JSONObject.quote(state)},${expectedDocument?.let(JSONObject::quote) ?: "null"}))")
                if (!observed.optBoolean("ok")) throw BrowserFailure(observed.optString("code"), observed.optString("error"))
                val matched = observed.optBoolean("matched")
                if (matched) {
                    val result = snapshot(tab, web, 8000, options = JSONObject().put("query", text.orEmpty()))
                    if (result.optString("navigation") != "pending" && result.optString("documentId") == observed.optString("documentId") &&
                        result.optString("url") == observed.optString("url") && result.optLong("revision", -1) == observed.optLong("revision", -2)) {
                        return@awaitDownloadOr result.put("conditionMet", true)
                    }
                }
                delay(100)
            } while (SystemClock.elapsedRealtime() < deadline)
            throw BrowserFailure("browser_wait_timeout", "The requested page condition was not reached before the timeout")
        }
    }

    internal suspend fun agentRelease(sessionId: String) = withContext(Dispatchers.Main.immediate) {
        PageImages.clear(sessionId)
        releasedAgents.add(sessionId)
        val active = tabs[sessionId] ?: return@withContext
        active.controlEpoch++
        active.operation?.cancel(CancellationException("Browser task released"))
        active.mutex.withLock { destroy(active, preserveHistory = true) }
        Unit
    }

    suspend fun agentScreenshot(sessionId: String): ByteArray = operation(sessionId, true) { tab, web ->
        if (!awaitPage(tab, web)) throw BrowserFailure("browser_navigation_pending", "The page is still loading. Wait before taking a screenshot")
        val bitmap = checkedFrame(tab,web,emptyList(),false).draw(false)
        try { Images.encode(bitmap).bytes } finally { bitmap.recycle() }
    }

    private suspend fun checkedFrame(tab:Tab, web:WebView, labels:List<String>, images:Boolean):VisualFrame {
        val page=publicLink(web.url.orEmpty()) ?: unavailable()
        val sequence=tab.navigationSequence
        val script=visualScript(labels,images)
        val first=evaluate(web,script)
        if (first.optBoolean("blocked")) unavailable()
        kotlinx.coroutines.delay(90)
        val last=evaluate(web,script)
        if (sequence!=tab.navigationSequence || tab.state.value.loading || web.url!=page || tab.web!==web ||
            last.toString()!=first.toString() || last.optJSONArray("targets")?.length()!=labels.size) unavailable()
        return VisualFrame(page,sequence,web,last.put("bitmapWidth",web.width).put("bitmapHeight",web.height))
    }

    internal suspend fun <T> inspectPage(owner:String,labels:List<String> = emptyList(),images:Boolean=false,
        manual:Boolean=false, inspect:(VisualFrame)->T):T = operation(owner,!manual,restorePage=false) { tab,web ->
        if (tabLayout(owner).value.active!=owner || tab.state.value.loading || replyViewer) unavailable()
        val frame=checkedFrame(tab,web,labels,images)
        if (tabLayout(owner).value.active!=owner) unavailable()
        inspect(frame)
    }

    private suspend fun <Result> operation(
        sessionId: String, agent: Boolean, restorePage: Boolean = true, action: suspend (Tab, WebView) -> Result,
    ): Result = withContext(Dispatchers.Main.immediate) {
        val tab = tab(sessionId)
        val requestedEpoch = dataEpoch
        val requestedControl = tab.controlEpoch
        tab.mutex.withLock {
            if (requestedEpoch != dataEpoch) throw BrowserFailure("browser_data_changed", "Browser data changed while this request was waiting. Read the page again")
            if (changingData) throw BrowserFailure("browser_busy", "Browser data is changing")
            if (agent && sessionId in releasedAgents) throw BrowserFailure("browser_not_open", "Open the browser task again before reading or acting.")
            if (agent && (replyViewer || tab.state.value.manualControl || tab.login != null)) throw BrowserFailure("browser_manual_control", "The user has control of this browser. Ask them to resume AI control in the browser page")
            if (agent && requestedControl != tab.controlEpoch) throw BrowserFailure("browser_control_changed", "Browser control changed while this request was waiting. Read the page again")
            val job = currentCoroutineContext()[Job]
            tab.operation = job
            var currentWeb: WebView? = null
            try {
                if (restorePage && tab.web == null && savedUrl(sessionId).isBlank()) {
                    throw BrowserFailure("browser_not_open", "Open a page in this conversation with browser_open first")
                }
                val web = view(sessionId, restorePage)
                currentWeb = web
                currentCoroutineContext().ensureActive()
                withTimeout(25_000) { action(tab, web) }
            } catch (cancelled: CancellationException) {
                if (tab.web === currentWeb) {
                    currentWeb?.stopLoading()
                    tab.pendingNavigation = null
                    tab.downloads.clear()
                    resetAttachment(tab)
                    tab.state.value = tab.state.value.copy(loading = false)
                }
                throw cancelled
            } finally { if (tab.operation === job) tab.operation = null }
        }
    }

    private suspend fun snapshot(tab: Tab, web: WebView, maxChars: Int, navigation: BrowserNavigation? = null,
                                 options: JSONObject = JSONObject().put("maxElements", 48)): JSONObject {
        val sequence = tab.navigationSequence
        ensureBridge(web)
        val result = evaluate(web, "JSON.stringify(window.__dshBrowser.snapshot(${maxChars.coerceIn(500, 40000)},$options))")
        if (!result.optBoolean("ok")) throw BrowserFailure(result.optString("code", "browser_page_unavailable"), result.optString("error"))
        val loading = tab.state.value.loading
        if (loading || sequence != tab.navigationSequence ||
            (navigation?.started(tab.navigationSequence, loading) == true &&
                !navigation.hasCurrentDocument(result.optString("documentId"), result.optString("url")))) {
            tab.pendingNavigation = navigation ?: navigation(tab, result, expected = true)
            return pendingResult(tab)
        }
        tab.documentId = result.optString("documentId")
        val elements = result.optJSONArray("elements")
        tab.visibleLinks = if (elements == null) emptyMap() else buildMap {
            for (i in 0 until elements.length()) {
                val element = elements.optJSONObject(i) ?: continue
                element.optString("href").takeIf(String::isNotEmpty)?.let { put(element.optInt("id"), it) }
            }
        }
        return result.put("sharedData", mutableShared.value).put("manualControl", tab.state.value.manualControl)
            .put("loading", tab.state.value.loading).put("loadError", tab.state.value.error ?: JSONObject.NULL)
            .put("source", "built_in").put("sessionId", tab.id)
    }

    private suspend fun ensureBridge(web: WebView): JSONObject = evaluate(web, bridgeScript)

    private suspend fun bridgeIfReady(web: WebView): JSONObject? = try {
        ensureBridge(web)
    } catch (failure: BrowserFailure) {
        if (failure.code != "browser_page_unavailable") throw failure
        null
    }

    private fun navigation(tab: Tab, status: JSONObject?, expected: Boolean) = BrowserNavigation(
        status?.optString("documentId"), status?.optString("url"), tab.navigationSequence, expected,
    )

    private fun navigationTimeout(tab: Tab): BrowserFailure {
        val message = "页面加载超时，请检查当前页面。若已提交，请先核对结果，避免重复提交。"
        tab.pendingNavigation = null
        tab.state.value = tab.state.value.copy(loading = false, error = message)
        return BrowserFailure("browser_navigation_timeout", message)
    }

    private fun pendingResult(tab: Tab, dispatched: Boolean? = null): JSONObject = JSONObject()
        .put("ok", true).put("navigation", "pending").put("loading", true)
        .put("status", "navigation_pending").put("source", "built_in").put("sessionId", tab.id)
        .put("actionStatus", if (dispatched == false) "not_dispatched" else "navigation_pending")
        .put("sharedData", mutableShared.value).put("manualControl", tab.state.value.manualControl)
        .put("message", "The current document is not ready. Call browser_wait or browser_read before another action.")
        .apply { if (dispatched != null) put("actionDispatched", dispatched) }

    private suspend fun <T> awaitDownloadOr(tab: Tab, fresh: Boolean = false, action: suspend () -> T): T =
        tab.downloads.awaitOr(fresh, action)

    private suspend fun awaitPage(
        tab: Tab, web: WebView, navigation: BrowserNavigation? = tab.pendingNavigation,
        timeoutMs: Long = 15_000, observeFor: Long = 0,
    ): Boolean {
        val startedAt = SystemClock.elapsedRealtime()
        val deadline = startedAt + timeoutMs
        do {
            val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)
            delay(minOf(80, remaining))
            val error = tab.navigationError
            if (error != null && !tab.state.value.loading) {
                tab.pendingNavigation = null
                throw BrowserFailure("browser_load_failed", error)
            }
            val budget = deadline - SystemClock.elapsedRealtime()
            if (budget <= 0) break
            val status = withTimeoutOrNull(minOf(4500L, budget)) { bridgeIfReady(web) } ?: continue
            val loading = tab.state.value.loading
            val started = navigation?.started(tab.navigationSequence, loading) == true
            val url = status.optString("url")
            val moved = navigation?.sameDocumentMove(status.optString("documentId"), url) == true && web.url == url
            if ((!loading || moved) && status.optString("readyState") == "complete" &&
                (status.optLong("quietMs") >= 120 || (moved && SystemClock.elapsedRealtime() - startedAt >= 1200)) &&
                (if (started) navigation!!.hasCurrentDocument(status.optString("documentId"), status.optString("url"))
                 else SystemClock.elapsedRealtime() - startedAt >= observeFor)) {
                if (moved) tab.state.value = tab.state.value.copy(url = url, loading = false, progress = 100, error = null)
                tab.pendingNavigation = null
                return true
            }
        } while (SystemClock.elapsedRealtime() < deadline)
        if (navigation?.started(tab.navigationSequence, tab.state.value.loading) == true) tab.pendingNavigation = navigation
        return false
    }

    private suspend fun evaluate(web: WebView, script: String): JSONObject = withTimeout(5000) {
        val result = suspendCancellableCoroutine<String> { continuation ->
            web.evaluateJavascript(script) { raw -> if (continuation.isActive) continuation.resume(raw ?: "null") }
        }
        val decoded = org.json.JSONTokener(result).nextValue()
        if (decoded !is String) throw BrowserFailure("browser_page_unavailable", "The page is not ready for browser tools")
        JSONObject(decoded)
    }

    private companion object {
        const val ATTACHMENT_OFFER_MS = 120_000L
    }
}

internal fun popupAddressAllowed(address: String): Boolean {
    if (address == "about:blank") return true
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    return (uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)) &&
        !uri.host.isNullOrBlank() && uri.rawUserInfo == null
}

internal fun normalizeBrowserUrl(raw: String): String {
    val trimmed = raw.trim()
    val url = if ("://" in trimmed) trimmed else "https://$trimmed"
    val parsed = runCatching { URI(url) }.getOrNull()
    if (parsed?.scheme !in listOf("https", "http") || parsed?.host.isNullOrBlank() || parsed?.userInfo != null) {
        throw BrowserFailure("invalid_url", "请输入有效的 HTTP/HTTPS 地址")
    }
    return url
}
