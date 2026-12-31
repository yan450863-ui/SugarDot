package io.github.jackwener.dsh.core.capability

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.platform.DeviceShell
import io.github.jackwener.dsh.service.DshAccessibilityService
import io.github.jackwener.dsh.service.DshInputMethodService
import kotlinx.coroutines.delay
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent displays use a verified node write or a window-bound IME. Main display fallbacks require the same
 * focused editor and unchanged content:
 *  1. AccessibilityNodeInfo ACTION_SET_TEXT (verified);
 *  2. Android 13+: the accessibility service's own input connection (flagInputMethodEditor);
 *  3. DSH 输入法 ([DshInputMethodService]) when it is the current keyboard;
 *  4. Shizuku: `input text` for ASCII; otherwise switch to DSH 输入法 with `ime set`, commit, and
 *     switch back to the user's keyboard;
 *  5. clipboard + ACTION_PASTE, restoring the previous clip.
 */
@Singleton
class TextInput @Inject constructor(@ApplicationContext private val context: Context, private val shizuku: DeviceShell) {

    /** How text got in, plus what the field shows afterwards (null when it cannot be read back). */
    class Typed(val method: String, val fieldText: String?)

    /**
     * Returns how the text was entered, or null when every path failed. Before each fallback the field
     * is re-read: if it changed at all, an earlier path did commit something (masked/reformatting
     * fields fail a strict check), so we stop rather than type the text a second time.
     */
    suspend fun type(svc: DshAccessibilityService, target: AccessibilityNodeInfo?, text: String, append: Boolean,
                     displayId: Int = Display.DEFAULT_DISPLAY, allowIme: suspend () -> Boolean = { false }): Typed? {
        if (target == null || target.isPassword) return null
        val main = displayId == Display.DEFAULT_DISPLAY
        val window = target.windowId
        val pkg = target.packageName?.toString() ?: return null
        val before = shownText(target)
        if (append && before == null) return null
        val full = if (append) before.orEmpty() + text else text
        // Only use a focus-based fallback when the original field is still the actual input target.
        fun valid(focused: Boolean, content: String? = before): Boolean {
            if (DshAccessibilityService.instance !== svc || io.github.jackwener.dsh.feature.settings.KeychainWindow.active) return false
            if (!target.refresh() || target.isPassword || !target.isVisibleToUser || !target.isEnabled || !target.isEditable ||
                target.windowId != window || target.packageName?.toString() != pkg || shownText(target) != content) return false
            val snap = svc.snapshot(displayId)
            if (snap.windowId != window || snap.packageName != pkg || target !in snap.nodes) return false
            return !focused || target.isFocused && (if (main) svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                else snap.nodes.singleOrNull { it.isEditable && it.isFocused && it.windowId == window }) == target
        }
        suspend fun result(method: String): Typed? {
            val shown = verify(target, full, before)
            val active = svc.snapshot(displayId)
            if (active.windowId != window || active.packageName != pkg || target !in active.nodes ||
                DshAccessibilityService.instance !== svc) return Typed(method, null)
            if (main && canFallback(before, full, shown)) return null
            return Typed(method, shown)
        }

        if (!valid(false)) return null
        if (before == full) return Typed("unchanged", before)
        val accepted = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, full)
            })
        if (accepted) result("set_text")?.let { return it }
        if (!main) {
            // Only an explicit rejection with unchanged content may fall back. Never click or send keys.
            if (Build.VERSION.SDK_INT < 34 || before == null || !ScreenDecision.ordinaryText(text) || !allowIme() || !valid(false)) return null
            val previous = if (target.isFocused) null else {
                val old = BackgroundIme.current(svc)
                if (!target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) return null
                old
            }
            val owner = BackgroundIme.Owner(displayId, window, pkg)
            val ime = DiveWait(svc.diveSignals).until(350, 100, {
                BackgroundIme.current(svc)?.takeIf { it !== previous && it.owner == owner }
            }) { it != null } ?: return null
            return ime.write(svc, owner, text, append, before, null) { content ->
                allowIme() && valid(true, content)
            }
        }

        if (!target.isFocused) {
            if (!valid(false)) return null
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (!valid(true) && valid(false)) target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        if (!valid(true)) return null
        if (svc.commitViaA11yInput(text, replace = !append)) result("a11y_input")?.let { return it }
        if (DshInputMethodService.isCurrent(context) && valid(true) &&
            DshInputMethodService.instance?.commit(text, replace = !append) == true) result("dsh_ime")?.let { return it }

        if (shizuku.available() && valid(true)) {
            if (text.all { it.code in 0x20..0x7e }) {
                if (!append && !before.isNullOrEmpty() && !clear(target)) return null
                if (!valid(true)) return null
                val command = "input -d 0 text " + shellQuote(text.replace(" ", "%s"))
                val sent = shizuku.exec(command).code == 0
                if (sent || !valid(true)) result("shell_input")?.let { return it }
            } else if (viaImeSwitch(text, !append) { valid(true) }) result("shell_ime")?.let { return it }
        }

        if (valid(true)) {
            if (!append && !before.isNullOrEmpty() && !clear(target)) return null
            val cm = context.getSystemService(ClipboardManager::class.java)
            val saved = runCatching { cm.primaryClip }.getOrNull()
            cm.setPrimaryClip(ClipData.newPlainText("dsh", text))
            try {
                if (valid(true) && target.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return result("paste")
            } finally {
                runCatching { if (saved != null) cm.setPrimaryClip(saved) else if (android.os.Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() }
            }
        }
        return null
    }

    private fun clear(n: AccessibilityNodeInfo): Boolean =
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, n.text?.length ?: 0)
        })

    /** Temporarily selects DSH 输入法 through Shizuku, commits, then restores the user's keyboard. */
    private suspend fun viaImeSwitch(text: String, replace: Boolean, valid: () -> Boolean): Boolean {
        val ours = DshInputMethodService.id(context)
        val previous = DshInputMethodService.currentId(context)
        if (shizuku.exec("ime enable $ours && ime set $ours").code != 0) return false
        try {
            repeat(20) {
                DshInputMethodService.instance?.let { if (!valid()) return false; if (it.commit(text, replace)) return true }
                delay(100)
            }
            return false
        } finally {
            if (previous != null && previous != ours) shizuku.exec("ime set ${shellQuote(previous)}")
        }
    }

    // A partial update may still settle, but even a transient change rules out another write.
    private suspend fun verify(n: AccessibilityNodeInfo, expected: String, before: String?): String? {
        var changed = false
        for (wait in listOf(0L, 45L, 90L, 160L, 300L)) {
            if (wait > 0) delay(wait)
            if (!n.refresh() || n.isPassword) return null
            val shown = shownText(n) ?: return null
            if (shown == expected) return shown
            if (shown != before) changed = true
        }
        return if (changed) null else before
    }

    private fun shellQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    companion object {
        internal fun canFallback(before: String?, expected: String, shown: String?) =
            before != null && shown == before && shown != expected

        fun exactReadback(expected: String?, shown: String?) = expected != null && expected == shown

        fun deleteRange(text: String, start: Int, end: Int): Pair<String, Int>? {
            if (start !in 0..text.length || end !in 0..text.length) return null
            val left = minOf(start, end)
            val right = maxOf(start, end)
            if (right == 0) return null
            val from = if (left == right) text.offsetByCodePoints(left, -1) else left
            if (listOf(from, right).any { it in 1 until text.length && text[it].isLowSurrogate() && text[it - 1].isHighSurrogate() }) return null
            return text.removeRange(from, right) to from
        }

        /** What the field contains: an empty field reports its hint as its text, which is not content. */
        fun shownText(n: AccessibilityNodeInfo): String? =
            if (n.isShowingHintText) "" else n.text?.toString()

        private val FORMATTING = Regex("[\\s\\-()]")

        /**
         * The field shows something other than [expected] (spaces, dashes and brackets that fields
         * insert while formatting are ignored): text rejected, truncated, or added to old content.
         */
        fun differs(expected: String, shown: String): Boolean =
            FORMATTING.replace(expected, "") != FORMATTING.replace(shown, "")
    }
}
