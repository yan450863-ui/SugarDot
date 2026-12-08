package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.Risk

/** Null means ask. Explicit refusals and system permissions are handled before this policy. */
internal fun automaticToolApproval(preset: PermissionPreset, tool: String, risk: Risk): Boolean? = when {
    preset == PermissionPreset.ReadOnly -> false
    preset == PermissionPreset.Full && tool !in setOf("sms_send", "notification_reply") -> true
    preset == PermissionPreset.Ask && (risk == Risk.read || risk == Risk.sensitive) -> true
    else -> null
}

internal fun presetApprovalOutcome(preset: PermissionPreset, card: PendingApproval): ApprovalOutcome? {
    if (!card.followsPreset && preset != PermissionPreset.ReadOnly) return null
    return automaticToolApproval(preset, card.toolName, card.risk)?.let {
        if (it) ApprovalOutcome.AllowOnce else ApprovalOutcome.Reject
    }
}
