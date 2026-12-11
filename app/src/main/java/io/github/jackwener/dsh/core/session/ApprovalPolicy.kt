package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.PUBLIC_FEEDBACK_TOOL
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.requiresAttendedSend

// approval/request's reason is an SDK pass-through field. The local guard uses this narrowly
// scoped prefix for an actual per-extension Ask Before Call setting. It can only require a
// card, never grant an action. No dependency on displayReason (not all SDKs forward it).
private const val EXTENSION_ASK_PREFIX = "@sugardot/approval:extension-confirm/v1\n"

internal fun extensionApprovalReason(reason: String?, tool: String): String? =
    reason?.takeIf { it.startsWith(EXTENSION_ASK_PREFIX + tool + ": ") }?.removePrefix(EXTENSION_ASK_PREFIX)

internal fun canGrantToolForSession(tool: String, risk: Risk, explicitAsk: Boolean): Boolean =
    !explicitAsk && risk != Risk.dangerous && !requiresAttendedSend(tool) && tool != PUBLIC_FEEDBACK_TOOL

/** Null means ask. Explicit refusals and system permissions are handled separately. */
internal fun automaticToolApproval(preset: PermissionPreset, tool: String, risk: Risk, explicitAsk: Boolean = false): Boolean? = when {
    preset == PermissionPreset.ReadOnly -> false
    explicitAsk || requiresAttendedSend(tool) -> null
    preset == PermissionPreset.Full -> true
    preset == PermissionPreset.Ask && (risk == Risk.read || risk == Risk.sensitive) -> true
    else -> null
}

internal fun presetApprovalOutcome(preset: PermissionPreset, card: PendingApproval): ApprovalOutcome? {
    if (!card.followsPreset && preset != PermissionPreset.ReadOnly) return null
    return automaticToolApproval(preset, card.toolName, card.risk)?.let {
        if (it) ApprovalOutcome.AllowOnce else ApprovalOutcome.Reject
    }
}
