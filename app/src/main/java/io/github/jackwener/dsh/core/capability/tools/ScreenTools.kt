package io.github.jackwener.dsh.core.capability.tools

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
import android.content.Context
import io.github.jackwener.dsh.core.capability.CaptureArea
import io.github.jackwener.dsh.core.capability.CaptureMap
import io.github.jackwener.dsh.core.capability.ScreenDecision
import io.github.jackwener.dsh.core.engine.EngineCalls
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.capability.optionalDiveHint
import io.github.jackwener.dsh.core.capability.ActionOutcome
import io.github.jackwener.dsh.core.capability.AgentScreen
import io.github.jackwener.dsh.core.capability.BackgroundIme
import io.github.jackwener.dsh.core.capability.AppExperience
import io.github.jackwener.dsh.core.capability.AppNotes
import io.github.jackwener.dsh.core.capability.HostDisplay
import io.github.jackwener.dsh.core.capability.AppKnowledge
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.DiveWait
import io.github.jackwener.dsh.core.capability.DiveMode
import io.github.jackwener.dsh.core.capability.DiveRoute
import io.github.jackwener.dsh.core.capability.LockState
import io.github.jackwener.dsh.core.capability.NavigationSample
import io.github.jackwener.dsh.core.capability.ExperienceMethod
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.service.TeachingSteps
import io.github.jackwener.dsh.core.capability.SugarDive
import io.github.jackwener.dsh.core.capability.Frame
import io.github.jackwener.dsh.core.capability.InvalidArgsException
import io.github.jackwener.dsh.core.capability.InputTarget
import io.github.jackwener.dsh.core.capability.inputTarget
import io.github.jackwener.dsh.core.capability.canWriteText
import io.github.jackwener.dsh.core.capability.LimitNotice
import io.github.jackwener.dsh.core.capability.OcrLine
import io.github.jackwener.dsh.core.capability.PermissionMissingException
import io.github.jackwener.dsh.core.capability.SchemaBuilder
import io.github.jackwener.dsh.core.capability.ScreenDiff
import io.github.jackwener.dsh.core.capability.ScreenOcr
import io.github.jackwener.dsh.core.capability.ScreenTarget
import io.github.jackwener.dsh.core.capability.StableIds
import io.github.jackwener.dsh.core.capability.TextInput
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.capability.bool
import io.github.jackwener.dsh.core.capability.int
import io.github.jackwener.dsh.core.capability.reqStr
import io.github.jackwener.dsh.core.capability.str
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.privacy.PrivacyRepository
import io.github.jackwener.dsh.core.platform.DeviceShell
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.TakeoverAnswer
import io.github.jackwener.dsh.service.DshAccessibilityService
import io.github.jackwener.dsh.service.DiveMark
import io.github.jackwener.dsh.service.DshInputMethodService
import io.github.jackwener.dsh.core.capability.HostProfiles
import io.github.jackwener.dsh.core.capability.screenRegions
import io.github.jackwener.dsh.service.ScreenSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

internal fun ScreenSnapshot.changedSince(before: Frame) = packageName != null &&
    (packageName != before.packageName || windowId != before.windowId || !SugarDive.sameElements(before.elements, elements))

/**
 * Reading and operating a screen through the accessibility service (Shizuku `input` as fallback):
 * the conversation's agent screen by default (AgentScreen), or the user's screen when explicitly requested. Element ids
 * are stable across reads, reads after an action only send what changed, and every action reports
 * its measured effect (docs/AGENT-SCREEN-V2.md §3).
 */
