package io.github.jackwener.dsh.core.ecosystem

/** Null means the Binder round trip failed, not that a previously granted task was revoked. */
internal fun jianSnapshotDropsControl(status: String?): Boolean =
    status != null && status !in setOf("OK", "LOADING", "BUSY", "INTERNAL")

internal fun jianSnapshotTargetState(raw: String?, hasTargets: Boolean): String =
    when {
        raw in setOf("viewport_unavailable", "document_not_ready") -> raw!!
        hasTargets -> "available"
        raw == "no_safe_visible_targets" -> raw
        else -> "no_clickable_targets"
    }

internal fun jianLayoutUnavailable(state: String?) = state == "viewport_unavailable" || state == "document_not_ready"

internal fun jianSnapshotNextAction(state: String): String? = when (state) {
    "viewport_unavailable" -> "Jian Browser has no usable rendering viewport. Keep the authorized tab and report this browser limitation. Do not retry scrolling, guess element IDs, or reopen the task tab. Full-page text can still be read."
    "document_not_ready" -> "The document is not ready. Wait for loading, then read the same authorized tab with jian_browser_snapshot. Do not scroll, click, or reopen it while loading."
    "available" -> null
    else -> "No safe visible link or button is available. Full-page text is separate from clickable targets; form fields and cross-origin links are not exposed here. Keep the tab and do not guess element IDs."
}

/** A repeated read is not an instruction to replace the existing page's grant. */
internal fun jianCanReuseReadUrl(requested: String?, existing: String?, deadline: Long, now: Long): Boolean =
    !requested.isNullOrBlank() && requested == existing && now < deadline
