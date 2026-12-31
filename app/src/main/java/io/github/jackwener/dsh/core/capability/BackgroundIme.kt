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

    suspend fun write(svc: DshAccessibilityService, target: Owner, text: String, append: Boolean,
                      allowed: suspend () -> Boolean): TextInput.Typed? {
        suspend fun connected(): Boolean = owner == target && allowed() && active() && current(svc) === this &&
            DshAccessibilityService.instance === svc && owner(svc, info) == target
        if (!connected()) return null
        // Only the selection range is needed. The editor need not expose its contents.
        val range = read(8192)
        if (range != null) {
            val end = range.offset + range.text.length
            val start = if (append) end else 0
            if (range.offset + range.selectionStart != start || range.offset + range.selectionEnd != end)
                select(start, end)
        }
        if (!connected()) return null
        currentCoroutineContext().ensureActive()
        commit(text)
        return TextInput.Typed(method, null)
    }

    companion object {
        private val sensitiveField = Regex("verification|one[ _-]?time[ _-]?code|(?:^|[^a-z])otp|passcode|password|payment|银行卡|身份证|密钥|助记词", RegexOption.IGNORE_CASE)

        fun sensitive(label: CharSequence?) = label != null &&
            (ScreenDecision.takeover(label.toString()) in listOf("login", "payment") || sensitiveField.containsMatchIn(label))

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
                    if (display == Display.DEFAULT_DISPLAY && app != null) mainKnown = true
                    if (app != pkg) continue
                    if (!w.isFocused || match != null) return null
                    match = Owner(display, w.id, pkg)
                }
            }
            return match?.takeIf { mainKnown }
        }
    }
}
