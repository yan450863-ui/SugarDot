package io.github.jackwener.dsh.core.capability

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
 * Text entry with fallbacks (review §7/G7). ACTION_SET_TEXT is the cleanest path but fails, or
 * "succeeds" without effect, in WebView, Flutter, games and some custom editors, so each step is
 * verified by re-reading the node and the next path is tried:
 *  1. AccessibilityNodeInfo ACTION_SET_TEXT (verified);
 *  2. Android 13+: the accessibility service's own input connection (flagInputMethodEditor);
 *  3. DSH 输入法 ([DshInputMethodService]) when it is the current keyboard;
 *  4. Shizuku: `input text` for ASCII; otherwise switch to DSH 输入法 with `ime set`, commit, and
 *     switch back to the user's keyboard;
 *  5. clipboard + ACTION_PASTE on the field (any language; the clipboard keeps the text).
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
    suspend fun type(svc: DshAccessibilityService, target: AccessibilityNodeInfo?, text: String, append: Boolean, displayId: Int = Display.DEFAULT_DISPLAY): Typed? {
        // The input connection, the keyboard and `ime set` belong to the user's focused field: on the
        // agent screen only paths bound to the target node (or to that display) are safe.
        if (target == null) return null
        val main = displayId == Display.DEFAULT_DISPLAY
        val window = target.windowId
        val pkg = target.packageName?.toString() ?: return null
        val before = shownText(target)
        if (append && before == null) return null
        val full = if (append) before.orEmpty() + text else text
        fun done(method: String) = Typed(method, readBack(target))
        // Only use a focus-based fallback when the original field is still the actual input target.
        fun valid(focused: Boolean): Boolean {
            if (DshAccessibilityService.instance !== svc || io.github.jackwener.dsh.feature.settings.KeychainWindow.active) return false
            if (!target.refresh() || target.isPassword || !target.isVisibleToUser || !target.isEnabled || !target.isEditable ||
                target.windowId != window || target.packageName?.toString() != pkg || shownText(target) != before) return false
            val snap = svc.snapshot(displayId)
            if (snap.windowId != window || snap.packageName != pkg || target !in snap.nodes) return false
            return !focused || target.isFocused && (if (main) svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) == target
                else snap.nodes.singleOrNull { it.isEditable && it.isFocused } == target)
        }
        suspend fun result(method: String): Typed {
            verify(target, full)
            val active = svc.snapshot(displayId)
            if (active.windowId != window || active.packageName != pkg || target !in active.nodes ||
                DshAccessibilityService.instance !== svc) return Typed(method, null)
            return done(method)
        }

        if (!valid(false)) return null
        if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, full)
            })) return result("set_text")

        if (!target.isFocused) {
            if (!valid(false)) return null
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (!valid(true) && valid(false)) target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        if (!valid(true)) return null
        if (main && svc.commitViaA11yInput(text, replace = !append)) return result("a11y_input")
        if (main && DshInputMethodService.isCurrent(context) && valid(true) &&
            DshInputMethodService.instance?.commit(text, replace = !append) == true) return result("dsh_ime")

        if (shizuku.available() && valid(true)) {
            if (text.all { it.code in 0x20..0x7e }) {
                if (!append && !before.isNullOrEmpty() && !clear(target)) return null
                if (!valid(true)) return null
                val command = (if (main) "input text " else "input -d $displayId text ") + shellQuote(text.replace(" ", "%s"))
                val sent = shizuku.exec(command).code == 0
                if (sent || !valid(true)) return result("shell_input")
            } else if (main && viaImeSwitch(text, !append) { valid(true) }) return result("shell_ime")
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

    private fun readBack(n: AccessibilityNodeInfo?): String? {
        if (n == null || n.isPassword) return null
        return if (n.refresh() && !n.isPassword) shownText(n) else null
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

    // Never issue another write after a method accepted input, even if the readback is delayed.
    private suspend fun verify(n: AccessibilityNodeInfo, expected: String) {
        for (wait in listOf(0L, 45L, 90L, 160L, 300L)) {
            if (wait > 0) delay(wait)
            if (!n.refresh() || n.isPassword || shownText(n) == expected) return
        }
    }

    private fun shellQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    companion object {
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
