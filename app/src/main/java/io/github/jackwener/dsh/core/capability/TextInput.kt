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

/** Prefer direct node actions. Only legacy global keyboard paths need an existing input focus. */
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
                     preferred: String? = null, allowIme: suspend () -> Boolean = { false }): Typed? {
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
            if (!target.refresh() || target.isPassword || !target.isVisibleToUser || !target.isEnabled || !target.canWriteText ||
                target.windowId != window || target.packageName?.toString() != pkg || shownText(target) != before) return false
            val snap = svc.snapshot(displayId)
            if (snap.windowId != window || snap.packageName != pkg || target !in snap.nodes) return false
            return !focused || target.isFocused && svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) == target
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
        fun sameEditor(): Boolean {
            val page = svc.snapshot(displayId)
            return page.windowId == window && page.packageName == pkg && !target.isPassword &&
                (page.inputTarget(context.packageName) as? InputTarget.Editor)?.node == target
        }
        suspend fun connectedWrite(wait: Boolean): Typed? {
            if (Build.VERSION.SDK_INT < 34 || !allowIme() || !sameEditor()) return null
            val owner = BackgroundIme.Owner(displayId, window, pkg)
            fun connection() = BackgroundIme.connected(svc, owner, preferred)
            val ime = if (wait) DiveWait(svc.diveSignals).until(350, 100, ::connection) { it != null } else connection()
            return ime?.write(svc, owner, text, append, before) { allowIme() && sameEditor() }
        }
        suspend fun displayKeys(): Typed? {
            if (main || keys == null || before != "" || !simpleKeys(text) || !allowIme() || !valid(false) || !sameEditor()) return null
            return if (keys(pkg)) result("display_keys") else Typed("display_keys", null)
        }
        val canPaste = main && target.actionList.any { it.id == AccessibilityNodeInfo.ACTION_PASTE }
        suspend fun directPaste() = paste(target, full, before, { valid(false) }, ::result)
        val preferPaste = canPaste && preferred == "paste"
        when {
            preferred == "a11y_ime" || preferred == "dsh_ime" -> connectedWrite(false)
            preferred == "display_keys" -> displayKeys()
            preferPaste -> directPaste()
            else -> null
        }?.let { return it }
        if (preferred != null && !valid(false)) return null
        val accepted = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, full)
        })
        if (accepted) return result("set_text")
        if (!valid(false) || !canFallback(before, full, shownText(target))) return Typed("set_text", null)
        connectedWrite(true)?.let { return it }
        if (!main) return displayKeys()
        if (canPaste && !preferPaste) directPaste()?.let { return it }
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

        return if (canPaste) null else paste(target, full, before, { valid(true) }, ::result)
    }

    private suspend fun paste(target: AccessibilityNodeInfo, full: String, before: String?, valid: () -> Boolean,
                              result: suspend (String) -> Typed): Typed? {
        if (!valid() || !before.isNullOrEmpty() && !clear(target)) return null
        val cm = context.getSystemService(ClipboardManager::class.java)
        val saved = runCatching { cm.primaryClip }.getOrNull()
        cm.setPrimaryClip(ClipData.newPlainText("dsh", full))
        try {
            if (valid() && target.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return result("paste")
            return if (valid()) null else Typed("paste", null)
        } finally {
            runCatching { if (saved != null) cm.setPrimaryClip(saved) else if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() }
        }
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
