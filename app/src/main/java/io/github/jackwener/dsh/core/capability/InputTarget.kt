package io.github.jackwener.dsh.core.capability

import android.graphics.Point
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import io.github.jackwener.dsh.service.ScreenSnapshot

internal sealed interface InputTarget {
    class Editor(val node: AccessibilityNodeInfo) : InputTarget
    data object Ambiguous : InputTarget
    data object Missing : InputTarget
    data object WindowChanged : InputTarget
}

internal val AccessibilityNodeInfo.canWriteText: Boolean
    get() = isEditable || actionList.any {
        it.id == AccessibilityNodeInfo.ACTION_SET_TEXT || it.id == AccessibilityNodeInfo.ACTION_PASTE
    }

private fun AccessibilityNodeInfo.bounds() = Rect().also(::getBoundsInScreen)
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
    val editors = usable.filter { it.canWriteText }
    if (editors.isNotEmpty()) {
        val candidates = if (native != null || ocr != null) editors.filter(::matchesTarget)
            else editors.filter { it.isFocused }.ifEmpty { editors }
        return when (candidates.size) {
            0 -> InputTarget.Missing
            1 -> InputTarget.Editor(candidates.single())
            else -> InputTarget.Ambiguous
        }
    }
    return InputTarget.Missing
}