@Singleton
class ScreenTools @Inject constructor(
    @ApplicationContext private val context: Context,
    private val shizuku: DeviceShell,
    private val textInput: TextInput,
    private val sessions: dagger.Lazy<SessionStore>,
    private val agent: AgentScreen,
    private val ocr: ScreenOcr,
    private val knowledge: AppKnowledge,
    private val experience: AppExperience,
    private val lock: LockState,
    private val settings: SettingsRepository,
) : ToolSet {
    /** What the model has seen of one screen of one conversation. */
    private class FieldTap(val turn: Any?, val owner: BackgroundIme.Owner, val point: Point)
    private class View {
        @Volatile var fieldTap: FieldTap? = null
        val ids = StableIds()
        @Volatile var editor: AppNotes.Note? = null
        @Volatile var capture: CaptureMap? = null
        @Volatile var preview: Bitmap? = null
        /** The last read sent to the model: the base of the next diff. */
        @Volatile var shown: Frame? = null
        @Volatile var reads = 0
        @Volatile var ocr: List<OcrLine> = emptyList()
        @Volatile var complete = false
        @Volatile var lastPackage: String? = null
        @Volatile var lastTurn: Any? = null
        @Volatile var lastHints: Any? = null
        @Volatile var previewTurn: Any? = null
    }
    private val nextFrame = java.util.concurrent.atomic.AtomicLong()
    private val views = ConcurrentHashMap<String, View>()
    private fun view(call: CallContext, d: Int) = views.getOrPut("${call.sessionId.substringBefore('/')}|$d") { View() }

    /** A live snapshot with stable ids assigned. */
    private class Read(val snap: ScreenSnapshot, val frame: Frame)

    private fun svc() = DshAccessibilityService.instance ?: throw PermissionMissingException("Accessibility service (SugarDot screen control)")

    private fun read(call: CallContext, d: Int): Read = observed(call, svc().snapshot(d))

    private fun observed(call: CallContext, snap: ScreenSnapshot) = Read(snap,
        view(call, snap.displayId).ids.assign(snap.packageName, snap.elements, snap.windowId))

    /** Requested explicitly by app_launch. No screenshots, OCR, automatic permission prompts
     * or fallback to a different display. A partial preview is never a complete diff base. */
    internal suspend fun launchPreview(call: CallContext, pkg: String, main: Boolean): String? {
        val service = DshAccessibilityService.instance ?: return null
        val d = if (main) Display.DEFAULT_DISPLAY else agent.current(call.sessionId) ?: return null
        if (!main && (agent.userTookOver(call.sessionId) || agent.showsProtected(d))) return null
        val snap = service.launchSnapshot(d, pkg) ?: return null
        val v = view(call, d)
        val frame = observed(call, snap).frame
        val labelled = frame.elements.mapIndexed { i, e ->
            if (e.readable && "click" !in e.flags && !e.editable) {
                val parent = clickable(snap.nodes[i])
                if (parent != null && parent.isEnabled && !parent.canWriteText && !parent.isPassword)
                    e.copy(flags = e.flags + "click") else e
            } else e
        }
        val lines = SugarDive.preview(Frame(frame.seq, frame.packageName, labelled, frame.ids, frame.windowId))
        if (lines.isEmpty() || !main && (agent.current(call.sessionId) != d || agent.userTookOver(call.sessionId)) ||
            service.launchPackage(d) != pkg) return null
        v.editor = null
        v.shown = frame
        v.ocr = emptyList()
        v.complete = false
        v.previewTurn = knowledge.turnToken(call.sessionId)
        val hints = optionalDiveHint { knowledge.previewHints(call.sessionId, pkg) }
        return header(frame, ScreenTarget(d, !main), ++v.reads) + "\nVisible controls (partial):\n" + lines +
            (hints?.let { "\n\n$it" } ?: "")
    }

    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = n
        repeat(6) {
            val node = cur ?: return null
            if (node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) return node
            cur = node.parent
        }
        return null
    }

    private suspend fun settle() = delay(400)

    private fun metrics(displayId: Int): DisplayMetrics = DisplayMetrics().also { m ->
        val dm = context.getSystemService(DisplayManager::class.java)
        val d = dm.getDisplay(displayId) ?: stale()
        @Suppress("DEPRECATION") d.getRealMetrics(m)
    }

    private fun stale(): Nothing = throw InvalidArgsException("Screen changed. Read or capture again.", "stale_target")

    private fun rotation(d: Int) = context.getSystemService(DisplayManager::class.java).getDisplay(d)?.rotation ?: stale()

    private suspend fun point(call: CallContext, d: Int, args: JsonObject, page: Frame, suffix: String = "",
                              onVerified: ((Bitmap) -> Unit)? = null): Point {
        val x = args.int("x$suffix") ?: throw InvalidArgsException("missing x$suffix")
        val y = args.int("y$suffix") ?: throw InvalidArgsException("missing y$suffix")
        val m = metrics(d)
        if ("frameId" in args) {
            val map = view(call, d).capture ?: stale()
            val verify = suffix != "2" && page.readableCount < ScreenOcr.SPARSE
            if (!map.current(args.reqStr("frameId"), SystemClock.elapsedRealtime(), d, rotation(d),
                    m.widthPixels, m.heightPixels, page, recheckRegion = verify && suffix.isEmpty()) ||
                map.regions != screenRegions(d, page.windowId, m.widthPixels, m.heightPixels)) stale()
            val (px, py) = map.point(x, y)
            if (verify) {
                val old = view(call, d).preview ?: stale()
                val fresh = screenshot(ScreenTarget(d, d != Display.DEFAULT_DISPLAY)) ?: stale()
                if (fresh.width != m.widthPixels || fresh.height != m.heightPixels || rotation(d) != map.rotation) stale()
                val now = Bitmap.createScaledBitmap(fresh, old.width, old.height, true)
                if (!sameRegion(old, now, px / 8, py / 8) || !sameRegion(old, now, old.width / 2, old.height / 12)) stale()
                onVerified?.invoke(fresh)
            }
            return Point(px, py)
        }
        if (x !in 0 until m.widthPixels || y !in 0 until m.heightPixels) throw InvalidArgsException("Point outside display")
        return Point(x, y)
    }

    private fun where(t: ScreenTarget) = if (t.agent) "agent screen" else "user's screen"

    private val hostProfiles by lazy { HostProfiles(context) }

    private fun header(f: Frame, t: ScreenTarget, g: Int) = metrics(t.displayId).let {
        val w = it.widthPixels
        val h = it.heightPixels
        val main = if (t.agent || t.displayId != 0) null else hostProfiles.profile()
        val layout = main?.takeIf { p -> p.screen.width == w && p.screen.height == h }
        "App: ${f.packageName} · read #$g · ${where(t)} ${w}x${h} px" +
            (layout?.let { p -> " · ${p.screen.dpi} dpi · ${p.screen.angle}°${p.calibration}" }.orEmpty()) +
            screenRegions(t.displayId, f.windowId, w, h)
    }

    private fun body(f: Frame, max: Int): String {
        val text = f.render().ifBlank { return "(no readable elements; try screen_capture, or screen_read with ocr: true)" }
        if (text.length <= max) return text
        val cut = text.lastIndexOf('\n', max).takeIf { it > 0 } ?: max
        val hidden = text.substring(cut).count { it == '\n' }
        return text.substring(0, cut) + "\n…(truncated: $hidden more elements; use screen_scroll or screen_read for the full list)"
    }

    /**
     * Sends [r] in full and makes it the base of the next diff. Adds recognized text when the tree
     * has too little ([forceOcr]: always), and app knowledge the first time the conversation is in an app.
     */
    private suspend fun full(call: CallContext, t: ScreenTarget, r: Read, max: Int, forceOcr: Boolean,
                             onImage: ((ToolResult) -> Unit)? = null): String {
        val v = view(call, t.displayId)
        val g = ++v.reads
        val rendered = body(r.frame, max)
        v.shown = r.frame
        v.previewTurn = null
        v.complete = r.frame.windowId != null && !rendered.contains("…(truncated:")
        return "${header(r.frame, t, g)}\n$rendered" + ocrSection(call, t, r.frame, v, forceOcr, onImage) + visit(call, t, r.frame)
    }

    /** Text recognition fallback (§3.3); also resets the `t` ids when not run. */
    private suspend fun ocrSection(call: CallContext, t: ScreenTarget, f: Frame, v: View, force: Boolean,
                                   onImage: ((ToolResult) -> Unit)?): String {
        v.editor = null
        val recognize = force || f.readableCount < ScreenOcr.SPARSE
        v.ocr = emptyList()
        if (!recognize && (f.elements.any { it.editable } || f.packageName?.let(experience::hasEditor) != true)) return ""
        val at = SystemClock.elapsedRealtime()
        val orientation = if (onImage != null) optionalDiveHint { rotation(t.displayId) } else null
        val bmp = screenshot(t)
        if (bmp == null) { v.ocr = emptyList(); return if (force) "\n(text recognition unavailable: no screenshot of this screen)" else "" }
        if (isBlank(bmp)) { v.ocr = emptyList(); return if (force) "\n(text recognition skipped: the page is protected)" else "" }
        v.editor = optionalDiveHint { savedEditor(call, t, f, bmp) }
        val hint = if (v.editor != null) "\n[input] Saved empty field candidate. Use screen_type(node=\"input\") if relevant." else ""
        if (!recognize) return hint
        val lines = runCatching { ocr.read(bmp) }.getOrElse { v.ocr = emptyList(); return "\n(text recognition failed)$hint" }
        v.ocr = lines
        if (onImage != null && orientation != null && !lock.isLocked && f.windowId != null &&
            !io.github.jackwener.dsh.feature.settings.KeychainWindow.active &&
            (!t.agent || agent.current(call.sessionId) == t.displayId && !agent.userTookOver(call.sessionId))) {
            optionalDiveHint { imageResult(call, t, f, bmp, at, orientation, JsonObject(emptyMap()), lines) }?.let(onImage)
        }
        val text = if (lines.isEmpty()) "\n-- text recognized from the screenshot: none --"
            else "\n-- text recognized from the screenshot (tap with node \"t<n>\") --\n" + ScreenOcr.render(lines)
        return text + hint
    }

    private fun editorLayout(t: ScreenTarget, f: Frame, bmp: Bitmap): String? {
        val d = t.displayId
        val m = metrics(d)
        if (bmp.width != m.widthPixels || bmp.height != m.heightPixels || f.windowId == null) return null
        val screen = HostDisplay(bmp.width, bmp.height, m.densityDpi, rotation(d))
        return (if (t.agent) "agent:" else "main:") + screen.key + screenRegions(d, f.windowId, bmp.width, bmp.height)
    }

    private fun savedEditor(call: CallContext, t: ScreenTarget, f: Frame, bmp: Bitmap): AppNotes.Note? {
        if (!call.viaEngine || call.unattended || '/' in call.sessionId ||
            f.elements.any { it.editable } || Build.VERSION.SDK_INT < 34) return null
        val layout = editorLayout(t, f, bmp) ?: return null
        return experience.savedEditor(f.packageName ?: return null, layout, DshInputMethodService.currentId(context)) { spot ->
            editorShape(bmp, spot.x, spot.y) == spot.shape
        }
    }

    /** First time in an app: its usage knowledge, if any. The agent screen also mutes apps that arrive on it. */
    private suspend fun visit(call: CallContext, t: ScreenTarget, f: Frame): String {
        val v = view(call, t.displayId)
        val pkg = f.packageName ?: return ""
        val hints = knowledge.hintToken(call.sessionId)
        if (v.shown === f) v.lastTurn = knowledge.turnToken(call.sessionId)
        val enteredApp = pkg != v.lastPackage
        if (!enteredApp && hints === v.lastHints) return ""
        v.lastPackage = pkg
        v.lastHints = hints
        if (enteredApp && t.agent) agent.mute(call.sessionId, pkg)
        return optionalDiveHint { knowledge.firstVisitNotice(call.sessionId, pkg) }?.let { "\n\n$it" } ?: ""
    }

    private suspend fun imageResult(call: CallContext, t: ScreenTarget, page: Frame, bmp: Bitmap, at: Long,
                                    orientation: Int, args: JsonObject, recognized: List<OcrLine>? = null): ToolResult {
        val d = t.displayId
        val protected = if (PrivacyRepository.screenMaskingEnabled(context)) {
            val detected = recognized ?: try { ocr.read(bmp) }
            catch (failure: CancellationException) { throw failure }
            catch (failure: Exception) {
                throw IllegalStateException("Local privacy scan failed; screenshot was not shared", failure)
            }
            PrivacyRepository.maskScreen(context, bmp, detected)
        } else bmp
        val keys = listOf("x", "y", "width", "height")
        val area = if (keys.none { it in args }) CaptureArea(0, 0, protected.width, protected.height) else {
            val (x, y, w, h) = keys.map { args.int(it) ?: throw InvalidArgsException("Give x,y,width,height together as integers") }
            CaptureArea(x, y, w, h).checkBounds(protected.width, protected.height)
        }
        val part = Bitmap.createBitmap(protected, area.x, area.y, area.width, area.height)
        val img = try { Images.encode(part) } finally { if (part !== protected) part.recycle() }
        val m = metrics(d)
        if (orientation != rotation(d) || m.widthPixels != bmp.width || m.heightPixels != bmp.height) stale()
        val token = "f" + nextFrame.incrementAndGet()
        view(call, d).preview = Bitmap.createScaledBitmap(
            protected, maxOf(1, bmp.width / 8), maxOf(1, bmp.height / 8), true)
        val regions = screenRegions(d, page.windowId, bmp.width, bmp.height)
        view(call, d).capture = CaptureMap(token, at, d, orientation, bmp.width, bmp.height, area, img.width, img.height, page, regions)
        val caption = "image ${img.width}x${img.height} (${where(t)}, display=$d, window=${page.windowId}, " +
            "${bmp.width}x${bmp.height}, ${orientation * 90}°, crop=${area.x},${area.y},${area.width},${area.height}$regions). " +
            "Use frameId=$token with image pixels. No extra offset."
        val hint = if (t.agent || d != 0) "" else
            hostProfiles.profile()?.captureHint(protected.width, protected.height).orEmpty()
        return ToolResult.image(Images.MIME, Base64.encodeToString(img.bytes, Base64.NO_WRAP), caption + hint)
    }

    private suspend fun screenshot(t: ScreenTarget, maxWidth: Int = 0): Bitmap? =
        if (t.agent) agent.frame(t.displayId, maxWidth)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        else DshAccessibilityService.instance?.let { capture(it, t.displayId).bitmap }

    /** Retry only the observation, never the gesture. */
    private suspend fun capture(a11y: DshAccessibilityService, d: Int): DshAccessibilityService.Capture {
        val shot = a11y.capture(d)
        if (shot.bitmap != null || shot.errorCode != ERROR_INTERVAL_TOO_SHORT) return shot
        delay(350)
        val retry = a11y.capture(d)
        if (retry.bitmap != null || retry.errorCode != ERROR_INTERVAL_TOO_SHORT) return retry
        delay(750)
        return a11y.capture(d)
    }

    /**
     * The read after an action: effects (no change, rate-limit message, another app, an app pulled
     * back from the user's screen), then only the differences from the read the model last saw,
     * unless the page changed.
     */
    private suspend fun after(call: CallContext, t: ScreenTarget, before: Frame?, done: String,
                              watch: AgentScreen.Watch? = null, scrolling: Boolean = false, navigationLabel: String? = null,
                              tap: Point? = null, verifiedInput: Boolean = false, intermediate: ((Frame) -> Unit)? = null): ToolResult {
        val service = DshAccessibilityService.instance
        val early = if (service == null || before == null) {
            settle()
            null
        } else if (before.readableCount < ScreenOcr.SPARSE && !verifiedInput) {
            DiveWait(service.diveSignals).waitForImage(scrolling)
            null
        } else {
            DiveWait(service.diveSignals).settled(scrolling, {
                service.snapshot(t.displayId)
            }, { sample ->
                sample.packageName != null && (verifiedInput || sample.elements.any { !it.system && it.readable }) &&
                    (verifiedInput || sample.packageName != before.packageName || sample.windowId != before.windowId ||
                        !SugarDive.sameElements(before.elements, sample.elements))
            }, { a, b ->
                a.packageName == b.packageName && a.windowId == b.windowId && SugarDive.sameElements(a.elements, b.elements)
            })
        }
        EngineCalls.ensureCallActive()
        val spill = agent.pullBack(call.sessionId, watch)
        if (t.agent && (agent.userTookOver(call.sessionId) || agent.current(call.sessionId) != t.displayId))
            return ToolResult.text("$done\nThe background screen changed hands. Stop and verify the outcome; do not repeat the action.")
        if (t.agent && agent.showsProtected(t.displayId)) return protectedScreen(call, t, "screen")
        if (DshAccessibilityService.instance == null) return ToolResult.text(done)
        if (io.github.jackwener.dsh.feature.settings.KeychainWindow.active) return ToolResult.text(done)
        val r = if (early != null && spill == null && DshAccessibilityService.instance === service)
            observed(call, early) else read(call, t.displayId)
        val v = view(call, t.displayId)
        if (intermediate != null && before != null) {
            // No model saw this page. Do not start OCR or compute a diff against it at the next step.
            v.shown = null
            v.complete = false
            v.ocr = emptyList()
            intermediate(r.frame)
            val effect = if (SugarDive.samePage(before, r.frame)) ActionOutcome.NoEffect else ActionOutcome.Effective
            return ToolResult.text(done).withOutcome(effect, r.frame.fingerprint)
                .withNavigation(if (spill == null) DiveRoute.sample(before, r.frame, t.displayId, navigationLabel) else null)
        }
        // A custom-drawn screen has (almost) no tree: whether it changed is judged by its recognized text.
        val sparse = r.frame.readableCount < ScreenOcr.SPARSE
        val textBefore = v.ocr.map { it.text }
        val shown = v.shown
        // Diffs leave out the status bar and shade: when the shade opened or closed, the full read shows it.
        val shade = before != null && before.systemUiChanged(r.frame)
        val screen = if (shown != null && v.complete && !sparse && !shade && !shown.systemUiChanged(r.frame)) {
            val diff = ScreenDiff.of(shown, r.frame)
            val delta = if (diff.pageChanged) null else diff.render(shown, r.frame).trimEnd()
            if (delta == null || delta.length > 6000 ||
                (delta.length > 400 && delta.length >= r.frame.render().length)) null
            else {
                val g = ++v.reads
                v.editor = null
                v.shown = r.frame
                val stale = if (v.ocr.isNotEmpty()) "\nText ids (t…) from earlier reads are no longer valid; use screen_read with ocr: true for new ones." else ""
                v.ocr = emptyList()
                (if (diff.empty) "Screen unchanged since read #${g - 1} (read #$g)."
                else "Screen now (read #$g) — changes since read #${g - 1}; everything else is unchanged:\n" + delta) +
                    stale + visit(call, t, r.frame)
            }
        } else null
        var image: ToolResult? = null
        val screenText = screen ?: "Screen now — " + full(call, t, r, 6000, forceOcr = false,
            onImage = if (sparse && call.actionImage && spill == null) { result -> image = result } else null)
        val noEffect = !verifiedInput && before != null && SugarDive.samePage(before, r.frame) && spill == null &&
            (!sparse || (textBefore.isNotEmpty() && textBefore == v.ocr.map { it.text }))
        val inputHint = if (tap != null && Build.VERSION.SDK_INT >= 34 && spill == null &&
            before?.windowId != null && before.packageName != null && before.windowId == r.frame.windowId &&
            before.packageName == r.frame.packageName && r.snap.nodes.none { it.canWriteText || it.isPassword }) {
            val owner = BackgroundIme.Owner(t.displayId, before.windowId, before.packageName)
            v.fieldTap = FieldTap(experience.tracker.token(call.sessionId), owner, tap)
            if (BackgroundIme.connected(svc(), owner) != null) "Editor connected. Use screen_type(text=…) here without another tap."
            else "If this is a text field, use screen_type(text=…) here even with the keyboard hidden."
        } else null
        val effects = buildList {
            inputHint?.let(::add)
            if (noEffect) add("Effect: nothing changed on screen.")
            LimitNotice.find(before, r.frame)?.let {
                add("Effect: the app says \"$it\" — it is limiting these actions. Stop repeating them and tell the user.")
            }
            if (before != null && r.frame.packageName != before.packageName && r.frame.packageName != null)
                add("Effect: switched to ${agent.label(r.frame.packageName)} (${r.frame.packageName}).")
            spill?.let(::add)
        }
        val message = (listOf(done) + effects + screenText).joinToString("\n")
        return (image?.prependText(message) ?: ToolResult.text(message))
            .withOutcome(if (noEffect) ActionOutcome.NoEffect else ActionOutcome.Effective, r.frame.fingerprint)
            .withNavigation(if (before != null && spill == null) DiveRoute.sample(before, r.frame, t.displayId, navigationLabel) else null)
    }

    internal companion object {
        // A coarse signature of the input row, without retaining its pixels or text.
        fun editorShape(bmp: Bitmap, x: Int, y: Int): Long? {
            if (x !in 0 until bmp.width || y !in 0 until bmp.height) return null
            var hash = 17L
            var min = 255
            var max = 0
            for (row in -6..6) for (column in 0 until 48) {
                val px = bmp.getPixel((2 * column + 1) * bmp.width / 96,
                    (y + row * bmp.width / 64).coerceIn(0, bmp.height - 1))
                val gray = ((px shr 16 and 255) + (px shr 8 and 255) + (px and 255)) / 3
                min = minOf(min, gray)
                max = maxOf(max, gray)
                hash = 31 * hash + gray / 32
            }
            return hash.takeIf { max - min >= 24 }
        }

        // Compare the neighborhood of a tap, ignoring small differences such as a blinking caret.
        fun sameRegion(old: Bitmap, now: Bitmap, x: Int, y: Int): Boolean {
            var changed = 0
            var count = 0
            for (j in maxOf(0, y - 8)..minOf(old.height - 1, y + 8)) {
                for (i in maxOf(0, x - 12)..minOf(old.width - 1, x + 12)) {
                    val a = old.getPixel(i, j)
                    val b = now.getPixel(i, j)
                    count++
                    if (kotlin.math.abs((a and 255) - (b and 255)) +
                        kotlin.math.abs((a shr 8 and 255) - (b shr 8 and 255)) +
                        kotlin.math.abs((a shr 16 and 255) - (b shr 16 and 255)) > 96) changed++
                }
            }
            return changed * 12 <= count
        }

        const val ERROR_INTERVAL_TOO_SHORT = 3 // AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
        const val ERROR_SECURE_WINDOW = 6 /* AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW (API 34) */
        const val KINDS = "login, captcha, payment, secure_page, choose, other"
        fun screenshotError(code: Int?) = when (code) {
            null -> "screenshots need Android 11+"
            1 -> "internal error"; 2 -> "accessibility screenshots are not enabled for SugarDot (re-enable the SugarDot accessibility service)"
            ERROR_INTERVAL_TOO_SHORT -> "called too often; wait a second"
            4 -> "invalid display"; 5 -> "invalid window"
            else -> "error code $code"
        }

        /**
         * Before Android 14 a FLAG_SECURE window is captured as pure black. Dark UIs are near-black but not
         * uniformly zero, so require every sample on a fine grid to be (almost) exactly black.
         */
        fun isBlank(bmp: Bitmap): Boolean {
            for (y in 0 until 32) for (x in 0 until 32) {
                val p = bmp.getPixel(x * (bmp.width - 1) / 31, y * (bmp.height - 1) / 31)
                if ((p shr 16 and 0xff) + (p shr 8 and 0xff) + (p and 0xff) > 6) return false
            }
            return true
        }
    }

    /** A protected (FLAG_SECURE) page cannot be seen, so it is not operated blind: it goes to the user. */
    private suspend fun protectedScreen(call: CallContext, t: ScreenTarget, toolName: String): ToolResult {
        val pkg = DshAccessibilityService.instance?.snapshot(t.displayId)?.packageName ?: "this app"
        return takeover(call, t, toolName, "${agent.label(pkg)} 的当前页面无法取得可用画面，可能受系统保护。请在手机上完成这一步。", "secure_page",
            "No usable preview of $pkg; its screen may be protected")
    }

    /**
     * Hands a step to the user (§2): card 我来处理 / 跳过; 我来处理 moves the agent screen's top task to
     * the user's screen (a step on the user's screen [t] is already in front of them); then 处理好了
     * (moved back, read again) / 我自己做完了 / 不做了. The agent screen is kept while the card waits;
     * a card that times out leaves the app with the user.
     */
    private suspend fun takeover(call: CallContext, t: ScreenTarget, toolName: String, reason: String, kind: String, why: String = "This step needs the user"): ToolResult {
        t.off?.let { return ToolResult.error("agent_display_off", it) }
        val sid = call.sessionId
        if (call.unattended || sid.isEmpty()) return ToolResult.error("needs_user",
            "$why ($reason). Automations cannot hand steps to the user; stop and report this.")
        val answer = agent.holding(sid) {
            try {
                call.waitFor("handle it on the phone") {
                    sessions.get().requestTakeover(sid, toolName, reason, kind) { t.agent && agent.handToUser(sid) != null }
                }
            } catch (e: CancellationException) {
                agent.leaveWithUser(sid)
                throw e
            }
        }
        return when (answer) {
            TakeoverAnswer.Skip, TakeoverAnswer.Start -> ToolResult.text("$why; the user skipped it (did not do it). Continue without it if you can; otherwise stop and summarize.")
            TakeoverAnswer.Abort -> { agent.leaveWithUser(sid); ToolResult.error("user_declined", "$why; the user chose not to do it. End this step and summarize.") }
            TakeoverAnswer.DoneByUser -> { agent.leaveWithUser(sid); ToolResult.text("$why; the user finished the task themselves on their screen. " +
                "Do not operate any more: only read the screen (screen: \"main\") to verify, then report.") }
            TakeoverAnswer.Handled -> {
                val back = agent.takeBack(sid)
                val now = agent.target(sid, if (t.agent) null else "main")
                settle()
                val screen = DshAccessibilityService.instance?.takeIf { now.off == null }?.let { "\nScreen now — ${full(call, now, read(call, now.displayId), 6000, forceOcr = false)}" } ?: ""
                ToolResult.text("$why; the user handled it and tapped 处理好了." + (if (back) " The app is back on the agent screen." else "") +
                    " Continue from the screen below; do not ask them to repeat it.$screen")
            }
        }
    }

    private fun unconfirmed(method: String) = ToolResult.error("input_unconfirmed",
        "Could not verify the entire field ($method). Do not submit or retry. Check the draft.")

    private suspend fun shellKey(code: Int, d: Int): Boolean = shizuku.available() && shizuku.exec("input -d $d keyevent $code").code == 0

    private suspend fun touch(call: CallContext, t: ScreenTarget, x: Int, y: Int,
                              toX: Int = x, toY: Int = y, duration: Int = 0): Boolean {
        EngineCalls.ensureCallActive()
        if (t.agent) {
            val d = t.displayId
            return agent.gesture(call.sessionId, d, x, y, toX, toY, duration)
        }
        return if (duration == 0) svc().tap(x.toFloat(), y.toFloat(), 60, t.displayId)
            else svc().swipe(x.toFloat(), y.toFloat(), toX.toFloat(), toY.toFloat(), duration.toLong(), t.displayId)
    }

    private class Hit(val node: AccessibilityNodeInfo?, val x: Int, val y: Int, val label: String?, val note: String? = null)

    /** Resolves `node` (e…, t…, or a bare number) / `text` against the fresh read [r]. Null when neither was given. */
    private suspend fun locate(call: CallContext, d: Int, args: JsonObject, r: Read): Hit? {
        // A sparse accessibility tree can stay identical during a scroll. Require a unique, stable OCR match.
        suspend fun verifiedLine(line: OcrLine): Hit {
            val screen = ScreenTarget(d, d != Display.DEFAULT_DISPLAY)
            val m = metrics(d)
            suspend fun sample(): OcrLine {
                val image = screenshot(screen) ?: stale()
                if (image.width != m.widthPixels || image.height != m.heightPixels || isBlank(image)) stale()
                return ocr.read(image).singleOrNull { it.text == line.text } ?: stale()
            }
            if (view(call, d).ocr.count { it.text == line.text } != 1) stale()
            var prior = line
            repeat(3) {
                val now = sample()
                if (kotlin.math.abs(now.x - prior.x) <= 8 && kotlin.math.abs(now.y - prior.y) <= 8) {
                    if (!SugarDive.samePage(r.frame, read(call, d).frame)) stale()
                    return Hit(null, now.x, now.y, now.text)
                }
                prior = now
                delay(90)
            }
            stale()
        }

        fun currentOcr(): List<OcrLine> {
            val v = view(call, d)
            // verifiedLine always locates the unique label in a fresh image before dispatch.
            if (v.ocr.isNotEmpty() && v.shown?.let { SugarDive.samePage(it, r.frame) } != true)
                throw InvalidArgsException("Recognized text is stale. Read the current screen again before acting.", "stale_target")
            return v.ocr
        }
        args.str("node")?.takeIf { it.isNotBlank() }?.let { raw ->
            val id = StableIds.normalize(raw)
            val v = view(call, d)
            if (id.startsWith("t")) {
                val line = id.drop(1).toIntOrNull()?.let { currentOcr().getOrNull(it - 1) }
                    ?: throw InvalidArgsException("Unknown text id $raw; call screen_read again (text ids come from text recognition)", "stale_target")
                return verifiedLine(line)
            }
            return when (val l = v.ids.resolve(id, r.frame)) {
                is StableIds.Lookup.Found -> hit(r, l.index, null)
                is StableIds.Lookup.Relocated -> hit(r, l.index, "$id was gone; used the matching element now listed as ${l.newId}.")
                StableIds.Lookup.Gone -> throw InvalidArgsException("Element $id is no longer on screen (it changed or disappeared); call screen_read and use a current id.", "stale_target")
                StableIds.Lookup.Unknown -> throw InvalidArgsException("Unknown element id $raw; call screen_read first.", "stale_target")
            }
        }
        val text = args.str("text")?.takeIf { it.isNotBlank() } ?: return null
        val els = r.frame.elements
        val targets = SugarDive.candidates(els, text) { i ->
            val node = r.snap.nodes[i]
            clickable(node) ?: node
        }
        if (targets.size > 1) {
            val ids = targets.take(6).joinToString { r.frame.ids[it] }
            throw InvalidArgsException("Ambiguous label ($ids). Nothing tapped. Identify the correct row and use its node id.", "ambiguous_target")
        }
        targets.singleOrNull()?.let { return hit(r, it, null) }
        val recognized = currentOcr()
        val lines = recognized.filter { it.text == text }.ifEmpty { recognized.filter { it.text.contains(text, ignoreCase = true) } }
        if (lines.size > 1) throw InvalidArgsException("Ambiguous recognized text. Nothing tapped. Verify the row and use its text id.", "ambiguous_target")
        val line = lines.singleOrNull()
            ?: throw InvalidArgsException("No element with text '$text'; call screen_read", "target_missing")
        return verifiedLine(line)
    }

    private fun hit(r: Read, i: Int, note: String?): Hit {
        val e = r.frame.elements[i]
        return Hit(r.snap.nodes[i], e.x, e.y, e.label, note)
    }

    /** Every screen tool takes `screen`; acting on the agent screen stops while the user has taken it over. */
    private abstract inner class ScreenTool(name: String, risk: Risk, needsUnlock: Boolean, description: String, schema: SchemaBuilder.() -> Unit) :
        Tool(name, ToolGroup.Screen, risk, needsUnlock, description, {
            schema()
            screen()
        }) {
        abstract suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult

        override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
            if (io.github.jackwener.dsh.feature.settings.KeychainWindow.active)
                return ToolResult.error("secure_page", "Private keychain is open. Wait for the user to close it.")
            val t = agent.target(call.sessionId, args.str("screen"))
            t.off?.let { return ToolResult.error("agent_display_off", it) }
            if (t.agent && risk != Risk.read && agent.userTookOver(call.sessionId)) return ToolResult.error("user_took_over",
                "The user took the app over from the agent screen and is using it on their own screen. Do not operate it; wait for their message or ask them.")
            if (t.agent && risk != Risk.read && agent.showsProtected(t.displayId))
                return ToolResult.error("screen_not_visible", "The background screen is black or protected. Nothing was changed. Ask the user to handle the step; do not act blind.")
            val r = agent.operating(call.sessionId, t.route, risk != Risk.read) {
                if (risk != Risk.read && name != "screen_type") view(call, t.displayId).fieldTap = null
                val v = view(call, t.displayId)
                val previous = v.capture
                try {
                    run(args, call, t)
                } catch (e: InvalidArgsException) {
                    if (name != "screen_tap" || e.code !in setOf("stale_target", "ambiguous_target", "target_missing")) throw e
                    val current = optionalDiveHint {
                        if (lock.isLocked || io.github.jackwener.dsh.feature.settings.KeychainWindow.active ||
                            t.agent && (agent.userTookOver(call.sessionId) || agent.current(call.sessionId) != t.displayId ||
                                agent.showsProtected(t.displayId))) return@optionalDiveHint null
                        full(call, t, read(call, t.displayId), 3000, false)
                    } ?: throw e
                    ToolResult.error(e.code, "No tap performed. Use this fresh screen:\n$current")
                } finally {
                    if (risk != Risk.read && v.capture === previous) { v.capture = null; v.preview = null }
                }
            }
            return t.note?.let { r.prependText(it) } ?: r
        }
    }

    private suspend fun interrupted(t: ScreenTarget, sid: String, service: DshAccessibilityService, token: Any,
                                stop: (String, String) -> ToolResult): ToolResult? {
        val display = t.displayId
        EngineCalls.ensureCallActive()
        val policy = settings.current()
        return when {
            ToolGroup.Screen !in policy.enabledGroups || sessions.get().notebookPrompt(sid) == null ||
                !sessions.get().allowsDeviceMutation(sid) -> stop("Screen control permission changed.", "not_authorized")
            lock.isLocked -> stop("Phone locked.", "device_locked_timeout")
            io.github.jackwener.dsh.feature.settings.KeychainWindow.active -> stop("Private window open.", "secure_page")
            DshAccessibilityService.instance !== service -> stop("Screen service changed.", "screen_not_visible")
            t.agent && agent.userTookOver(sid) -> stop("User took over.", "user_took_over")
            t.agent && (!policy.agentScreen || agent.current(sid) != display || agent.showsProtected(display)) ->
                stop("Background screen unavailable.", "screen_not_visible")
            knowledge.turnToken(sid) !== token -> stop("User request changed.", "request_changed")
            else -> null
        }
    }

    private suspend fun review(call: CallContext, t: ScreenTarget, tool: String, reason: String): ToolResult? {
        val sid = call.sessionId
        val token = knowledge.turnToken(sid)
        val service = svc()
        val approved = call.waitFor("approve $tool") {
            sessions.get().approveScreenAction(sid, call.callId, tool, reason)
        }
        if (!approved) return ToolResult.error("not_authorized", "Action declined. Do not retry.")
        return interrupted(t, sid, service, token) { message, code -> ToolResult.error(code, message) }
    }

    private suspend fun selectPoints(call: CallContext, t: ScreenTarget, args: JsonObject): ToolResult {
        val sid = call.sessionId
        val d = t.displayId
        val v = view(call, d)
        val map = v.capture ?: stale()
        val points = map.selection(args)
        val preview = v.preview ?: stale()
        val token = knowledge.turnToken(sid)
        val service = svc()
        val watch = if (t.agent) agent.watch(sid) else null
        var completed = 0
        fun stop(reason: String, code: String = "selection_stopped") = ToolResult.error(code,
            "$completed/${points.size} taps completed. $reason Inspect the draft or selection. Do not replay the batch.")
        if (!call.viaEngine || call.unattended) return stop("Use an active conversation.", "not_authorized")
        try {
            for ((x, y) in points) {
                if (completed > 0) delay(150)
                interrupted(t, sid, service, token, ::stop)?.let { return it }
                // Only the first frame needs full-resolution OCR. Keep taps in display pixels.
                val width = if (t.agent && completed > 0) map.screenWidth / 2 else map.screenWidth
                val image = screenshot(t, width) ?: return stop("Screen unavailable.")
                if (image.width != width || image.height != map.screenHeight * width / map.screenWidth || isBlank(image))
                    return stop("Display changed or protected.")
                val now = Bitmap.createScaledBitmap(image, preview.width, preview.height, true)
                if (completed > 0 && !sameRegion(preview, now, preview.width / 2, preview.height / 12))
                    return stop("Page header changed.")
                val pending = if (completed == 0) points else listOf(x to y)
                if (pending.any { (px, py) -> !sameRegion(preview, now, px / 8, py / 8) }) return stop("Target changed.")
                if (completed == 0 && ocr.read(image).any { line -> ScreenDecision.needsTapReview(line.text, null, null) &&
                        pending.any { (px, py) -> line.bounds.contains(px, py) } })
                    return stop("Use a separate action for confirmation or sending.")
                interrupted(t, sid, service, token, ::stop)?.let { return it }
                val r = observed(call, service.snapshot(d))
                val m = metrics(d)
                if (r.snap.displayId != d || v.capture !== map || !map.current(args.reqStr("frameId"),
                        SystemClock.elapsedRealtime(), d, rotation(d), m.widthPixels, m.heightPixels, r.frame, completed > 0) ||
                    map.regions != screenRegions(d, r.frame.windowId, m.widthPixels, m.heightPixels))
                    return stop("Screen or keyboard changed. Capture again.")
                for (node in r.snap.nodes) {
                    val bounds = Rect().also(node::getBoundsInScreen)
                    if (pending.none { (px, py) -> bounds.contains(px, py) }) continue
                    if (node.isPassword || !node.isEnabled || ScreenDecision.needsTapReview(node.text?.toString(),
                            node.contentDescription?.toString(), node.viewIdResourceName))
                        return stop("Selection only. Check the target and use a separate action.")
                }
                if (!touch(call, t, x, y)) return stop("Last tap unconfirmed.")
                completed++
            }
            interrupted(t, sid, service, token, ::stop)?.let { return it }
            return after(call, t, map.page, "$completed taps completed. Verify the draft or count before sending.", watch)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return stop("Could not verify the screen or last tap.")
        }
    }

    /** Execute one reviewed navigation hint on the screen already selected by the normal write tool. */
    private suspend fun followRoute(call: CallContext, t: ScreenTarget, args: JsonObject): ToolResult {
        val sid = call.sessionId
        val display = t.displayId
        val id = args.str("routeId")
        if (id.isNullOrBlank() || args.keys.any { it != "screen" && it != "routeId" } ||
            !call.viaEngine || call.unattended || sid.isBlank() || '/' in sid)
            return ToolResult.error("invalid_args", "Use one offered routeId alone in the active user conversation.")
        val token = knowledge.turnToken(sid)
        val view = view(call, display)
        val service = svc()
        var completed = 0
        var attempted = false
        fun stop(reason: String, code: String = "route_stopped") = ToolResult.error(code,
            "$completed verified navigation step(s). $reason " +
                (if (attempted) "Last click unconfirmed. " else "No additional click attempted. ") +
                (if (code == "route_stopped") "Inspect the current screen and correct the next step. Never replay the route."
                 else "Do not continue on this screen until control is available."))
        var before = view.shown?.takeIf { view.lastTurn === token || view.previewTurn === token } ?: return stop("Read this screen first.")
        val pkg = before.packageName ?: return stop("App unavailable.")
        val note = knowledge.offeredRoute(sid, token, pkg, id) ?: return stop("No matching reviewed route.")
        val labels = DiveRoute.labels(note) ?: return stop("Follow the hint manually.")
        if (before.windowId == null || !knowledge.claimRoute(sid, token, note)) return stop("Stale or already attempted.")
        suspend fun interruption() = interrupted(t, sid, service, token, ::stop)
            ?: if (knowledge.offeredRoute(sid, token, pkg, id) != note) stop("Hint changed.") else null
        for ((step, label) in labels.withIndex()) {
            interruption()?.let { return it }
            val watch = if (t.agent) agent.watch(sid) else null
            val r = observed(call, service.snapshot(display))
            if (r.snap.displayId != display || !SugarDive.samePage(before, r.frame)) return stop("Page changed.")
            val index = DiveRoute.target(r.frame.elements, label) ?: return stop("Entry missing, disabled or ambiguous.")
            val node = r.snap.nodes[index]
            if (!node.refresh() || TeachingSteps.click(node.text, node.contentDescription) != "点击「$label」" ||
                !node.isVisibleToUser || !node.isEnabled || node.isPassword || node.canWriteText || node.isCheckable ||
                node.isSelected || node.windowId != before.windowId || node.packageName?.toString() != pkg)
                return stop("Entry changed.")
            val owner = clickable(node) ?: return stop("No native navigation action.")
            if (!owner.refresh() || !owner.isVisibleToUser || !owner.isEnabled || !owner.isClickable || owner.isSelected ||
                owner.canWriteText || owner.isPassword || owner.isCheckable || owner.windowId != before.windowId ||
                owner.packageName?.toString() != pkg || ScreenDecision.takeover(owner.viewIdResourceName) != null ||
                listOfNotNull(owner.text, owner.contentDescription).any { it.isNotBlank() && it.toString() != label })
                return stop("Cannot verify the button.")
            EngineCalls.ensureCallActive()
            interruption()?.let { return it }
            attempted = true
            if (!owner.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return stop("Click not confirmed.")
            var localFrame: Frame? = null
            val capture: ((Frame) -> Unit)? = if (step == labels.lastIndex) null else { frame -> localFrame = frame }
            val result = after(call, t, r.frame, "Navigation step ${step + 1} of ${labels.size}: $label", watch,
                navigationLabel = label, intermediate = capture)
            val next = if (capture != null) localFrame else view.shown
            if (!result.ok) return result
            interruption()?.let { return it }
            if (result.outcome != ActionOutcome.Effective || result.navigation == null || next == null ||
                !DiveRoute.verified(r.frame, next, label, labels.getOrNull(step + 1)))
                return stop("Page change or destination unconfirmed.")
            attempted = false
            completed++
            before = next
            if (step == labels.lastIndex) {
                optionalDiveHint { knowledge.used(note) }
                return result.prependText("Reviewed route completed. Check the page for the user's remaining request.")
            }
        }
        return stop("No navigation performed.")
    }

    override val tools = listOf(
        object : ScreenTool("screen_mark", Risk.read, true,
            "Live Dive only. Show a touch-through guide on the main screen. Never taps. Use screen: main.", {
                string("kind", "Default circle", enum = listOf("circle", "arrow", "box", "point", "clear"))
                string("node", "Current element or OCR id")
                string("text", "Unique visible label")
                number("x", "Screenshot pixel"); number("y", "Screenshot pixel")
                string("frameId", "Required for x,y")
                bool("follow", "Wait up to 15s for a user click before the next guidance step")
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val sid = call.sessionId
                val mode = DiveMode.current(sid)
                if (mode == null || !call.viaEngine || call.unattended || t.agent || sessions.get().notebookPrompt(sid) == null)
                    return ToolResult.error("not_authorized", "Screen marks require live Dive in this conversation and screen: main.")
                val service = svc()
                val overlay = service.controlOverlay ?: stale()
                val kind = args.str("kind") ?: "circle"
                if (kind == "clear") {
                    withContext(Dispatchers.Main.immediate) { overlay.clearMark(sid) }
                    return ToolResult.text("Guide cleared.")
                }
                val token = knowledge.turnToken(sid)
                val d = t.displayId
                val current = read(call, d)
                val window = current.snap.windowId ?: stale()
                val hit = locate(call, d, args, current)
                val bounds = Rect()
                if (hit != null) {
                    if (hit.node != null) hit.node.getBoundsInScreen(bounds)
                    if (bounds.isEmpty) bounds.set(hit.x, hit.y, hit.x, hit.y)
                } else {
                    if ("frameId" !in args) throw InvalidArgsException("Give node, text or frameId with x,y.")
                    val p = point(call, d, args, current.frame)
                    bounds.set(p.x, p.y, p.x, p.y)
                }
                if (!SugarDive.samePage(current.frame, read(call, d).frame)) stale()
                val guide = withContext(Dispatchers.Main.immediate) {
                    EngineCalls.ensureCallActive()
                    if (lock.isLocked || DiveMode.current(sid) !== mode || knowledge.turnToken(sid) !== token || service.controlOverlay !== overlay ||
                        io.github.jackwener.dsh.feature.settings.KeychainWindow.active) stale()
                    DiveMark(service, sid, window, kind, bounds)
                        .also { if (!overlay.showMark(it)) stale() }
                }
                if (args.bool("follow") != true) return ToolResult.text("Guide shown. Nothing tapped.")
                return try {
                    if (guide.dismissed.await()) ToolResult.text("User clicked. The screen may have changed.")
                    else ToolResult.text("Guide dismissed without a confirmed click.")
                } finally {
                    if (!guide.dismissed.isCompleted) withContext(NonCancellable + Dispatchers.Main.immediate) {
                        if (!guide.dismissed.isCompleted) overlay.clearMark(sid)
                    }
                }
            }
        },
        object : ScreenTool("screen_read", Risk.read, true,
            "Read controls [e12], flags and pixel centers. Sparse pages add OCR IDs [t3]. Use current IDs for actions.", {
                bool("ocr", "Force text recognition")
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                if (t.agent && agent.showsProtected(t.displayId)) return protectedScreen(call, t, name)
                val r = read(call, t.displayId)
                val v = view(call, t.displayId)
                val same = v.complete && v.shown?.let { SugarDive.samePage(it, r.frame) } == true
                val textBefore = v.ocr.map { it.text }
                val text = full(call, t, r, 12000, forceOcr = args.bool("ocr") == true)
                val unchanged = same && textBefore == v.ocr.map { it.text }
                return ToolResult.text(text).withOutcome(if (unchanged) ActionOutcome.ReadUnchanged else ActionOutcome.ReadChanged, r.frame.fingerprint)
                    .withNavigation(DiveRoute.sample(r.frame, r.frame, t.displayId, null))
            }
        },
        object : ScreenTool("screen_find", Risk.read, true,
            "Find up to 8 visible nodes by label or resource ID. Use screen_read for rows or OCR.", {
            string("query", "1–80 characters", required = true)
            bool("exact", "Whole value")
        }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val query = args.reqStr("query").trim()
                if (query.length !in 1..80) throw InvalidArgsException("Give 1 to 80 characters for query.")
                if (t.agent && agent.showsProtected(t.displayId)) return protectedScreen(call, t, name)
                val r = read(call, t.displayId)
                val v = view(call, t.displayId)
                v.editor = null
                v.shown = r.frame
                v.complete = false
                v.previewTurn = null
                v.ocr = emptyList()
                val matches = SugarDive.find(r.frame, query, args.bool("exact") == true)
                val text = header(r.frame, t, ++v.reads) + "\n" + matches + visit(call, t, r.frame)
                return ToolResult.text(text).withOutcome(null, r.frame.fingerprint)
            }
        },
        object : ScreenTool("screen_capture", Risk.read, true,
            "Screenshot when screen_read is insufficient. Optional crop requires x,y,width,height in pixels. Pass frameId for image coordinates.", {
                number("x", "Left pixel"); number("y", "Top pixel")
                number("width", "Crop width"); number("height", "Crop height")
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                view(call, d).capture = null
                view(call, d).preview = null
                val page = read(call, d).frame
                val at = SystemClock.elapsedRealtime()
                val orientation = rotation(d)
                val bmp = if (t.agent) {
                    if (agent.showsProtected(d)) return protectedScreen(call, t, name)
                    screenshot(t) ?: throw IllegalStateException("No frame from the agent screen yet; wait a moment and retry")
                } else {
                    val shot = capture(svc(), d)
                    if (shot.errorCode == ERROR_SECURE_WINDOW) return protectedScreen(call, t, name)
                    val b = shot.bitmap ?: throw IllegalStateException("Screenshot failed: ${screenshotError(shot.errorCode)}")
                    val interactive = context.getSystemService(PowerManager::class.java).isInteractive
                    if (Build.VERSION.SDK_INT < 34 && interactive && isBlank(b)) return protectedScreen(call, t, name)
                    b
                }
                return imageResult(call, t, page, bmp, at, orientation, args).appendText(visit(call, t, page))
            }
        },
        object : ScreenTool("screen_tap", Risk.write, true,
            "Tap by ID, unique text or pixel x,y.", {
                string("node", "Current e12 or OCR t3")
                string("text", "Use ID for duplicate labels.")
                number("x", ""); number("y", "")
                string("frameId", "Screenshot pixels")
                string("kind", "", enum = listOf("tap", "long"))
                raw("points", buildJsonObject {
                    put("type", "array"); put("minItems", 2); put("maxItems", 12)
                    put("description", "With frameId alone: select on one stable panel, e.g. emoji. Verify count. Send separately.")
                    put("items", SchemaBuilder().apply { int("x", "", true); int("y", "", true) }.build())
                })
                string("routeId", "Reviewed route for this task. Use alone with screen. Verify arrival.")
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                if ("points" in args) return selectPoints(call, t, args)
                if ("routeId" in args) return followRoute(call, t, args)
                val long = args.str("kind") == "long"
                val px = args.int("x"); val py = args.int("y")
                if (DshAccessibilityService.instance == null && px != null && py != null)
                    throw PermissionMissingException("Accessibility service (SugarDot screen control)")
                suspend fun resolve(r: Read): Hit {
                    locate(call, d, args, r)?.let { return it }
                    var verified: Bitmap? = null
                    val pos = point(call, d, args, r.frame) { verified = it }
                    val label = verified?.let { image ->
                        val v = view(call, d)
                        val lines = if (v.capture?.page === v.shown) v.ocr else optionalDiveHint { ocr.read(image) }
                        lines?.singleOrNull { it.bounds.contains(pos.x, pos.y) }?.text
                    } ?: r.snap.nodes.singleOrNull { node ->
                        node.isClickable && node.isVisibleToUser && node.isEnabled &&
                            Rect().also(node::getBoundsInScreen).contains(pos.x, pos.y)
                    }?.let { it.contentDescription?.toString() ?: it.text?.toString() }
                    return Hit(null, pos.x, pos.y, label)
                }
                var r = read(call, d)
                var hit = resolve(r)
                var reviewed = false
                while (true) {
                    val target = hit
                    val nodes = target.node?.let { listOfNotNull(it, clickable(it)) } ?: r.snap.nodes.filter {
                        Rect().also(it::getBoundsInScreen).contains(target.x, target.y)
                    }
                    target.node?.let { node ->
                        if (!node.refresh() || !Rect().also(node::getBoundsInScreen).contains(target.x, target.y) ||
                            !node.isVisibleToUser || !node.isEnabled) stale()
                    }
                    val risk = ScreenDecision.tapTakeover(target.label) ?: nodes.firstNotNullOfOrNull { node ->
                        ScreenDecision.tapTakeover(node.text?.toString(), node.isPassword) ?:
                            ScreenDecision.tapTakeover(node.contentDescription?.toString())
                    }
                    if (risk != null) return takeover(call, t, name, "涉及敏感操作，请核对后手动完成", risk)
                    if (reviewed || long || !call.viaEngine || call.unattended ||
                        args.keys.none { it in setOf("node", "text", "frameId") }) break
                    val needsReview = target.label.isNullOrBlank() || ScreenDecision.needsTapReview(target.label, null, null) ||
                        nodes.any { it.className?.toString()?.endsWith("Switch") == true } ||
                        nodes.any { ScreenDecision.needsTapReview(it.text?.toString(), it.contentDescription?.toString(), it.viewIdResourceName) }
                    if (!needsReview) break
                    review(call, t, name, target.label ?: "点击 ${target.x},${target.y}")?.let { return it }
                    val fresh = read(call, d)
                    if (!SugarDive.samePage(r.frame, fresh.frame)) stale()
                    hit = resolve(fresh)
                    if (hit.label != target.label || hit.x != target.x || hit.y != target.y) stale()
                    r = fresh
                    reviewed = true
                }
                val watch = if (t.agent) agent.watch(call.sessionId) else null
                EngineCalls.ensureCallActive()
                val c = hit.node?.let(::clickable)
                var tapped = true
                val done = if (c != null && c.performAction(if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK)) {
                    "Tapped [${hit.label ?: "element"}]"
                } else {
                    val (x, y) = hit.node?.let { n -> Rect().also(n::getBoundsInScreen).let { it.centerX() to it.centerY() } } ?: (hit.x to hit.y)
                    tapped = touch(call, t, x, y, duration = if (long) 700 else 0)
                    if (tapped) "Tapped at $x,$y" + (hit.label?.let { " [$it]" } ?: "") else "Tap was cancelled"
                }
                if (!tapped) return ToolResult.error("gesture_cancelled", "Tap cancelled. Verify the screen before continuing.")
                val label = hit.node?.takeIf { !long && !it.isPassword && !it.canWriteText && !it.isCheckable }
                    ?.let { TeachingSteps.click(it.text, it.contentDescription) }?.removeSurrounding("点击「", "」")
                return after(call, t, r.frame, listOfNotNull(hit.note, done).joinToString("\n"), watch, navigationLabel = label,
                    tap = if (long) null else Point(hit.x, hit.y))
            }

        },
        object : ScreenTool("screen_type", Risk.write, true,
            "Type directly on either screen, even with the keyboard hidden. After tapping a field omit coordinates. Otherwise use the editor ID, saved input or field x,y.", {
                string("text", "", required = true)
                string("node", "Editor or OCR ID, or input when offered for a saved field")
                int("x", "Field x"); int("y", "Field y")
                string("frameId", "Screenshot pixels")
                bool("append", "")
                bool("submit", "Search only, default false")
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                val service = svc()
                val text = args.reqStr("text")
                val implicitTap = "x" in args || args.str("node")?.startsWith("t") == true
                if (call.viaEngine && !call.unattended && args.bool("submit") != true &&
                    (implicitTap || !ScreenDecision.ordinaryText(text))) {
                    review(call, t, name, "输入文字")?.let { return it }
                }
                val r = observed(call, service.snapshot(d))
                val v = view(call, d)
                val lastTap = v.fieldTap
                v.fieldTap = null
                val saved = if (args.str("node") == "input") {
                    val offered = v.editor ?: stale()
                    v.editor = null
                    if (v.lastTurn !== knowledge.turnToken(call.sessionId) || v.shown?.let { SugarDive.samePage(it, r.frame) } != true ||
                        args.bool("submit") == true || args.keys.any { it in setOf("x", "y", "frameId") } ||
                        r.snap.nodes.any { it.canWriteText || it.isPassword }) stale()
                    val image = screenshot(t) ?: stale()
                    if (savedEditor(call, t, r.frame, image) != offered) stale()
                    offered
                } else null
                val hit = saved?.editor?.let { Hit(null, it.x, it.y, null) } ?: locate(call, d, args.only("node"), r)
                val append = args.bool("append") == true
                val point = hit?.takeIf { it.node == null }?.let { Point(it.x, it.y) }
                    ?: if (hit == null && ("x" in args || "y" in args || "frameId" in args)) point(call, d, args, r.frame) else null
                val choice = r.snap.inputTarget(context.packageName, hit?.node, point)
                val original = r.snap
                fun sameWindow(page: ScreenSnapshot) = original.windowId != null && page.windowId == original.windowId &&
                    page.packageName == original.packageName && service === DshAccessibilityService.instance &&
                    (!t.agent || !agent.userTookOver(call.sessionId) && agent.current(call.sessionId) == d)
                suspend fun allowIme(): Boolean {
                    EngineCalls.ensureCallActive()
                    return !t.agent || agent.canSwitchKeyboard(call.sessionId, d) && !agent.showsProtected(d)
                }
                fun changed() = ToolResult.error("input_window_changed", "Target window changed.")
                if (choice == InputTarget.Missing && Build.VERSION.SDK_INT >= 34 && hit?.node == null &&
                    r.snap.nodes.none { it.isPassword || it.canWriteText }) {
                    val owner = BackgroundIme.Owner(d, r.snap.windowId ?: return changed(), r.snap.packageName ?: return changed())
                    val watch = if (t.agent) agent.watch(call.sessionId) else null
                    val turn = experience.tracker.token(call.sessionId)
                    val tapped = lastTap?.takeIf { it.turn === turn && it.owner == owner }?.point
                    val field = point ?: tapped
                    val candidate = saved?.editor ?: optionalDiveHint {
                        if (field == null || turn == null || !call.viaEngine || call.unattended ||
                            '/' in call.sessionId || !settings.current().reflectExperience) return@optionalDiveHint null
                        val image = screenshot(t) ?: return@optionalDiveHint null
                        val layout = editorLayout(t, r.frame, image) ?: return@optionalDiveHint null
                        val shape = editorShape(image, field.x, field.y) ?: return@optionalDiveHint null
                        AppNotes.EditorSpot(layout, field.x, field.y, shape)
                    }
                    val imeId = DshInputMethodService.currentId(context)
                    val known = saved ?: candidate?.let { field -> optionalDiveHint {
                        experience.savedEditor(owner.pkg, field.layout, imeId, field::sameField)
                    } }
                    val preferred = known?.editor?.takeIf { it.ime == imeId }?.method
                    val needsTap = point != null && point != tapped
                    val previous = if (needsTap) BackgroundIme.connected(service, owner, preferred) else null
                    if (needsTap) {
                        if (!sameWindow(service.snapshot(d)) || !touch(call, t, point.x, point.y)) return changed()
                    }
                    val ime = DiveWait(service.diveSignals).until(1050, 75, {
                        BackgroundIme.connected(service, owner, preferred)?.takeUnless { it === previous }
                    }) { it != null } ?: return when {
                        !sameWindow(service.snapshot(d)) -> changed()
                        BackgroundIme.current(service)?.owner?.let { it != owner } == true ->
                            ToolResult.error("ime_wrong_target", "Keyboard belongs to another window. No input attempted.")
                        point == null -> ToolResult.error("no_editor", "No connected editor. Check text mode or locate the field on a fresh capture.")
                        else -> ToolResult.error("ime_timeout", "No new matching connection. No text committed. Check the draft and text mode before using a different method.")
                    }
                    val out = ime.write(service, owner, text, append, original = if (saved != null) "" else null) {
                        allowIme() && sameWindow(service.snapshot(d))
                    } ?: return if (!sameWindow(service.snapshot(d))) changed() else
                        ToolResult.error("editor_unreadable", "Draft unreadable, nonempty or selection not confirmed. No commit attempted. Check the draft first.")
                    if (out.fieldText == null) return unconfirmed(out.method)
                    if (out.method != "unchanged" && text.isNotEmpty()) optionalDiveHint {
                        if (known != null) knowledge.used(known)
                        if (candidate != null) experience.learnEditor(call, owner.pkg,
                            candidate.copy(ime = imeId, method = out.method), turn)
                    }
                    return after(call, t, r.frame, "Draft verified via " + out.method, watch, verifiedInput = true)
                }
                val target = when (choice) {
                    is InputTarget.Editor -> choice.node
                    InputTarget.WindowChanged -> return changed()
                    InputTarget.Ambiguous -> return ToolResult.error("ambiguous_input", "Multiple editors match. Read the screen and pass one native editor ID.")
                    InputTarget.Missing -> return ToolResult.error("no_editor", "No matching native editor. Check text mode and the editor ID. Do not paste or type blindly.")
                }
                if (target.isPassword) return takeover(call, t, name, "请亲自填写密码", "login")
                if (Build.VERSION.SDK_INT >= 34 &&
                    listOf(target.hintText, target.contentDescription, target.viewIdResourceName).any(BackgroundIme::sensitive))
                    return ToolResult.error("needs_user", "Sensitive field. Leave input to the user.")
                val submit = args.bool("submit") == true
                // Capture the original field metadata before TextInput refreshes or changes the node.
                val search = target.takeIf { submit && r.allowsKeyboard(it, searchOnly = true) }
                val before = TextInput.shownText(target)
                EngineCalls.ensureCallActive()
                if (t.agent && (agent.userTookOver(call.sessionId) || agent.current(call.sessionId) != d)) return changed()
                val turn = experience.tracker.token(call.sessionId)
                val spot = optionalDiveHint {
                    if (turn == null || !call.viaEngine || call.unattended || '/' in call.sessionId ||
                        !settings.current().reflectExperience) return@optionalDiveHint null
                    val bounds = Rect().also(target::getBoundsInScreen)
                    val m = metrics(d)
                    val layout = (if (t.agent) "agent:" else "main:") + HostDisplay(m.widthPixels, m.heightPixels,
                        m.densityDpi, rotation(d)).key + ":node:" + (target.viewIdResourceName ?: target.className)
                    AppNotes.EditorSpot(layout, bounds.centerX(), bounds.centerY(), bounds.width().toLong() shl 32 or
                        bounds.height().toLong(), DshInputMethodService.currentId(context))
                }
                val pkg = original.packageName ?: return changed()
                val known = spot?.let { field -> optionalDiveHint {
                    experience.savedEditor(pkg, field.layout, field.ime, field::sameField)
                } }
                val out = textInput.type(service, target, text, append, d,
                    preferred = known?.editor?.takeIf { it.ime == spot.ime }?.method,
                    keys = { agent.editorKeys(call.sessionId, d, it, text) }, allowIme = ::allowIme)
                    ?: return if (t.agent) ToolResult.error("isolated_input_unavailable", "Cannot confirm isolated node input. Check the draft. Do not use shell keys, clipboard or the main screen.")
                    else ToolResult.error("input_failed", "Could not confirm the intended editor. Read the current draft before any further input.")
                val watch = if (t.agent) agent.watch(call.sessionId) else null
                val expected = if (append) before?.plus(text) else text
                if (out.fieldText == null || out.fieldText != expected) return unconfirmed(out.method)
                if (spot != null && out.method != "unchanged" && text.isNotEmpty()) optionalDiveHint {
                    if (known != null) knowledge.used(known)
                    experience.learnEditor(call, pkg, spot.copy(method = out.method), turn)
                }
                val submission = when {
                    !submit -> null
                    search == null -> "No search field."
                    else -> submitSearch(call, t, r, search, expected, out.fieldText)
                }
                return after(call, t, r.frame, listOfNotNull(hit?.note, "Typed (${out.method})", submission).joinToString("\n"), watch)
            }
        },
        object : ScreenTool("screen_set_wheel", Risk.write, true,
            "Set one {wheel} picker column by ID and displayed value (07, 下午, 2026年). Returns readback or an error.", {
                string("node", "Wheel or current value ID", required = true)
                string("value", "Target value as shown on the wheel", required = true)
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                if (t.agent && agent.showsProtected(d)) return protectedScreen(call, t, name)
                val value = args.reqStr("value").trim().ifEmpty { throw InvalidArgsException("value is empty") }
                val r = read(call, d)
                val hit = locate(call, d, args.only("node"), r) ?: throw InvalidArgsException("Give node: the id of the wheel or of the value it shows (call screen_read first)")
                val (x, y) = hit.node?.let { n -> Rect().also(n::getBoundsInScreen).let { it.centerX() to it.centerY() } } ?: (hit.x to hit.y)
                val m = metrics(d)
                val watch = if (t.agent) agent.watch(call.sessionId) else null
                val setter = WheelSetter(svc(), d, m.heightPixels, m.density) {
                    screenshot(t)?.takeUnless { isBlank(it) }?.let { b -> runCatching { ocr.read(b) }.getOrNull() }
                }
                return when (val out = setter.set(hit.node, x, y, value)) {
                    is WheelSetter.Done -> after(call, t, r.frame, listOfNotNull(hit.note,
                        "Wheel set: value \"${out.value}\" (from \"${out.from}\", ${out.attempts} attempts, method ${out.method})").joinToString("\n"), watch)
                    is WheelSetter.Failed -> ToolResult.error(out.code, listOfNotNull(hit.note, out.message).joinToString("\n"))
                }
            }
        },
        object : ScreenTool("screen_swipe", Risk.write, true, "Swipe/drag from (x1,y1) to (x2,y2), in screen pixels.", {
            number("x1", "", required = true); number("y1", "", required = true)
            number("x2", "", required = true); number("y2", "", required = true)
            int("durationMs", "Default 300")
            string("frameId", "Screenshot pixels")
        }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                val before = read(call, d).frame
                val start = point(call, d, args, before, "1")
                val end = point(call, d, args, before, "2")
                val accepted = touch(call, t, start.x, start.y, end.x, end.y, (args.int("durationMs") ?: 300).coerceIn(50, 5000))
                if (!accepted) return ToolResult.error("gesture_cancelled", "Swipe cancelled. Re-read the page before continuing.")
                val result = after(call, t, before, "Swiped", scrolling = true)
                val sample = result.navigation ?: return result
                val stroke = optionalDiveHint {
                    val m = metrics(d)
                    ExperienceMethod.fingerStroke(start.x, start.y, end.x, end.y, m.widthPixels, m.heightPixels,
                        args.int("durationMs") ?: 300)
                } ?: return result
                return result.withNavigation(sample.copy(stroke = stroke))
            }
        },
        object : ScreenTool("screen_scroll", Risk.write, true, "Scroll the screen or a scrollable element.", {
            string("direction", "Direction", required = true, enum = listOf("down", "up", "left", "right"))
            string("node", "Scrollable element id (optional)")
        }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                val dir = args.reqStr("direction")
                val r = read(call, d)
                val n = locate(call, d, args.only("node"), r)?.node
                if ("node" in args && (n == null || !n.isScrollable || !n.isEnabled || !n.isVisibleToUser ||
                        n.windowId != r.frame.windowId || n.packageName?.toString() != r.frame.packageName))
                    return ToolResult.error("stale_target", "Scroll target unavailable. Re-read the intended list.")
                val accepted = if (n != null) {
                    n.performAction(if (dir == "down" || dir == "right") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                } else {
                    val m = metrics(d)
                    val cx = m.widthPixels / 2; val cy = m.heightPixels / 2
                    val dy = m.heightPixels * 3 / 10; val dx = m.widthPixels * 3 / 10
                    when (dir) {
                        "down" -> touch(call, t, cx, cy + dy, cx, cy - dy, 350)
                        "up" -> touch(call, t, cx, cy - dy, cx, cy + dy, 350)
                        "right" -> touch(call, t, cx + dx, cy, cx - dx, cy, 350)
                        else -> touch(call, t, cx - dx, cy, cx + dx, cy, 350)
                    }
                }
                if (!accepted) return ToolResult.error("gesture_cancelled", "Scroll declined or cancelled. Check for the end of the list.")
                return after(call, t, r.frame, "Scrolled $dir", scrolling = true)
            }
        },
        object : ScreenTool("screen_key", Risk.write, true,
            "Agent screen supports enter/search/delete/back/home.", {
            string("key", "Key", required = true, enum = listOf("enter", "search", "delete", "back", "home", "recents", "notifications", "quick_settings", "lock_screen"))
        }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val key = args.reqStr("key")
                val d = t.displayId
                val watch = if (t.agent) agent.watch(call.sessionId) else null
                val r = read(call, d)
                if (key == "enter" || key == "search") {
                    val focused = focusedInput(d, r)
                    if (focused == null || !focused.isFocused || !r.allowsKeyboard(focused, searchOnly = key == "search") ||
                        !editorAllowsKey(d, r.frame.packageName, searchOnly = key == "search"))
                        return ToolResult.error("explicit_action_required",
                            "Do not submit this field by keyboard. Use the verified native action or leave it to the user.")
                    EngineCalls.ensureCallActive()
                }
                val done: String = when (key) {
                    "enter", "search" -> pressEnter(key == "search", d, r) ?: return ToolResult.error("failed",
                        "Could not press $key. Read the screen and check the draft; do not retry automatically.")
                    "delete" -> {
                        val field = focusedInput(d, r) ?: return ToolResult.error("no_focus", "No focused editor.")
                        val expected = svc().deleteBackward(field, d) ?: return ToolResult.error("input_unconfirmed",
                            "Cannot verify the field or deletion. Check the draft before further editing.")
                        if (!field.refresh() || !field.isFocused || field.isPassword || TextInput.shownText(field).orEmpty() != expected)
                            return ToolResult.error("input_unconfirmed", "Deletion not confirmed. Re-read the field. Do not repeat automatically.")
                        "Verified deletion in the focused editor"
                    }
                    else -> {
                        val global = when (key) {
                            "back" -> GLOBAL_ACTION_BACK; "home" -> GLOBAL_ACTION_HOME; "recents" -> GLOBAL_ACTION_RECENTS
                            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS; "lock_screen" -> GLOBAL_ACTION_LOCK_SCREEN
                            else -> GLOBAL_ACTION_NOTIFICATIONS
                        }
                        if (d != Display.DEFAULT_DISPLAY) {
                            val code = when (key) { "back" -> 4; "home" -> 3; else -> throw InvalidArgsException("'$key' only works on the user's screen (screen: \"main\")") }
                            if (!shellKey(code, d)) return ToolResult.error("shizuku_unavailable", "Keys on the agent screen need wireless debugging or Shizuku.")
                            "Pressed $key"
                        } else if (svc().performGlobalAction(global)) "Pressed $key" else return ToolResult.error("failed", "Android refused '$key'.")
                    }
                }
                if (key == "lock_screen") return ToolResult.text(done)
                return after(call, t, r.frame, done, watch)
            }
        },
        object : ScreenTool("screen_wait", Risk.read, true,
            "Wait for text or app instead of polling. Returns current screen on match or timeout.", {
                string("text", "Visible text/description to wait for")
                string("package", "Wait until this app is in front")
                bool("gone", "Wait for the text to disappear instead")
                bool("change", "Live Dive only. Wait for the main page to change since the last read, without a text or app filter.")
                int("timeoutMs", "Default 10000, max 30000")
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val text = args.str("text")?.takeIf { it.isNotBlank() }
                val pkg = args.str("package")?.takeIf { it.isNotBlank() }
                val change = args.bool("change") == true
                val mode = DiveMode.current(call.sessionId)
                if (change && (mode == null || !call.viaEngine || call.unattended || t.agent))
                    return ToolResult.error("not_authorized", "Page following requires live Dive on the main screen.")
                if (!change && text == null && pkg == null) throw InvalidArgsException("Give text and/or package")
                val before = if (change) view(call, t.displayId).shown ?: throw InvalidArgsException("Read the main screen first.") else null
                val gone = args.bool("gone") == true
                val timeout = (args.int("timeoutMs") ?: 10_000).coerceIn(500, 30_000).toLong()
                fun matches(snap: ScreenSnapshot): Boolean {
                    if (before != null) return snap.changedSince(before)
                    val hasText = text == null || snap.elements.any { e -> (e.text ?: "").contains(text, true) || (e.desc ?: "").contains(text, true) }
                    return (pkg == null || snap.packageName == pkg) && (if (gone && text != null)
                        !hasText && snap.packageName != null && snap.elements.any { !it.system } else hasText)
                }
                val service = svc()
                fun lostScreen() = (change && (lock.isLocked || DiveMode.current(call.sessionId) !== mode)) ||
                    (t.agent && (agent.current(call.sessionId) != t.displayId || agent.userTookOver(call.sessionId)))
                val snap = DiveWait(service.diveSignals).until(timeout, 500, {
                    if (lostScreen() || DshAccessibilityService.instance !== service ||
                        io.github.jackwener.dsh.feature.settings.KeychainWindow.active) null
                    else service.snapshot(t.displayId)
                }) { it == null || matches(it) }
                if (snap == null || lostScreen() || DshAccessibilityService.instance !== service)
                    return ToolResult.error("screen_not_visible", "The original screen is no longer available. Stop and verify before continuing.")
                if (io.github.jackwener.dsh.feature.settings.KeychainWindow.active)
                    return ToolResult.error("secure_page", "Private keychain is open.")
                if (t.agent && agent.showsProtected(t.displayId)) return protectedScreen(call, t, name)
                val r = observed(call, snap)
                return ToolResult.text("${if (matches(snap)) "Condition met" else "Timed out waiting"} — ${full(call, t, r, 6000, forceOcr = false)}")
                    .withOutcome(null, r.frame.fingerprint)
            }
        },
        object : Tool("hand_to_user", ToolGroup.Screen, Risk.read, false,
            "Hand off login, captcha, payment, protected pages or personal choices. Check whether the user handled, finished, skipped or stopped.", {
                string("reason", "User-facing step in their language", required = true)
                string("kind", "", required = true, enum = KINDS.split(", "))
                screen()
            }, timeoutMs = ToolDescriptor.UNLOCK_TIMEOUT_MS) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult =
                takeover(call, agent.target(call.sessionId, args.str("screen")), name, args.reqStr("reason"), args.str("kind") ?: "other")
        },
    )

    private fun JsonObject.only(vararg keys: String) = JsonObject(filter { it.key in keys })

    private fun focusedInput(d: Int, r: Read): AccessibilityNodeInfo? =
        if (d == Display.DEFAULT_DISPLAY) svc().findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        else r.snap.nodes.singleOrNull { it.isEditable && it.isFocused }

    private fun Read.allowsKeyboard(field: AccessibilityNodeInfo, searchOnly: Boolean): Boolean {
        val pkg = frame.packageName ?: return false
        if (field.packageName?.toString() != pkg || !field.isVisibleToUser || !field.isEnabled || !field.isEditable) return false
        val index = snap.nodes.indexOf(field)
        val element = frame.elements.getOrNull(index) ?: return false
        if (snap.nodes.indices.firstOrNull { !frame.elements[it].system }?.let { snap.nodes[it].windowId } != field.windowId)
            return false
        val hint = field.hintText?.toString() ?: if (field.isShowingHintText) field.text?.toString() else null
        val label = if (Build.VERSION.SDK_INT >= 30) field.actionList.firstOrNull {
            it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
        }?.label?.toString() else null
        return ScreenDecision.keyboardAllowed(element, hint, field.isPassword, frame.elements, searchOnly, label)
    }

    private fun editorAllowsKey(d: Int, pkg: String?, searchOnly: Boolean): Boolean {
        if (d != Display.DEFAULT_DISPLAY || Build.VERSION.SDK_INT < 33) return true
        val editor = svc().inputMethod?.currentInputEditorInfo ?: return true
        val action = editor.imeOptions and EditorInfo.IME_MASK_ACTION
        if (editor.packageName != pkg) return false
        return !searchOnly || (action == EditorInfo.IME_ACTION_SEARCH &&
            (editor.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0)
    }

    // ACTION_IME_ENTER can also mean Send. Never retry an automatic search with a global key event.
    private suspend fun submitSearch(call: CallContext, t: ScreenTarget, original: Read, target: AccessibilityNodeInfo,
                                     expected: String, typed: String?): String {
        val draft = "Search not submitted: could not verify the focused search action. Check the draft. Do not retry with Enter."
        val d = t.displayId
        if (t.agent && (agent.showsProtected(d) || agent.userTookOver(call.sessionId))) return draft
        val fresh = read(call, d)
        val field = focusedInput(d, fresh) ?: return draft
        if (fresh.frame.packageName != original.frame.packageName || field != target || field.windowId != target.windowId ||
            !field.refresh() || !field.isFocused || !fresh.allowsKeyboard(field, searchOnly = true)) return draft
        if (!ScreenDecision.searchReadbackMatches(expected, typed, TextInput.shownText(field)))
            return "Search not submitted: the full query could not be verified. Check the draft before doing anything else."
        if (Build.VERSION.SDK_INT < 30) return draft
        val enter = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
        if (field.actionList.none { it.id == enter } || !editorAllowsKey(d, fresh.frame.packageName, searchOnly = true)) return draft
        EngineCalls.ensureCallActive()
        return if (field.performAction(enter)) "Requested Search once. Verify the results on screen."
        else "Search was not confirmed. Check the screen; do not retry automatically."
    }

    private suspend fun pressEnter(search: Boolean, d: Int, r: Read): String? {
        val field = focusedInput(d, r) ?: return null
        if (!field.refresh() || !field.isFocused || field.windowId != r.frame.windowId || !r.allowsKeyboard(field, search)) return null
        val ok = if (d == Display.DEFAULT_DISPLAY) svc().pressImeAction(search)
            else Build.VERSION.SDK_INT >= 30 && field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        return if (!ok) null else if (search) "Search" else "Enter"
    }
}
