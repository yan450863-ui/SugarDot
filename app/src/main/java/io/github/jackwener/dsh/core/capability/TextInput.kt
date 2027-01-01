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
 * Agent displays use a verified node, bound IME or display and UID targeted keys. Main display fallbacks require the same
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
                     displayId: Int = Display.DEFAULT_DISPLAY, keys: (suspend (String) -> Boolean)? = null,
                     allowIme: suspend () -> Boolean = { false }): Typed? {
        if (target == null || target.isPassword) return null
        val main = displayId == Display.DEFAULT_DISPLAY
        val window = target.windowId
        val pkg = target.packageName?.toString() ?: return null
        val before = shownText(target)
        if (append && before == null) return null
        val full = if (append) before.orEmpty() + text else text
        // Only use a focus-based fallback when the original field is still the actual input target.
        fun valid(focused: Boolean): Boolean {
            if (DshAccessibilityService.instance !== svc || io.github.jackwener.dsh.feature.settings.KeychainWindow.active) return false
            if (!target.refresh() || target.isPassword || !target.isVisibleToUser || !target.isEnabled || !target.isEditable ||
                target.windowId != window || target.packageName?.toString() != pkg || shownText(target) != before) return false
            val snap = svc.snapshot(displayId)
            if (snap.windowId != window || snap.packageName != pkg || target !in snap.nodes) return false
            return !focused || target.isFocused && (if (main) svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                else snap.nodes.singleOrNull { it.isEditable && it.isFocused && it.windowId == window }) == target
        }
        suspend fun result(method: String): Typed {
            val shown = verify(target, full, before)
            val active = svc.snapshot(displayId)
            if (active.windowId != window || active.packageName != pkg || target !in active.nodes ||
                DshAccessibilityService.instance !== svc) return Typed(method, null)
            return Typed(method, shown?.takeIf { it == full })
        }

        if (!valid(false)) return null
        if (before == full) return Typed("unchanged", before)
        val accepted = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, full)
            })
        if (accepted) return result("set_text")
        if (!valid(false) || !canFallback(before, full, shownText(target))) return Typed("set_text", null)
        if (!main) {
            // Only fall back after explicit rejection and unchanged content.
            if (Build.VERSION.SDK_INT < 34 || !allowIme() || !valid(false)) return null
            val previous = if (target.isFocused) null else {
                val old = BackgroundIme.current(svc)
                if (!target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) return null
                old
            }
            val owner = BackgroundIme.Owner(displayId, window, pkg)
            val ime = DiveWait(svc.diveSignals).until(350, 100, {
                BackgroundIme.current(svc)?.takeIf { it !== previous && it.owner == owner }
            }) { it != null }
            if (ime != null) return ime.write(svc, owner, text, append, before) {
                allowIme() && target.refresh() && target.isFocused && target.isEditable && !target.isPassword &&
                    target.windowId == window && target.packageName?.toString() == pkg &&
                    svc.snapshot(displayId).nodes.singleOrNull { it.isEditable && it.isFocused } == target
            }
            if (previous?.owner == owner && BackgroundIme.current(svc) === previous) return null
            if (keys != null && before == "" && simpleKeys(text) && allowIme() && valid(true)) {
                val completed = keys(pkg)
                return if (completed) result("display_keys") else Typed("display_keys", null)
            }
            return null
        }

        if (!target.isFocused) {
            if (!valid(false)) return null
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (!valid(true) && valid(false)) target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        if (!valid(true)) return null
        if (svc.commitViaA11yInput(text, replace = !append)) return result("a11y_input")
        if (DshInputMethodService.isCurrent(context) && valid(true) &&
            DshInputMethodService.instance?.commit(text, replace = !append) == true) return result("dsh_ime")

        if (shizuku.available() && valid(true)) {
            if (text.all { it.code in 0x20..0x7e }) {
                if (!append && !before.isNullOrEmpty() && !clear(target)) return null
                if (!valid(true)) return null
                val command = "input -d 0 text " + shellQuote(text.replace(" ", "%s"))
                shizuku.exec(command)
                return result("shell_input")
            } else if (viaImeSwitch(text, !append) { valid(true) }) return result("shell_ime")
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
        if (previous == null || previous == ours) return false
        try {
            if (shizuku.exec("ime enable $ours && ime set $ours").code != 0) return false
            repeat(20) {
                DshInputMethodService.instance?.let { if (!valid()) return false; return it.commit(text, replace) }
                delay(100)
            }
            return false
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                if (DshInputMethodService.isCurrent(context)) shizuku.exec("ime set ${shellQuote(previous)}")
            }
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
        internal fun simpleKeys(text: String) = text.length in 1..64 && text.all { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' }

        internal fun canFallback(before: String?, expected: String, shown: String?) =
            before != null && shown == before && shown != expected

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
