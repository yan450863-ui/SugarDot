package io.github.jackwener.dsh.core.capability

import android.text.InputType
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.SurroundingText
import androidx.annotation.RequiresApi
import io.github.jackwener.dsh.feature.settings.KeychainWindow
import io.github.jackwener.dsh.service.DshAccessibilityService
import io.github.jackwener.dsh.service.DshInputMethodService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One onStartInput, one captured connection. Never resolve a different connection during a write. */
@RequiresApi(34)
internal class BackgroundIme(
    val owner: Owner,
    private val info: EditorInfo,
    private val method: String,
    private val active: () -> Boolean,
    private val read: (Int) -> SurroundingText?,
    private val select: (Int, Int) -> Unit,
    private val commit: (String) -> Unit,
) {
    data class Owner(val display: Int, val window: Int, val pkg: String)

    /** null means no text dispatched. A dispatched but uncertain write must never select another path. */
    suspend fun write(svc: DshAccessibilityService, target: Owner, text: String, append: Boolean,
                      nativeBefore: String?, hint: String?, allowed: suspend (String?) -> Boolean): TextInput.Typed? {
        if (owner != target || !ScreenDecision.ordinaryText(text) ||
            hint != null && info.hintText?.toString()?.trim() != hint.trim()) return null
        suspend fun valid(content: String? = nativeBefore): Boolean {
            if (!allowed(content) || DshAccessibilityService.instance !== svc || owner(svc, info) != target) return false
            currentCoroutineContext().ensureActive()
            return active() && current(svc) === this
        }
        // Request more than the accepted length and require the start of the document.
        fun draft() = read(512)?.takeIf { it.offset == 0 && it.text.length < 512 }
        var dispatched = false
        try {
            if (!valid()) return null
            val original = draft() ?: return null
            val before = original.text.toString()
            if (nativeBefore != null && before != nativeBefore) return null
            val expected = if (append) before + text else text
            if (!ScreenDecision.ordinaryText(expected)) return null
            if (before == expected) return if (valid()) TextInput.Typed(method, before) else null
            // Without a native target never erase an existing, unseen draft.
            if (nativeBefore == null && !append && before.isNotEmpty()) return null
            val start = if (append) before.length else 0
            if (original.selectionStart != start || original.selectionEnd != before.length) {
                if (!valid()) return null
                select(start, before.length)
                val selected = draft() ?: return null
                if (selected.text.toString() != before || selected.selectionStart != start || selected.selectionEnd != before.length) return null
            }
            if (!valid()) return null
            dispatched = true
            commit(text)
            val shown = draft()?.text?.toString()
            return TextInput.Typed(method, shown?.takeIf { it == expected && valid(expected) })
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            return if (dispatched) TextInput.Typed(method, null) else null
        }
    }

    companion object {
        private val sensitiveField = Regex("verification|one[ _-]?time[ _-]?code|(?:^|[^a-z])otp|passcode|password|payment|银行卡|身份证|密钥|助记词", RegexOption.IGNORE_CASE)

        fun sensitive(label: CharSequence?) = label != null &&
            (ScreenDecision.takeover(label.toString()) in listOf("login", "payment") || sensitiveField.containsMatchIn(label))

        fun verifiedDraft(svc: DshAccessibilityService, target: Owner): String? {
            val ime = current(svc) ?: return null
            if (ime.owner != target || !ime.active() || owner(svc, ime.info) != target) return null
            val draft = ime.read(512) ?: return null
            return draft.text.toString().takeIf { draft.offset == 0 && it.length < 512 && ime.active() && current(svc) === ime }
        }

        fun current(svc: DshAccessibilityService): BackgroundIme? =
            DshInputMethodService.instance?.backgroundIme ?: svc.backgroundIme

        // EditorInfo has no display ID. At connection start and again before use, resolve its
        // package to a single focused app window across displays. A hidden keyboard is OK.
        fun owner(svc: DshAccessibilityService, info: EditorInfo): Owner? {
            val pkg = info.packageName?.takeIf { it.isNotBlank() } ?: return null
            if (KeychainWindow.active || pkg == svc.packageName || pkg == "com.android.systemui" ||
                info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT ||
                info.inputType and InputType.TYPE_MASK_VARIATION in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) ||
                listOf(info.hintText, info.label, info.fieldName).any(::sensitive)) return null
            val windows = svc.windowsOnAllDisplays
            var match: Owner? = null
            var mainKnown = false
            for (i in 0 until windows.size()) {
                val display = windows.keyAt(i)
                for (w in windows.valueAt(i)) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val app = w.root?.packageName?.toString()
                    if (app == null && w.isFocused) return null
                    if (display == Display.DEFAULT_DISPLAY && w.isFocused && app != null) mainKnown = true
                    if (app != pkg) continue
                    if (!w.isFocused || match != null) return null
                    match = Owner(display, w.id, pkg)
                }
            }
            return match?.takeIf { mainKnown }
        }
    }
}
