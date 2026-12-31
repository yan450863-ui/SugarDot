package io.github.jackwener.dsh.core.capability

import android.graphics.Point
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import io.github.jackwener.dsh.service.ScreenSnapshot

internal sealed interface InputTarget {
    class Editor(val node: AccessibilityNodeInfo) : InputTarget
    class Keyboard(val node: AccessibilityNodeInfo) : InputTarget
    data object Ambiguous : InputTarget
    data object Missing : InputTarget
    data object Voice : InputTarget
    data object WindowChanged : InputTarget
}

internal val voiceLabels = setOf("按住说话", "按住转文字", "可按住转文字")
private val keyboardLabels = setOf("键盘", "切换键盘", "切换到键盘", "切换到键盘输入", "切换至键盘输入")
private fun AccessibilityNodeInfo.bounds() = Rect().also(::getBoundsInScreen)
private fun AccessibilityNodeInfo.matches(labels: Set<String>) = listOfNotNull(text, contentDescription)
    .any { it.toString().filterNot(Char::isWhitespace) in labels }

/** An OCR point can identify a native editor by containment. Never tap the point itself. */
internal fun ScreenSnapshot.inputTarget(ownPackage: String, native: AccessibilityNodeInfo? = null,
                                       ocr: Point? = null): InputTarget {
    if (windowId == null || packageName.isNullOrBlank() || packageName == ownPackage || packageName == "com.android.systemui")
        return InputTarget.WindowChanged
    val usable = nodes.filterIndexed { i, n -> !elements[i].system && n.windowId == windowId &&
        n.packageName?.toString() == packageName && n.isVisibleToUser && n.isEnabled }
    fun matchesTarget(n: AccessibilityNodeInfo) = when {
        native != null -> n == native
        ocr != null -> n.bounds().contains(ocr.x, ocr.y)
        else -> true
    }
    val editors = usable.filter { it.isEditable }
    if (editors.isNotEmpty()) {
        val candidates = if (native != null || ocr != null) editors.filter(::matchesTarget)
            else editors.filter { it.isFocused }.ifEmpty { editors }
        return when (candidates.size) {
            0 -> InputTarget.Missing
            1 -> InputTarget.Editor(candidates.single())
            else -> InputTarget.Ambiguous
        }
    }
    // Both the voice strip and an aligned keyboard switch must belong to this window.
    val voice = usable.singleOrNull { it.matches(voiceLabels) } ?: return InputTarget.Missing
    val bar = voice.bounds()
    val key = usable.singleOrNull {
        it.isClickable && it.matches(keyboardLabels) && it.bounds().let { b ->
            !b.isEmpty && !bar.isEmpty && b.centerY() in bar.top until bar.bottom && b.centerX() < bar.left
        }
    }
    if (!matchesTarget(voice) && (key == null || !matchesTarget(key))) return InputTarget.Missing
    return key?.let { InputTarget.Keyboard(it) } ?: InputTarget.Voice
}
