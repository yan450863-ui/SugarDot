package io.github.jackwener.dsh.feature.quick

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.WindowInsets
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.MainActivity
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.ReceiptStatus
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshTheme
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SugarMark
import io.github.jackwener.dsh.core.designsystem.elevated
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.PanelSession
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.session.SessionModels
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.feature.conversation.ChatStream
import io.github.jackwener.dsh.feature.conversation.LocalImageDraft
import io.github.jackwener.dsh.feature.conversation.ComposerSlot
import io.github.jackwener.dsh.feature.conversation.ComposerDraftJournal
import io.github.jackwener.dsh.feature.conversation.PermissionCard
import io.github.jackwener.dsh.feature.conversation.QuickViewModel
import io.github.jackwener.dsh.feature.conversation.addBitmap
import io.github.jackwener.dsh.feature.conversation.addImages
import io.github.jackwener.dsh.feature.conversation.draftFor
import io.github.jackwener.dsh.feature.conversation.rememberComposerState
import io.github.jackwener.dsh.service.DshAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The summon-anywhere panel (floating ball, QS tile, assistant gesture, share sheet, RUN_TASK):
 * a compact dsh card with the current run's progress and the same composer slot (approval /
 * permission / question cards replace the composer exactly as on the home screen).
 *
 * singleInstance: a summon while the panel is alive arrives in [onNewIntent]. A plain summon
 * keeps (or, after a dismiss, reopens) the recent panel session, so the run started here stays
 * visible. Android shares go to a separate draft, under a user-selected target.
 */
@AndroidEntryPoint
class QuickActivity : ComponentActivity() {
    @Inject lateinit var settingsRepo: SettingsRepository
    @Inject lateinit var store: SessionStore
    @Inject lateinit var beta: io.github.jackwener.dsh.core.extensions.BetaAccess
    private val vm: QuickViewModel by viewModels()
    private val incoming: QuickDraftState by viewModels()
    private val receipts by lazy { io.github.jackwener.dsh.core.capability.OperationReceipts(applicationContext) }
    private var capturing by mutableStateOf(false)
    private var captureSource: DshAccessibilityService.QuickSource?
        get() = incoming.captureSource
        set(value) { incoming.captureSource = value }
    private var floatingPanelReopens by mutableIntStateOf(0)

