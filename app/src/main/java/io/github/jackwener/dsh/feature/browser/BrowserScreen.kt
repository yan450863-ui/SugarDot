package io.github.jackwener.dsh.feature.browser

import android.content.MutableContextWrapper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnAttach
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.browser.BrowserController
import io.github.jackwener.dsh.core.browser.bookmarkAddress
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.CapsulePreview
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.CapsuleMenuItem as MenuItem
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.choiceTile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun BrowserScreen(
    controller: BrowserController,
    ownerId: String,
    scope: CoroutineScope,
    modifier: Modifier,
    request: ReplyWebLink? = null,
    containerColor: Color = Dsh.colors.bgBase,
    floating: Boolean = false,
    onClose: (() -> Unit)? = null,
    onCapture: ((io.github.jackwener.dsh.feature.conversation.ImageAttachment) -> Unit)? = null,
) {
    val linkViewer = request != null
    val layout by remember(controller, ownerId) { controller.tabLayout(ownerId) }.collectAsStateWithLifecycle()
    val sessionId = if (linkViewer) ownerId else layout.active
    val mainTab = sessionId == ownerId
    val pageFlow = remember(controller, sessionId) { controller.state(sessionId) }
    val localPage by pageFlow.collectAsStateWithLifecycle()
    val client = controller.jian
    val linked by client.linked.collectAsStateWithLifecycle()
    val previews by client.previews.collectAsStateWithLifecycle()
    val preview = previews[sessionId].takeUnless { linkViewer }
    var selected by remember(sessionId, request, preview) {
        mutableStateOf(preview?.let { !it.builtIn } ?: false.takeUnless { client.gecko.value && linked })
    }
    LaunchedEffect(sessionId, request, preview) {
        if (selected == null) selected = client.defaultGecko()
    }
    val remote = selected ?: return
    val unavailable = stringResource(R.string.browser_gecko_unavailable)
    val panel = remember(sessionId, request, remote, preview, linked) {
        if (remote) GeckoPanel(client, preview, request?.url.orEmpty(), unavailable) else null
    }
    LaunchedEffect(panel) { panel?.run() }
    val page = panel?.page ?: localPage
    val closePanel: () -> Unit = {
        if (remote && preview != null) scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { runCatching { client.closePreview(preview) } }
        }
        if (!remote) controller.cancelLogin(ownerId)
        onClose?.invoke()
    }
    val popupFlow = remember(controller, sessionId) { controller.popupState(sessionId) }
    val popup by popupFlow.collectAsStateWithLifecycle()
    val shared by controller.sharedData.collectAsStateWithLifecycle()
    val loginWindow = androidx.activity.compose.LocalActivity.current?.window
    if (mainTab && !linkViewer && page.manualControl) {
        androidx.compose.runtime.DisposableEffect(controller, ownerId) {
            val window = loginWindow
            val secure = android.view.WindowManager.LayoutParams.FLAG_SECURE
            val added = window != null && (window.attributes.flags and secure) == 0
            if (added) window?.addFlags(secure)
            io.github.jackwener.dsh.feature.settings.KeychainWindow.enter()
            onDispose {
                io.github.jackwener.dsh.feature.settings.KeychainWindow.leave()
                if (added) window?.clearFlags(secure)
            }
        }
    }
    val colors = Dsh.colors
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var address by rememberSaveable(sessionId) { mutableStateOf("") }
    var addressFocused by remember(sessionId) { mutableStateOf(false) }
    var addressEdited by rememberSaveable(sessionId) { mutableStateOf(false) }
    var options by rememberSaveable(sessionId) { mutableStateOf(false) }
    var titleOptions by remember(sessionId) { mutableStateOf(false) }
    var expandedReading by rememberSaveable(ownerId) { mutableStateOf(false) }
    var bookmarksOpen by rememberSaveable(sessionId) { mutableStateOf(false) }
    var siteDataOpen by rememberSaveable(sessionId) { mutableStateOf(false) }
    var confirmClear by rememberSaveable(sessionId) { mutableStateOf(false) }
    var busy by remember(sessionId) { mutableStateOf(false) }
    var actionError by remember(sessionId) { mutableStateOf<String?>(null) }
    val web = if (remote) null else remember(controller, sessionId, page.revision) { controller.activeView(sessionId) }
    var firstFrame by remember(web, page.url) { mutableStateOf(false) }
    var frameTimedOut by remember(web, page.url) { mutableStateOf(false) }
    val hasPage = page.url.isNotBlank() && page.url != "about:blank"
    val empty = !hasPage || (!remote && web == null)
    val unknownError = stringResource(R.string.browser_error)

    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        actionError = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                actionError = error.message ?: unknownError
            } finally {
                busy = false
            }
        }
    }

    suspend fun navigate(action: String, url: String? = null) {
        if (panel != null) return panel.navigate(action, url)
        when (action) {
            "load" -> controller.open(sessionId, requireNotNull(url))
            "back" -> controller.back(sessionId)
            "forward" -> controller.forward(sessionId)
            "reload" -> controller.reload(sessionId)
        }
    }

    val openAddress = {
        if (address.isNotBlank() && !busy && page.supported && page.manualControl) {
            val target = address.trim()
            focus.clearFocus()
            keyboard?.hide()
            addressEdited = false
            runAction { navigate("load", target) }
        }
    }

    fun leaveCurrentTab() {
        focus.clearFocus()
        keyboard?.hide()
        web?.clearFocus()
    }

    LaunchedEffect(controller, sessionId, linkViewer, remote) {
        if (!remote && !linkViewer) {
            try { controller.restoreVisibleTab(sessionId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { actionError = error.message ?: unknownError }
        }
    }

    var handledLink by rememberSaveable(sessionId) { mutableStateOf<String?>(null) }
    LaunchedEffect(request, remote) {
        if (remote || request == null || (handledLink == request.id && controller.activeView(sessionId) != null)) return@LaunchedEffect
        busy = true
        actionError = null
        try {
            val target = if (handledLink == request.id) page.url.ifBlank { request.url } else request.url
            if (controller.activeView(sessionId)?.url != target) controller.open(sessionId, target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            actionError = failure.message ?: unknownError
        } finally {
            busy = false
        }
        handledLink = request.id
    }

    LaunchedEffect(page.url) {
        if (!addressFocused || !addressEdited) address = page.url.takeUnless { it == "about:blank" }.orEmpty()
    }
    LaunchedEffect(web, page.url, page.loading) {
        val current = web ?: return@LaunchedEffect
        if (!hasPage || page.loading || firstFrame) return@LaunchedEffect
        frameTimedOut = false
        var active = true
        val platformView = object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                if (active) { firstFrame = true; frameTimedOut = false }
            }
        }
        try {
            current.doOnAttach {
                current.post {
                    if (active && current.isAttachedToWindow) current.postVisualStateCallback(0, platformView)
                }
            }
            delay(4500)
            if (!firstFrame) frameTimedOut = true
            awaitCancellation()
        } finally {
            active = false
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.CREATED)
    if (!remote) DisposableEffect(controller, sessionId, lifecycle) {
        controller.setVisible(sessionId, lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) controller.setVisible(sessionId, true)
            if (event == Lifecycle.Event.ON_PAUSE) controller.setVisible(sessionId, false)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            controller.setVisible(sessionId, false)
            popupFlow.value?.let { controller.closePopup(sessionId, it) }
        }
    }

    val body: @Composable ColumnScope.() -> Unit = {
        if (!floating) {
        if (linkViewer) {
            val canNavigate = page.supported && page.manualControl && !busy
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconBtn(R.drawable.dsw_chevron_left_outline, { runAction { navigate("back") } },
                    size = 44.dp, contentDescription = stringResource(R.string.browser_back), enabled = canNavigate && page.canGoBack)
                Text(page.title.ifBlank {
                    android.net.Uri.parse(page.url.ifBlank { request?.url.orEmpty() }).host.orEmpty()
                        .ifBlank { stringResource(R.string.sugar_link_preview) }
                }, Modifier.weight(1f), style = DshType.s14m, color = colors.labelPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box {
                    IconBtn(R.drawable.dsw_ellipsis_outline, { options = true }, size = 44.dp,
                        contentDescription = stringResource(R.string.browser_options))
                    DMenu(options, { options = false }) {
                        MenuItem(stringResource(R.string.browser_forward), {
                            options = false
                            runAction { navigate("forward") }
                        }, R.drawable.dsw_chevron_right_outline, enabled = canNavigate && page.canGoForward)
                        MenuItem(stringResource(R.string.browser_reload), {
                            options = false
                            runAction { navigate("reload") }
                        }, R.drawable.dsw_refresh_outline, enabled = canNavigate && page.url.isNotBlank())
                    }
                }
                if (onClose != null) IconBtn(R.drawable.dsw_close_outline, closePanel, size = 44.dp,
                    contentDescription = stringResource(R.string.browser_close))
            }
        } else {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = if (onClose == null) 10.dp else 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (onClose != null) IconBtn(R.drawable.dsw_close_outline, closePanel,
                contentDescription = stringResource(R.string.browser_close), iconSize = 18.dp, size = 44.dp)
            Column(Modifier.weight(1f)) {
                Text(page.title.ifBlank { stringResource(R.string.browser_title) },
                    style = DshType.s14m, color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val state = when {
                    page.loading -> R.string.browser_frame_loading
                    frameTimedOut && page.error == null -> R.string.browser_frame_pending
                    page.manualControl -> R.string.browser_manual_active
                    hasPage -> R.string.sugar_browser_observe_gestures
                    else -> R.string.browser_agent_active
                }
                Text(stringResource(state), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = DshType.xxs12, color = if (!page.loading && frameTimedOut && page.error == null) colors.warnLabel else colors.labelSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!remote && mainTab) DButton(
                stringResource(if (page.manualControl) R.string.browser_resume_agent else R.string.browser_take_over),
                {
                    leaveCurrentTab()
                    runAction { controller.setManualControl(sessionId, !page.manualControl) }
                },
                variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = page.supported && !busy,
            )
            if (!remote) IconBtn(R.drawable.dsw_settings_outline, { options = true }, size = 44.dp,
                contentDescription = stringResource(R.string.browser_options))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val addressLabel = stringResource(R.string.browser_address)
            val placeholder = stringResource(R.string.browser_address_hint)
            BasicTextField(address, {
                address = it
                addressEdited = true
            }, Modifier.weight(1f).clip(Radius.md).background(colors.bgModule)
                .onFocusChanged { addressFocused = it.isFocused }
                .semantics { contentDescription = addressLabel }.padding(horizontal = 12.dp, vertical = 10.dp),
                enabled = page.supported && page.manualControl && !busy,
                singleLine = true, textStyle = DshType.s14.copy(color = colors.labelPrimary),
                cursorBrush = SolidColor(colors.brandPrimary),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { openAddress() }),
                decorationBox = { inner ->
                    Box {
                        if (address.isEmpty()) Text(placeholder, style = DshType.s14, color = colors.labelCaption)
                        inner()
                    }
                })
            DButton(stringResource(R.string.browser_go), openAddress, size = BtnSize.Md,
                enabled = page.supported && page.manualControl && !busy && address.isNotBlank())
            IconBtn(R.drawable.dsw_refresh_outline, { runAction { navigate("reload") } },
                contentDescription = stringResource(R.string.browser_reload), enabled = page.supported && page.manualControl && page.url.isNotBlank() && !busy)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(R.drawable.dsw_chevron_left_outline, { runAction { navigate("back") } },
                contentDescription = stringResource(R.string.browser_back), enabled = page.supported && page.manualControl && page.canGoBack && !busy)
            IconBtn(R.drawable.dsw_chevron_right_outline, { runAction { navigate("forward") } },
                contentDescription = stringResource(R.string.browser_forward), enabled = page.supported && page.manualControl && page.canGoForward && !busy)
                if (!remote) Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically) {
                    layout.ids.forEachIndexed { index, tabId ->
                        val selected = tabId == sessionId
                        val label = if (index == 0) stringResource(R.string.sugar_browser_main_tab)
                            else stringResource(R.string.sugar_browser_numbered_tab, index + 1)
                        Box(Modifier.widthIn(min = 40.dp).heightIn(min = 48.dp)
                            .choiceTile(selected, CircleShape, role = Role.Tab) {
                                if (!selected) { leaveCurrentTab(); controller.selectTab(ownerId, tabId) }
                            }
                            .semantics { contentDescription = label }.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                            Text(if (index == 0) stringResource(R.string.sugar_browser_main_tab_short) else (index + 1).toString(),
                                style = DshType.xxs12m, color = if (selected) colors.labelPrimary else colors.labelSecondary)
                        }
                    }
                }
                if (!mainTab) IconBtn(R.drawable.dsw_close_outline, {
                    leaveCurrentTab()
                    controller.closeTab(ownerId, sessionId)
                }, size = 34.dp, contentDescription = stringResource(R.string.sugar_browser_close_tab), enabled = !busy)
                if (!remote) IconBtn(R.drawable.dsw_plus_outline, {
                    leaveCurrentTab()
                    controller.addTab(ownerId)
                }, size = 34.dp, contentDescription = stringResource(R.string.sugar_browser_new_tab),
                    enabled = page.supported && layout.canAdd)
        }
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (page.loading) Box(Modifier.fillMaxWidth((page.progress / 100f).coerceIn(0.03f, 1f)).height(2.dp).background(colors.brandPrimary))
        }
        HDivider()
        }
        val error = actionError ?: page.error
        if (error != null && page.supported) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(error, Modifier.weight(1f), style = DshType.xs13, color = colors.error, maxLines = 3, overflow = TextOverflow.Ellipsis)
                DButton(stringResource(R.string.browser_retry), {
                    runAction {
                        if (page.url.isNotBlank()) navigate("reload")
                        else request?.let { controller.open(sessionId, it.url) }
                    }
                }, size = BtnSize.Sm, variant = BtnVariant.Outline, enabled = page.manualControl && !busy && (page.url.isNotBlank() || linkViewer))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            if (!page.supported) {
                Text(page.error ?: stringResource(R.string.browser_unavailable), Modifier.align(Alignment.Center).padding(28.dp),
                    style = DshType.s14, color = colors.labelSecondary)
            } else {
                if (panel != null && hasPage && lifecycleState.isAtLeast(Lifecycle.State.STARTED) && android.os.Build.VERSION.SDK_INT >= 30) {
                    key(panel) { GeckoSurface(panel) }
                }
                web?.let { current ->
                    val observing = hasPage && !page.manualControl
                    var viewport by key(sessionId, page.url, page.manualControl) {
                        rememberSaveable(stateSaver = ObservationViewportSaver) { mutableStateOf(ObservationViewport()) }
                    }
                    val viewModifier = if (observing) Modifier.fillMaxSize().graphicsLayer {
                        val view = viewport
                        scaleX = view.scale
                        scaleY = view.scale
                        translationX = view.offset.x
                        translationY = view.offset.y
                    } else Modifier.fillMaxSize()
                    key(sessionId, page.revision, current) {
                        AndroidView(factory = {
                            (current.parent as? ViewGroup)?.removeView(current)
                            (current.context as? MutableContextWrapper)?.baseContext = context
                            current
                        }, modifier = viewModifier, update = {
                            (it.context as? MutableContextWrapper)?.baseContext = context
                            it.isFocusable = page.manualControl
                            it.isFocusableInTouchMode = page.manualControl
                            it.importantForAccessibility = if (page.manualControl) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                            it.setOnTouchListener { _, _ -> !page.manualControl }
                        }, onRelease = {
                            it.setOnTouchListener(null)
                            (it.parent as? ViewGroup)?.removeView(it)
                            (it.context as? MutableContextWrapper)?.baseContext = context.applicationContext
                        })
                    }
                    if (observing) {
                        // This layer handles gestures before the WebView sees them. Its drawing transform
                        // leaves browser scroll positions and input coordinates unchanged.
                        Box(Modifier.matchParentSize()
                            .onSizeChanged { viewport = viewport.clamp(it) }
                            .pointerInput(current, page.url) {
                                detectTransformGestures(panZoomLock = true) { center, pan, zoom, _ ->
                                    viewport = viewport.move(center, pan, zoom, size)
                                }
                            })
                    }
                }
                if (empty && page.loading && error == null) {
                    Text(stringResource(R.string.browser_frame_loading),
                        Modifier.align(Alignment.Center).background(colors.bgBase, Radius.md).padding(horizontal = 16.dp, vertical = 10.dp),
                        style = DshType.s14, color = colors.labelSecondary)
                } else if (empty) {
                    Column(Modifier.align(Alignment.Center).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (remote && floating && page.manualControl) {
                            DButton(stringResource(R.string.browser_address), { titleOptions = true }, variant = BtnVariant.Outline)
                        } else Text(stringResource(R.string.browser_empty_title), style = DshType.s14, color = colors.labelSecondary)
                    }
                }
            }
        }
    }

    if (floating) {
        val canNavigate = page.supported && page.manualControl && !busy
        val title = page.title.ifBlank {
            android.net.Uri.parse(page.url.ifBlank { request?.url.orEmpty() }).host.orEmpty()
                .ifBlank { stringResource(R.string.browser_title) }
        }
        CapsulePreview(title, closePanel,
            onTitle = { titleOptions = true }, expandedReading = expandedReading,
            progress = if (page.loading) page.progress / 100f else null,
            titleMenu = {
                DMenu(titleOptions, { titleOptions = false }, Modifier.widthIn(max = 320.dp)) {
                    val state = when {
                        page.loading -> R.string.browser_frame_loading
                        frameTimedOut && page.error == null -> R.string.browser_frame_pending
                        page.manualControl -> R.string.browser_manual_active
                        else -> R.string.browser_agent_active
                    }
                    Text(stringResource(state), Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }, style = DshType.xs13, color = colors.labelSecondary)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(address, {
                            address = it
                            addressEdited = true
                        }, Modifier.weight(1f).onFocusChanged { addressFocused = it.isFocused },
                            readOnly = !page.manualControl || busy, singleLine = true, textStyle = DshType.s14,
                            label = { Text(stringResource(R.string.browser_address)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { titleOptions = false; openAddress() }))
                        IconBtn(R.drawable.dsw_right_up_outline, { titleOptions = false; openAddress() }, size = 48.dp,
                            contentDescription = stringResource(R.string.browser_go), enabled = canNavigate && address.isNotBlank())
                    }
                    val currentUrl = page.url.takeUnless { it == "about:blank" }.orEmpty().ifBlank { request?.url.orEmpty() }
                    if (!remote && !linkViewer && mainTab && onCapture!=null && context.getSharedPreferences("visual-web",0).getBoolean("capture",true)) MenuItem("截取当前区域并提问", {
                        titleOptions=false
                        runAction {
                            val bitmap=controller.inspectPage(ownerId,manual=true) { it.draw(false) }
                            val image=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { io.github.jackwener.dsh.feature.conversation.protectImage(context,bitmap) }
                            onCapture(image)
                        }
                    }, R.drawable.dsw_copy_outline, enabled=hasPage && !busy)
                    MenuItem(stringResource(R.string.capsule_copy_address), {
                        copyText(context, currentUrl)
                        titleOptions = false
                    }, R.drawable.dsw_copy_outline, enabled = currentUrl.isNotBlank())
                    if (!remote && !linkViewer && mainTab) MenuItem(
                        stringResource(if (page.manualControl) R.string.browser_resume_agent else R.string.browser_take_over), {
                            titleOptions = false
                            leaveCurrentTab()
                            runAction { controller.setManualControl(sessionId, !page.manualControl) }
                        }, R.drawable.dsw_user_outline, enabled = page.supported && !busy)
                    MenuItem(stringResource(R.string.browser_forward), {
                        titleOptions = false
                        runAction { navigate("forward") }
                    }, R.drawable.dsw_chevron_right_outline, enabled = canNavigate && page.canGoForward)
                    MenuItem(stringResource(if (expandedReading) R.string.capsule_collapse else R.string.capsule_expand), {
                        titleOptions = false
                        expandedReading = !expandedReading
                    }, R.drawable.dsw_fullscreen_outline)
                    if (!remote && !linkViewer) {
                        layout.ids.forEachIndexed { index, tabId ->
                            MenuItem(if (index == 0) stringResource(R.string.sugar_browser_main_tab)
                                else stringResource(R.string.sugar_browser_numbered_tab, index + 1), {
                                titleOptions = false
                                if (tabId != sessionId) { leaveCurrentTab(); controller.selectTab(ownerId, tabId) }
                            }, R.drawable.dsw_globe_outline, selected = tabId == sessionId, enabled = !busy)
                        }
                        MenuItem(stringResource(R.string.sugar_browser_new_tab), {
                            titleOptions = false
                            leaveCurrentTab()
                            controller.addTab(ownerId)
                        }, R.drawable.dsw_plus_outline, enabled = page.supported && layout.canAdd && !busy)
                        if (!mainTab) MenuItem(stringResource(R.string.sugar_browser_close_tab), {
                            titleOptions = false
                            leaveCurrentTab()
                            controller.closeTab(ownerId, sessionId)
                        }, R.drawable.dsw_close_outline, enabled = !busy)
                        MenuItem(stringResource(R.string.browser_options), {
                            titleOptions = false
                            options = true
                        }, R.drawable.dsw_settings_outline)
                    }
                }
            }, actions = {
                IconBtn(R.drawable.dsw_chevron_left_outline, { runAction { navigate("back") } },
                    size = 48.dp, iconSize = 21.dp, contentDescription = stringResource(R.string.browser_back),
                    enabled = canNavigate && page.canGoBack)
                IconBtn(R.drawable.dsw_refresh_outline, { runAction { navigate("reload") } },
                    size = 48.dp, iconSize = 21.dp, contentDescription = stringResource(R.string.browser_reload),
                    enabled = canNavigate && hasPage)
            }, content = body)
    } else Column(modifier.background(containerColor), content = body)

    if (!remote) popup?.let { active ->
        BrowserPopupDialog(active) { controller.closePopup(sessionId, active) }
    }

    if (!remote && options && !linkViewer) DDialog({ if (!busy) options = false }, stringResource(R.string.browser_options), buttons = {
        DButton(stringResource(R.string.browser_done), { options = false }, enabled = !busy)
    }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.browser_shared_data), Modifier.weight(1f), style = DshType.s14, color = colors.labelPrimary)
            DSwitch(shared, { value -> runAction { controller.setSharedData(value) } }, enabled = page.supported && !busy)
        }
        if (!floating) {
            Text(stringResource(if (shared) R.string.browser_shared_on else R.string.browser_shared_off), style = DshType.xs13)
            Text(stringResource(R.string.browser_switch_data_body), style = DshType.xxs12, color = colors.labelTertiary)
        }
        DButton(stringResource(R.string.browser_bookmarks), { options = false; bookmarksOpen = true }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.browser_site_data), { options = false; siteDataOpen = true },
            variant = BtnVariant.Outline, enabled = !busy)
        DButton(stringResource(R.string.browser_clear_data), { options = false; confirmClear = true }, variant = BtnVariant.Danger,
            enabled = page.supported && !busy)
        if (busy) Text(stringResource(R.string.browser_working), style = DshType.xs13)
        actionError?.let { Text(it, style = DshType.xs13, color = colors.error) }
    }
    if (!remote && siteDataOpen && !linkViewer) {
        BrowserSiteDataDialog(controller, controller.siteDataScope(sessionId)) { siteDataOpen = false }
    }
    if (!remote && bookmarksOpen && !linkViewer) {
        val entries by controller.bookmarks.entries.collectAsStateWithLifecycle()
        val url = remember(page.url) { bookmarkAddress(page.url) }
        val saved = entries.any { it.url == url }
        DDialog({ if (!busy) bookmarksOpen = false }, stringResource(R.string.browser_bookmarks), buttons = {
            DButton(stringResource(R.string.browser_done), { bookmarksOpen = false }, enabled = !busy)
        }) {
            Text(stringResource(R.string.browser_bookmarks_scope), style = DshType.xs13)
            DButton(stringResource(if (saved) R.string.browser_bookmark_saved else R.string.browser_bookmark_add), {
                val currentUrl = url
                if (currentUrl != null) runAction { controller.bookmarks.add(currentUrl, page.title) }
            }, enabled = url != null && !page.loading && !saved && !busy, variant = BtnVariant.Outline)
            if (!page.manualControl) Text(stringResource(R.string.browser_bookmark_take_over), style = DshType.xs13)
            if (entries.isEmpty()) Text(stringResource(R.string.browser_bookmarks_empty), style = DshType.s14)
            for (entry in entries) key(entry.url) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DButton(entry.title, {
                        runAction {
                            controller.open(sessionId, entry.url)
                            bookmarksOpen = false
                        }
                    }, modifier = Modifier.weight(1f), enabled = page.supported && page.manualControl && !busy,
                        variant = BtnVariant.Outline)
                    IconBtn(R.drawable.dsw_trash_outline, { runAction { controller.bookmarks.remove(entry.url) } },
                        contentDescription = stringResource(R.string.browser_bookmark_remove, entry.title), enabled = !busy)
                }
                Text(entry.url, style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            actionError?.let { Text(it, style = DshType.xs13, color = colors.error) }
        }
    }
    if (confirmClear) DDialog({ if (!busy) confirmClear = false }, stringResource(R.string.browser_clear_data_title), buttons = {
        DButton(stringResource(R.string.browser_cancel), { confirmClear = false }, variant = BtnVariant.Outline, enabled = !busy)
        DButton(stringResource(R.string.browser_clear_confirm), {
            runAction {
                controller.clearData(sessionId)
                confirmClear = false
                options = false
            }
        }, variant = BtnVariant.Danger, enabled = !busy)
    }) {
        Text(stringResource(if (shared) R.string.browser_clear_shared_body else R.string.browser_clear_session_body), style = DshType.s14)
        actionError?.let { Text(it, style = DshType.xs13, color = colors.error) }
    }
}

private val ObservationViewportSaver = listSaver<ObservationViewport, Float>(
    save = { listOf(it.scale, it.offset.x, it.offset.y) },
    restore = { ObservationViewport(it[0], Offset(it[1], it[2])) },
)

private data class ObservationViewport(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    fun move(pivot: Offset, pan: Offset, zoom: Float, viewport: IntSize): ObservationViewport {
        val next = (scale * zoom).coerceIn(1f, 3f)
        val anchor = pivot - Offset(viewport.width / 2f, viewport.height / 2f)
        return ObservationViewport(next, anchor + (offset - anchor) * (next / scale) + pan).clamp(viewport)
    }

    fun clamp(viewport: IntSize): ObservationViewport {
        val x = viewport.width * (scale - 1f) / 2f
        val y = viewport.height * (scale - 1f) / 2f
        return copy(offset = Offset(offset.x.coerceIn(-x, x), offset.y.coerceIn(-y, y)))
    }
}
