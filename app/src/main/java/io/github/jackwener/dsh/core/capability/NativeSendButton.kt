package io.github.jackwener.dsh.core.capability

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import io.github.jackwener.dsh.core.capability.DirectMessage.Issue
import io.github.jackwener.dsh.service.ScreenSnapshot
import kotlinx.coroutines.delay

internal sealed interface SendCheck {
    class Ready(val button: AccessibilityNodeInfo) : SendCheck
    class Correct(val issue: Issue) : SendCheck
}

/** A chat label may own the accessibility action itself or be inside a native button. */
internal object NativeSendButton {
    private fun click(node: AccessibilityNodeInfo) =
        node.actionList.firstOrNull { it.id == AccessibilityNodeInfo.ACTION_CLICK }

    fun actionable(node: AccessibilityNodeInfo) = node.isClickable || click(node) != null

    fun owner(label: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var node = label
        repeat(6) {
            if (actionable(node)) return node
            node = node.parent ?: return null
        }
        return null
    }

    private fun issue(node: AccessibilityNodeInfo, pkg: String, window: Int): Issue? {
        if (node.packageName?.toString() != pkg || node.windowId != window) return Issue.BUTTON_WINDOW
        if (node.isPassword || node.isEditable) return Issue.PROTECTED
        if (!node.isVisibleToUser || !node.isEnabled) return Issue.BUTTON_INACTIVE
        // Both the label and its owner must agree. Never accept a bare 'Send' over conflicting metadata.
        for (value in listOf(node.text, node.contentDescription)) {
            if (!value.isNullOrBlank() && !ScreenDecision.plainSend(value.toString())) return Issue.BUTTON_LABEL
        }
        val action = click(node)?.label?.toString()?.trim()
        if (!action.isNullOrEmpty() && !ScreenDecision.plainSend(action) &&
            action.lowercase() !in setOf("点击", "点按", "click", "tap")) return Issue.BUTTON_LABEL
        return null
    }

    // The editor may publish the draft before the button is enabled. Only retry a read, never the action.
    suspend fun recheckInactive(first: SendCheck, readAgain: suspend () -> SendCheck): SendCheck {
        if (first !is SendCheck.Correct || first.issue != Issue.BUTTON_INACTIVE) return first
        delay(180)
        return readAgain()
    }

    /** No clicks or coordinate fallbacks. Check the complete draft from this same live window. */
    fun verify(
        context: Context, snap: ScreenSnapshot, target: AccessibilityNodeInfo?,
        request: String, width: Int, height: Int,
    ): SendCheck {
        val pkg = snap.packageName ?: return SendCheck.Correct(Issue.APP)
        if (target == null) return SendCheck.Correct(Issue.BUTTON_SOURCE)
        if (pkg == context.packageName ||
            pkg == android.provider.Telephony.Sms.getDefaultSmsPackage(context)) return SendCheck.Correct(Issue.PROTECTED)
        val app = runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull() ?: return SendCheck.Correct(Issue.APP)
        val nodes = snap.nodes
        // The hit must point into this exact snapshot, not a relocated accessibility object.
        val index = nodes.indexOfFirst { it === target }
        if (index < 0) return SendCheck.Correct(Issue.BUTTON)
        val label = nodes[index]
        if (!ScreenDecision.plainSend(snap.elements[index].label) ||
            (label.text.isNullOrBlank() && label.contentDescription.isNullOrBlank()))
            return SendCheck.Correct(Issue.BUTTON_LABEL)
        if (snap.windowId != label.windowId || snap.elements[index].system)
            return SendCheck.Correct(Issue.BUTTON_WINDOW)
        issue(label, pkg, label.windowId)?.let { return SendCheck.Correct(it) }
        val button = owner(label) ?: return SendCheck.Correct(Issue.BUTTON_ACTION)
        if (button !== label) {
            issue(button, pkg, label.windowId)?.let { return SendCheck.Correct(it) }
        }
        val elements = nodes.indices.filter {
            nodes[it].windowId == label.windowId && nodes[it].packageName?.toString() == pkg
        }.map { i ->
            val element = snap.elements[i]
            if (!element.editable) element else {
                val field = nodes[i]
                if (field.isPassword) return SendCheck.Correct(Issue.PROTECTED)
                if (field.isShowingHintText) return SendCheck.Correct(Issue.FIELD)
                // Screen reads abbreviate long text. Verify the entire real draft, never the preview.
                element.copy(text = TextInput.shownText(field))
            }
        }
        val issue = DirectMessage.issue(request, app, elements, snap.elements[index], width, height)
        return if (issue == null) SendCheck.Ready(button) else SendCheck.Correct(issue)
    }
}