    /** Android 10–12: the in-app language (AppLanguage); 13+ does it itself. */
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(io.github.jackwener.dsh.core.platform.AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        val fresh = savedInstanceState == null
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (fresh || captureSource == null) captureSource = sourceFor(intent)
        if (fresh) {
            if (!intent.hasExtra(EXTRA_SESSION) && intent.action != ACTION_RUN_TASK) reopenRecent()
            handleIntent(intent, freshPanel = true)
            lifecycleScope.launch {
                if (receipts.latest("quick_draft")?.status == io.github.jackwener.dsh.core.capability.ReceiptStatus.Unknown) {
                    Toast.makeText(this@QuickActivity, R.string.quick_draft_result_unknown, Toast.LENGTH_LONG).show()
                }
            }
        }
        setContent {
            val loaded by settingsRepo.settings.collectAsStateWithLifecycle(null)
            // Wait for the stored theme: no one-frame flash of the default theme.
            val settings = loaded ?: return@setContent
            DshTheme(settings.theme) {
                io.github.jackwener.dsh.feature.extensions.BetaNotice(beta, showWelcome = false)
                val c = Dsh.colors
                val live by vm.live.collectAsStateWithLifecycle()
                val conv by vm.conversation.collectAsStateWithLifecycle()
                val currentId by vm.currentId.collectAsStateWithLifecycle()
                val rows by store.conversations.collectAsStateWithLifecycle(initialValue = emptyList())
                val model by vm.model.collectAsStateWithLifecycle()
                val composer = rememberComposerState(live.sessionId)
                val list = rememberLazyListState()
                val review = incoming.active
                var chooseTarget by remember { mutableStateOf(false) }
                val focusManager = LocalFocusManager.current
                val keyboard = LocalSoftwareKeyboardController.current
                LaunchedEffect(floatingPanelReopens) {
                    if (floatingPanelReopens > 0) {
                        focusManager.clearFocus(force = true)
                        keyboard?.hide()
                    }
                }
                val target = rows.firstOrNull { it.id == currentId }
                val targetLabel = target?.title?.takeUnless(String::isBlank) ?: live.title.takeIf { live.sessionId == currentId && it.isNotBlank() }
                    ?: stringResource(R.string.quick_draft_new_chat)
                BackHandler(review != null || capturing) {
                    if (!capturing && review?.busy == false) cancelDraft(review)
                }
                // A tap on the dim area dismisses, unless that would drop a draft or hide a run in progress.
                val dismissable = review == null && !capturing && composer.isEmpty && !live.running
                Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { if (dismissable) finish() }
                    .statusBarsPadding(), contentAlignment = Alignment.BottomCenter) {
                    if (!capturing) Column(
                        Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(8.dp)
                            .elevated(Radius.panel, c.borderL2, 12.dp).clip(Radius.panel).background(c.bgBase)
                            .clickable(remember { MutableInteractionSource() }, null) {}.padding(bottom = 8.dp),
                    ) {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            SugarMark(width = 20.dp)
                            Spacer(Modifier.width(8.dp))
                            Box(Modifier.weight(1f)) {
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 44.dp)
                                        .background(c.selector, CircleShape)
                                        .pressable({ chooseTarget = true }, CircleShape, review?.busy != true)
                                        .padding(horizontal = 12.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(stringResource(R.string.quick_draft_target), style = DshType.xxs12,
                                            color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(targetLabel, style = DshType.s14m, color = c.labelPrimary,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Chevron(open = chooseTarget, size = 16.dp, tint = c.labelSecondary)
                                }
                                DMenu(chooseTarget, { chooseTarget = false }) {
                                    MenuItem(stringResource(R.string.quick_draft_new_chat), { chooseTarget = false; vm.newSession() }, icon = R.drawable.dsw_new_chat_outline)
                                    rows.asSequence().filter { !it.archived && it.hostId == null }.take(30).forEach { row ->
                                        MenuItem(row.title.ifBlank { stringResource(R.string.quick_draft_new_chat) },
                                            { chooseTarget = false; vm.open(row.id) }, selected = row.id == currentId)
                                    }
                                }
                            }
                            if (review == null) IconBtn(R.drawable.dsw_right_up_outline, { open(vm.id) }, size = 40.dp, contentDescription = stringResource(R.string.open_in_app))
                            IconBtn(R.drawable.dsw_close_outline, { if (review == null) finish() else if (!review.busy) cancelDraft(review) }, size = 40.dp, contentDescription = stringResource(R.string.close))
                        }
                        val permission = live.permission
                        if (review?.busy == true && live.sessionId == currentId && permission != null) {
                            PermissionCard(permission) { vm.answerPermission(permission.requestKey, it) }
                        } else if (review != null) {
                            QuickDraftPanel(review, model.choice.model, model.choice.acceptsImages,
                                sendEnabled = live.sessionId == currentId && !live.running && live.hostId == null,
                                onSend = { sendDraft(review, currentId) }, onCancel = { cancelDraft(review) },
                                onCapture = { captureDraft(review, null) })
                        } else if (!live.running && live.sessionId == currentId) {
                            ScreenDraftActions { prompt -> captureDraft(null, prompt) }
                        }
                        if (review == null && (!conv.isEmpty || live.running)) {
                            // weight(fill = false): the stream gives way first, so the composer / approval buttons stay on screen.
                            CompositionLocalProvider(LocalImageDraft provides composer.takeIf { it.sessionId == currentId }) {
                                io.github.jackwener.dsh.feature.trajectory.TraceHost(vm)
                                ChatStream(conv, live, list, onTrace = { vm.openTrace(it) }, onRetry = vm::retry, onContinue = { vm.continueTask() }, onOpenSettings = { openSettings(it) },
                                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 380.dp), compact = true)
                            }
                        }
                        if (review == null) Box(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                            ComposerSlot(vm, composer, settings, live, conv, hero = false, honorDraftFocusRequests = false) { text ->
                                PanelSession.remember(this@QuickActivity, vm.id)
                                text
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_RETURN_FROM_CAPTURE) return
        if (capturing) return
        captureSource = sourceFor(intent)
        if (intent.action == ACTION_FLOATING_PANEL) floatingPanelReopens++
        setIntent(intent)
        handleIntent(intent, freshPanel = false)
    }

    override fun onStop() {
        super.onStop()
        PanelSession.touch(this, vm.id)
    }

    private fun sourceFor(intent: Intent): DshAccessibilityService.QuickSource? {
        val token = if (intent.action == ACTION_FLOATING_PANEL) {
            intent.getStringExtra(EXTRA_CAPTURE_SOURCE_TOKEN) ?: return null
        } else null
        return DshAccessibilityService.instance?.consumeQuickPanelSource(token)?.copy()
    }

    /**
     * A plain summon continues the latest of the panel's last session and the one the app was showing when
     * the user left it (#83), if it is still running or was left in the last 10 minutes ([PanelSession]; a
     * deleted one is forgotten).
     */
    private fun reopenRecent(): Boolean {
        val id = PanelSession.reopen(this, System.currentTimeMillis()) { store.status.value[it].let { s -> s != null && s != RowStatus.Idle } } ?: return false
        vm.open(id)
        return true
    }

    /** A share or RUN_TASK goes to a fresh session unless the current one is still untouched. */
    private fun freshSessionIfUsed() {
        if (vm.live.value.running || vm.live.value.events.isNotEmpty() || !draftFor(vm.id).isEmpty) vm.newSession()
    }

    private fun handleIntent(i: Intent, freshPanel: Boolean) {
        // The floating ball / capsule during a run started here: exactly that conversation (#39).
        i.getStringExtra(EXTRA_SESSION)?.let { id -> if (id != vm.id && incoming.active == null) vm.open(id); return }
        if (i.action == ACTION_RUN_TASK) {
            val task = i.getStringExtra(EXTRA_TASK)?.takeIf { it.isNotBlank() } ?: return
            lifecycleScope.launch {
                // 允许其他 App 调用 (Settings → General → entry points) is off by default.
                if (settingsRepo.current().allowExternalApps && incoming.active == null) { freshSessionIfUsed(); vm.send(task) }
                else {
                    Toast.makeText(applicationContext, getString(R.string.external_refused, callerLabel()), Toast.LENGTH_LONG).show()
                    if (freshPanel) finish()
                }
            }
            return
        }
        val input = runCatching { i.sharedDraftInput(packageName) }.getOrElse {
            Toast.makeText(this, R.string.quick_draft_import_failed, Toast.LENGTH_SHORT).show()
            return
        } ?: return
        if (incoming.active != null || capturing) {
            Toast.makeText(this, R.string.quick_draft_finish_first, Toast.LENGTH_SHORT).show()
            return
        }
        incoming.accept(input, vm.id)
        val draft = incoming.active ?: return
        val share = incoming.takeShare() ?: return
        draft.busy = true
        draft.composer.text = share.text
        val context = applicationContext
        incoming.viewModelScope.launch {
            try {
                val (images, files) = share.uris.partition { uri ->
                    (runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: share.mime).orEmpty().startsWith("image/")
                }
                draft.staged += stageAttachments(context, files)
                if (images.isNotEmpty()) addImages(context, draft.composer, images)
                if (draft.composer.images.size != images.size) draft.error = R.string.quick_draft_import_failed
                draft.kind = when {
                    images.isNotEmpty() -> QuickDraftKind.Image
                    else -> draftKind(share.mime, draft.staged.firstOrNull()?.name.orEmpty(), share.text)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                draft.error = R.string.quick_draft_import_failed
            } finally {
                draft.composer.pending = 0
                draft.busy = false
            }
        }
    }

    private fun cancelDraft(draft: QuickDraft) {
        if (draft.busy || incoming.active !== draft) return
        incoming.clear()
        if (vm.id != draft.originalTarget) vm.open(draft.originalTarget)
    }

    private fun sendDraft(draft: QuickDraft, target: String) {
        if (incoming.active !== draft || target != vm.id || !draft.canSend(vm.model.value.choice.acceptsImages)) return
        val context = applicationContext
        val drafts = incoming
        val controller = vm
        val sessionStore = store
        val journal = receipts
        val settings = settingsRepo
        draft.busy = true
        draft.error = null
        draft.sendFailed = false
        drafts.viewModelScope.launch {
            var submitting = false
            try {
                val kind = "quick_draft"
                when (journal.read(kind, target, draft.receiptId)?.status) {
                    ReceiptStatus.Completed -> { drafts.clear(); return@launch }
                    ReceiptStatus.Unknown -> { draft.error = R.string.quick_draft_result_unknown; return@launch }
                    else -> Unit
                }
                val currentSettings = settings.current()
                val live = sessionStore.state(target).value
                if (target != controller.id || live.running || live.hostId != null) {
                    draft.sendFailed = true
                    return@launch
                }
                val images = draft.outgoingImages()
                if (images.isNotEmpty() && !SessionModels.resolveConversation(live, currentSettings).choice.acceptsImages) {
                    draft.error = R.string.quick_draft_vision_required
                    return@launch
                }
                val root = if (draft.staged.isEmpty()) null else java.io.File(controller.ensureWorkspace(target).rootPath)
                val text = prepareQuickSend(context, root, draft.composer.text, draft.staged.toList())
                val outgoing = text.ifBlank { context.getString(R.string.quick_draft_view_attachment) }
                PanelSession.remember(context, target)
                journal.write(kind, target, draft.receiptId, ReceiptStatus.Unknown, latest = true)
                submitting = true
                if (sessionStore.prompt(target, outgoing, images = images)) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        journal.write(kind, target, draft.receiptId, ReceiptStatus.Completed, latest = true)
                        if (draft.isScreen && target == draft.originalTarget) {
                            val source = draftFor(target)
                            if (draft.consumeQuestion(source)) ComposerDraftJournal.capture(context, source)
                        }
                        drafts.clear()
                    }
                } else if (draft.isScreen) {
                    journal.write(kind, target, draft.receiptId, ReceiptStatus.Failed, latest = true)
                    draft.sendFailed = true
                } else {
                    draft.error = R.string.quick_draft_result_unknown
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                draft.error = if (submitting) R.string.quick_draft_result_unknown else R.string.quick_draft_import_failed
            } finally { draft.busy = false }
        }
    }

    private fun captureDraft(previous: QuickDraft?, prompt: String?) {
        if (capturing || previous?.busy == true || incoming.active !== previous) return
        val target = vm.id
        val draft = previous ?: incoming.showScreen(draftFor(target), prompt)
        fun reportFailure(warning: Int) {
            draft.captureFailed(warning)
            if (!hasWindowFocus()) {
                val message = getString(warning)
                val text = if (draft.composer.images.isNotEmpty()) getString(R.string.quick_capture_previous, message) else message
                Toast.makeText(this, text, Toast.LENGTH_LONG).show()
            }
        }
        val a11y = DshAccessibilityService.instance
        val problem = when {
            Build.VERSION.SDK_INT < 30 -> R.string.quick_capture_unsupported
            a11y == null -> R.string.ball_screen_needs_a11y
            else -> null
        }
        if (problem != null || a11y == null) {
            reportFailure(problem ?: R.string.quick_capture_failed)
            return
        }
        capturing = true
        lifecycleScope.launch {
            val source = captureSource
            var moved = false
            var attached = false
            try {
                if (source == null) {
                    reportFailure(R.string.quick_capture_no_source)
                    return@launch
                }
                val decor = window.decorView
                val systemBars = captureSystemBars()
                val keyboard = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                keyboard?.hideSoftInputFromWindow(decor.windowToken, 0)
                moved = moveTaskToBack(true)
                if (!moved) {
                    reportFailure(R.string.quick_capture_failed)
                    return@launch
                }
                val image = when (val capture = captureBehindPanel(a11y, source, systemBars)) {
                    is QuickCapture.Image -> capture.bitmap
                    is QuickCapture.Failure -> {
                        reportFailure(when (capture) {
                            QuickCapture.Failure.NO_SOURCE -> R.string.quick_capture_no_source
                            QuickCapture.Failure.OBSCURED -> R.string.quick_capture_obscured
                            QuickCapture.Failure.PROTECTED -> R.string.quick_capture_protected
                            QuickCapture.Failure.NO_FRAME -> R.string.quick_capture_failed
                        })
                        return@launch
                    }
                }
                val converted = io.github.jackwener.dsh.feature.conversation.ComposerState()
                try { addBitmap(applicationContext, converted, image) }
                finally { if (converted.images.none { it.thumb === image }) image.recycle() }
                val attachment = converted.images.firstOrNull() ?: run {
                    reportFailure(R.string.quick_capture_failed)
                    return@launch
                }
                if (vm.id != target || incoming.active !== draft || captureSource !== source) {
                    attachment.thumb.recycle()
                    reportFailure(R.string.quick_capture_no_source)
                    return@launch
                }
                draft.replaceScreen(attachment)
                attached = true
            } catch (error: CancellationException) {
                draft.captureFailed(R.string.quick_capture_failed)
                throw error
            } catch (_: Exception) {
                reportFailure(R.string.quick_capture_failed)
            } finally {
                try {
                    if (moved && source != null) returnToCaptureDraft(a11y, source)
                } finally {
                    capturing = false
                    if (attached && source != null && !hasWindowFocus() && canReturnFromCapture(source)) {
                        Toast.makeText(this@QuickActivity, R.string.quick_capture_reopen, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun canReturnFromCapture(source: DshAccessibilityService.QuickSource) =
        !isFinishing && !isDestroyed && captureSource === source

    @androidx.annotation.RequiresApi(30)
    private suspend fun returnToCaptureDraft(
        a11y: DshAccessibilityService,
        source: DshAccessibilityService.QuickSource,
    ) {
        if (!canReturnFromCapture(source) || !a11y.isQuickSourceFocused(source) || !canReturnFromCapture(source)) return
        val reopen = Intent(this, QuickActivity::class.java).setAction(ACTION_RETURN_FROM_CAPTURE)
        io.github.jackwener.dsh.core.platform.ActivityStarts.start(a11y, reopen)
        kotlinx.coroutines.delay(450L)
        if (hasWindowFocus() || !canReturnFromCapture(source) || !a11y.isQuickSourceFocused(source) ||
            !canReturnFromCapture(source)) return
        runCatching { a11y.startActivity(reopen.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        kotlinx.coroutines.delay(450L)
    }

    @androidx.annotation.RequiresApi(30)
    private fun captureSystemBars(): List<Rect> {
        val inset = window.decorView.rootWindowInsets?.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
            ?: return emptyList()
        val bounds = getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds
        return buildList {
            if (inset.top > 0) add(Rect(bounds.left, bounds.top, bounds.right, bounds.top + inset.top))
            if (inset.bottom > 0) add(Rect(bounds.left, bounds.bottom - inset.bottom, bounds.right, bounds.bottom))
            if (inset.left > 0) add(Rect(bounds.left, bounds.top, bounds.left + inset.left, bounds.bottom))
            if (inset.right > 0) add(Rect(bounds.right - inset.right, bounds.top, bounds.right, bounds.bottom))
        }
    }

    private fun open(sessionId: String?) {
        startActivity(Intent(this, MainActivity::class.java).apply { sessionId?.let { putExtra(MainActivity.EXTRA_SESSION, it) } }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    /** Error-row actions (登录 / 添加 API Key / 打开自检) open the matching Settings page in the app. */
    private fun openSettings(section: String) {
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SECTION, section).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun callerLabel(): String = referrer?.host?.let(::appLabel) ?: getString(R.string.external_unknown_app)

    private fun appLabel(pkg: String) = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    companion object {
        private const val ACTION_RETURN_FROM_CAPTURE = "io.github.jackwener.dsh.action.RETURN_FROM_CAPTURE"
        internal const val ACTION_FLOATING_PANEL = "io.github.jackwener.dsh.action.FLOATING_PANEL"
        internal const val EXTRA_CAPTURE_SOURCE_TOKEN = "capture_source_token"
        const val ACTION_RUN_TASK = "io.github.jackwener.dsh.RUN_TASK"
        const val EXTRA_TASK = "task"
        /** Open this panel conversation (the floating ball while a run started here goes on). */
        const val EXTRA_SESSION = "session"

        /** The conversation last used in the panel (a run started there reopens in the panel, not the app). */
        fun panelSession(context: Context): String? = PanelSession.last(context)
    }
}
