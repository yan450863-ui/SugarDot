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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay

/** One onStartInput, one captured connection. Never resolve a different connection during a write. */
@RequiresApi(34)
internal class BackgroundIme(
    val owner: Owner,
    private val info: EditorInfo,
    val method: String,
    private val active: () -> Boolean,
    private val read: (Int) -> SurroundingText?,
    private val select: (Int, Int) -> Unit,
    private val commit: (String) -> Unit,
) {
    data class Owner(val display: Int, val window: Int, val pkg: String)

    fun matches(svc: DshAccessibilityService, target: Owner) = owner == target && active() && current(svc, method) === this &&
        DshAccessibilityService.instance === svc && owner(svc, info) == target

    private fun draft(): SurroundingText? = read(8192)?.takeIf {
        it.offset == 0 && it.selectionStart in 0..it.text.length && it.selectionEnd in 0..it.text.length &&
            it.text.length - it.selectionEnd < 8192
    }

    suspend fun write(svc: DshAccessibilityService, target: Owner, text: String, append: Boolean,
                      original: String? = null, allowed: suspend () -> Boolean): TextInput.Typed? {
        suspend fun connected() = allowed() && matches(svc, target)
        if (!connected()) return null
        // A new connection may not have its first surrounding text yet. Only repeat a read.
        val range = draft() ?: run {
            delay(100)
            if (!connected()) return null
            draft() ?: return null
        }
        val before = range.text.toString()
        if (original != null && original != before) return null
        val expected = if (append) before + text else text
        if (expected == before) return if (connected()) TextInput.Typed("unchanged", before) else null
        val end = before.length
        val start = if (append) end else 0
        if (range.selectionStart != start || range.selectionEnd != end) {
            if (!connected()) return null
            select(start, end)
            fun selected() = draft()?.let {
                it.text.toString() == before && it.selectionStart == start && it.selectionEnd == end
            } == true
            if (!selected()) {
                delay(80)
                if (!connected() || !selected()) return null
            }
        }
        if (!connected()) return null
        currentCoroutineContext().ensureActive()
        commit(text)
        // Only retry the read, never the write.
        for (wait in listOf(0L, 45L, 90L, 160L, 300L)) {
            if (wait > 0) delay(wait)
            if (!connected()) break
            if (draft()?.text?.toString() == expected && connected()) return TextInput.Typed(method, expected)
        }
        return TextInput.Typed(method, null)
    }

    companion object {
        private val sensitiveField = Regex("verification|one[ _-]?time[ _-]?code|(?:^|[^a-z])otp|passcode|password|payment|银行卡|身份证|密钥|助记词", RegexOption.IGNORE_CASE)

        fun sensitive(label: CharSequence?) = label != null &&
            (ScreenDecision.takeover(label.toString()) in listOf("login", "payment") || sensitiveField.containsMatchIn(label))

        fun current(svc: DshAccessibilityService, preferred: String? = null): BackgroundIme? {
            val keyboard = DshInputMethodService.instance?.backgroundIme
            val accessibility = svc.backgroundIme
            return if (accessibility != null && preferred == accessibility.method &&
                (keyboard == null || keyboard.owner == accessibility.owner)) accessibility else keyboard ?: accessibility
        }

        fun connected(svc: DshAccessibilityService, owner: Owner, preferred: String? = null) =
            current(svc, preferred)?.takeIf { it.matches(svc, owner) }

        // EditorInfo has no display ID. At connection start and again before use, resolve its
        // package to a single app window across displays. A hidden keyboard is OK.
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
                    if (display == Display.DEFAULT_DISPLAY && app != null) mainKnown = true
                    if (app != pkg) continue
                    if (match != null) return null
                    match = Owner(display, w.id, pkg)
                }
            }
            return match?.takeIf { mainKnown }
        }
    }
}
