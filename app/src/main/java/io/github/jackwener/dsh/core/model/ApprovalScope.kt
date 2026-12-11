package io.github.jackwener.dsh.core.model

/** These actions require a person and a transaction-specific review; a rule cannot answer the card. */
internal fun requiresAttendedSend(tool: String): Boolean = tool in setOf("sms_send", "notification_reply")

internal const val PUBLIC_FEEDBACK_TOOL = "publish_optimization_feedback"
